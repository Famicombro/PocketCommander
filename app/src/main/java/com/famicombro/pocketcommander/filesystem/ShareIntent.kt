package com.famicombro.pocketcommander.filesystem

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import java.util.Locale

internal data class ShareStream(val uri: String, val mime: String)

// The same ordered list backs EXTRA_STREAM and ClipData, including single-file grants.
internal class ShareIntentSpec(val streams: List<ShareStream>) {
    init {
        require(streams.isNotEmpty())
        for (stream in streams) {
            val value = stream.uri
            require(value.startsWith("content://"))
            val authority = value.substringAfter("content://").substringBefore('/')
            require(authority.isNotBlank() && authority.none { it.isWhitespace() || it == '?' || it == '#' })
        }
    }

    val action = if (streams.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE
    val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
    val type: String

    init {
        val types = streams.map { it.mime.substringBefore(';').trim().lowercase(Locale.ROOT) }
        val first = types.first()
        val family = first.substringBefore('/')
        type = when {
            types.any { '/' !in it || it.startsWith('/') || it.endsWith('/') } -> "*/*"
            types.all { it == first } -> first
            types.all { it.substringBefore('/') == family } -> "$family/*"
            else -> "*/*"
        }
    }

    fun chooser(title: String): Intent {
        val uris = streams.mapTo(ArrayList(streams.size)) { Uri.parse(it.uri) }
        val clip = ClipData(title, arrayOf(type), ClipData.Item(uris.first()))
        for (index in 1 until uris.size) clip.addItem(ClipData.Item(uris[index]))
        val send = Intent(action).setType(type).addFlags(flags)
        send.clipData = clip
        if (action == Intent.ACTION_SEND) send.putExtra(Intent.EXTRA_STREAM, uris.single())
        else send.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        return Intent.createChooser(send, title)
    }
}
