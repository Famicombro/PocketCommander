package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText
import com.famicombro.pocketcommander.filesystem.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.util.TreeMap


internal data class RenameRules(
    val mask: String = "[N]", val start: String = "1", val step: String = "1",
    val find: String = "", val replacement: String = "", val casing: Int = 0, val keep: Boolean = true
)

internal data class RenameInput(val name: String, val folder: Boolean = false)
internal data class RenameRow(val old: String, val new: String, val error: String? = null)
internal data class RenamePlan(val rules: RenameRules, val rows: List<RenameRow>) {
    val valid = rows.none { it.error != null } && rows.any { it.old != it.new }
}

internal class RenameDirectory(existing: List<String>, private val fs: DestinationFs, private val direct: Boolean = false) {
    private val occupied = TreeMap<String, Int>(String.CASE_INSENSITIVE_ORDER).apply {
        existing.forEach { put(it, (get(it) ?: 0) + 1) }
    }

    suspend fun plan(inputs: List<RenameInput>, rules: RenameRules): RenamePlan {
        val start = rules.start.toLongOrNull()
        val step = rules.step.toLongOrNull()
        val tokens = mutableListOf<String>()
        val mask = rules.mask
        var pos = 0
        while (pos < mask.length) {
            val end = when (mask[pos]) {
                '[' -> mask.indexOf(']', pos) + 1
                ']' -> 0
                else -> {
                    var i = pos + 1
                    while (i < mask.length && mask[i] != '[' && mask[i] != ']') i++
                    i
                }
            }
            if (end <= pos) break
            val token = mask.substring(pos, end)
            if (token.startsWith('[') && token != "[N]" && token != "[E]" && token != "[C]" &&
                !(token.startsWith("[C:") && token.substring(3, token.lastIndex) in widths)) break
            tokens.add(token)
            pos = end
        }
        val invalid = when {
            mask.isBlank() || pos != mask.length -> Msg.batch_bad_mask
            start == null || step == null || start < 0 || step <= 0 ||
                inputs.size > 1 && step > (Long.MAX_VALUE - start) / (inputs.size - 1) -> Msg.batch_bad_count
            else -> null
        }
        if (invalid != null) return RenamePlan(rules, inputs.map { RenameRow(it.name, "", appText(invalid)) })
        val explicitExtension = "[E]" in tokens
        val counts = TreeMap<String, Int>(String.CASE_INSENSITIVE_ORDER)
        val rows = inputs.mapIndexed { i, input ->
            currentCoroutineContext().ensureActive()
            val old = input.name
            val dot = old.lastIndexOf('.').takeIf { !input.folder && it > 0 && it < old.lastIndex }
            val stem = dot?.let { old.substring(0, it) } ?: old
            val suffix = dot?.let { old.substring(it) }.orEmpty()
            val number = (start!! + step!! * i).toString()
            val raw = buildString {
                for (token in tokens) {
                    append(when (token) {
                        "[N]" -> stem
                        "[E]" -> {
                            if (suffix.isEmpty() && lastOrNull() == '.') deleteCharAt(lastIndex)
                            suffix.drop(1)
                        }
                        "[C]" -> number
                        else -> if (token.startsWith("[C:")) number.padStart(token.substring(3, token.lastIndex).toInt(), '0') else token
                    })
                    if (length > 1024) break
                }
            }
            if (raw.length > 1024) return@mapIndexed RenameRow(old, "", appText(Msg.pc_invalid_file_name))
            val replaced = if (rules.find.isEmpty()) raw else raw.replace(rules.find, rules.replacement)
            if (replaced.length > 1024) return@mapIndexed RenameRow(old, "", appText(Msg.pc_invalid_file_name))
            val converted = when (rules.casing) {
                1 -> replaced.lowercase()
                2 -> replaced.uppercase()
                else -> replaced
            }
            val name = if (!rules.keep || suffix.isEmpty()) converted
                else if ((replaced != stem || explicitExtension) && converted.endsWith(suffix, true))
                    converted.dropLast(suffix.length) + suffix
                else converted + suffix
            val error = try {
                validateOperationName(name)
                fs.checkName(name)
                when {
                    converted.isBlank() || name.length > 255 || direct && name.toByteArray().size > 255 -> appText(Msg.pc_invalid_file_name)
                    (occupied[old] ?: 0) > 1 -> appText(Msg.batch_occupied)
                    old == name -> null
                    old.equals(name, true) -> if (direct && occupied[old] == 1) null else appText(Msg.batch_case_only)
                    name in occupied -> appText(Msg.batch_occupied)
                    else -> null
                }
            } catch (e: IOException) { e.message }
            counts[name] = (counts[name] ?: 0) + 1
            RenameRow(old, name, error)
        }
        return RenamePlan(rules, rows.map {
            if (it.error == null && (counts[it.new] ?: 0) > 1) it.copy(error = appText(Msg.batch_duplicate)) else it
        })
    }

    private companion object { val widths = (1..18).map(Int::toString).toSet() }
}

internal suspend fun OperationStorage.renameDirectory(items: List<OperationSource>): RenameDirectory {
    val location = items.first().parent
    val listings = SafTransferListings()
    if (items.any { it.parent != location } || !canOfferContextWrite(location) ||
        !(if (location is BrowserLocation.Saf) canRenameSafSources(items, listings)
          else canCreateIn(location) && canRemoveSources(items))) throw IOException(appText(Msg.pc_folder_is_not_writable))
    val parent = directory(location, listings)
    val existing = when (parent) {
        is OperationStorage.SafNode -> parent.listedNames()
        is AdbNode -> parent.listedChildren().map { it.name }
        else -> parent.children().map { it.name }
    }
    return RenameDirectory(existing, parent.destinationFs, parent is LocalOperationNode)
}

internal suspend fun RenamePlan.execute(change: suspend (Int, String) -> Unit) {
    if (!valid) throw IOException(rows.firstNotNullOfOrNull { it.error } ?: appText(Msg.batch_unchanged))
    rows.forEachIndexed { index, row ->
        currentCoroutineContext().ensureActive()
        if (row.old != row.new) change(index, row.new)
    }
}
