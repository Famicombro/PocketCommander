package com.famicombro.pocketcommander.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.util.LruCache
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.famicombro.pocketcommander.R
import com.famicombro.pocketcommander.model.DocumentResource
import com.famicombro.pocketcommander.model.FileItem
import com.famicombro.pocketcommander.model.LocalResource
import kotlinx.coroutines.*
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import kotlin.coroutines.resume

internal enum class Preview(val title: Int, val bit: Int) {
    IMAGE(R.string.preview_images, 1), VIDEO(R.string.preview_video, 2), APK(R.string.preview_apk, 4)
}

internal fun previewType(item: FileItem, mask: Int): Preview? {
    if (mask == 0 || item.isDirectory) return null
    val mime = item.mimeType.orEmpty()
    val type = when (item.name.substringAfterLast('.', "").lowercase()) {
        "apk" -> if (item.resource is LocalResource) Preview.APK else return null
        "jpg", "jpeg", "png", "webp", "bmp", "gif", "heic", "heif", "avif", "ico" -> Preview.IMAGE
        "mp4", "m4v", "webm", "3gp", "mkv", "avi", "mov", "ts", "mpeg", "mpg" -> Preview.VIDEO
        else -> when {
            mime.startsWith("image/") -> Preview.IMAGE
            mime.startsWith("video/") -> Preview.VIDEO
            else -> return null
        }
    }
    return type.takeIf { mask and it.bit != 0 }
}

private const val EDGE = 192
internal fun previewSize(width: Int, height: Int): Pair<Int, Int> {
    require(width > 0 && height > 0)
    val ratio = minOf(1.0, EDGE.toDouble() / maxOf(width, height))
    return maxOf(1, (width * ratio).toInt()) to maxOf(1, (height * ratio).toInt())
}

internal data class PreviewSource(val mask: Int, val root: File?)
private data class PreviewKey(val source: Preview, val id: String, val size: Long?, val modified: Long?)

private object PreviewCache {
    val workers = Dispatchers.IO.limitedParallelism(2)
    val images = object : LruCache<PreviewKey, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: PreviewKey, value: Bitmap) = value.allocationByteCount
    }
}

@Composable
internal fun PanelIcon(item: FileItem?, source: PreviewSource?, directory: Boolean, selected: Boolean,
                       dpSize: Int, fallback: (@Composable () -> Unit)? = null) {
    val type = if (selected || item == null || source == null) null else
        remember(item, source) { previewType(item, source.mask) }
    if (type == null || item == null || source == null) {
        if (fallback == null) EntryIcon(directory, selected, dpSize) else fallback()
        return
    }
    val context = LocalContext.current.applicationContext
    val id = remember(item, type) { PreviewKey(type, item.resource.id, item.size, item.lastModified) }
    key(id, source.root) {
        val bitmap by produceState<Bitmap?>(null) {
            value = withContext(PreviewCache.workers) {
                val cacheable = item.lastModified != null && item.lastModified != 0L
                if (cacheable) PreviewCache.images.get(id)?.let { return@withContext it }
                suspendCancellableCoroutine<Bitmap?> { job ->
                    val signal = CancellationSignal()
                    job.invokeOnCancellation { signal.cancel() }
                    val result = try {
                        signal.throwIfCanceled()
                        decodePreview(context, item, source.root, type, signal)?.let { image ->
                            val (w, h) = previewSize(image.width, image.height)
                            Bitmap.createScaledBitmap(image, w, h, true)
                        }
                    } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
                    if (job.isActive) {
                        if (cacheable && result != null) PreviewCache.images.put(id, result)
                        job.resume(result)
                    }
                }
            }
        }
        val image = bitmap
        if (image != null) Image(image.asImageBitmap(), null, Modifier.size(dpSize.dp))
        else if (fallback == null) EntryIcon(directory, false, dpSize) else fallback()
    }
}

@Suppress("DEPRECATION")
private fun decodePreview(context: Context, item: FileItem, root: File?, type: Preview,
                          signal: CancellationSignal): Bitmap? {
    val resolver = context.contentResolver
    val uri = if (item.resource is DocumentResource && root == null)
        Uri.parse(item.resource.id).takeIf { it.scheme == "content" } else null
    val file = if (root != null && item.resource is LocalResource) {
        val path = File(item.resource.id).toPath()
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) ||
            !path.toRealPath().startsWith(root.toPath().toRealPath())) return null
        path.toFile()
    } else null
    if (file == null && uri == null) return null
    if (uri != null && Build.VERSION.SDK_INT >= 29) {
        try {
            return resolver.loadThumbnail(uri, Size(EDGE, EDGE), signal)
        } catch (_: java.io.IOException) {
            // Providers without thumbnail support can still offer a readable descriptor.
        } catch (_: UnsupportedOperationException) { }
    }
    signal.throwIfCanceled()
    return when (type) {
        Preview.APK -> {
            val path = file?.absolutePath ?: return null
            val pm = context.packageManager
            val app = pm.getPackageArchiveInfo(path, 0)?.applicationInfo ?: return null
            if (app.icon == 0) return null
            app.sourceDir = path
            app.publicSourceDir = path
            signal.throwIfCanceled()
            pm.getResourcesForApplication(app).getDrawable(app.icon, null).toBitmap(EDGE, EDGE)
        }
        Preview.IMAGE -> if (Build.VERSION.SDK_INT >= 28) {
            val input = if (file != null) ImageDecoder.createSource(file)
                else ImageDecoder.createSource(resolver, requireNotNull(uri))
            ImageDecoder.decodeBitmap(input) { decoder, info, _ ->
                signal.throwIfCanceled()
                val (w, h) = previewSize(info.size.width, info.size.height)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSize(w, h)
            }
        } else {
            fun read(options: BitmapFactory.Options): Bitmap? {
                signal.throwIfCanceled()
                if (file != null) return BitmapFactory.decodeFile(file.path, options)
                return resolver.openFileDescriptor(requireNotNull(uri), "r", signal)?.use {
                    BitmapFactory.decodeFileDescriptor(it.fileDescriptor, null, options)
                }
            }
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            read(options)
            require(options.outWidth > 0 && options.outHeight > 0)
            options.inJustDecodeBounds = false
            options.inSampleSize = 1
            while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > EDGE * 2)
                options.inSampleSize *= 2
            read(options)
        }
        Preview.VIDEO -> {
            val video = MediaMetadataRetriever()
            try {
                if (file != null) video.setDataSource(file.path)
                else resolver.openAssetFileDescriptor(requireNotNull(uri), "r", signal)?.use {
                    if (it.declaredLength < 0) video.setDataSource(it.fileDescriptor)
                    else video.setDataSource(it.fileDescriptor, it.startOffset, it.declaredLength)
                } ?: return null
                signal.throwIfCanceled()
                if (Build.VERSION.SDK_INT >= 27)
                    video.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, EDGE, EDGE)
                else {
                    val width = video.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
                    val height = video.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
                    if (width !in 1..1920 || height !in 1..1920) return null
                    video.getFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                }
            } finally { video.release() }
        }
    }
}
