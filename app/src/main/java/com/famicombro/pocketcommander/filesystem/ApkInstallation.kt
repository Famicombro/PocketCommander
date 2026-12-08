package com.famicombro.pocketcommander.filesystem

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import com.famicombro.pocketcommander.model.FileItem

internal const val APK_MIME_TYPE = "application/vnd.android.package-archive"

internal fun FileItem.isApkFile(): Boolean = !isDirectory && name.endsWith(".apk", ignoreCase = true)

// Keep this intent-based flow so Android obtains consent and reads the selected content URI.
@Suppress("DEPRECATION")
internal fun OpenTarget.installIntent(context: Context): Intent {
    require(uri.scheme == "content" && mime == APK_MIME_TYPE)
    val intent = Intent(Intent.ACTION_INSTALL_PACKAGE)
        .setDataAndType(uri, mime)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    intent.clipData = ClipData.newRawUri("APK", uri)
    return intent.requireSystemHandler(context, Manifest.permission.INSTALL_PACKAGES)
}

internal fun apkPermissionSettingsIntent(context: Context): Intent =
    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", context.packageName, null))
        .requireSystemHandler(context)

private fun Intent.requireSystemHandler(context: Context, permission: String? = null): Intent {
    val manager = context.packageManager
    val handler = manager.queryIntentActivities(this, PackageManager.MATCH_DEFAULT_ONLY or PackageManager.MATCH_SYSTEM_ONLY)
        .map { it.activityInfo }
        .firstOrNull {
            it.exported && (permission == null || manager.checkPermission(permission, it.packageName) == PackageManager.PERMISSION_GRANTED)
        } ?: throw ActivityNotFoundException()
    return setClassName(handler.packageName, handler.name)
}
