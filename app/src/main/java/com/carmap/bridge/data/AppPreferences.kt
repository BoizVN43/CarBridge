package com.carmap.bridge.data

import android.content.Context
import android.content.SharedPreferences
import android.os.UserManager
import com.carmap.bridge.model.ConnectionMode
import com.carmap.bridge.model.DeviceRole
import com.carmap.bridge.model.DiscoveredBox
import com.carmap.bridge.model.LinkKind
import com.carmap.bridge.model.MapProvider
import com.carmap.bridge.model.MapWaypoint
import com.carmap.bridge.model.ParsedMapLink
import com.carmap.bridge.model.ParkingPin
import com.carmap.bridge.model.SavedPlace
import com.carmap.bridge.model.SharedTransferRecord
import com.carmap.bridge.model.ThemeMode
import com.carmap.bridge.model.TransportChannel
import com.carmap.bridge.network.BoxNetworkConstants
import org.json.JSONArray
import org.json.JSONObject

data class PersistedOutboxItem(
    val rawText: String,
    val resolvedUrl: String,
    val title: String,
    val preferredTarget: MapProvider,
    val queuedAtMs: Long
)

data class LoadedHeavyCollections(
    val history: List<SharedTransferRecord>,
    val savedPlaces: List<SavedPlace>,
    val clipboardHistory: List<String>,
    val parkingPin: ParkingPin?,
    val pendingQueueTitle: String?
)

object AppPreferences {
    private const val PREF_NAME = "carmap_bridge_prefs"
    private const val DEVICE_PROTECTED_PREF_NAME = "carmap_bridge_boot_prefs"

    private const val KEY_DEVICE_INSTANCE_ID = "device_instance_id"
    private const val KEY_THEME_MODE = "theme_mode"
    private const val KEY_ROLE = "device_role"
    private const val KEY_ROLE_CONFIGURED = "device_role_configured"
    private const val KEY_AUTO_START_ON_BOOT = "auto_start_on_boot"
    private const val KEY_AUTO_LAUNCH_UI_ON_BOOT = "auto_launch_ui_on_boot"
    private const val KEY_LAST_BOOT_START_NOTE = "last_boot_start_note"
    private const val KEY_BOX_NAME = "box_name"
    private const val KEY_PAIRING_PIN = "pairing_pin"
    private const val KEY_BLE_ENABLED = "ble_enabled"
    private const val KEY_PREFER_BLE = "prefer_ble"
    private const val KEY_CONNECTION_MODE = "connection_mode"
    private const val KEY_PROXIMITY_ONLY_2M = "proximity_only_2m"
    private const val KEY_AUTO_CONNECT_PHONE = "auto_connect_on_car_bt"
    private const val KEY_LAST_LAN_HOST = "last_known_lan_host"
    private const val KEY_LAST_LAN_PORT = "last_known_lan_port"
    private const val KEY_LAST_BLE_ADDR = "last_known_ble_addr"
    private const val KEY_LAST_AUTO_CONNECT_NOTE = "last_auto_connect_note"
    private const val KEY_AUTO_OPEN = "auto_open"
    private const val KEY_PREFER_YT_MUSIC_ON_BOX = "prefer_yt_music_on_box"
    private const val KEY_ROOT_MODE_ENABLED = "root_mode_enabled"
    private const val KEY_ROOT_AUTO_SPLIT = "root_auto_split_screen"
    private const val KEY_ROOT_SILENT_INSTALL = "root_silent_install"
    private const val KEY_ROOT_AUTO_RADIOS = "root_auto_enable_radios"
    private const val KEY_SIMULATE_PREVIEW = "simulate_preview_v2"
    private const val KEY_BOX_TARGET = "box_preferred_target"

    private const val KEY_PAIRED_ID = "paired_id"
    private const val KEY_PAIRED_NAME = "paired_name"
    private const val KEY_PAIRED_HOST = "paired_host"
    private const val KEY_PAIRED_PORT = "paired_port"
    private const val KEY_PAIRED_CHANNEL = "paired_channel"
    private const val KEY_PAIRED_BLE = "paired_ble_addr"
    private const val KEY_RECENT_BOXES_JSON = "recent_boxes_json"

    private const val KEY_HISTORY_JSON = "transfer_history_json"
    private const val KEY_SAVED_PLACES_JSON = "saved_places_json"
    private const val KEY_CLIPBOARD_HISTORY_JSON = "clipboard_history_json"
    private const val KEY_PARKING_PIN_JSON = "parking_pin_json"
    private const val KEY_PENDING_OUTBOX_JSON = "pending_outbox_json"

    private val writeLock = Any()

    fun isUserUnlocked(context: Context): Boolean {
        return runCatching {
            context.applicationContext.getSystemService(UserManager::class.java)?.isUserUnlocked != false
        }.getOrDefault(true)
    }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    private fun bootPrefs(context: Context): SharedPreferences {
        val dpCtx = context.applicationContext.createDeviceProtectedStorageContext()
        return dpCtx.getSharedPreferences(DEVICE_PROTECTED_PREF_NAME, Context.MODE_PRIVATE)
    }

    fun shouldAutoStartOnBoot(context: Context): Boolean {
        val dp = runCatching { bootPrefs(context) }.getOrNull()
        if (dp != null && dp.contains(KEY_ROLE_CONFIGURED)) {
            val configured = dp.getBoolean(KEY_ROLE_CONFIGURED, false)
            val role = dp.getString(KEY_ROLE, DeviceRole.PHONE_SENDER.name)
            val autoStart = dp.getBoolean(KEY_AUTO_START_ON_BOOT, true)
            return configured && role == DeviceRole.CAR_BOX_RECEIVER.name && autoStart
        }
        if (!isUserUnlocked(context)) return false
        return runCatching {
            val p = prefs(context)
            p.getBoolean(KEY_ROLE_CONFIGURED, false) &&
                p.getString(KEY_ROLE, DeviceRole.PHONE_SENDER.name) == DeviceRole.CAR_BOX_RECEIVER.name &&
                p.getBoolean(KEY_AUTO_START_ON_BOOT, true)
        }.getOrDefault(false)
    }

    fun shouldAutoLaunchUiOnBoot(context: Context): Boolean {
        val dp = runCatching { bootPrefs(context) }.getOrNull()
        if (dp != null && dp.contains(KEY_AUTO_LAUNCH_UI_ON_BOOT)) {
            return dp.getBoolean(KEY_ROLE_CONFIGURED, false) &&
                dp.getString(KEY_ROLE, DeviceRole.PHONE_SENDER.name) == DeviceRole.CAR_BOX_RECEIVER.name &&
                dp.getBoolean(KEY_AUTO_LAUNCH_UI_ON_BOOT, false)
        }
        if (!isUserUnlocked(context)) return false
        return runCatching {
            val p = prefs(context)
            p.getBoolean(KEY_ROLE_CONFIGURED, false) &&
                p.getString(KEY_ROLE, DeviceRole.PHONE_SENDER.name) == DeviceRole.CAR_BOX_RECEIVER.name &&
                p.getBoolean(KEY_AUTO_LAUNCH_UI_ON_BOOT, false)
        }.getOrDefault(false)
    }

    fun isRootModeEnabledForBoot(context: Context): Boolean {
        val dp = runCatching { bootPrefs(context) }.getOrNull()
        if (dp != null && dp.contains(KEY_ROOT_MODE_ENABLED)) {
            return dp.getBoolean(KEY_ROOT_MODE_ENABLED, false)
        }
        if (!isUserUnlocked(context)) return false
        return runCatching { prefs(context).getBoolean(KEY_ROOT_MODE_ENABLED, false) }.getOrDefault(false)
    }

    fun shouldAutoConnectOnPhone(context: Context): Boolean {
        if (!isUserUnlocked(context)) return false
        return runCatching {
            val p = prefs(context)
            p.getBoolean(KEY_ROLE_CONFIGURED, false) &&
                p.getString(KEY_ROLE, DeviceRole.PHONE_SENDER.name) == DeviceRole.PHONE_SENDER.name &&
                p.getBoolean(KEY_AUTO_CONNECT_PHONE, true)
        }.getOrDefault(false)
    }

    fun recordAutoConnectEvent(context: Context, triggerLabel: String) {
        if (!isUserUnlocked(context)) return
        val fmt = java.text.SimpleDateFormat("HH:mm dd/MM", java.util.Locale.getDefault())
        val note = "${fmt.format(java.util.Date())} ($triggerLabel)"
        runCatching {
            prefs(context).edit().putString(KEY_LAST_AUTO_CONNECT_NOTE, note).apply()
        }
    }

    fun recordBootAutoStart(context: Context, trigger: String) {
        val fmt = java.text.SimpleDateFormat("HH:mm dd/MM", java.util.Locale.getDefault())
        val note = "${fmt.format(java.util.Date())} ($trigger)"
        runCatching {
            bootPrefs(context).edit().putString(KEY_LAST_BOOT_START_NOTE, note).apply()
        }
        if (isUserUnlocked(context)) {
            runCatching {
                prefs(context).edit().putString(KEY_LAST_BOOT_START_NOTE, note).apply()
            }
        }
    }

    fun getOrCreateInstanceId(context: Context): String {
        val dp = runCatching { bootPrefs(context) }.getOrNull()
        if (!isUserUnlocked(context)) {
            val dpId = dp?.getString(KEY_DEVICE_INSTANCE_ID, null)
            return if (!dpId.isNullOrBlank()) dpId else "cb-directboot"
        }
        val p = prefs(context)
        val existing = p.getString(KEY_DEVICE_INSTANCE_ID, null)
            ?: dp?.getString(KEY_DEVICE_INSTANCE_ID, null)
        val resolved = if (!existing.isNullOrBlank()) {
            existing
        } else {
            "cb-" + java.util.UUID.randomUUID().toString().take(8)
        }
        if (p.getString(KEY_DEVICE_INSTANCE_ID, null).isNullOrBlank()) {
            p.edit().putString(KEY_DEVICE_INSTANCE_ID, resolved).apply()
        }
        if (dp != null && dp.getString(KEY_DEVICE_INSTANCE_ID, null).isNullOrBlank()) {
            runCatching { dp.edit().putString(KEY_DEVICE_INSTANCE_ID, resolved).apply() }
        }
        return resolved
    }

    private fun resolveOrGeneratePin(p: SharedPreferences, fallbackPin: String? = null): String {
        if (p.contains(KEY_PAIRING_PIN)) {
            return p.getString(KEY_PAIRING_PIN, "") ?: ""
        }
        val generated = fallbackPin ?: (100000..999999).random().toString()
        runCatching { p.edit().putString(KEY_PAIRING_PIN, generated).apply() }
        return generated
    }

    private fun readCoreStateFromPrefs(
        p: SharedPreferences,
        bootNoteFallback: String?,
        pinFallback: String? = null
    ): BridgeUiState {
        val theme = runCatching {
            ThemeMode.valueOf(p.getString(KEY_THEME_MODE, ThemeMode.DARK.name)!!)
        }.getOrDefault(ThemeMode.DARK)

        val role = runCatching {
            DeviceRole.valueOf(p.getString(KEY_ROLE, DeviceRole.PHONE_SENDER.name)!!)
        }.getOrDefault(DeviceRole.PHONE_SENDER)

        val boxTarget = runCatching {
            MapProvider.valueOf(p.getString(KEY_BOX_TARGET, MapProvider.AUTO.name)!!)
        }.getOrDefault(MapProvider.AUTO)

        val pairedHost = p.getString(KEY_PAIRED_HOST, null)
        val pairedBox = if (!pairedHost.isNullOrBlank()) {
            val ch = runCatching {
                TransportChannel.valueOf(p.getString(KEY_PAIRED_CHANNEL, TransportChannel.LAN.name)!!)
            }.getOrDefault(TransportChannel.LAN)
            DiscoveredBox(
                id = p.getString(KEY_PAIRED_ID, "saved-$pairedHost") ?: "saved-$pairedHost",
                name = p.getString(KEY_PAIRED_NAME, "Android Box") ?: "Android Box",
                host = pairedHost,
                port = p.getInt(KEY_PAIRED_PORT, BoxNetworkConstants.TCP_PORT),
                channel = ch,
                bleAddress = p.getString(KEY_PAIRED_BLE, null),
                isLocalDemo = pairedHost == "127.0.0.1"
            )
        } else {
            null
        }

        val lastBootNote = bootNoteFallback ?: p.getString(KEY_LAST_BOOT_START_NOTE, null)
        val lastAutoConnectNote = p.getString(KEY_LAST_AUTO_CONNECT_NOTE, null)
        val lastLanHost = p.getString(KEY_LAST_LAN_HOST, null)
            ?: pairedBox?.takeIf { it.channel == TransportChannel.LAN && !it.isLocalDemo }?.host
        val lastLanPort = p.getInt(KEY_LAST_LAN_PORT, BoxNetworkConstants.TCP_PORT)
        val lastBleAddr = p.getString(KEY_LAST_BLE_ADDR, null)
            ?: pairedBox?.bleAddress

        val legacyBleEnabled = p.getBoolean(KEY_BLE_ENABLED, true)
        val legacyPreferBle = p.getBoolean(KEY_PREFER_BLE, false)
        val rawMode = p.getString(KEY_CONNECTION_MODE, null)
        val connectionMode = if (!rawMode.isNullOrBlank()) {
            runCatching { ConnectionMode.valueOf(rawMode) }.getOrDefault(ConnectionMode.AUTO)
        } else {
            when {
                !legacyBleEnabled -> ConnectionMode.LAN_ONLY
                legacyPreferBle -> ConnectionMode.BLE_ONLY
                else -> ConnectionMode.AUTO
            }
        }
        val parsedRecent = parseRecentBoxesJson(p.getString(KEY_RECENT_BOXES_JSON, null))
        val recentBoxes = if (parsedRecent.isNotEmpty()) {
            parsedRecent
        } else if (pairedBox != null && !pairedBox.isLocalDemo) {
            listOf(pairedBox)
        } else {
            emptyList()
        }

        val pairingPin = resolveOrGeneratePin(p, pinFallback)

        return BridgeUiState(
            themeMode = theme,
            role = role,
            roleConfigured = p.getBoolean(KEY_ROLE_CONFIGURED, false),
            autoStartOnBoot = p.getBoolean(KEY_AUTO_START_ON_BOOT, true),
            autoLaunchUiOnBoot = p.getBoolean(KEY_AUTO_LAUNCH_UI_ON_BOOT, false),
            lastBootStartNote = lastBootNote,
            autoConnectOnCarBt = p.getBoolean(KEY_AUTO_CONNECT_PHONE, true),
            lastAutoConnectNote = lastAutoConnectNote,
            lastKnownLanHost = lastLanHost,
            lastKnownLanPort = lastLanPort,
            lastKnownBleAddress = lastBleAddr,
            boxName = p.getString(KEY_BOX_NAME, "Android Box Mazda CX-5") ?: "Android Box Mazda CX-5",
            pairingPin = pairingPin,
            connectionMode = connectionMode,
            bleEnabled = connectionMode.allowsBle,
            preferBleOverLan = connectionMode == ConnectionMode.BLE_ONLY,
            proximityOnly2m = p.getBoolean(KEY_PROXIMITY_ONLY_2M, false),
            rootModeEnabled = p.getBoolean(KEY_ROOT_MODE_ENABLED, false),
            rootAutoSplitScreen = p.getBoolean(KEY_ROOT_AUTO_SPLIT, false),
            rootSilentInstall = p.getBoolean(KEY_ROOT_SILENT_INSTALL, true),
            rootAutoEnableRadios = p.getBoolean(KEY_ROOT_AUTO_RADIOS, false),
            autoOpenOnBox = p.getBoolean(KEY_AUTO_OPEN, true),
            preferYouTubeMusicOnBox = p.getBoolean(KEY_PREFER_YT_MUSIC_ON_BOX, true),
            simulatePreviewOnEmulator = p.getBoolean(KEY_SIMULATE_PREVIEW, false),
            boxPreferredTarget = boxTarget,
            pairedBox = pairedBox,
            recentBoxes = recentBoxes
        )
    }

    private fun writeCoreConfig(
        editor: SharedPreferences.Editor,
        state: BridgeUiState,
        instanceId: String? = null
    ) {
        if (!instanceId.isNullOrBlank()) {
            editor.putString(KEY_DEVICE_INSTANCE_ID, instanceId)
        }
        editor.putString(KEY_THEME_MODE, state.themeMode.name)
        editor.putString(KEY_ROLE, state.role.name)
        editor.putBoolean(KEY_ROLE_CONFIGURED, state.roleConfigured)
        editor.putBoolean(KEY_AUTO_START_ON_BOOT, state.autoStartOnBoot)
        editor.putBoolean(KEY_AUTO_LAUNCH_UI_ON_BOOT, state.autoLaunchUiOnBoot)
        editor.putString(KEY_BOX_NAME, state.boxName)
        editor.putString(KEY_PAIRING_PIN, state.pairingPin)
        editor.putString(KEY_CONNECTION_MODE, state.connectionMode.name)
        editor.putBoolean(KEY_BLE_ENABLED, state.connectionMode.allowsBle)
        editor.putBoolean(KEY_PREFER_BLE, state.connectionMode == ConnectionMode.BLE_ONLY)
        editor.putBoolean(KEY_PROXIMITY_ONLY_2M, state.proximityOnly2m)
        editor.putBoolean(KEY_AUTO_CONNECT_PHONE, state.autoConnectOnCarBt)
        if (!state.lastKnownLanHost.isNullOrBlank()) {
            editor.putString(KEY_LAST_LAN_HOST, state.lastKnownLanHost)
            editor.putInt(KEY_LAST_LAN_PORT, state.lastKnownLanPort)
        }
        if (!state.lastKnownBleAddress.isNullOrBlank()) {
            editor.putString(KEY_LAST_BLE_ADDR, state.lastKnownBleAddress)
        }
        editor.putBoolean(KEY_AUTO_OPEN, state.autoOpenOnBox)
        editor.putBoolean(KEY_PREFER_YT_MUSIC_ON_BOX, state.preferYouTubeMusicOnBox)
        editor.putBoolean(KEY_ROOT_MODE_ENABLED, state.rootModeEnabled)
        editor.putBoolean(KEY_ROOT_AUTO_SPLIT, state.rootAutoSplitScreen)
        editor.putBoolean(KEY_ROOT_SILENT_INSTALL, state.rootSilentInstall)
        editor.putBoolean(KEY_ROOT_AUTO_RADIOS, state.rootAutoEnableRadios)
        editor.putBoolean(KEY_SIMULATE_PREVIEW, state.simulatePreviewOnEmulator)
        editor.putString(KEY_BOX_TARGET, state.boxPreferredTarget.name)
        editor.putString(KEY_RECENT_BOXES_JSON, serializeRecentBoxes(state.recentBoxes))

        val box = state.pairedBox
        if (box != null && !box.isLocalDemo && box.host != "127.0.0.1") {
            editor.putString(KEY_PAIRED_ID, box.id)
            editor.putString(KEY_PAIRED_NAME, box.name)
            editor.putString(KEY_PAIRED_HOST, box.host)
            editor.putInt(KEY_PAIRED_PORT, box.port)
            editor.putString(KEY_PAIRED_CHANNEL, box.channel.name)
            editor.putString(KEY_PAIRED_BLE, box.bleAddress)
        } else {
            editor.remove(KEY_PAIRED_ID)
            editor.remove(KEY_PAIRED_NAME)
            editor.remove(KEY_PAIRED_HOST)
            editor.remove(KEY_PAIRED_PORT)
            editor.remove(KEY_PAIRED_CHANNEL)
            editor.remove(KEY_PAIRED_BLE)
        }
    }

    fun loadFastCoreState(context: Context): BridgeUiState {
        val dp = runCatching { bootPrefs(context) }.getOrNull()
        val dpBootNote = runCatching { dp?.getString(KEY_LAST_BOOT_START_NOTE, null) }.getOrNull()
        val dpPin = runCatching {
            dp?.takeIf { it.contains(KEY_PAIRING_PIN) }?.getString(KEY_PAIRING_PIN, "")
        }.getOrNull()
        if (!isUserUnlocked(context)) {
            return if (dp != null) readCoreStateFromPrefs(dp, dpBootNote) else BridgeUiState()
        }

        val p = prefs(context)
        val bootNote = dpBootNote ?: p.getString(KEY_LAST_BOOT_START_NOTE, null)
        val pConfigured = p.getBoolean(KEY_ROLE_CONFIGURED, false)
        val dpConfigured = dp?.getBoolean(KEY_ROLE_CONFIGURED, false) == true

        // Self-heal CE preferences from Device-Protected mirror if CE was wiped/empty
        if (!pConfigured && dp != null && dpConfigured) {
            val recovered = readCoreStateFromPrefs(dp, bootNote)
            val recoveredId = dp.getString(KEY_DEVICE_INSTANCE_ID, null)
            val ceEditor = p.edit()
            writeCoreConfig(ceEditor, recovered, recoveredId)
            recovered.lastAutoConnectNote?.let { ceEditor.putString(KEY_LAST_AUTO_CONNECT_NOTE, it) }
            recovered.lastBootStartNote?.let { ceEditor.putString(KEY_LAST_BOOT_START_NOTE, it) }
            ceEditor.apply()
            return recovered
        }

        val core = readCoreStateFromPrefs(p, bootNote, dpPin)
        // One-time backfill mirror from CE -> Device-Protected storage for devices upgrading from <= v1.6.0
        if (pConfigured && dp != null && (!dp.getBoolean(KEY_ROLE_CONFIGURED, false) || !dp.contains(KEY_BOX_NAME))) {
            val ceId = p.getString(KEY_DEVICE_INSTANCE_ID, null)
            runCatching {
                val dpEditor = dp.edit()
                writeCoreConfig(dpEditor, core, ceId)
                bootNote?.let { dpEditor.putString(KEY_LAST_BOOT_START_NOTE, it) }
                dpEditor.apply()
            }
        }
        return core
    }

    fun loadHeavyCollections(context: Context): LoadedHeavyCollections {
        if (!isUserUnlocked(context)) {
            return LoadedHeavyCollections(
                history = emptyList(),
                savedPlaces = emptyList(),
                clipboardHistory = emptyList(),
                parkingPin = null,
                pendingQueueTitle = null
            )
        }
        val p = prefs(context)
        return LoadedHeavyCollections(
            history = parseHistoryJson(p.getString(KEY_HISTORY_JSON, null)),
            savedPlaces = parseSavedPlacesJson(p.getString(KEY_SAVED_PLACES_JSON, null)),
            clipboardHistory = parseClipboardHistoryJson(p.getString(KEY_CLIPBOARD_HISTORY_JSON, null)),
            parkingPin = parseParkingPinJson(p.getString(KEY_PARKING_PIN_JSON, null)),
            pendingQueueTitle = loadPendingOutbox(context)?.title
        )
    }

    fun loadIntoState(context: Context): BridgeUiState {
        val core = loadFastCoreState(context)
        val heavy = loadHeavyCollections(context)
        return core.copy(
            history = heavy.history,
            savedPlaces = heavy.savedPlaces,
            clipboardHistory = heavy.clipboardHistory,
            parkingPin = heavy.parkingPin,
            pendingQueueTitle = heavy.pendingQueueTitle
        )
    }

    fun saveConfigOnly(context: Context, state: BridgeUiState) {
        if (!isUserUnlocked(context)) return
        synchronized(writeLock) {
            val p = prefs(context)
            val dp = runCatching { bootPrefs(context) }.getOrNull()
            // Guard against blind reset overwriting an already-configured device role
            if (!state.roleConfigured) {
                val alreadyConfigured = p.getBoolean(KEY_ROLE_CONFIGURED, false) ||
                    (dp?.getBoolean(KEY_ROLE_CONFIGURED, false) == true)
                if (alreadyConfigured) return
            }
            val instanceId = p.getString(KEY_DEVICE_INSTANCE_ID, null)
                ?: dp?.getString(KEY_DEVICE_INSTANCE_ID, null)

            val ceEditor = p.edit()
            writeCoreConfig(ceEditor, state, instanceId)
            ceEditor.commit()

            // Mirror full lightweight config into Device-Protected Storage so Direct Boot works & CE can self-heal
            if (dp != null) {
                runCatching {
                    val dpEditor = dp.edit()
                    writeCoreConfig(dpEditor, state, instanceId)
                    dpEditor.commit()
                }
            }
        }
    }

    fun saveCollectionsOnly(context: Context, state: BridgeUiState) {
        if (!isUserUnlocked(context)) return
        synchronized(writeLock) {
            val editor = prefs(context).edit()
            editor.putString(KEY_HISTORY_JSON, serializeHistory(state.history))
            editor.putString(KEY_SAVED_PLACES_JSON, serializeSavedPlaces(state.savedPlaces))
            editor.putString(KEY_CLIPBOARD_HISTORY_JSON, serializeClipboardHistory(state.clipboardHistory))
            val pin = state.parkingPin
            if (pin != null) {
                editor.putString(KEY_PARKING_PIN_JSON, serializeParkingPin(pin))
            } else {
                editor.remove(KEY_PARKING_PIN_JSON)
            }
            editor.commit()
        }
    }

    fun saveState(context: Context, state: BridgeUiState) {
        saveConfigOnly(context, state)
        saveCollectionsOnly(context, state)
    }

    fun savePendingOutbox(context: Context, item: PersistedOutboxItem?) {
        if (!isUserUnlocked(context)) return
        synchronized(writeLock) {
            val editor = prefs(context).edit()
            if (item == null) {
                editor.remove(KEY_PENDING_OUTBOX_JSON)
            } else {
                val json = JSONObject().apply {
                    put("rawText", item.rawText)
                    put("resolvedUrl", item.resolvedUrl)
                    put("title", item.title)
                    put("preferredTarget", item.preferredTarget.name)
                    put("queuedAtMs", item.queuedAtMs)
                }.toString()
                editor.putString(KEY_PENDING_OUTBOX_JSON, json)
            }
            editor.commit()
        }
    }

    fun loadPendingOutbox(context: Context): PersistedOutboxItem? {
        if (!isUserUnlocked(context)) return null
        val raw = prefs(context).getString(KEY_PENDING_OUTBOX_JSON, null) ?: return null
        return runCatching {
            val o = JSONObject(raw)
            PersistedOutboxItem(
                rawText = o.getString("rawText"),
                resolvedUrl = o.optString("resolvedUrl", ""),
                title = o.optString("title", "Đích đến chờ gửi"),
                preferredTarget = runCatching {
                    MapProvider.valueOf(o.optString("preferredTarget", MapProvider.AUTO.name))
                }.getOrDefault(MapProvider.AUTO),
                queuedAtMs = o.optLong("queuedAtMs", System.currentTimeMillis())
            )
        }.getOrNull()
    }

    private fun serializeWaypoint(wp: MapWaypoint): JSONObject = JSONObject().apply {
        put("label", wp.label)
        wp.lat?.let { put("lat", it) }
        wp.lng?.let { put("lng", it) }
    }

    private fun parseWaypoint(o: JSONObject?): MapWaypoint? {
        o ?: return null
        val label = o.optString("label", "").trim()
        val lat = if (o.has("lat") && !o.isNull("lat")) o.optDouble("lat") else null
        val lng = if (o.has("lng") && !o.isNull("lng")) o.optDouble("lng") else null
        if (label.isBlank() && lat == null && lng == null) return null
        return MapWaypoint(label = label, lat = lat, lng = lng)
    }

    private fun serializeHistory(history: List<SharedTransferRecord>): String {
        val arr = JSONArray()
        history.take(40).forEach { rec ->
            arr.put(
                JSONObject().apply {
                    put("id", rec.id)
                    put("ts", rec.timestampMs)
                    put("dir", rec.direction)
                    put("peer", rec.peerName)
                    put("raw", rec.parsed.rawInput)
                    put("url", rec.parsed.resolvedUrl)
                    put("src", rec.parsed.sourceProvider.name)
                    put("kind", rec.parsed.kind.name)
                    put("title", rec.parsed.title)
                    rec.parsed.origin?.let { put("origin", serializeWaypoint(it)) }
                    rec.parsed.destination?.let { put("dest", serializeWaypoint(it)) }
                    if (rec.parsed.waypoints.isNotEmpty()) {
                        put("waypoints", JSONArray().apply {
                            rec.parsed.waypoints.forEach { put(serializeWaypoint(it)) }
                        })
                    }
                    rec.parsed.primaryLat?.let { put("lat", it) }
                    rec.parsed.primaryLng?.let { put("lng", it) }
                    put("target", rec.targetProvider.name)
                    put("intent", rec.intentUri)
                    put("transport", rec.transportUsed)
                    put("status", rec.status)
                }
            )
        }
        return arr.toString()
    }

    private fun parseHistoryJson(raw: String?): List<SharedTransferRecord> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val waypointsJson = o.optJSONArray("waypoints")
                    val waypoints = if (waypointsJson != null) {
                        (0 until waypointsJson.length()).mapNotNull { idx ->
                            parseWaypoint(waypointsJson.optJSONObject(idx))
                        }
                    } else {
                        emptyList()
                    }
                    val parsed = ParsedMapLink(
                        rawInput = o.optString("raw", ""),
                        extractedUrl = o.optString("url", "").takeIf { it.isNotBlank() },
                        resolvedUrl = o.optString("url", ""),
                        sourceProvider = runCatching { MapProvider.valueOf(o.optString("src")) }.getOrDefault(MapProvider.UNKNOWN),
                        kind = runCatching { LinkKind.valueOf(o.optString("kind")) }.getOrDefault(LinkKind.UNKNOWN),
                        title = o.optString("title", "Điểm đến"),
                        origin = parseWaypoint(o.optJSONObject("origin")),
                        destination = parseWaypoint(o.optJSONObject("dest")),
                        waypoints = waypoints,
                        primaryLat = if (o.has("lat") && !o.isNull("lat")) o.optDouble("lat") else null,
                        primaryLng = if (o.has("lng") && !o.isNull("lng")) o.optDouble("lng") else null
                    )
                    add(
                        SharedTransferRecord(
                            id = o.optString("id", "h-$i"),
                            timestampMs = o.optLong("ts", System.currentTimeMillis()),
                            direction = o.optString("dir", ""),
                            peerName = o.optString("peer", ""),
                            parsed = parsed,
                            targetProvider = runCatching { MapProvider.valueOf(o.optString("target")) }.getOrDefault(MapProvider.AUTO),
                            intentUri = o.optString("intent", ""),
                            transportUsed = o.optString("transport", ""),
                            status = o.optString("status", "")
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun serializeSavedPlaces(places: List<SavedPlace>): String {
        val arr = JSONArray()
        places.take(12).forEach { p ->
            arr.put(
                JSONObject().apply {
                    put("id", p.id)
                    put("label", p.label)
                    put("link", p.rawLink)
                }
            )
        }
        return arr.toString()
    }

    private fun parseSavedPlacesJson(raw: String?): List<SavedPlace> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val label = o.optString("label", "").trim()
                    val link = o.optString("link", "").trim()
                    if (label.isNotBlank() && link.isNotBlank()) {
                        add(SavedPlace(id = o.optString("id", "p-$i"), label = label, rawLink = link))
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun serializeClipboardHistory(items: List<String>): String {
        val arr = JSONArray()
        items.take(8).forEach { arr.put(it) }
        return arr.toString()
    }

    private fun parseClipboardHistoryJson(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val s = arr.optString(i, "").trim()
                    if (s.isNotBlank()) add(s)
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun serializeParkingPin(pin: ParkingPin): String = JSONObject().apply {
        put("lat", pin.lat)
        put("lng", pin.lng)
        put("ts", pin.savedAtMs)
        put("label", pin.label)
    }.toString()

    fun clearStoredBoxReferences(
        context: Context,
        deletedBox: DiscoveredBox?,
        replacement: DiscoveredBox?,
        updatedRecent: List<DiscoveredBox>
    ) {
        if (!isUserUnlocked(context)) return
        synchronized(writeLock) {
            val applyCleanup: (SharedPreferences) -> Unit = { store ->
                val ed = store.edit()
                ed.putString(KEY_RECENT_BOXES_JSON, serializeRecentBoxes(updatedRecent))

                if (replacement != null && !replacement.isLocalDemo && replacement.host != "127.0.0.1") {
                    ed.putString(KEY_PAIRED_ID, replacement.id)
                    ed.putString(KEY_PAIRED_NAME, replacement.name)
                    ed.putString(KEY_PAIRED_HOST, replacement.host)
                    ed.putInt(KEY_PAIRED_PORT, replacement.port)
                    ed.putString(KEY_PAIRED_CHANNEL, replacement.channel.name)
                    ed.putString(KEY_PAIRED_BLE, replacement.bleAddress)
                } else {
                    ed.remove(KEY_PAIRED_ID)
                    ed.remove(KEY_PAIRED_NAME)
                    ed.remove(KEY_PAIRED_HOST)
                    ed.remove(KEY_PAIRED_PORT)
                    ed.remove(KEY_PAIRED_CHANNEL)
                    ed.remove(KEY_PAIRED_BLE)
                }

                if (deletedBox == null) {
                    ed.remove(KEY_LAST_LAN_HOST)
                    ed.remove(KEY_LAST_LAN_PORT)
                    ed.remove(KEY_LAST_BLE_ADDR)
                } else {
                    val savedLanHost = store.getString(KEY_LAST_LAN_HOST, null)
                    if (savedLanHost != null && deletedBox.channel == TransportChannel.LAN && savedLanHost == deletedBox.host) {
                        val nextLan = updatedRecent.firstOrNull {
                            it.channel == TransportChannel.LAN && !it.isLocalDemo && it.host != "127.0.0.1"
                        }
                        if (nextLan != null) {
                            ed.putString(KEY_LAST_LAN_HOST, nextLan.host)
                            ed.putInt(KEY_LAST_LAN_PORT, nextLan.port)
                        } else {
                            ed.remove(KEY_LAST_LAN_HOST)
                            ed.remove(KEY_LAST_LAN_PORT)
                        }
                    }
                    val savedBle = store.getString(KEY_LAST_BLE_ADDR, null)
                    val deletedBle = deletedBox.bleAddress ?: deletedBox.takeIf { it.channel == TransportChannel.BLE }?.host
                    if (savedBle != null && deletedBle != null && savedBle.equals(deletedBle, ignoreCase = true)) {
                        val nextBle = updatedRecent.firstNotNullOfOrNull { it.bleAddress?.takeIf { addr -> addr.isNotBlank() } }
                        if (nextBle != null) {
                            ed.putString(KEY_LAST_BLE_ADDR, nextBle)
                        } else {
                            ed.remove(KEY_LAST_BLE_ADDR)
                        }
                    }
                }
                ed.commit()
            }

            applyCleanup(prefs(context))
            runCatching { bootPrefs(context) }.getOrNull()?.let { dp ->
                runCatching { applyCleanup(dp) }
            }
        }
    }

    private fun serializeRecentBoxes(boxes: List<DiscoveredBox>): String {
        val arr = JSONArray()
        boxes.filterNot { it.isLocalDemo || it.host == "127.0.0.1" }
            .distinctBy { "${it.channel.name}:${it.host}:${it.port}" }
            .take(10)
            .forEach { box ->
                arr.put(
                    JSONObject().apply {
                        put("id", box.id)
                        put("name", box.name)
                        put("host", box.host)
                        put("port", box.port)
                        put("channel", box.channel.name)
                        box.bleAddress?.takeIf { it.isNotBlank() }?.let { put("ble", it) }
                    }
                )
            }
        return arr.toString()
    }

    private fun parseRecentBoxesJson(raw: String?): List<DiscoveredBox> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val host = o.optString("host", "").trim()
                    if (host.isBlank() || host == "127.0.0.1") continue
                    val ch = runCatching {
                        TransportChannel.valueOf(o.optString("channel", TransportChannel.LAN.name))
                    }.getOrDefault(TransportChannel.LAN)
                    val bleAddr = o.optString("ble", "").trim().takeIf { it.isNotBlank() }
                        ?: if (ch == TransportChannel.BLE) host else null
                    add(
                        DiscoveredBox(
                            id = o.optString("id", "recent-$host").ifBlank { "recent-$host" },
                            name = o.optString("name", "Android Box").ifBlank { "Android Box" },
                            host = host,
                            port = o.optInt("port", BoxNetworkConstants.TCP_PORT),
                            channel = ch,
                            bleAddress = bleAddr,
                            lastSeenMs = 0L
                        )
                    )
                }
            }.distinctBy { "${it.channel.name}:${it.host}:${it.port}" }.take(10)
        }.getOrDefault(emptyList())
    }

    private fun parseParkingPinJson(raw: String?): ParkingPin? {
        if (raw.isNullOrBlank()) return null
        return runCatching {
            val o = JSONObject(raw)
            ParkingPin(
                lat = o.getDouble("lat"),
                lng = o.getDouble("lng"),
                savedAtMs = o.optLong("ts", System.currentTimeMillis()),
                label = o.optString("label", "Vị trí đỗ xe")
            )
        }.getOrNull()
    }
}
