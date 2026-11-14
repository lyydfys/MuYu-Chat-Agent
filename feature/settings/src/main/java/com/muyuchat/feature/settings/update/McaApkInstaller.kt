package com.muyuchat.feature.settings.update

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

/**
 * Hands a verified update archive to the system installer.
 *
 * ## Why the app installs nothing itself
 *
 * Installing an APK requires either the user's confirmation in the system installer or an elevated permission MCA does not hold - and should not.
 * So this only *offers* the file: the installer shows its own screen, the person taps 安装, and the platform does the rest.
 *
 * ## Why FileProvider, not a file path
 *
 * Since Android 7 a `file://` URI cannot be handed to another app. [FileProvider] turns the archive into a `content://` URI with a temporary read
 * grant scoped to that one intent.
 *
 * ## The layout contract
 *
 * The file must live under `filesDir/updates/`, which is the `app_updates` path declared in the app's `image_share_file_paths.xml`. A path
 * anywhere else makes [FileProvider.getUriForFile] throw, and the failure would surface here rather than at download time.
 */
object McaApkInstaller {

    /** Relative to `filesDir`; must match the `app_updates` entry in the provider paths. */
    const val UPDATE_DIRECTORY = "updates"

    /** Where a verified archive belongs. */
    fun targetFile(context: Context, fileName: String = "mca-update.apk"): File =
        File(File(context.filesDir, UPDATE_DIRECTORY), fileName)

    /**
     * Opens the system installer for [apk].
     *
     * Returns a failed [Result] instead of throwing: an update that cannot be handed over must leave the app running and say so, not crash on the
     * way out.
     */
    fun install(context: Context, apk: File): Result<Unit> {
        if (!apk.isFile) {
            return Result.failure(IllegalStateException("update archive is missing"))
        }
        return runCatching {
            val authority = context.packageName + ".fileprovider"
            val uri = FileProvider.getUriForFile(context, authority, apk)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }
}
