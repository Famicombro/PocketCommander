package com.famicombro.pocketcommander.filesystem

import com.famicombro.pocketcommander.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asContextElement

internal enum class DirectMetric {
    NAME, ACCESS, PATH, ATTRS, CREATE_FILE, SEPARATE, RENAME, AFTER_RENAME,
    STATUS, READABLE, VOLUMES, MANAGER, MANAGER_ROOT, STATE, REAL_PATH, VOLUME_BUILD, DESCRIPTION, AFTER_TOTAL,
    MANAGER_PRIMARY, VOLUME_LIST, SKIP_ROOT, SKIP_STATE, TEMP_CLOSE, CONTENT, TEMP_OPEN
}

internal class DirectCounters {
    private val counts = IntArray(DirectMetric.entries.size)
    private val times = LongArray(counts.size)

    // Other can include parallel workers. Creation and replacement publication are sequential.
    @Synchronized fun add(metric: DirectMetric, ns: Long) {
        counts[metric.ordinal]++
        times[metric.ordinal] += ns
    }

    fun count(metric: DirectMetric) = counts[metric.ordinal]
    operator fun get(metric: DirectMetric) = times[metric.ordinal]
    fun checks() = this[DirectMetric.ACCESS] + this[DirectMetric.PATH] + this[DirectMetric.ATTRS]

    fun breakdown(create: Boolean, total: Long): String = buildString {
        val prefix = if (create) "create" else "publish"
        var remaining = total
        fun field(name: String, ns: Long) {
            remaining -= ns
            append(" ${name}Ms=${ns / 1_000_000.0}")
        }
        append("phase=$prefix")
        field(prefix + "Access", get(DirectMetric.ACCESS))
        field(prefix + "Path", get(DirectMetric.PATH))
        field(prefix + "Attrs", get(DirectMetric.ATTRS))
        if (create) {
            field("name", get(DirectMetric.NAME))
            field("createFile", get(DirectMetric.CREATE_FILE))
        } else {
            field("separate", get(DirectMetric.SEPARATE))
            field("rename", get(DirectMetric.RENAME))
            field("afterRename", get(DirectMetric.AFTER_RENAME))
        }
        field(prefix + "Other", remaining)
    }

    fun calls(phase: String) = buildString {
        append("calls=$phase count/totalUs/avgNs")
        for (metric in DirectMetric.entries) {
            val n = count(metric)
            val ns = get(metric)
            append(" ${metric.name}=$n/${ns / 1000}/${if (n == 0) 0L else ns / n}")
        }
    }
}

internal fun countTemporaryOpen() {
    if (BuildConfig.BUILD_TYPE == "profileable") ReplacementTimings.current.get()?.active?.add(DirectMetric.TEMP_OPEN, 0)
}

internal fun skippedAccess(metric: DirectMetric) {
    if (BuildConfig.BUILD_TYPE == "profileable") ReplacementTimings.current.get()?.active?.add(metric, 0)
}

internal inline fun <T> directMeasure(metric: DirectMetric, block: () -> T): T {
    if (BuildConfig.BUILD_TYPE != "profileable") return block()
    val stats = ReplacementTimings.current.get() ?: return block()
    return stats.measure(metric, block)
}
internal inline fun <T> measureReplacementContent(writer: java.io.OutputStream?, block: () -> T): T =
    if (writer == null) block() else directMeasure(DirectMetric.CONTENT, block)

internal enum class ReplacementStep { CREATE, WRITE, SOURCE, TARGET, PUBLISH }

internal class ReplacementTimings(val clock: () -> Long = System::nanoTime) {
    companion object {
        val current = ThreadLocal<ReplacementTimings?>()
        fun forCopy(move: Boolean, delete: Boolean) =
            if (BuildConfig.BUILD_TYPE == "profileable" && !move && !delete) ReplacementTimings() else null
    }

    val ioContext = Dispatchers.IO + current.asContextElement(this)
    val create = DirectCounters()
    val publish = DirectCounters()
    val other = DirectCounters()
    var active = other
    private val start = clock()

    // Outer access/path measurements include their API calls. Count nested calls separately.
    inline fun <T> measure(metric: DirectMetric, block: () -> T): T {
        val bucket = active
        val after = metric == DirectMetric.AFTER_RENAME && bucket === publish
        val prior = if (after) bucket.checks() else 0L
        val before = clock()
        try {
            return block()
        } finally {
            val elapsed = clock() - before
            val nested = if (after) bucket.checks() - prior else 0L
            if (after) bucket.add(DirectMetric.AFTER_TOTAL, elapsed)
            bucket.add(metric, elapsed - nested)
        }
    }

    fun details() = listOf(
        create.breakdown(true, nanos[ReplacementStep.CREATE.ordinal]),
        publish.breakdown(false, nanos[ReplacementStep.PUBLISH.ordinal]),
        create.calls("create"), publish.calls("publish"), other.calls("other")
    )
    val nanos = LongArray(ReplacementStep.entries.size)
    var metadataNs = 0L
    var waitNs = 0L
    var published = 0
    val fileSync = FileSyncSamples()

    fun summary(): String? {
        if (nanos[ReplacementStep.CREATE.ordinal] == 0L) return null
        val total = clock() - start
        val remainder = total - metadataNs - nanos.sum() - waitNs
        val buckets = listOf(create, publish, other)
        fun calls(metric: DirectMetric) = buckets.sumOf { it.count(metric) }
        val managerCalls = calls(DirectMetric.MANAGER) + calls(DirectMetric.MANAGER_PRIMARY) +
            calls(DirectMetric.MANAGER_ROOT)
        val stateCalls = calls(DirectMetric.STATE)
        val lists = calls(DirectMetric.VOLUME_LIST)
        val access = buckets.sumOf { it[DirectMetric.ACCESS] }
        return buildString {
            append("published=$published totalMs=${total / 1_000_000} waitMs=${waitNs / 1_000_000}")
            append(" metadataMs=${metadataNs / 1_000_000}")
            for (step in ReplacementStep.entries) {
                val elapsed = nanos[step.ordinal] - if (step == ReplacementStep.WRITE) fileSync.total else 0L
                append(" ${step.name.lowercase()}Ms=${elapsed / 1_000_000}")
            }
            append(" otherMs=${remainder / 1_000_000} netMs=${(total - waitNs) / 1_000_000}")
            append(" accessMs=${access / 1_000_000.0} apiCalls=${managerCalls + stateCalls + lists}")
            append(" tempOpens=${calls(DirectMetric.TEMP_OPEN)} tempCloses=${calls(DirectMetric.TEMP_CLOSE)}")
            append(" createWriteMs=${(nanos[ReplacementStep.CREATE.ordinal] + nanos[ReplacementStep.WRITE.ordinal]) / 1_000_000.0}")
            append(fileSync.report())
            append(" managerCalls=$managerCalls volumeLists=$lists stateCalls=$stateCalls")
            append(" skipped=${calls(DirectMetric.SKIP_ROOT) + calls(DirectMetric.SKIP_STATE)}")
        }
    }
}

internal inline fun <T> ReplacementTimings?.timed(step: ReplacementStep, block: () -> T): T {
    if (this == null) return block()
    val prior = active
    active = when (step) {
        ReplacementStep.CREATE -> create
        ReplacementStep.PUBLISH -> publish
        else -> other
    }
    val start = clock()
    try {
        return block()
    } finally {
        nanos[step.ordinal] += clock() - start
        active = prior
    }
}

// Sequential replacements only. Keep exact quantiles for typical groups, bounded sampling thereafter.
internal class FileSyncSamples {
    private var samples = LongArray(0)
    private var count = 0
    private var maximum = 0L
    private var errors = 0
    private var unsupported = 0
    var total = 0L
        private set

    fun record(ns: Long, failure: Exception?) {
        total += ns
        maximum = maxOf(maximum, ns)
        if (failure != null) {
            val unavailable = generateSequence<Throwable>(failure) { it.cause }.take(8).any {
                it is UnsupportedOperationException || it is android.system.ErrnoException &&
                    (it.errno == android.system.OsConstants.EOPNOTSUPP ||
                     it.errno == android.system.OsConstants.ENOSYS || it.errno == android.system.OsConstants.EINVAL)
            }
            if (unavailable) unsupported++ else errors++
        }
        if (count == samples.size && count < 16384) samples = samples.copyOf(maxOf(64, count * 2))
        val index = if (count < samples.size) count else kotlin.random.Random.nextInt(count + 1)
        if (index < samples.size) samples[index] = ns
        count++
    }

    fun report(): String {
        val sorted = samples.copyOf(minOf(count, samples.size))
        sorted.sort()
        val n = sorted.size
        val median = if (n == 0) 0.0 else (sorted[(n - 1) / 2].toDouble() + sorted[n / 2]) / 2
        val p95 = if (n == 0) 0L else sorted[(n * 95 - 1) / 100]
        return " fileSyncCount=$count fileSyncMs=${total / 1e6}" +
            " fileSyncAvgMs=${total / 1e6 / maxOf(1, count)} fileSyncMaxMs=${maximum / 1e6}" +
            " fileSyncErrors=$errors fileSyncUnsupported=$unsupported" +
            " fileSyncMedianMs=${median / 1e6} fileSyncP95Ms=${p95 / 1e6} fileSyncSamples=$n"
    }
}

internal inline fun ReplacementTimings?.measureFileSync(block: () -> Unit) {
    if (this == null) return block()
    val start = clock()
    var failure: Exception? = null
    try {
        block()
    } catch (e: Exception) {
        failure = e
        throw e
    } finally {
        fileSync.record(clock() - start, failure)
    }
}
