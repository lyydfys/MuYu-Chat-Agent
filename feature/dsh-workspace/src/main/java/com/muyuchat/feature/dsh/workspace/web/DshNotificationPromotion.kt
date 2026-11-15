package com.muyuchat.feature.dsh.workspace.web

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import org.json.JSONObject

/**
 * Whether this device will let an approval reach the status bar chip / island.
 *
 * Two gates, neither assumed open:
 *
 * - **Android 16 Live Update.** A notification carrying [EXTRA_REQUEST_PROMOTED_ONGOING] may be promoted into the status bar chip, the shade's top and
 *   the lock screen. HyperOS 3.1+ (and ColorOS 16 / MagicOS 10) additionally draw promoted notifications inside their islands. Public platform path.
 * - **Xiaomi focus template (超级岛).** The private `miui.focus.param` + `miui.focus.pics` extras, accepted only for an app SystemUI approves. The
 *   provider answers that for one package and only for a caller that owns it, so this can only ever answer about ourselves.
 *
 * [probe] reports what is true; it never throws and never guesses. Both gates are known to be open on the HyperOS 3 test device (sdk=36, protocol=3).
 */
object DshNotificationPromotion {

    private const val TAG = "McaPromo"

    /** `Notification.EXTRA_REQUEST_PROMOTED_ONGOING`; public only from SDK 36.1, so it is spelled out. */
    const val EXTRA_REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"

    const val XIAOMI_EXTRA_PARAM = "miui.focus.param"
    const val XIAOMI_EXTRA_PICS = "miui.focus.pics"
    const val XIAOMI_PIC_ICON = "miui.focus.pic_icon"

    /** `notification_focus_protocol`: 1 HyperOS 1, 2 HyperOS 2, 3 HyperOS 3 (超级岛), 0 elsewhere. */
    private const val XIAOMI_PROTOCOL_SETTING = "notification_focus_protocol"
    private const val XIAOMI_FOCUS_PROVIDER = "content://miui.statusbar.notification.public"
    private const val XIAOMI_MANUFACTURER = "Xiaomi"

    /** The template's cap, in UTF-8 bytes. */
    const val PARAM_MAX_BYTES = 3072

    /** The island's text areas hold about six characters. */
    private const val ISLAND_CHARS = 6

    class Facts(
        val sdk: Int,
        val canPromote: Boolean,
        val xiaomiProtocol: Int,
        val xiaomiFocusAllowed: Boolean
    ) {
        /** True when Android 16 promotion is available on this build. */
        val android16Api: Boolean get() = sdk >= 36

        /** Anything at all may appear outside the app: promotion, or Xiaomi's template. */
        val anyChannel: Boolean get() = canPromote || xiaomiFocusAllowed

        override fun toString(): String =
            "sdk=$sdk android16=$android16Api promote=$canPromote " +
                "xiaomiProtocol=$xiaomiProtocol xiaomiFocus=$xiaomiFocusAllowed any=$anyChannel"
    }

    fun probe(context: Context): Facts {
        val manager = context.getSystemService(NotificationManager::class.java)
        val canPromote = runCatching { manager?.canPostPromotedNotifications() == true }
            .getOrDefault(false)
        return Facts(
            sdk = Build.VERSION.SDK_INT,
            canPromote = canPromote,
            xiaomiProtocol = xiaomiProtocol(context),
            xiaomiFocusAllowed = canShowFocus(context)
        )
    }

    fun logFacts(context: Context) {
        runCatching { Log.i(TAG, probe(context).toString()) }
    }

    fun xiaomiProtocol(context: Context): Int {
        if (!isXiaomi()) return 0
        return runCatching {
            Settings.System.getInt(context.contentResolver, XIAOMI_PROTOCOL_SETTING, 0)
        }.getOrDefault(0)
    }

    fun canShowFocus(context: Context): Boolean = runCatching {
        val extras = Bundle().apply { putString("package", context.packageName) }
        context.contentResolver
            .call(Uri.parse(XIAOMI_FOCUS_PROVIDER), "canShowFocus", null, extras)
            ?.getBoolean("canShowFocus", false) == true
    }.getOrDefault(false)

    /**
     * Marks [builder] as a Live Update: the platform may surface it outside the shade.
     *
     * Only called when [Facts.anyChannel]; on a device with neither gate this would be an inert extra.
     */
    fun markPromoted(builder: Notification.Builder) {
        runCatching {
            builder.addExtras(
                Bundle().apply { putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING, true) }
            )
        }
    }

    /**
     * Xiaomi's focus template: the island's two text areas and the card's title/line.
     *
     * [word] is what the island can show (about six characters), [title]/[text] are the card's. The template is shrunk until it fits
     * [PARAM_MAX_BYTES], because SystemUI silently drops an oversized one.
     */
    fun xiaomiParam(word: String, title: String, text: String): String {
        var w = word.take(ISLAND_CHARS)
        var t = title
        var body = text
        while (true) {
            val json = xtemplate(w, t, body).toString()
            if (json.toByteArray(Charsets.UTF_8).size <= PARAM_MAX_BYTES ||
                (t.length <= 8 && body.isEmpty())
            ) {
                return json
            }
            if (body.isNotEmpty()) body = body.take(body.length / 2) else t = t.take(t.length / 2)
        }
    }

    private fun xtemplate(word: String, title: String, text: String): JSONObject {
        val pic = JSONObject().put("type", 1).put("pic", XIAOMI_PIC_ICON)
        val island = JSONObject()
            .put("islandProperty", 1)
            .put(
                "bigIslandArea",
                JSONObject().put(
                    "imageTextInfoLeft",
                    JSONObject()
                        .put("type", 1)
                        .put("picInfo", pic)
                        .put("textInfo", JSONObject().put("title", word))
                )
            )
            .put("smallIslandArea", JSONObject().put("picInfo", pic))
        val paramV2 = JSONObject()
            .put("protocol", 1)
            .put("business", "mca_approval")
            .put("updatable", true)
            .put("enableFloat", false)
            .put("ticker", "$word · $title")
            .put("aoaTitle", word)
            .put("param_island", island)
            .put("baseInfo", JSONObject().put("type", 2).put("title", title).put("content", text))
        return JSONObject().put("param_v2", paramV2)
    }

    /** Adds the picture bundle the template's `pic` keys refer to. */
    fun addXiaomiPicture(builder: Notification.Builder, icon: Icon) {
        runCatching {
            builder.addExtras(
                Bundle().apply {
                    putBundle(XIAOMI_EXTRA_PICS, Bundle().apply { putParcelable(XIAOMI_PIC_ICON, icon) })
                }
            )
        }
    }

    private fun isXiaomi(): Boolean =
        Build.MANUFACTURER.equals(XIAOMI_MANUFACTURER, ignoreCase = true) ||
            Build.BRAND.equals(XIAOMI_MANUFACTURER, ignoreCase = true)
}
