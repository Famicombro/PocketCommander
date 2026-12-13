package com.famicombro.pocketcommander

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import java.util.Locale

internal enum class AppLanguage(val tag: String, val title: Int) {
    RU("ru", R.string.language_ru), EN("en", R.string.language_en);

    companion object {
        fun resolve(saved: String?, system: String): AppLanguage =
            entries.firstOrNull { it.tag == saved } ?: if (system == "ru") RU else EN
    }

    val locale: Locale = Locale.forLanguageTag(tag)
    fun configuration(base: Configuration) = Configuration(base).apply { setLocale(this@AppLanguage.locale) }
}

internal class LanguageSelection(saved: String?, system: String, private val persist: (String) -> Unit) {
    var current by mutableStateOf(AppLanguage.resolve(saved, system))
        private set

    init {
        if (saved != current.tag) persist(current.tag)
    }

    fun select(language: AppLanguage) {
        if (language == current) return
        persist(language.tag)
        current = language
    }
}

internal object AppLanguageSettings {
    private const val KEY = "language"
    private const val PREFS = "interface"
    private lateinit var selection: LanguageSelection
    val current get() = selection.current
    var resources by mutableStateOf<Resources?>(null)
        private set

    fun initialize(context: Context) {
        if (::selection.isInitialized) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        selection = LanguageSelection(prefs.getString(KEY, null), Resources.getSystem().configuration.locales[0].language) { tag ->
            prefs.edit { putString(KEY, tag) }
        }
        updateResources(context)
    }

    fun select(context: Context, language: AppLanguage) {
        if (language == current) return
        selection.select(language)
        updateResources(context)
    }

    private fun updateResources(context: Context) {
        val app = context.applicationContext
        resources = app.createConfigurationContext(current.configuration(app.resources.configuration)).resources
    }
}

// Detached storage workers have no Activity or application resources. Their write
// errors carry only resource IDs and an optional errno or attribute resource.
internal fun appText(id: Int, vararg args: Any): String {
    val resources = AppLanguageSettings.resources
        ?: return "@pc:$id" + args.joinToString("") { ":$it" }
    return if (args.isEmpty()) resources.getString(id) else resources.getString(id, *args)
}

// Only decode error payloads, never names, paths or already formatted UI labels.
// Android's reliable pipes can prefix a remote error with a system message.
private val workerPayload = Regex("""@pc:(\d+)(?::(@pc:)?(-?\d+))?""")

internal fun workerError(message: String): String {
    val resources = AppLanguageSettings.resources ?: return message
    return decodeWorkerError(message, resources.getString(R.string.pc_file_system_error)) { id, args ->
        resources.getString(id, *args)
    }
}

internal fun decodeWorkerError(
    message: String, fallback: String, format: (Int, Array<Any>) -> String
): String {
    val payload = message.removePrefix("Remote error: ").removePrefix("java.io.IOException: ")
    if (!payload.startsWith("@pc:")) return message
    val match = workerPayload.matchEntire(payload) ?: return fallback
    return try {
        val (id, nested, value) = match.destructured
        val args: Array<Any> = when {
            value.isEmpty() -> emptyArray()
            nested.isEmpty() -> arrayOf(value.toInt())
            else -> arrayOf(format(value.toInt(), emptyArray()))
        }
        format(id.toInt(), args)
    } catch (_: RuntimeException) {
        fallback
    }
}
