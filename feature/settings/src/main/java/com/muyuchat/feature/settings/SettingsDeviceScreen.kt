package com.muyuchat.feature.settings
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.muyuchat.core.designsystem.*
import com.muyuchat.feature.settings.R

/**
 * Settings -> Device and peripherals.
 *
 * Every row here answers one question: what of my phone may the assistant use? These controls used to
 * sit inside the privacy page, whose subject is local data and cache boundaries, so two unrelated
 * intents shared one card. The rows themselves did not change: the eight sensor toggles, read-only SMS
 * access and the four permission buttons keep their exact behaviour, their all-off defaults and their
 * storage keys. Only the owning page moved, which is why this is a move and not a rewrite.
 *
 * The card keeps its own `SharedPreferences` because the keys are shared with the app-side
 * `AgentDeviceAccessStore`; that contract is pinned by an app-side source test, and this module still
 * has no compile-time dependency on `:app`.
 */
@Composable
internal fun SettingsDeviceScreen(
    modifier: Modifier = Modifier,
    /** Row-level reveal channel; defaulted so previews and non-search callers are unaffected. */
    reveal: SettingsRevealState? = null,
    /** False when hosted inside [SettingsDetailScreen], which already renders the section header. */
    showStandaloneTitle: Boolean = true
) {
    val pageTitle = stringResource(R.string.settings_device_screen_title)
    val listState = rememberLazyListState()
    RevealScrollEffect(
        state = listState,
        reveal = reveal,
        layout = SettingsRevealLayouts.device(hasStandaloneTitle = showStandaloneTitle)
    )
    LazyColumn(
        state = listState,
        modifier = modifier
            .fillMaxSize()
            .mcaSoftGlassCanvas()
            .mcaTopScrollEdgeFade(scrolled = listState.canScrollBackward, fadeHeight = 16.dp),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (showStandaloneTitle) {
            item {
                Text(
                    pageTitle,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
            }
        }
        item { DeviceAccessCard(reveal = reveal) }
    }
}
// ---------------------------------------------------------------------------------------------
// DSH 设备访问授权卡：传感器/定位/手电筒（逐项）+ 短信只读（单独开关 + 每次确认）
//
// 这一块与 app 侧 `AgentDeviceAccessStore` 共用同一个 SharedPreferences 文件与键名；两个模块
// 之间没有编译期依赖（feature:settings 不能依赖 app），键名一致性由 app 侧
// `AgentDeviceAccessSettingsKeyContractTest` 做源码契约校验。全部默认关闭。
// ---------------------------------------------------------------------------------------------

private const val DEVICE_ACCESS_PREFERENCES = "mca_agent_device_access"
private const val DEVICE_ACCESS_SENSOR_KEY_PREFIX = "sensor."
private const val DEVICE_ACCESS_SMS_READ_KEY = "sms.read_enabled"
private const val DEVICE_ACCESS_SMS_SKIP_KEY = "sms.skip_confirmation_session"

private const val PERMISSION_ACTIVITY_RECOGNITION = "android.permission.ACTIVITY_RECOGNITION"
private const val PERMISSION_FINE_LOCATION = "android.permission.ACCESS_FINE_LOCATION"
private const val PERMISSION_READ_SMS = "android.permission.READ_SMS"

/** One row of the sensor authorisation list (ids match `AgentSensorId` on the app side). */
private data class DeviceSensorSetting(
    val id: String,
    @StringRes val nameRes: Int,
    val permission: String?,
    @StringRes val permissionLabelRes: Int?,
    @StringRes val noteRes: Int
)

private val DEVICE_SENSOR_SETTINGS = listOf(
    DeviceSensorSetting(
        id = "light", nameRes = R.string.settings_device_screen_sensor_light, permission = null,
        permissionLabelRes = null, noteRes = R.string.settings_device_screen_sensor_light_note
    ),
    DeviceSensorSetting(
        id = "accelerometer", nameRes = R.string.settings_device_screen_sensor_accelerometer,
        permission = null, permissionLabelRes = null,
        noteRes = R.string.settings_device_screen_sensor_accelerometer_note
    ),
    DeviceSensorSetting(
        id = "gyroscope", nameRes = R.string.settings_device_screen_sensor_gyroscope,
        permission = null, permissionLabelRes = null,
        noteRes = R.string.settings_device_screen_sensor_gyroscope_note
    ),
    DeviceSensorSetting(
        id = "magnetometer", nameRes = R.string.settings_device_screen_sensor_magnetometer,
        permission = null, permissionLabelRes = null,
        noteRes = R.string.settings_device_screen_sensor_magnetometer_note
    ),
    DeviceSensorSetting(
        id = "barometer", nameRes = R.string.settings_device_screen_sensor_barometer,
        permission = null, permissionLabelRes = null,
        noteRes = R.string.settings_device_screen_sensor_barometer_note
    ),
    DeviceSensorSetting(
        id = "step_counter", nameRes = R.string.settings_device_screen_sensor_step_counter,
        permission = PERMISSION_ACTIVITY_RECOGNITION,
        permissionLabelRes = R.string.settings_device_screen_permission_activity_recognition,
        noteRes = R.string.settings_device_screen_sensor_step_counter_note
    ),
    DeviceSensorSetting(
        id = "location", nameRes = R.string.settings_device_screen_sensor_location,
        permission = PERMISSION_FINE_LOCATION,
        permissionLabelRes = R.string.settings_device_screen_permission_fine_location,
        noteRes = R.string.settings_device_screen_sensor_location_note
    ),
    DeviceSensorSetting(
        id = "torch", nameRes = R.string.settings_device_screen_sensor_torch, permission = null,
        permissionLabelRes = null, noteRes = R.string.settings_device_screen_sensor_torch_note
    )
)

private fun deviceAccessPermissionGranted(context: Context, permission: String?): Boolean =
    permission == null ||
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

private fun openMcaAppSettings(context: Context) {
    val intent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts("package", context.packageName, null)
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

@Composable
private fun DeviceAccessCard(reveal: SettingsRevealState? = null) {
    val context = LocalContext.current
    val preferences = remember(context) {
        context.getSharedPreferences(DEVICE_ACCESS_PREFERENCES, Context.MODE_PRIVATE)
    }
    // Re-read permission grants when the user comes back from the system settings page.
    var permissionRevision by remember { mutableIntStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) permissionRevision += 1
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val permissionGrants = remember(permissionRevision, context) {
        DEVICE_SENSOR_SETTINGS.associate { it.id to deviceAccessPermissionGranted(context, it.permission) }
    }
    var sensorToggles by remember {
        mutableStateOf(
            DEVICE_SENSOR_SETTINGS.associate { setting ->
                setting.id to preferences.getBoolean(DEVICE_ACCESS_SENSOR_KEY_PREFIX + setting.id, false)
            }
        )
    }
    var pendingSensorId by remember { mutableStateOf<String?>(null) }
    var smsPermissionDenied by remember { mutableStateOf(false) }
    var smsEnabled by remember {
        mutableStateOf(preferences.getBoolean(DEVICE_ACCESS_SMS_READ_KEY, false))
    }
    var smsSkipConfirmation by remember {
        mutableStateOf(preferences.getBoolean(DEVICE_ACCESS_SMS_SKIP_KEY, false))
    }

    fun writeSensor(setting: DeviceSensorSetting, enabled: Boolean) {
        preferences.edit().putBoolean(DEVICE_ACCESS_SENSOR_KEY_PREFIX + setting.id, enabled).apply()
        sensorToggles = sensorToggles + (setting.id to enabled)
    }

    val activityRecognitionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { grantedNow ->
        val sensorId = pendingSensorId
        pendingSensorId = null
        val setting = DEVICE_SENSOR_SETTINGS.firstOrNull { it.id == sensorId }
        if (grantedNow && setting != null) writeSensor(setting, true)
        permissionRevision += 1
    }
    val locationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { grantedNow ->
        val sensorId = pendingSensorId
        pendingSensorId = null
        val setting = DEVICE_SENSOR_SETTINGS.firstOrNull { it.id == sensorId }
        if (grantedNow && setting != null) writeSensor(setting, true)
        permissionRevision += 1
    }
    val smsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { grantedNow ->
        smsPermissionDenied = !grantedNow
        if (grantedNow) {
            preferences.edit().putBoolean(DEVICE_ACCESS_SMS_READ_KEY, true).apply()
            smsEnabled = true
        }
        permissionRevision += 1
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        RuntimeSurfaceCard(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalSpacing = 10.dp
        ) {
            RuntimeCardHeader(
                icon = McaIcons.Storage,
                title = stringResource(R.string.settings_device_screen_sensors_title),
                modifier = Modifier.settingsRevealSpot("privacy.device_access", reveal)
            )
            Text(
                stringResource(R.string.settings_device_screen_sensors_description),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            DEVICE_SENSOR_SETTINGS.forEachIndexed { index, setting ->
                if (index > 0) {
                    HorizontalDivider(
                        thickness = McaHairline.Width,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.40f)
                    )
                }
                val enabled = sensorToggles[setting.id] == true
                val granted = permissionGrants[setting.id] != false
                // Resolved here, in the nearest composable scope: the sensor rows themselves are a
                // plain top-level val of resource ids, so they cannot read text on their own.
                val sensorName = stringResource(setting.nameRes)
                val sensorNote = stringResource(setting.noteRes)
                val permissionLabel = setting.permissionLabelRes?.let { stringResource(it) }.orEmpty()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            sensorName,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            sensorNote,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    McaSwitch(
                        checked = enabled,
                        onCheckedChange = { wanted ->
                            if (!wanted) {
                                writeSensor(setting, false)
                            } else if (granted) {
                                writeSensor(setting, true)
                            } else {
                                pendingSensorId = setting.id
                                when (setting.permission) {
                                    PERMISSION_ACTIVITY_RECOGNITION -> activityRecognitionLauncher.launch(
                                        PERMISSION_ACTIVITY_RECOGNITION
                                    )
                                    PERMISSION_FINE_LOCATION -> locationLauncher.launch(PERMISSION_FINE_LOCATION)
                                }
                            }
                        }
                    )
                }
                if (enabled && !granted) {
                    Text(
                        stringResource(R.string.settings_device_screen_missing_permission, permissionLabel),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        McaButton(style = McaButtonStyle.Text, onClick = {
                            pendingSensorId = setting.id
                            when (setting.permission) {
                                PERMISSION_ACTIVITY_RECOGNITION ->
                                    activityRecognitionLauncher.launch(PERMISSION_ACTIVITY_RECOGNITION)
                                PERMISSION_FINE_LOCATION ->
                                    locationLauncher.launch(PERMISSION_FINE_LOCATION)
                            }
                        }) { Text(stringResource(R.string.settings_device_screen_grant_permission)) }
                        McaButton(style = McaButtonStyle.Text, onClick = { openMcaAppSettings(context) }) {
                            Text(stringResource(R.string.settings_device_screen_open_system_settings))
                        }
                    }
                }
            }
        }

        RuntimeSurfaceCard(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalSpacing = 10.dp
        ) {
            val smsPermissionGranted = deviceAccessPermissionGranted(context, PERMISSION_READ_SMS)
            RuntimeCardHeader(
                icon = McaIcons.Shield,
                title = stringResource(R.string.settings_device_screen_sms_title),
                tone = if (smsEnabled && smsPermissionGranted) RuntimeTone.ONLINE else RuntimeTone.ACCENT,
                modifier = Modifier.settingsRevealSpot("privacy.sms", reveal)
            )
            Text(
                stringResource(R.string.settings_device_screen_sms_description),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            val smsStatusText = if (smsPermissionGranted) {
                stringResource(R.string.settings_device_screen_sms_granted)
            } else {
                stringResource(R.string.settings_device_screen_sms_not_granted)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        stringResource(R.string.settings_device_screen_sms_allow),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        smsStatusText,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (smsPermissionGranted) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.error
                        }
                    )
                }
                McaSwitch(
                    checked = smsEnabled && smsPermissionGranted,
                    onCheckedChange = { wanted ->
                        if (!wanted) {
                            preferences.edit().putBoolean(DEVICE_ACCESS_SMS_READ_KEY, false).apply()
                            smsEnabled = false
                        } else {
                            smsPermissionDenied = false
                            smsLauncher.launch(PERMISSION_READ_SMS)
                        }
                    }
                )
            }
            if (!smsPermissionGranted || smsPermissionDenied) {
                Text(
                    stringResource(R.string.settings_device_screen_sms_denied),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    McaButton(style = McaButtonStyle.Text, onClick = {
                        smsPermissionDenied = false
                        smsLauncher.launch(PERMISSION_READ_SMS)
                    }) { Text(stringResource(R.string.settings_device_screen_sms_regrant)) }
                    McaButton(style = McaButtonStyle.Text, onClick = { openMcaAppSettings(context) }) {
                        Text(stringResource(R.string.settings_device_screen_open_system_settings))
                    }
                }
            }
            HorizontalDivider(
                thickness = McaHairline.Width,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.40f)
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        stringResource(R.string.settings_device_screen_sms_skip_title),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        stringResource(R.string.settings_device_screen_sms_skip_description),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                McaSwitch(
                    checked = smsSkipConfirmation,
                    enabled = smsEnabled && smsPermissionGranted,
                    onCheckedChange = { wanted ->
                        preferences.edit().putBoolean(DEVICE_ACCESS_SMS_SKIP_KEY, wanted).apply()
                        smsSkipConfirmation = wanted
                    }
                )
            }
            Text(
                stringResource(R.string.settings_device_screen_footnote),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
