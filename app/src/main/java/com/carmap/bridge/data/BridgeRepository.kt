package com.carmap.bridge.data

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.compose.runtime.Immutable
import com.carmap.bridge.R
import com.carmap.bridge.ShareReceiverActivity
import com.carmap.bridge.model.ConnectionMode
import com.carmap.bridge.model.DeviceRole
import com.carmap.bridge.model.DiscoveredBox
import com.carmap.bridge.model.MapProvider
import com.carmap.bridge.model.ParsedMapLink
import com.carmap.bridge.model.ParkingPin
import com.carmap.bridge.model.SavedPlace
import com.carmap.bridge.model.SharedTransferRecord
import com.carmap.bridge.model.ThemeMode
import com.carmap.bridge.model.TransportChannel
import com.carmap.bridge.network.BoxNetworkConstants
import com.carmap.bridge.widget.CarBridgeWidgetProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

@Immutable
data class BridgeUiState(
    val themeMode: ThemeMode = ThemeMode.DARK,
    val role: DeviceRole = DeviceRole.PHONE_SENDER,
    val roleConfigured: Boolean = false,
    val autoStartOnBoot: Boolean = true,
    val autoLaunchUiOnBoot: Boolean = false,
    val lastBootStartNote: String? = null,
    val boxName: String = "Android Box Mazda CX-5",
    val pairingPin: String = "",
    val boxServiceRunning: Boolean = false,
    val connectionMode: ConnectionMode = ConnectionMode.AUTO,
    val bleEnabled: Boolean = true,
    val bleAdvertising: Boolean = false,
    val bleScanning: Boolean = false,
    val preferBleOverLan: Boolean = false,
    val proximityOnly2m: Boolean = false,
    val autoConnectOnCarBt: Boolean = true,
    val lastKnownLanHost: String? = null,
    val lastKnownLanPort: Int = BoxNetworkConstants.TCP_PORT,
    val lastKnownBleAddress: String? = null,
    val lastAutoConnectNote: String? = null,
    val rootDetected: Boolean = false,
    val rootModeEnabled: Boolean = false,
    val rootAutoSplitScreen: Boolean = false,
    val rootSilentInstall: Boolean = true,
    val rootAutoEnableRadios: Boolean = false,
    val autoOpenOnBox: Boolean = true,
    val preferYouTubeMusicOnBox: Boolean = true,
    val simulatePreviewOnEmulator: Boolean = false,
    val boxPreferredTarget: MapProvider = MapProvider.AUTO,
    val discoveredBoxes: List<DiscoveredBox> = emptyList(),
    val pairedBox: DiscoveredBox? = null,
    val recentBoxes: List<DiscoveredBox> = emptyList(),
    val history: List<SharedTransferRecord> = emptyList(),
    val savedPlaces: List<SavedPlace> = emptyList(),
    val clipboardHistory: List<String> = emptyList(),
    val lastReceivedClipboard: String? = null,
    val parkingPin: ParkingPin? = null,
    val fileTransferProgress: Float? = null,
    val fileTransferLabel: String? = null,
    val pendingQueueTitle: String? = null,
    val lastPingSummary: String? = null,
    val lastStatusBanner: String? = null
)

object BridgeRepository {

    private val _state = MutableStateFlow(BridgeUiState())
    val state: StateFlow<BridgeUiState> = _state.asStateFlow()

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile
    private var ceInitialized: Boolean = false
    @Volatile
    private var dpBootstrapped: Boolean = false
    @Volatile
    private var heavyLoaded: Boolean = false
    @Volatile
    private var pendingCollectionsPersist: Boolean = false
    @Volatile
    private var historyClearedBeforeLoad: Boolean = false
    @Volatile
    private var savedPlacesClearedBeforeLoad: Boolean = false
    @Volatile
    private var clipboardClearedBeforeLoad: Boolean = false
    private val removedSavedPlaceIds = ConcurrentHashMap.newKeySet<String>()
    private var appContext: Context? = null
    private var configPersistJob: Job? = null
    private val boxLastSeenMap = ConcurrentHashMap<String, Long>()
    var deviceInstanceId: String = "cb-local"
        private set

    @Volatile
    var cachedBoxClipboard: String? = null
        private set

    fun updateCachedBoxClipboard(text: String?) {
        val clean = text?.trim()?.takeIf { it.isNotBlank() }
        if (clean != null) {
            cachedBoxClipboard = clean
        }
    }

    @Synchronized
    fun init(context: Context) {
        if (ceInitialized) return
        val app = context.applicationContext
        if (!AppPreferences.isUserUnlocked(app)) {
            if (dpBootstrapped) return
            runCatching {
                deviceInstanceId = AppPreferences.getOrCreateInstanceId(app)
                val dpCore = AppPreferences.loadFastCoreState(app)
                _state.update { cur ->
                    dpCore.copy(
                        boxServiceRunning = cur.boxServiceRunning,
                        bleAdvertising = cur.bleAdvertising,
                        bleScanning = cur.bleScanning,
                        rootDetected = cur.rootDetected,
                        discoveredBoxes = if (cur.discoveredBoxes.isNotEmpty()) cur.discoveredBoxes else dpCore.discoveredBoxes,
                        pairedBox = dpCore.pairedBox ?: cur.pairedBox,
                        recentBoxes = if (dpCore.recentBoxes.isNotEmpty()) dpCore.recentBoxes else cur.recentBoxes
                    )
                }
                dpBootstrapped = true
            }
            return
        }

        // Load CE state BEFORE marking initialized so any transient error never locks out init()
        val id = AppPreferences.getOrCreateInstanceId(app)
        val core = AppPreferences.loadFastCoreState(app)
        deviceInstanceId = id
        appContext = app
        ceInitialized = true

        _state.update { cur ->
            core.copy(
                boxServiceRunning = cur.boxServiceRunning,
                bleAdvertising = cur.bleAdvertising,
                bleScanning = cur.bleScanning,
                rootDetected = cur.rootDetected,
                discoveredBoxes = if (cur.discoveredBoxes.isNotEmpty()) cur.discoveredBoxes else core.discoveredBoxes,
                pairedBox = core.pairedBox ?: cur.pairedBox,
                recentBoxes = if (core.recentBoxes.isNotEmpty()) core.recentBoxes else cur.recentBoxes
            )
        }
        core.pairedBox?.let { pushDirectShareShortcut(app, it) }

        // Load heavier JSON collections asynchronously off Main Thread
        ioScope.launch {
            val heavy = AppPreferences.loadHeavyCollections(app)
            _state.update { cur ->
                val mergedHistory = if (historyClearedBeforeLoad) {
                    cur.history
                } else {
                    (cur.history + heavy.history).distinctBy { it.id }.take(40)
                }
                val mergedPlaces = if (savedPlacesClearedBeforeLoad) {
                    cur.savedPlaces
                } else {
                    (cur.savedPlaces + heavy.savedPlaces.filterNot { it.id in removedSavedPlaceIds })
                        .distinctBy { it.id }
                        .take(12)
                }
                val mergedClipboard = if (clipboardClearedBeforeLoad) {
                    cur.clipboardHistory
                } else {
                    (cur.clipboardHistory + heavy.clipboardHistory).distinct().take(8)
                }
                cur.copy(
                    history = mergedHistory,
                    savedPlaces = mergedPlaces,
                    clipboardHistory = mergedClipboard,
                    parkingPin = cur.parkingPin ?: heavy.parkingPin,
                    pendingQueueTitle = cur.pendingQueueTitle ?: heavy.pendingQueueTitle
                )
            }
            heavyLoaded = true
            if (pendingCollectionsPersist) {
                pendingCollectionsPersist = false
                AppPreferences.saveCollectionsOnly(app, _state.value)
            }
            if (_state.value.savedPlaces.isNotEmpty()) {
                CarBridgeWidgetProvider.requestUpdate(app)
            }
        }
    }

    private fun persistConfig(debounced: Boolean = false) {
        if (!ceInitialized) return
        val ctx = appContext ?: return
        if (debounced) {
            configPersistJob?.cancel()
            configPersistJob = ioScope.launch {
                delay(350L)
                AppPreferences.saveConfigOnly(ctx, _state.value)
            }
        } else {
            configPersistJob?.cancel()
            ioScope.launch { AppPreferences.saveConfigOnly(ctx, _state.value) }
        }
    }

    private fun persistCollections() {
        if (!ceInitialized) return
        if (!heavyLoaded) {
            pendingCollectionsPersist = true
            return
        }
        val ctx = appContext ?: return
        ioScope.launch { AppPreferences.saveCollectionsOnly(ctx, _state.value) }
    }

    fun setThemeMode(mode: ThemeMode) {
        _state.update { it.copy(themeMode = mode) }
        persistConfig()
    }

    fun setRole(role: DeviceRole) {
        _state.update { it.copy(role = role, roleConfigured = true) }
        persistConfig()
    }

    fun setAutoStartOnBoot(enabled: Boolean) {
        _state.update { it.copy(autoStartOnBoot = enabled) }
        persistConfig()
    }

    fun setAutoLaunchUiOnBoot(enabled: Boolean) {
        _state.update { it.copy(autoLaunchUiOnBoot = enabled) }
        persistConfig()
    }

    fun setRootDetected(detected: Boolean) {
        _state.update { it.copy(rootDetected = detected) }
    }

    fun setRootModeEnabled(enabled: Boolean) {
        _state.update { it.copy(rootModeEnabled = enabled) }
        persistConfig()
    }

    fun setRootAutoSplitScreen(enabled: Boolean) {
        _state.update { it.copy(rootAutoSplitScreen = enabled) }
        persistConfig()
    }

    fun setRootSilentInstall(enabled: Boolean) {
        _state.update { it.copy(rootSilentInstall = enabled) }
        persistConfig()
    }

    fun setRootAutoEnableRadios(enabled: Boolean) {
        _state.update { it.copy(rootAutoEnableRadios = enabled) }
        persistConfig()
    }

    fun setAutoConnectOnCarBt(enabled: Boolean) {
        _state.update { it.copy(autoConnectOnCarBt = enabled) }
        persistConfig()
    }

    fun recordAutoConnectNote(triggerLabel: String) {
        val ctx = appContext
        val fmt = java.text.SimpleDateFormat("HH:mm dd/MM", java.util.Locale.getDefault())
        val note = "${fmt.format(java.util.Date())} ($triggerLabel)"
        _state.update { it.copy(lastAutoConnectNote = note) }
        if (ctx != null) {
            ioScope.launch { AppPreferences.recordAutoConnectEvent(ctx, triggerLabel) }
        }
    }

    fun rememberLanEndpoint(host: String, port: Int = BoxNetworkConstants.TCP_PORT) {
        val clean = host.trim()
        if (clean.isBlank() || clean == "127.0.0.1") return
        val cur = _state.value
        if (cur.lastKnownLanHost == clean && cur.lastKnownLanPort == port) return
        _state.update { it.copy(lastKnownLanHost = clean, lastKnownLanPort = port) }
        persistConfig()
    }

    fun setBoxServiceRunning(running: Boolean) {
        _state.update { current ->
            val localDemo = DiscoveredBox(
                id = "local-box-demo",
                name = "${current.boxName} (Máy này)",
                host = "127.0.0.1",
                port = BoxNetworkConstants.TCP_PORT,
                isLocalDemo = true
            )
            val boxes = if (running) {
                (listOf(localDemo) + current.discoveredBoxes.filterNot { it.isLocalDemo })
            } else {
                current.discoveredBoxes.filterNot { it.isLocalDemo }
            }
            val paired = when {
                running && current.pairedBox == null -> localDemo
                !running && current.pairedBox?.isLocalDemo == true -> boxes.firstOrNull()
                else -> current.pairedBox
            }
            current.copy(
                boxServiceRunning = running,
                discoveredBoxes = boxes,
                pairedBox = paired
            )
        }
    }

    private fun boxKey(box: DiscoveredBox): String = "${box.channel.name}:${box.id}:${box.host}:${box.port}"

    fun upsertDiscoveredBox(box: DiscoveredBox) {
        if (!box.isLocalDemo && box.id == deviceInstanceId) return
        val now = System.currentTimeMillis()
        boxLastSeenMap[boxKey(box)] = now
        // Fast path: if an identical box is already in state (only heartbeat timestamp or tiny RSSI jitter changed),
        // skip StateFlow emission completely to prevent unnecessary UI recompositions!
        val cur = _state.value
        val existing = cur.discoveredBoxes.firstOrNull {
            it.channel == box.channel && it.host == box.host && it.port == box.port &&
                it.id == box.id && it.name == box.name && it.bleAddress == box.bleAddress
        }
        val distUnchanged = if (existing != null) {
            val oldD = existing.estimatedDistanceMeters
            val newD = box.estimatedDistanceMeters
            (oldD == null && newD == null) ||
                (oldD != null && newD != null && abs(oldD - newD) < 0.25f)
        } else {
            false
        }
        if (existing != null && distUnchanged && cur.pairedBox != null) return

        val normalizedBox = box.copy(lastSeenMs = 0L)
        val isBleRpaCandidate = normalizedBox.channel == TransportChannel.BLE && normalizedBox.id.startsWith("ble-")
        var endpointsChanged = false
        _state.update { current ->
            val filtered = current.discoveredBoxes.filterNot { old ->
                (old.channel == normalizedBox.channel && old.host == normalizedBox.host && old.port == normalizedBox.port) ||
                    (old.channel == normalizedBox.channel && old.id == normalizedBox.id && !old.isLocalDemo) ||
                    // Collapse rotated BLE RPA random MACs for the same Box name once stale (>3s)
                    (isBleRpaCandidate &&
                        old.channel == TransportChannel.BLE &&
                        old.id.startsWith("ble-") &&
                        old.id != normalizedBox.id &&
                        old.name.equals(normalizedBox.name, ignoreCase = true) &&
                        now - (boxLastSeenMap[boxKey(old)] ?: 0L) > 3_000L)
            }
            val updated = (filtered + normalizedBox).sortedWith(
                compareByDescending<DiscoveredBox> { it.isLocalDemo }
                    .thenBy { it.channel.ordinal }
                    .thenBy { it.name.lowercase() }
                    .thenBy { it.host }
            )
            val updatedPaired = when {
                current.pairedBox == null -> {
                    when (current.connectionMode) {
                        ConnectionMode.LAN_ONLY -> if (normalizedBox.channel == TransportChannel.LAN) normalizedBox else null
                        ConnectionMode.BLE_ONLY -> if (normalizedBox.channel == TransportChannel.BLE) normalizedBox else null
                        ConnectionMode.AUTO -> normalizedBox
                    }
                }
                current.pairedBox.id == normalizedBox.id && current.pairedBox.channel == normalizedBox.channel -> normalizedBox
                current.pairedBox.channel == normalizedBox.channel && current.pairedBox.host == normalizedBox.host && current.pairedBox.port == normalizedBox.port -> normalizedBox
                // Follow rotated BLE RPA MAC if pairedBox is BLE with the exact same Box name
                isBleRpaCandidate &&
                    current.pairedBox.channel == TransportChannel.BLE &&
                    current.pairedBox.id.startsWith("ble-") &&
                    current.pairedBox.name.equals(normalizedBox.name, ignoreCase = true) -> normalizedBox
                // Auto-upgrade from BLE to live LAN only when mode allows LAN and user hasn't forced BLE
                current.connectionMode == ConnectionMode.AUTO &&
                    !current.preferBleOverLan &&
                    current.pairedBox.channel == TransportChannel.BLE &&
                    normalizedBox.channel == TransportChannel.LAN &&
                    !normalizedBox.isLocalDemo -> normalizedBox
                else -> current.pairedBox
            }
            val nextLanHost = if (!normalizedBox.isLocalDemo &&
                normalizedBox.channel == TransportChannel.LAN &&
                normalizedBox.host.isNotBlank() &&
                normalizedBox.host != "127.0.0.1"
            ) normalizedBox.host else current.lastKnownLanHost
            val nextLanPort = if (!normalizedBox.isLocalDemo && normalizedBox.channel == TransportChannel.LAN) {
                normalizedBox.port
            } else current.lastKnownLanPort
            val nextBleAddr = if (!normalizedBox.bleAddress.isNullOrBlank()) {
                normalizedBox.bleAddress
            } else current.lastKnownBleAddress

            val nextRecent = if (updatedPaired != null && !updatedPaired.isLocalDemo && updatedPaired != current.pairedBox) {
                mergeIntoRecentBoxes(current.recentBoxes, updatedPaired, moveToTop = false)
            } else {
                current.recentBoxes
            }

            endpointsChanged = nextLanHost != current.lastKnownLanHost ||
                nextLanPort != current.lastKnownLanPort ||
                nextBleAddr != current.lastKnownBleAddress ||
                (updatedPaired != current.pairedBox && !normalizedBox.isLocalDemo) ||
                nextRecent != current.recentBoxes

            current.copy(
                discoveredBoxes = updated,
                pairedBox = updatedPaired,
                recentBoxes = nextRecent,
                lastKnownLanHost = nextLanHost,
                lastKnownLanPort = nextLanPort,
                lastKnownBleAddress = nextBleAddr
            )
        }
        if (endpointsChanged) {
            persistConfig()
        }
    }

    private fun mergeIntoRecentBoxes(
        current: List<DiscoveredBox>,
        box: DiscoveredBox,
        moveToTop: Boolean = true
    ): List<DiscoveredBox> {
        if (box.isLocalDemo || box.host == "127.0.0.1" || box.host.isBlank()) return current
        val clean = box.copy(lastSeenMs = 0L, rssiDbm = null, estimatedDistanceMeters = null)
        val isBleRpa = clean.channel == TransportChannel.BLE && clean.id.startsWith("ble-")
        val matchesSameDevice: (DiscoveredBox) -> Boolean = { old ->
            (old.channel == clean.channel && old.host == clean.host && old.port == clean.port) ||
                (isBleRpa && old.channel == TransportChannel.BLE && old.id.startsWith("ble-") && old.name.equals(clean.name, ignoreCase = true))
        }
        if (!moveToTop) {
            val idx = current.indexOfFirst(matchesSameDevice)
            if (idx >= 0) {
                val mutable = current.toMutableList()
                mutable[idx] = clean
                return mutable.distinctBy { "${it.channel.name}:${it.host}:${it.port}" }.take(10)
            }
        }
        return (listOf(clean) + current.filterNot(matchesSameDevice)).take(10)
    }

    fun pruneStaleBoxes(maxAgeMs: Long) {
        val cutoff = System.currentTimeMillis() - maxAgeMs
        _state.update { current ->
            val kept = current.discoveredBoxes.filter { box ->
                if (box.isLocalDemo || box.id.startsWith("manual-") || box.id.startsWith("qr-")) {
                    true
                } else {
                    val lastSeen = boxLastSeenMap[boxKey(box)] ?: box.lastSeenMs
                    lastSeen >= cutoff
                }
            }
            if (kept.size == current.discoveredBoxes.size) return@update current
            val nextPaired = current.pairedBox?.let { paired ->
                val inRecent = current.recentBoxes.any { it.host == paired.host && it.channel == paired.channel }
                if (inRecent ||
                    kept.any { it.host == paired.host && it.channel == paired.channel } ||
                    paired.id.startsWith("manual-") ||
                    paired.id.startsWith("qr-")
                ) {
                    paired
                } else {
                    kept.firstOrNull()
                }
            }
            current.copy(discoveredBoxes = kept, pairedBox = nextPaired)
        }
    }

    fun setBleAdvertising(active: Boolean) {
        _state.update { it.copy(bleAdvertising = active) }
    }

    fun setBleScanning(active: Boolean) {
        _state.update { it.copy(bleScanning = active) }
    }

    fun setConnectionMode(mode: ConnectionMode) {
        _state.update { cur ->
            val filteredDiscovered = cur.discoveredBoxes.filter { box ->
                box.isLocalDemo ||
                    (mode.allowsLan && box.channel == TransportChannel.LAN) ||
                    (mode.allowsBle && box.channel == TransportChannel.BLE)
            }
            val currentPairedValid = cur.pairedBox?.let { p ->
                p.isLocalDemo ||
                    (mode.allowsLan && p.channel == TransportChannel.LAN) ||
                    (mode.allowsBle && p.channel == TransportChannel.BLE)
            } == true
            val replacementPaired = if (currentPairedValid) {
                cur.pairedBox
            } else {
                filteredDiscovered.firstOrNull { !it.isLocalDemo }
                    ?: cur.recentBoxes.firstOrNull { box ->
                        (mode.allowsLan && box.channel == TransportChannel.LAN) ||
                            (mode.allowsBle && box.channel == TransportChannel.BLE)
                    }
                    ?: cur.pairedBox?.takeIf { it.isLocalDemo }
            }
            cur.copy(
                connectionMode = mode,
                bleEnabled = mode.allowsBle,
                preferBleOverLan = (mode == ConnectionMode.BLE_ONLY),
                proximityOnly2m = if (mode == ConnectionMode.LAN_ONLY) false else cur.proximityOnly2m,
                discoveredBoxes = filteredDiscovered,
                pairedBox = replacementPaired
            )
        }
        persistConfig()
    }

    fun setBleEnabled(enabled: Boolean) {
        val nextMode = if (!enabled) {
            ConnectionMode.LAN_ONLY
        } else if (_state.value.connectionMode == ConnectionMode.LAN_ONLY) {
            ConnectionMode.AUTO
        } else {
            _state.value.connectionMode
        }
        setConnectionMode(nextMode)
    }

    fun setPreferBleOverLan(preferBle: Boolean) {
        setConnectionMode(if (preferBle) ConnectionMode.BLE_ONLY else ConnectionMode.AUTO)
    }

    fun setProximityOnly2m(enabled: Boolean) {
        _state.update { cur ->
            val filtered = if (enabled) {
                cur.discoveredBoxes.filter { box ->
                    box.isLocalDemo ||
                        box.id.startsWith("manual-") ||
                        box.id.startsWith("qr-") ||
                        (box.estimatedDistanceMeters != null && box.estimatedDistanceMeters <= 2.3f)
                }
            } else {
                cur.discoveredBoxes
            }
            val nextPaired = cur.pairedBox?.let { paired ->
                if (!enabled ||
                    paired.isLocalDemo ||
                    paired.id.startsWith("manual-") ||
                    paired.id.startsWith("qr-") ||
                    filtered.any { it.host == paired.host && it.channel == paired.channel }
                ) {
                    paired
                } else {
                    filtered.firstOrNull()
                }
            }
            cur.copy(
                proximityOnly2m = enabled,
                discoveredBoxes = filtered,
                pairedBox = nextPaired
            )
        }
        persistConfig()
    }

    fun selectPairedBox(context: Context, box: DiscoveredBox) {
        _state.update { cur ->
            val nextLanHost = if (!box.isLocalDemo && box.channel == TransportChannel.LAN && box.host.isNotBlank() && box.host != "127.0.0.1") {
                box.host
            } else cur.lastKnownLanHost
            val nextLanPort = if (!box.isLocalDemo && box.channel == TransportChannel.LAN) box.port else cur.lastKnownLanPort
            val nextBleAddr = if (!box.bleAddress.isNullOrBlank()) box.bleAddress else cur.lastKnownBleAddress
            cur.copy(
                pairedBox = box,
                recentBoxes = mergeIntoRecentBoxes(cur.recentBoxes, box),
                lastKnownLanHost = nextLanHost,
                lastKnownLanPort = nextLanPort,
                lastKnownBleAddress = nextBleAddr,
                lastStatusBanner = "Đã chọn Box: ${box.name}"
            )
        }
        pushDirectShareShortcut(context, box)
        persistConfig()
    }

    fun addManualBox(context: Context, host: String, name: String) {
        addRecentBox(
            context = context,
            name = name.ifBlank { "Box (${host.trim()})" },
            endpoint = host.trim(),
            channel = TransportChannel.LAN,
            port = BoxNetworkConstants.TCP_PORT
        )
    }

    fun addRecentBox(
        context: Context,
        name: String,
        endpoint: String,
        channel: TransportChannel,
        port: Int = BoxNetworkConstants.TCP_PORT
    ) {
        val cleanEndpoint = endpoint.trim()
        if (cleanEndpoint.isBlank() || cleanEndpoint == "127.0.0.1") return
        val box = if (channel == TransportChannel.BLE) {
            val normalizedMac = cleanEndpoint.uppercase()
            DiscoveredBox(
                id = "manual-ble-$normalizedMac",
                name = name.trim().ifBlank { "Box BLE ($normalizedMac)" },
                host = normalizedMac,
                port = 0,
                channel = TransportChannel.BLE,
                bleAddress = normalizedMac
            )
        } else {
            DiscoveredBox(
                id = "manual-$cleanEndpoint",
                name = name.trim().ifBlank { "Box ($cleanEndpoint)" },
                host = cleanEndpoint,
                port = port,
                channel = TransportChannel.LAN
            )
        }
        upsertDiscoveredBox(box)
        selectPairedBox(context, box)
    }

    fun removeRecentBox(context: Context, box: DiscoveredBox) {
        val app = context.applicationContext
        boxLastSeenMap.remove(boxKey(box))
        var replacementPaired: DiscoveredBox? = null
        var updatedRecent: List<DiscoveredBox> = emptyList()
        _state.update { cur ->
            val nextRecent = cur.recentBoxes.filterNot {
                it.channel == box.channel && it.host == box.host && it.port == box.port
            }
            val nextDiscovered = cur.discoveredBoxes.filterNot {
                it.channel == box.channel && it.host == box.host && it.port == box.port
            }
            val removedPaired = cur.pairedBox?.let {
                it.channel == box.channel && it.host == box.host && it.port == box.port
            } == true
            val nextPaired = if (removedPaired) {
                nextDiscovered.firstOrNull { !it.isLocalDemo } ?: nextRecent.firstOrNull()
            } else {
                cur.pairedBox
            }
            val nextLanHost = if (box.channel == TransportChannel.LAN && cur.lastKnownLanHost == box.host) {
                nextRecent.firstOrNull { it.channel == TransportChannel.LAN && !it.isLocalDemo }?.host
            } else {
                cur.lastKnownLanHost
            }
            val deletedBle = box.bleAddress ?: box.takeIf { it.channel == TransportChannel.BLE }?.host
            val nextBleAddr = if (deletedBle != null && cur.lastKnownBleAddress?.equals(deletedBle, ignoreCase = true) == true) {
                nextRecent.firstNotNullOfOrNull { it.bleAddress?.takeIf { addr -> addr.isNotBlank() } }
            } else {
                cur.lastKnownBleAddress
            }
            replacementPaired = nextPaired
            updatedRecent = nextRecent
            cur.copy(
                recentBoxes = nextRecent,
                discoveredBoxes = nextDiscovered,
                pairedBox = nextPaired,
                lastKnownLanHost = nextLanHost,
                lastKnownBleAddress = nextBleAddr,
                lastStatusBanner = "Đã xoá thiết bị ${box.name}"
            )
        }
        ioScope.launch {
            AppPreferences.clearStoredBoxReferences(app, box, replacementPaired, updatedRecent)
        }
    }

    fun clearAllRecentBoxes(context: Context) {
        val app = context.applicationContext
        boxLastSeenMap.clear()
        _state.update { cur ->
            val keptDiscovered = cur.discoveredBoxes.filterNot {
                it.id.startsWith("manual-") || it.id.startsWith("qr-") || !it.isLocalDemo
            }
            cur.copy(
                recentBoxes = emptyList(),
                discoveredBoxes = keptDiscovered,
                pairedBox = keptDiscovered.firstOrNull(),
                lastKnownLanHost = null,
                lastKnownBleAddress = null,
                lastStatusBanner = "Đã xoá toàn bộ thiết bị gần đây"
            )
        }
        ioScope.launch {
            AppPreferences.clearStoredBoxReferences(app, null, null, emptyList())
        }
    }

    fun updateSettings(
        boxName: String? = null,
        pin: String? = null,
        autoOpen: Boolean? = null,
        preferYouTubeMusicOnBox: Boolean? = null,
        simulatePreview: Boolean? = null,
        boxPreferredTarget: MapProvider? = null
    ) {
        _state.update {
            it.copy(
                boxName = boxName ?: it.boxName,
                pairingPin = pin ?: it.pairingPin,
                autoOpenOnBox = autoOpen ?: it.autoOpenOnBox,
                preferYouTubeMusicOnBox = preferYouTubeMusicOnBox ?: it.preferYouTubeMusicOnBox,
                simulatePreviewOnEmulator = simulatePreview ?: it.simulatePreviewOnEmulator,
                boxPreferredTarget = boxPreferredTarget ?: it.boxPreferredTarget
            )
        }
        val isTypingEdit = (boxName != null || pin != null) &&
            autoOpen == null && preferYouTubeMusicOnBox == null &&
            simulatePreview == null && boxPreferredTarget == null
        persistConfig(debounced = isTypingEdit)
    }

    fun setStatusBanner(msg: String?) {
        _state.update { it.copy(lastStatusBanner = msg) }
    }

    fun setPendingQueueTitle(title: String?) {
        _state.update { it.copy(pendingQueueTitle = title) }
    }

    fun setLastPingSummary(summary: String?) {
        _state.update { it.copy(lastPingSummary = summary) }
    }

    fun addSavedPlace(label: String, rawLink: String) {
        val cleanLabel = label.trim()
        val cleanLink = rawLink.trim()
        if (cleanLabel.isBlank() || cleanLink.isBlank()) return
        val item = SavedPlace(
            id = UUID.randomUUID().toString(),
            label = cleanLabel,
            rawLink = cleanLink
        )
        _state.update { cur ->
            cur.copy(savedPlaces = (cur.savedPlaces + item).take(12))
        }
        persistCollections()
        appContext?.let { CarBridgeWidgetProvider.requestUpdate(it) }
    }

    fun removeSavedPlace(id: String) {
        if (!heavyLoaded) {
            removedSavedPlaceIds.add(id)
        }
        _state.update { cur ->
            cur.copy(savedPlaces = cur.savedPlaces.filterNot { it.id == id })
        }
        persistCollections()
        appContext?.let { CarBridgeWidgetProvider.requestUpdate(it) }
    }

    fun clearHistory() {
        if (!heavyLoaded) {
            historyClearedBeforeLoad = true
        }
        _state.update { it.copy(history = emptyList()) }
        persistCollections()
    }

    fun recordClipboardItem(text: String, isReceivedOnBox: Boolean = false) {
        val clean = text.trim()
        if (clean.isBlank()) return
        if (isReceivedOnBox) {
            cachedBoxClipboard = clean
        }
        _state.update { cur ->
            val updated = (listOf(clean) + cur.clipboardHistory.filterNot { it == clean }).take(8)
            cur.copy(
                clipboardHistory = updated,
                lastReceivedClipboard = if (isReceivedOnBox) clean else cur.lastReceivedClipboard
            )
        }
        persistCollections()
    }

    fun clearClipboardHistory() {
        if (!heavyLoaded) {
            clipboardClearedBeforeLoad = true
        }
        _state.update { it.copy(clipboardHistory = emptyList(), lastReceivedClipboard = null) }
        persistCollections()
    }

    fun setParkingPin(pin: ParkingPin?) {
        _state.update { it.copy(parkingPin = pin) }
        persistCollections()
    }

    fun setFileTransferProgress(progress: Float?, label: String? = null) {
        _state.update { it.copy(fileTransferProgress = progress, fileTransferLabel = label) }
    }

    fun recordTransfer(
        direction: String,
        peerName: String,
        parsed: ParsedMapLink,
        targetProvider: MapProvider,
        intentUri: String,
        transportUsed: String,
        status: String
    ) {
        val record = SharedTransferRecord(
            id = UUID.randomUUID().toString(),
            timestampMs = System.currentTimeMillis(),
            direction = direction,
            peerName = peerName,
            parsed = parsed,
            targetProvider = targetProvider,
            intentUri = intentUri,
            transportUsed = transportUsed,
            status = status
        )
        _state.update {
            it.copy(history = (listOf(record) + it.history).take(40))
        }
        persistCollections()
    }

    fun findBoxByShortcutId(shortcutId: String?): DiscoveredBox? {
        if (shortcutId.isNullOrBlank()) return null
        val targetId = shortcutId.removePrefix("box_")
        val cur = _state.value
        if (cur.pairedBox?.id == targetId) return cur.pairedBox
        return cur.discoveredBoxes.firstOrNull { it.id == targetId }
    }

    fun pushDirectShareShortcut(context: Context, box: DiscoveredBox) {
        if (box.isLocalDemo || box.host == "127.0.0.1") return
        val app = context.applicationContext
        ioScope.launch {
            runCatching {
                val shortcut = ShortcutInfoCompat.Builder(app, "box_${box.id}")
                    .setShortLabel(box.name)
                    .setLongLabel("Gửi thẳng lên ${box.name}")
                    .setIcon(IconCompat.createWithResource(app, R.mipmap.ic_launcher))
                    .setCategories(setOf("com.carmap.bridge.SHARE_TO_CAR_BOX"))
                    .setLongLived(true)
                    .setIntent(
                        Intent(app, ShareReceiverActivity::class.java).apply {
                            action = Intent.ACTION_SEND
                            putExtra("target_box_host", box.host)
                        }
                    )
                    .build()
                ShortcutManagerCompat.pushDynamicShortcut(app, shortcut)
            }
        }
    }
}
