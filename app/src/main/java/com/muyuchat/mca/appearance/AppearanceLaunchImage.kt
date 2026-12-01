package com.muyuchat.mca.appearance

import android.content.Context

/**
 * The user's "launch image": the picture painted on the **first frame after the OS splash**.
 *
 * ## What this is, and what it is not
 * It is **not** the Android system splash. The system draws that window before `onCreate`, from the
 * manifest theme, and no public API lets an app change it per user at launch time:
 * `windowSplashScreenBackground` is a resource, and `androidx.core:core-splashscreen` only lets you
 * declare a *theme* to keep on screen, never a user-selected bitmap. The manifests therefore keep the
 * themed background colour (`app/src/main/res/values/styles.xml`, `values-night/styles.xml`).
 *
 * What this provides is the frame immediately after that splash: the app's own first composition paints
 * this image edge to edge while the real content is still being assembled. Visually the user goes
 * splash colour -> their image -> app, with no flash of the default background in between, because the
 * stored file name is read **synchronously** during the first composition (`RememberFirstRunState` in
 * FirstRunHost.kt), exactly like the colour mode.
 *
 * Storage, limits and failure handling are the wallpaper's: the same [AppearanceWallpaperStore] decode
 * path (32 MiB source, 64 MP source, 2048px longest edge, sampled decode, re-encoded into a private
 * file), only a different private directory and a different preference file. There is no second
 * decoder and no second set of limits.
 */
internal object AppearanceLaunchImages {

    /** Longest-edge ceiling; identical to the wallpaper's, deliberately. */
    const val MAX_DIMENSION: Int = AppearanceWallpaperStore.MAX_DIMENSION

    /** The launch image lives in its own directory so clearing one never touches the other. */
    const val DIRECTORY: String = "appearance_launch_image"

    /** Builds the store over the launch-image directory, reusing every decode/limit rule. */
    fun store(context: Context): AppearanceWallpaperStore =
        AppearanceWallpaperStore(context, DIRECTORY)

    /**
     * The one owner of the app background for this process.
     *
     * Cached on purpose. The controller holds a `StateFlow` describing one preference, so two instances
     * would mean two independent flows over the same file: the settings page could write through one
     * while the backdrop kept painting from the other, and a picked image would change nothing on
     * screen until the activity was recreated. A process-wide owner removes that class of bug instead
     * of asking every call site to pass the same instance along.
     *
     * `applicationContext` is used inside, so the cache never retains an Activity.
     */
    @Volatile
    private var controllerInstance: AppearanceWallpaperController? = null

    fun controller(context: Context): AppearanceWallpaperController =
        controllerInstance ?: synchronized(this) {
            controllerInstance ?: AppearanceWallpaperController(
                preferences = AppearanceLaunchImagePreferences(
                    SharedPreferencesAppearanceStore(
                        context.applicationContext,
                        AppearanceLaunchImagePreferences.PREFERENCES_NAME
                    )
                ),
                store = store(context.applicationContext),
                subject = "背景图"
            ).also { controllerInstance = it }
        }
}

/** Persisted launch-image preference: the stored file name, never the picker Uri. */
internal class AppearanceLaunchImagePreferences(
    private val store: AppearancePreferenceStore
) : AppearanceImageFileNamePreferences {

    override fun loadFileName(): String? = store.read(KEY_LAUNCH_IMAGE_FILE)?.takeIf { it.isNotBlank() }

    override fun saveFileName(fileName: String?) {
        store.write(KEY_LAUNCH_IMAGE_FILE, fileName)
    }

    internal companion object {
        const val KEY_LAUNCH_IMAGE_FILE: String = "appearance_launch_image_file"

        /** A fourth preferences file, for the same reason the wallpaper has its own. */
        const val PREFERENCES_NAME: String = "mca_appearance_launch_image"
    }
}
