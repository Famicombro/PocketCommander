package com.famicombro.pocketcommander.ui

import android.content.Context
import android.net.ConnectivityManager
import com.famicombro.pocketcommander.BuildConfig
import com.famicombro.pocketcommander.ui.theme.ThemeJson
import java.io.IOException
import java.net.URL
import java.nio.ByteBuffer
import javax.net.ssl.HttpsURLConnection

internal const val RELEASES_PAGE = "https://github.com/Famicombro/PocketCommander/releases"
private const val REPO = "https://api.github.com/repos/Famicombro/PocketCommander"
private const val LIMIT = 512 * 1024

internal enum class UpdateStatus { NEW, CURRENT, EMPTY, INACCESSIBLE, OFFLINE, UNAVAILABLE, INVALID }
internal data class UpdateResult(
    val status: UpdateStatus, val code: Int = 0, val tag: String = "", val notes: String = "",
    val time: Long = 0, val apkUrl: String? = null
) {
    fun downloadUrl(installed: Int): String? =
        apkUrl?.takeIf { status == UpdateStatus.NEW && code > installed &&
            releaseTag.matches(tag) && it == "$RELEASES_PAGE/download/$tag/${apkName(tag)}" }
}

private val releaseTag = Regex("""v?[0-9]{1,9}\.[0-9]{1,9}\.[0-9]{1,9}""")
private fun apkName(tag: String) = "PocketCommander-${tag.removePrefix("v")}.apk"

internal fun checkRelease(installed: Int, offline: () -> Boolean,
                          request: (String) -> Pair<Int, String>): UpdateResult {
    try {
        val (status, json) = request("$REPO/releases/latest")
        if (status == 404) {
            // GitHub conceals private repositories behind the same response as a missing release.
            val (probe, info) = request(REPO)
            return UpdateResult(when (probe) {
                200 -> {
                    require(ThemeJson(info).read()["full_name"] == "Famicombro/PocketCommander")
                    UpdateStatus.EMPTY
                }
                404 -> UpdateStatus.INACCESSIBLE
                else -> UpdateStatus.UNAVAILABLE
            })
        }
        if (status != 200) return UpdateResult(UpdateStatus.UNAVAILABLE)
        val fields = ThemeJson(json, retainArrays = true).read()
        val tag = requireNotNull(fields["tag_name"] as? String)
        require(releaseTag.matches(tag))
        require(fields["html_url"] == "$RELEASES_PAGE/tag/$tag")
        require(fields["draft"] == false && fields["prerelease"] == false)
        val lines = requireNotNull(fields["body"] as? String).lineSequence()
        val marker = lines.filter { it.trim().startsWith("versionCode:") }.single().trim()
        val number = marker.substringAfter(':').trim()
        require(number.matches(Regex("[1-9][0-9]{0,9}")))
        val code = number.toInt()
        val notes = lines.filter { it.trim() != marker }.joinToString(" ", limit = 80)
            .replace(Regex("""[\p{Cc}\p{Cf}]"""), " ").trim().take(240).dropLastWhile { it.isHighSurrogate() }
        if (code <= installed) return UpdateResult(UpdateStatus.CURRENT, code, tag, notes)
        val apk = (fields["assets"] as? List<*>)?.filterIsInstance<Map<*, *>>()
            ?.singleOrNull { it["name"] == apkName(tag) }
        val result = UpdateResult(UpdateStatus.NEW, code, tag, notes,
            apkUrl = apk?.get("browser_download_url") as? String)
        return result.copy(apkUrl = result.downloadUrl(installed))
    } catch (_: IOException) {
        return UpdateResult(if (offline()) UpdateStatus.OFFLINE else UpdateStatus.UNAVAILABLE)
    } catch (_: SecurityException) {
        return UpdateResult(UpdateStatus.UNAVAILABLE)
    } catch (_: RuntimeException) {
        return UpdateResult(UpdateStatus.INVALID)
    }
}

private fun githubRequest(endpoint: String): Pair<Int, String> {
    val connection = URL(endpoint).openConnection() as HttpsURLConnection
    try {
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.connectTimeout = 8000
        connection.readTimeout = 10000
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        connection.setRequestProperty("User-Agent", "PocketCommander")
        val status = connection.responseCode
        if (status != 200) return status to ""
        return status to connection.inputStream.use { input ->
            val bytes = ByteArray(LIMIT + 1)
            var used = 0
            while (used < bytes.size) {
                val n = input.read(bytes, used, bytes.size - used)
                if (n < 0) break
                require(n > 0)
                used += n
            }
            require(used <= LIMIT)
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes, 0, used)).toString()
        }
    } finally {
        connection.disconnect()
    }
}

internal class UpdateHistory(private val context: Context) {
    private val prefs get() = context.getSharedPreferences("app_updates", Context.MODE_PRIVATE)

    fun last(): UpdateResult? = with(prefs) {
        if (getInt("installed", 0) != BuildConfig.VERSION_CODE) return null
        val status = UpdateStatus.entries.find { it.name == getString("status", null) } ?: return null
        UpdateResult(status, getInt("code", 0), getString("tag", "").orEmpty(),
            getString("notes", "").orEmpty(), getLong("time", 0), getString("apk", null))
    }

    fun check(): UpdateResult {
        val result = checkRelease(BuildConfig.VERSION_CODE, {
            context.getSystemService(ConnectivityManager::class.java)?.activeNetwork == null
        }, ::githubRequest).copy(time = System.currentTimeMillis())
        prefs.edit().putInt("installed", BuildConfig.VERSION_CODE).putString("status", result.status.name)
            .putLong("time", result.time).putInt("code", result.code)
            .putString("tag", result.tag).putString("notes", result.notes)
            .putString("apk", result.apkUrl).apply()
        return result
    }
}
