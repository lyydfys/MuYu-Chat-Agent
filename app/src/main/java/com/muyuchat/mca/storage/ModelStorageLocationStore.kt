package com.muyuchat.mca.storage

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.ContextCompat
import java.io.File

internal enum class ModelStorageCategory(val subDir: String) {
    IMAGE_MODELS("image_models"),
    IMAGE_LORAS("image_loras"),
    IMAGE_UPSCALERS("image_upscalers"),
    IMAGE_TEXTUAL_INVERSIONS("textual_inversions")
}

internal enum class ModelStorageMode(val wireName: String) {
    INTERNAL_APP_PRIVATE("internal"),
    EXTERNAL_DOWNLOADS("external_downloads");

    companion object {
        fun fromWireName(raw: String?): ModelStorageMode {
            val normalized = raw?.trim()?.lowercase().orEmpty()
            return entries.firstOrNull { it.wireName == normalized } ?: INTERNAL_APP_PRIVATE
        }
    }
}

/**
 * Single owner for the active image-model storage mode (`filesDir`/external app dir vs public
 * `Download/MCA/image_models`) and storage permission checks. Native `.so` libraries and runtime
 * binaries always remain in app-private storage regardless of this setting.
 */
internal class ModelStorageLocationStore(
    private val appContext: Context?,
    private val prefsOverride: SharedPreferences? = null,
    private val internalRootOverride: File? = null,
    private val externalRootOverride: File? = null,
    private val permissionChecker: (() -> Boolean)? = null
) {
    constructor(appContext: Context) : this(
        appContext = appContext.applicationContext,
        prefsOverride = null,
        internalRootOverride = null,
        externalRootOverride = null,
        permissionChecker = null
    )

    @Volatile
    private var inMemoryModeFallback: ModelStorageMode = ModelStorageMode.INTERNAL_APP_PRIVATE

    private val prefs: SharedPreferences?
        get() = prefsOverride
            ?: appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun internalImageModelsDir(): File =
        internalRootOverride ?: (
            appContext?.getExternalFilesDir("image_models")
                ?: File(requireNotNull(appContext).filesDir, "image_models")
            )

    fun externalDownloadsImageModelsDir(): File =
        externalRootOverride ?: File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "MCA/image_models"
        )

    fun hasExternalStorageAccess(): Boolean {
        permissionChecker?.let { return it() }
        val ctx = appContext ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(
                ctx,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun currentMode(): ModelStorageMode {
        val stored = prefs?.getString(KEY_STORAGE_MODE, null)
            ?: return inMemoryModeFallback
        return ModelStorageMode.fromWireName(stored)
    }

    fun saveMode(mode: ModelStorageMode): Boolean {
        inMemoryModeFallback = mode
        val editor = prefs?.edit() ?: return true
        return editor.putString(KEY_STORAGE_MODE, mode.wireName).commit()
    }

    /**
     * Resolves the effective root used for storing and importing new image models. If external
     * Downloads mode is selected but All-Files access has been revoked, falls back to app-private
     * storage so existing app functionality stays unbroken.
     */
    fun activeImageModelsDir(): File =
        if (currentMode() == ModelStorageMode.EXTERNAL_DOWNLOADS && hasExternalStorageAccess()) {
            externalDownloadsImageModelsDir()
        } else {
            internalImageModelsDir()
        }

    fun dirForMode(mode: ModelStorageMode): File = when (mode) {
        ModelStorageMode.INTERNAL_APP_PRIVATE -> internalImageModelsDir()
        ModelStorageMode.EXTERNAL_DOWNLOADS -> externalDownloadsImageModelsDir()
    }

    fun internalCategoryDir(category: ModelStorageCategory): File = when (category) {
        ModelStorageCategory.IMAGE_MODELS -> internalImageModelsDir()
        ModelStorageCategory.IMAGE_LORAS -> internalRootOverride?.let {
            File(it.parentFile ?: it, "${it.name}_loras")
        } ?: File(requireNotNull(appContext).filesDir, category.subDir)
        ModelStorageCategory.IMAGE_UPSCALERS -> internalRootOverride?.let {
            File(it.parentFile ?: it, "${it.name}_upscalers")
        } ?: File(requireNotNull(appContext).filesDir, category.subDir)
        ModelStorageCategory.IMAGE_TEXTUAL_INVERSIONS -> internalRootOverride?.let {
            File(it.parentFile ?: it, "${it.name}_textual_inversions")
        } ?: File(requireNotNull(appContext).noBackupFilesDir, category.subDir)
    }

    fun externalCategoryDir(category: ModelStorageCategory): File = when (category) {
        ModelStorageCategory.IMAGE_MODELS -> externalDownloadsImageModelsDir()
        ModelStorageCategory.IMAGE_LORAS -> externalRootOverride?.let {
            File(it.parentFile ?: it, "${it.name}_loras")
        } ?: File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "MCA/${category.subDir}"
        )
        ModelStorageCategory.IMAGE_UPSCALERS -> externalRootOverride?.let {
            File(it.parentFile ?: it, "${it.name}_upscalers")
        } ?: File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "MCA/${category.subDir}"
        )
        ModelStorageCategory.IMAGE_TEXTUAL_INVERSIONS -> externalRootOverride?.let {
            File(it.parentFile ?: it, "${it.name}_textual_inversions")
        } ?: File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "MCA/${category.subDir}"
        )
    }

    fun categoryDirForMode(category: ModelStorageCategory, mode: ModelStorageMode): File = when (mode) {
        ModelStorageMode.INTERNAL_APP_PRIVATE -> internalCategoryDir(category)
        ModelStorageMode.EXTERNAL_DOWNLOADS -> externalCategoryDir(category)
    }

    fun activeCategoryDir(category: ModelStorageCategory): File =
        if (currentMode() == ModelStorageMode.EXTERNAL_DOWNLOADS && hasExternalStorageAccess()) {
            externalCategoryDir(category)
        } else {
            internalCategoryDir(category)
        }

    companion object {
        internal const val PREFS_NAME = "mca_model_storage_prefs"
        internal const val KEY_STORAGE_MODE = "image_model_storage_mode"

        fun manageAllFilesAccessIntent(context: Context): Intent {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val packageIntent = Intent(
                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:${context.packageName}")
                )
                if (packageIntent.resolveActivity(context.packageManager) != null) {
                    return packageIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                return Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}
