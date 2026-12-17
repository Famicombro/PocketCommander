package com.famicombro.pocketcommander.filesystem

import android.webkit.MimeTypeMap
import java.util.Locale

private const val UNKNOWN_MIME_TYPE = "application/octet-stream"

internal fun fileMimeType(
    name: String,
    lookup: (String) -> String? = { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it) }
): String? {
    val dot = name.lastIndexOf('.')
    if (dot <= 0 || dot == name.lastIndex) return null
    return lookup(name.substring(dot + 1).lowercase(Locale.ROOT))
}

internal fun externalFileMimeType(
    name: String,
    providerMime: String?,
    lookup: (String) -> String? = { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it) }
): String = providerMime?.trim()
    ?.takeUnless { it.isEmpty() || it.equals(UNKNOWN_MIME_TYPE, ignoreCase = true) }
    ?: fileMimeType(name, lookup)
    ?: UNKNOWN_MIME_TYPE
