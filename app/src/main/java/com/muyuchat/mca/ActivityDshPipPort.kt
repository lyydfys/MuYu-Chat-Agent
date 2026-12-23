package com.muyuchat.mca

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import android.os.Build
import android.util.Rational
import com.muyuchat.feature.dsh.workspace.ui.DshPipPort

/** MainActivity publishes one port per instance and removes it on destruction. */
internal class ActivityDshPipPort(private val activity: Activity) : DshPipPort {
    override fun isAvailable(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    override fun enterShrunken(): String? {
        if (!isAvailable()) return activity.getString(R.string.main_activity_pip_unsupported)
        if (activity.isInPictureInPictureMode) return null
        return runCatching {
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(Rational(3, 4))
                .build()
            if (activity.enterPictureInPictureMode(params)) null
            else activity.getString(R.string.main_activity_pip_refused)
        }.getOrElse { error ->
            activity.getString(R.string.main_activity_pip_launch_failed, error.javaClass.simpleName)
        }
    }
}
