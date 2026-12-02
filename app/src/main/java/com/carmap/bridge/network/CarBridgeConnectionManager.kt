package com.carmap.bridge.network

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.core.content.ContextCompat
import com.carmap.bridge.data.AppPreferences
import com.carmap.bridge.data.BridgeRepository
import com.carmap.bridge.data.PersistedOutboxItem
import com.carmap.bridge.launcher.MapIntentLauncher
import com.carmap.bridge.model.BridgeAction
import com.carmap.bridge.model.ConnectionMode
import com.carmap.bridge.model.DeviceRole
import com.carmap.bridge.model.DiscoveredBox
import com.carmap.bridge.model.LinkKind
import com.carmap.bridge.model.MapProvider
import com.carmap.bridge.model.ParsedMapLink
import com.carmap.bridge.model.ParkingPin
import com.carmap.bridge.model.TransportChannel
import com.carmap.bridge.parser.MapLinkResolver
import com.carmap.bridge.parser.MediaLinkHelper
import com.carmap.bridge.service.BoxReceiverService
import com.carmap.bridge.update.AppUpdater
import com.carmap.bridge.util.CarBridgeNotifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class PendingSendItem(
    val rawText: String,
    val resolvedUrl: String,
    val parsed: ParsedMapLink,
    val preferredTarget: MapProvider,
    val action: BridgeAction = BridgeAction.MAP,
    val queuedAtMs: Long = System.currentTimeMillis()
)

object CarBridgeConnectionManager {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val initialized = AtomicBoolean(false)
    private var appContext: Context? = null
    private var client: PhoneDiscoveryAndClient? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var btReceiver: BroadcastReceiver? = null
    private var pruneJob: Job? = null
    private var activeConsumers = 0
    private var discoveryStartedAtMs = 0L

    @Volatile
    private var pendingOutbox: PendingSendItem? = null
    private val flushing = AtomicBoolean(false)
    private val autoConnectBusy = AtomicBoolean(false)
    @Volatile
    private var lastBgAutoConnectMs = 0L
    private val activeConnectedBoxId = AtomicReference<String?>(null)
    @Volatile
    private var lastNotifiedBoxKey: String? = null
    @Volatile
    private var lastNotifiedAtMs: Long = 0L

    fun init(context: Context) {
        if (!AppPreferences.isUserUnlocked(context)) return
        BridgeRepository.init(context)
        if (!initialized.compareAndSet(false, true)) return
        val app = context.applicationContext
        appContext = app

        runCatching {
            AppPreferences.loadPendingOutbox(app)?.let { saved ->
                val media = MediaLinkHelper.extractMediaLink(saved.rawText)
                val web = if (media == null) MediaLinkHelper.extractGenericWebLink(saved.rawText) else null
                val parsed = when {
                    media != null -> MediaLinkHelper.toParsedRecord(saved.rawText, media)
                    web != null -> MediaLinkHelper.toWebParsedRecord(saved.rawText, web)
                    else -> MapLinkResolver.parseImmediate(saved.rawText)
                }
                val action = when {
                    media != null -> BridgeAction.MEDIA_LINK
                    web != null -> BridgeAction.WEB_LINK
                    else -> BridgeAction.MAP
                }
                pendingOutbox = PendingSendItem(
                    rawText = saved.rawText,
                    resolvedUrl = saved.resolvedUrl,
                    parsed = parsed,
                    preferredTarget = saved.preferredTarget,
                    action = action,
                    queuedAtMs = saved.queuedAtMs
                )
                BridgeRepository.setPendingQueueTitle(saved.title)
            }
        }

        client = PhoneDiscoveryAndClient(
            context = app,
            scope = scope,
            selfInstanceIdProvider = { BridgeRepository.deviceInstanceId },
            proximityOnly2mProvider = { BridgeRepository.state.value.proximityOnly2m },
            onBoxFound = { box ->
                val state = BridgeRepository.state.value
                if (box.channel == TransportChannel.LAN && !box.isLocalDemo && !state.connectionMode.allowsLan) {
                    return@PhoneDiscoveryAndClient
                }
                if (box.channel == TransportChannel.BLE && !state.connectionMode.allowsBle) {
                    return@PhoneDiscoveryAndClient
                }
                val acceptedBox = if (state.proximityOnly2m && box.channel == TransportChannel.LAN && !box.isLocalDemo) {
                    // Gate LAN auto-discovery behind BLE ~2m proximity check
                    if (client?.hasRecentNearbyBleSighting() != true) {
                        return@PhoneDiscoveryAndClient
                    }
                    box.copy(estimatedDistanceMeters = client?.nearestBleDistanceMeters())
                } else {
                    box
                }
                BridgeRepository.upsertDiscoveredBox(acceptedBox)
                onBoxSeenOnline(app, acceptedBox)
                tryFlushPendingOutbox()
            },
            onBleScanStateChanged = { scanning ->
                BridgeRepository.setBleScanning(scanning)
            }
        )

        registerNetworkWatcher(app)
        registerBluetoothWatcher(app)
    }

    private fun onBoxSeenOnline(context: Context, box: DiscoveredBox) {
        if (box.isLocalDemo) return
        val state = BridgeRepository.state.value
        if (!state.roleConfigured || state.role != DeviceRole.PHONE_SENDER) return
        activeConnectedBoxId.set(box.id)
        val normalizedKey = box.name.removeSuffix(" (BLE)").trim().lowercase()
        val now = System.currentTimeMillis()
        if (normalizedKey != lastNotifiedBoxKey || now - lastNotifiedAtMs >= 30_000L) {
            lastNotifiedBoxKey = normalizedKey
            lastNotifiedAtMs = now
            CarBridgeNotifier.notifyBoxConnected(context, box)
        }
    }

    @Synchronized
    fun retainDiscovery(context: Context) {
        init(context)
        activeConsumers += 1
        discoveryStartedAtMs = System.currentTimeMillis()
        val state = BridgeRepository.state.value
        val bleEnabled = state.connectionMode.allowsBle && (state.bleEnabled || state.proximityOnly2m)
        client?.startDiscovery(enableLan = state.connectionMode.allowsLan, enableBle = bleEnabled)
        if (state.connectionMode.allowsLan) {
            client?.sendActiveProbe(listOfNotNull(state.lastKnownLanHost))
        }
        scope.launch { fastReconnectSavedEndpoints(context.applicationContext) }
        startPruneLoop()
    }

    @Synchronized
    fun releaseDiscovery() {
        activeConsumers = (activeConsumers - 1).coerceAtLeast(0)
        if (activeConsumers == 0) {
            pruneJob?.cancel()
            pruneJob = null
            client?.stopDiscovery()
        }
    }

    fun applyConnectionMode(context: Context, mode: ConnectionMode) {
        init(context)
        val st = BridgeRepository.state.value
        val bleEnabled = mode.allowsBle && (st.bleEnabled || st.proximityOnly2m)
        if (activeConsumers > 0) {
            client?.startDiscovery(enableLan = mode.allowsLan, enableBle = bleEnabled)
        } else {
            client?.refreshBleScan(bleEnabled)
        }
        if (mode.allowsLan) {
            client?.sendActiveProbe(listOfNotNull(st.lastKnownLanHost))
        }
        scope.launch { fastReconnectSavedEndpoints(context.applicationContext) }
    }

    fun refreshBle(enable: Boolean) {
        val allowsBle = BridgeRepository.state.value.connectionMode.allowsBle
        client?.refreshBleScan(enable && allowsBle)
    }

    fun probeNow() {
        val state = BridgeRepository.state.value
        if (!state.connectionMode.allowsLan) return
        client?.sendActiveProbe(listOfNotNull(state.lastKnownLanHost))
    }

    suspend fun fastReconnectSavedEndpoints(context: Context): DiscoveredBox? {
        init(context)
        val state = BridgeRepository.state.value
        val c = client ?: return null

        val proximityAllowsLan = !state.proximityOnly2m || c.hasRecentNearbyBleSighting()
        val lanHost = state.lastKnownLanHost
            ?: state.pairedBox?.takeIf { it.channel == TransportChannel.LAN && !it.isLocalDemo }?.host
        val lanPort = state.lastKnownLanPort

        if (state.connectionMode.allowsLan && proximityAllowsLan && !lanHost.isNullOrBlank()) {
            val foundLan = c.probeDirectLanBox(lanHost, lanPort)
            if (foundLan != null) {
                val enriched = if (state.proximityOnly2m) {
                    foundLan.copy(estimatedDistanceMeters = c.nearestBleDistanceMeters())
                } else foundLan
                BridgeRepository.upsertDiscoveredBox(enriched)
                onBoxSeenOnline(context, enriched)
                tryFlushPendingOutbox()
                return enriched
            }
        }

        if (state.connectionMode.allowsLan) {
            c.sendActiveProbe(listOfNotNull(lanHost))
        }

        val bleAddr = state.lastKnownBleAddress
            ?: state.pairedBox?.bleAddress
        if (state.connectionMode.allowsBle && !bleAddr.isNullOrBlank() && (state.bleEnabled || state.proximityOnly2m)) {
            val bleBox = DiscoveredBox(
                id = "ble-$bleAddr",
                name = state.pairedBox?.name ?: "Android Box (BLE)",
                host = bleAddr,
                port = 0,
                channel = TransportChannel.BLE,
                bleAddress = bleAddr
            )
            var discoveredLanFromBle: String? = null
            val pingRes = c.pingBox(bleBox) { lanIp ->
                discoveredLanFromBle = lanIp
            }
            if (pingRes.isSuccess) {
                if (!discoveredLanFromBle.isNullOrBlank() && state.connectionMode.allowsLan) {
                    BridgeRepository.rememberLanEndpoint(discoveredLanFromBle!!, BoxNetworkConstants.TCP_PORT)
                    val upgradedLan = c.probeDirectLanBox(discoveredLanFromBle!!, BoxNetworkConstants.TCP_PORT)
                    if (upgradedLan != null) {
                        BridgeRepository.upsertDiscoveredBox(upgradedLan)
                        onBoxSeenOnline(context, upgradedLan)
                        tryFlushPendingOutbox()
                        return upgradedLan
                    }
                }
                BridgeRepository.upsertDiscoveredBox(bleBox)
                onBoxSeenOnline(context, bleBox)
                tryFlushPendingOutbox()
                return bleBox
            }
        }
        return null
    }

    suspend fun triggerBackgroundAutoConnect(context: Context, trigger: String) {
        val now = System.currentTimeMillis()
        if (now - lastBgAutoConnectMs < 12_000L) return
        if (!autoConnectBusy.compareAndSet(false, true)) return
        lastBgAutoConnectMs = now
        try {
            init(context)
            var found = fastReconnectSavedEndpoints(context)
            if (found == null) {
                val state = BridgeRepository.state.value
                val needTempScan = activeConsumers == 0
                if (needTempScan) {
                    client?.startDiscovery(
                        enableLan = state.connectionMode.allowsLan,
                        enableBle = state.connectionMode.allowsBle && (state.bleEnabled || state.proximityOnly2m)
                    )
                }
                if (state.connectionMode.allowsLan) {
                    client?.sendActiveProbe(listOfNotNull(state.lastKnownLanHost))
                }
                repeat(10) {
                    delay(500L)
                    found = BridgeRepository.state.value.discoveredBoxes.firstOrNull { !it.isLocalDemo }
                    if (found != null) return@repeat
                }
                if (needTempScan && activeConsumers == 0) {
                    client?.stopDiscovery()
                }
            }
            found?.let { box ->
                BridgeRepository.recordAutoConnectNote("$trigger · ${box.channel.label}")
                onBoxSeenOnline(context, box)
                tryFlushPendingOutbox()
            }
        } finally {
            autoConnectBusy.set(false)
        }
    }

    fun clearPendingOutbox() {
        pendingOutbox = null
        BridgeRepository.setPendingQueueTitle(null)
        appContext?.let { ctx ->
            scope.launch { AppPreferences.savePendingOutbox(ctx, null) }
        }
    }

    private fun saveQueue(item: PendingSendItem?) {
        pendingOutbox = item
        BridgeRepository.setPendingQueueTitle(item?.parsed?.title)
        appContext?.let { ctx ->
            val persisted = item?.let {
                PersistedOutboxItem(
                    rawText = it.rawText,
                    resolvedUrl = it.resolvedUrl,
                    title = it.parsed.title,
                    preferredTarget = it.preferredTarget,
                    queuedAtMs = it.queuedAtMs
                )
            }
            scope.launch { AppPreferences.savePendingOutbox(ctx, persisted) }
        }
    }

    fun saveParkingPinNow(context: Context, label: String = "Vị trí đỗ xe"): Boolean {
        val hasFine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (!hasFine && !hasCoarse) return false

        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return false
        val cutoffMs = System.currentTimeMillis() - 15 * 60_000L
        val best: Location = runCatching {
            val providers = lm.getProviders(true)
            providers.mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
                .filter { it.time >= cutoffMs }
                .minWithOrNull(compareByDescending<Location> { it.time / 30_000L }.thenBy { it.accuracy })
        }.getOrNull() ?: return false

        BridgeRepository.setParkingPin(
            ParkingPin(
                lat = best.latitude,
                lng = best.longitude,
                savedAtMs = System.currentTimeMillis(),
                label = label
            )
        )
        return true
    }

    suspend fun pingActiveBox(context: Context): Result<String> {
        init(context)
        val state = BridgeRepository.state.value
        val box = state.pairedBox ?: state.discoveredBoxes.firstOrNull()
            ?: return Result.failure(IllegalStateException("Chưa có Android Box nào để Ping"))
        val res = client?.pingBox(box) { lanIp ->
            BridgeRepository.rememberLanEndpoint(lanIp, BoxNetworkConstants.TCP_PORT)
            scope.launch {
                client?.probeDirectLanBox(lanIp, BoxNetworkConstants.TCP_PORT)?.let { lanBox ->
                    BridgeRepository.upsertDiscoveredBox(lanBox)
                }
            }
        } ?: Result.failure(IllegalStateException("Chưa khởi tạo kết nối"))
        res.onSuccess { (channel, rttMs) ->
            onBoxSeenOnline(context, box)
            val summary = "$channel · ${rttMs}ms"
            BridgeRepository.setLastPingSummary(summary)
            BridgeRepository.setStatusBanner("Kết nối tốt tới ${box.name} ($summary)")
        }.onFailure { err ->
            BridgeRepository.setLastPingSummary("Mất kết nối")
            BridgeRepository.setStatusBanner("Ping thất bại: ${err.message}")
        }
        return res.map { "${it.first} · ${it.second}ms" }
    }

    suspend fun sendClipboardToBox(context: Context, text: String): Result<String> {
        init(context)
        val clean = text.trim()
        if (clean.isBlank()) return Result.failure(IllegalStateException("Nội dung trống"))
        val state = BridgeRepository.state.value
        val box = state.pairedBox ?: state.discoveredBoxes.firstOrNull()
            ?: return Result.failure(IllegalStateException("Chưa thấy Android Box"))
        val res = client?.sendHybridToBox(
            primaryBox = box,
            discoveredBoxes = state.discoveredBoxes,
            preferBle = state.preferBleOverLan,
            connectionMode = state.connectionMode,
            pin = state.pairingPin,
            senderName = Build.MODEL ?: "Phone",
            rawText = clean,
            preferredTarget = MapProvider.AUTO,
            action = BridgeAction.CLIPBOARD,
            fallbackLanHost = if (state.proximityOnly2m || !state.connectionMode.allowsLan) null else state.lastKnownLanHost,
            fallbackLanPort = state.lastKnownLanPort,
            fallbackBleAddress = if (state.proximityOnly2m || !state.connectionMode.allowsBle) null else state.lastKnownBleAddress,
            onWorkingBoxResolved = { BridgeRepository.selectPairedBox(context, it) }
        ) ?: Result.failure(IllegalStateException("Chưa khởi tạo kết nối"))
        res.onSuccess {
            onBoxSeenOnline(context, box)
            BridgeRepository.recordClipboardItem(clean, isReceivedOnBox = false)
            BridgeRepository.setStatusBanner(it)
        }.onFailure { BridgeRepository.setStatusBanner(it.message ?: "Gửi Clipboard thất bại") }
        return res
    }

    suspend fun pullClipboardFromBox(context: Context): Result<String> {
        init(context)
        val state = BridgeRepository.state.value
        val box = state.pairedBox ?: state.discoveredBoxes.firstOrNull()
            ?: return Result.failure(IllegalStateException("Chưa thấy Android Box"))
        val res = client?.sendHybridToBox(
            primaryBox = box,
            discoveredBoxes = state.discoveredBoxes,
            preferBle = state.preferBleOverLan,
            connectionMode = state.connectionMode,
            pin = state.pairingPin,
            senderName = Build.MODEL ?: "Phone",
            rawText = "PULL",
            preferredTarget = MapProvider.AUTO,
            action = BridgeAction.PULL_CLIPBOARD,
            fallbackLanHost = if (state.proximityOnly2m || !state.connectionMode.allowsLan) null else state.lastKnownLanHost,
            fallbackLanPort = state.lastKnownLanPort,
            fallbackBleAddress = if (state.proximityOnly2m || !state.connectionMode.allowsBle) null else state.lastKnownBleAddress,
            onWorkingBoxResolved = { BridgeRepository.selectPairedBox(context, it) }
        ) ?: Result.failure(IllegalStateException("Chưa khởi tạo kết nối"))

        res.onSuccess { clipText ->
            withContext(Dispatchers.Main.immediate) {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("CarBridge Box", clipText))
            }
            BridgeRepository.recordClipboardItem(clipText, isReceivedOnBox = false)
            BridgeRepository.setStatusBanner("Đã lấy Clipboard từ Box (${clipText.take(36)})")
        }.onFailure {
            BridgeRepository.setStatusBanner(it.message ?: "Không lấy được Clipboard từ Box")
        }
        return res
    }

    suspend fun sendBoxSystemCommand(context: Context, cmd: String, label: String): Result<String> {
        init(context)
        val state = BridgeRepository.state.value
        val box = state.pairedBox ?: state.discoveredBoxes.firstOrNull() ?: run {
            if (!state.proximityOnly2m) {
                (if (state.connectionMode.allowsLan) state.lastKnownLanHost else null)?.let { host ->
                    DiscoveredBox("saved-$host", state.boxName, host, state.lastKnownLanPort, TransportChannel.LAN, state.lastKnownBleAddress)
                } ?: (if (state.connectionMode.allowsBle) state.lastKnownBleAddress else null)?.let { addr ->
                    DiscoveredBox("ble-$addr", state.boxName, addr, 0, TransportChannel.BLE, addr)
                }
            } else null
        } ?: return Result.failure(IllegalStateException("Chưa thấy Android Box"))

        val res = client?.sendHybridToBox(
            primaryBox = box,
            discoveredBoxes = state.discoveredBoxes,
            preferBle = state.preferBleOverLan,
            connectionMode = state.connectionMode,
            pin = state.pairingPin,
            senderName = Build.MODEL ?: "Phone",
            rawText = cmd,
            preferredTarget = MapProvider.AUTO,
            action = BridgeAction.BOX_SYSTEM_CMD,
            fallbackLanHost = if (state.proximityOnly2m || !state.connectionMode.allowsLan) null else state.lastKnownLanHost,
            fallbackLanPort = state.lastKnownLanPort,
            fallbackBleAddress = if (state.proximityOnly2m || !state.connectionMode.allowsBle) null else state.lastKnownBleAddress,
            onWorkingBoxResolved = { BridgeRepository.selectPairedBox(context, it) }
        ) ?: Result.failure(IllegalStateException("Chưa khởi tạo kết nối"))

        res.onSuccess {
            onBoxSeenOnline(context, box)
            BridgeRepository.setStatusBanner(it)
        }.onFailure {
            BridgeRepository.setStatusBanner("$label thất bại: ${it.message}")
        }
        return res
    }

    suspend fun sendFileUriToBox(context: Context, uri: Uri): Result<String> = withContext(Dispatchers.IO) {
        init(context)
        val state = BridgeRepository.state.value
        val lanBox = state.pairedBox?.takeIf { it.channel == TransportChannel.LAN }
            ?: state.discoveredBoxes.firstOrNull { it.channel == TransportChannel.LAN }
            ?: return@withContext Result.failure(IllegalStateException("Gửi APK/Ảnh cần kết nối chung mạng LAN/Hotspot với Box"))

        var fileName = "carbridge_file"
        var fileSize = -1L
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0) fileName = cursor.getString(nameIdx) ?: fileName
                if (sizeIdx >= 0) fileSize = cursor.getLong(sizeIdx)
            }
        }
        val mimeType = context.contentResolver.getType(uri)
            ?: if (fileName.endsWith(".apk", ignoreCase = true)) "application/vnd.android.package-archive" else "application/octet-stream"

        if (fileSize <= 0L) {
            return@withContext Result.failure(IllegalStateException("Không đọc được dung lượng tệp"))
        }

        BridgeRepository.setFileTransferProgress(0.02f, "Đang gửi $fileName...")
        val res = try {
            val stream = context.contentResolver.openInputStream(uri)
                ?: return@withContext Result.failure(IllegalStateException("Không mở được tệp đã chọn"))
            stream.use { input ->
                client?.sendFileToBox(
                    box = lanBox,
                    pin = state.pairingPin,
                    fileName = fileName,
                    mimeType = mimeType,
                    fileSize = fileSize,
                    inputStream = input,
                    onProgress = { pct ->
                        BridgeRepository.setFileTransferProgress(pct, "Đang gửi $fileName (${(pct * 100).toInt()}%)")
                    }
                ) ?: Result.failure(IllegalStateException("Chưa khởi tạo kết nối"))
            }
        } finally {
            BridgeRepository.setFileTransferProgress(null, null)
        }

        res.onSuccess { msg ->
            BridgeRepository.setStatusBanner(msg)
        }.onFailure { err ->
            BridgeRepository.setStatusBanner("Gửi tệp thất bại: ${err.message}")
        }
        res
    }

    fun enqueuePendingManual(
        context: Context,
        rawText: String,
        parsed: ParsedMapLink,
        preferredTarget: MapProvider = MapProvider.AUTO
    ) {
        init(context)
        val action = when (parsed.kind) {
            LinkKind.MEDIA -> BridgeAction.MEDIA_LINK
            LinkKind.WEB -> BridgeAction.WEB_LINK
            else -> BridgeAction.MAP
        }
        val effectiveTarget = if (preferredTarget != MapProvider.AUTO) {
            preferredTarget
        } else if (action == BridgeAction.MAP && parsed.sourceProvider != MapProvider.UNKNOWN) {
            parsed.sourceProvider
        } else {
            MapProvider.AUTO
        }
        saveQueue(PendingSendItem(rawText, parsed.resolvedUrl, parsed, effectiveTarget, action))
        probeNow()
    }

    suspend fun sendOrQueue(
        context: Context,
        primaryBox: DiscoveredBox?,
        rawText: String,
        preResolved: ParsedMapLink? = null,
        preferredTarget: MapProvider = MapProvider.AUTO,
        queueOnFailure: Boolean = true
    ): Result<String> {
        init(context)
        val media = MediaLinkHelper.extractMediaLink(rawText)
        val webUrl = if (media == null) MediaLinkHelper.extractGenericWebLink(rawText) else null
        var action = when {
            media != null -> BridgeAction.MEDIA_LINK
            webUrl != null -> BridgeAction.WEB_LINK
            else -> BridgeAction.MAP
        }
        var parsed = when {
            media != null -> MediaLinkHelper.toParsedRecord(rawText, media)
            webUrl != null -> MediaLinkHelper.toWebParsedRecord(rawText, webUrl)
            preResolved != null -> preResolved
            else -> MapLinkResolver.resolveAndParse(rawText)
        }
        // Re-classify short redirect links (g.co, bit.ly, tinyurl...) after redirect expansion
        if (action == BridgeAction.MAP &&
            parsed.sourceProvider == MapProvider.UNKNOWN &&
            parsed.primaryLat == null &&
            parsed.resolvedUrl.startsWith("http", ignoreCase = true)
        ) {
            val resolvedMedia = MediaLinkHelper.extractMediaLink(parsed.resolvedUrl)
            val resolvedWeb = if (resolvedMedia == null) {
                MediaLinkHelper.extractGenericWebLink(parsed.resolvedUrl, allowShortRedirect = true)
            } else {
                null
            }
            if (resolvedMedia != null) {
                action = BridgeAction.MEDIA_LINK
                parsed = MediaLinkHelper.toParsedRecord(rawText, resolvedMedia)
            } else if (resolvedWeb != null) {
                action = BridgeAction.WEB_LINK
                parsed = MediaLinkHelper.toWebParsedRecord(rawText, resolvedWeb)
            }
        }
        val effectiveTarget = when {
            preferredTarget != MapProvider.AUTO -> preferredTarget
            action == BridgeAction.MAP && parsed.sourceProvider != MapProvider.UNKNOWN -> parsed.sourceProvider
            else -> MapProvider.AUTO
        }
        val resolvedUrl = parsed.resolvedUrl
        val state = BridgeRepository.state.value
        val box = primaryBox ?: state.pairedBox ?: state.discoveredBoxes.firstOrNull() ?: run {
            if (!state.proximityOnly2m) {
                (if (state.connectionMode.allowsLan) state.lastKnownLanHost else null)?.let { host ->
                    DiscoveredBox("saved-$host", state.boxName, host, state.lastKnownLanPort, TransportChannel.LAN, state.lastKnownBleAddress)
                } ?: (if (state.connectionMode.allowsBle) state.lastKnownBleAddress else null)?.let { addr ->
                    DiscoveredBox("ble-$addr", state.boxName, addr, 0, TransportChannel.BLE, addr)
                }
            } else null
        }

        if (box == null) {
            if (state.connectionMode.allowsLan) {
                client?.sendActiveProbe(listOfNotNull(state.lastKnownLanHost))
            }
            return if (queueOnFailure) {
                saveQueue(PendingSendItem(rawText, resolvedUrl, parsed, effectiveTarget, action))
                Result.failure(IllegalStateException("Chưa thấy Box — đã xếp hàng Smart Queue, sẽ tự gửi ngay khi lên xe"))
            } else {
                Result.failure(IllegalStateException("Điện thoại chưa kết nối được với Android Box. Hãy kiểm tra Wi-Fi / Bluetooth trên xe."))
            }
        }

        var resolvedBox = box
        val res = client?.sendHybridToBox(
            primaryBox = box,
            discoveredBoxes = state.discoveredBoxes,
            preferBle = state.preferBleOverLan,
            connectionMode = state.connectionMode,
            pin = state.pairingPin,
            senderName = Build.MODEL ?: "Phone",
            rawText = rawText,
            resolvedUrl = resolvedUrl,
            preferredTarget = effectiveTarget,
            action = action,
            fallbackLanHost = if (state.proximityOnly2m || !state.connectionMode.allowsLan) null else state.lastKnownLanHost,
            fallbackLanPort = state.lastKnownLanPort,
            fallbackBleAddress = if (state.proximityOnly2m || !state.connectionMode.allowsBle) null else state.lastKnownBleAddress,
            onWorkingBoxResolved = { working ->
                resolvedBox = working
                BridgeRepository.selectPairedBox(context, working)
            }
        ) ?: Result.failure(IllegalStateException("Chưa khởi tạo kết nối"))

        res.onSuccess { msg ->
            onBoxSeenOnline(context, resolvedBox)
            CarBridgeNotifier.cancelSendFailedNotification(context)
            saveQueue(null)
            if (!resolvedBox.isLocalDemo) {
                val spec = if (action == BridgeAction.MAP) {
                    MapIntentLauncher.buildLaunchSpec(context, parsed, effectiveTarget)
                } else null
                BridgeRepository.recordTransfer(
                    direction = when (action) {
                        BridgeAction.MEDIA_LINK -> "GỬI MEDIA"
                        BridgeAction.WEB_LINK -> "GỬI WEB"
                        else -> "ĐÃ GỬI"
                    },
                    peerName = resolvedBox.name,
                    parsed = parsed,
                    targetProvider = spec?.effectiveProvider ?: MapProvider.UNKNOWN,
                    intentUri = spec?.intentUri ?: resolvedUrl,
                    transportUsed = resolvedBox.channel.label,
                    status = msg
                )
            }
        }.onFailure {
            if (queueOnFailure) {
                saveQueue(PendingSendItem(rawText, resolvedUrl, parsed, effectiveTarget, action))
            }
            if (state.connectionMode.allowsLan) {
                client?.sendActiveProbe(listOfNotNull(state.lastKnownLanHost))
            }
        }

        return res
    }

    private fun tryFlushPendingOutbox() {
        val pending = pendingOutbox ?: return
        if (!flushing.compareAndSet(false, true)) return
        val ctx = appContext ?: run {
            flushing.set(false)
            return
        }
        scope.launch {
            try {
                val state = BridgeRepository.state.value
                val box = state.pairedBox ?: state.discoveredBoxes.firstOrNull() ?: return@launch
                var resolvedBox = box
                val res = client?.sendHybridToBox(
                    primaryBox = box,
                    discoveredBoxes = state.discoveredBoxes,
                    preferBle = state.preferBleOverLan,
                    connectionMode = state.connectionMode,
                    pin = state.pairingPin,
                    senderName = Build.MODEL ?: "Phone",
                    rawText = pending.rawText,
                    resolvedUrl = pending.resolvedUrl,
                    preferredTarget = pending.preferredTarget,
                    action = pending.action,
                    fallbackLanHost = if (state.proximityOnly2m || !state.connectionMode.allowsLan) null else state.lastKnownLanHost,
                    fallbackLanPort = state.lastKnownLanPort,
                    fallbackBleAddress = if (state.proximityOnly2m || !state.connectionMode.allowsBle) null else state.lastKnownBleAddress,
                    onWorkingBoxResolved = { working ->
                        resolvedBox = working
                        BridgeRepository.selectPairedBox(ctx, working)
                    }
                )
                if (res?.isSuccess == true) {
                    val msg = res.getOrNull().orEmpty()
                    onBoxSeenOnline(ctx, resolvedBox)
                    CarBridgeNotifier.cancelSendFailedNotification(ctx)
                    saveQueue(null)
                    if (!resolvedBox.isLocalDemo) {
                        val spec = if (pending.action == BridgeAction.MAP) {
                            MapIntentLauncher.buildLaunchSpec(ctx, pending.parsed, pending.preferredTarget)
                        } else null
                        BridgeRepository.recordTransfer(
                            direction = when (pending.action) {
                                BridgeAction.MEDIA_LINK -> "GỬI MEDIA"
                                BridgeAction.WEB_LINK -> "GỬI WEB"
                                else -> "ĐÃ GỬI"
                            },
                            peerName = resolvedBox.name,
                            parsed = pending.parsed,
                            targetProvider = spec?.effectiveProvider ?: MapProvider.UNKNOWN,
                            intentUri = spec?.intentUri ?: pending.resolvedUrl,
                            transportUsed = resolvedBox.channel.label,
                            status = msg.ifBlank { "Smart Queue đã gửi" }
                        )
                    }
                    BridgeRepository.setStatusBanner("Smart Queue: Đã tự động gửi ${pending.parsed.title}")
                }
            } finally {
                flushing.set(false)
            }
        }
    }

    private fun startPruneLoop() {
        if (pruneJob?.isActive == true) return
        pruneJob = scope.launch {
            while (isActive) {
                delay(5000L)
                BridgeRepository.pruneStaleBoxes(maxAgeMs = 30_000L)
                client?.pruneBleCache()
                val ctx = appContext
                val state = BridgeRepository.state.value
                var stillHasOnlineBox = state.discoveredBoxes.any { !it.isLocalDemo }
                val elapsedSinceStart = System.currentTimeMillis() - discoveryStartedAtMs
                // Verify saved LAN endpoint with a sub-100ms unicast PING before declaring disconnect (prevents false Parking Pin!)
                if (!stillHasOnlineBox && state.connectionMode.allowsLan && !state.proximityOnly2m && !state.lastKnownLanHost.isNullOrBlank()) {
                    val alive = client?.probeDirectLanBox(state.lastKnownLanHost, state.lastKnownLanPort)
                    if (alive != null) {
                        BridgeRepository.upsertDiscoveredBox(alive)
                        stillHasOnlineBox = true
                    }
                }
                // Save battery: step down BLE scan to BALANCED once Box is stably online after 10s
                if (state.connectionMode.allowsBle && (state.bleEnabled || state.proximityOnly2m)) {
                    val shouldUseBalanced = stillHasOnlineBox && elapsedSinceStart >= 10_000L
                    client?.setBleBalancedMode(shouldUseBalanced)
                }
                if (!stillHasOnlineBox && activeConnectedBoxId.getAndSet(null) != null && ctx != null) {
                    lastNotifiedBoxKey = null
                    CarBridgeNotifier.cancelBoxConnectedNotification(ctx)
                    if (state.role == DeviceRole.PHONE_SENDER) {
                        val saved = saveParkingPinNow(ctx, "Tự lưu khi rời xe")
                        if (saved) {
                            BridgeRepository.setStatusBanner("Đã tự động ghi nhớ vị trí đỗ xe")
                        }
                    }
                }
                tryFlushPendingOutbox()
            }
        }
    }

    private fun registerNetworkWatcher(context: Context) {
        runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (activeConsumers > 0) {
                        if (BridgeRepository.state.value.connectionMode.allowsLan) {
                            client?.restartNsdAndProbe()
                        }
                        scope.launch { fastReconnectSavedEndpoints(context) }
                    }
                    scope.launch {
                        runCatching { AppUpdater.checkForUpdate(context, silent = true, autoShowDialog = false) }
                    }
                }

                override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                    if (activeConsumers > 0) {
                        if (BridgeRepository.state.value.connectionMode.allowsLan) {
                            client?.restartNsdAndProbe()
                        }
                        scope.launch { fastReconnectSavedEndpoints(context) }
                    }
                }
            }
            networkCallback = cb
            cm.registerNetworkCallback(req, cb)
        }
    }

    private fun registerBluetoothWatcher(context: Context) {
        runCatching {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context, intent: Intent?) {
                    if (intent?.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
                    val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                    if (state == BluetoothAdapter.STATE_ON) {
                        if (activeConsumers > 0 && BridgeRepository.state.value.bleEnabled) {
                            client?.refreshBleScan(true)
                        }
                        BoxReceiverService.refreshBle(ctx)
                    } else if (state == BluetoothAdapter.STATE_OFF) {
                        client?.refreshBleScan(false)
                        BridgeRepository.setBleAdvertising(false)
                    }
                }
            }
            btReceiver = receiver
            ContextCompat.registerReceiver(
                context,
                receiver,
                IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
                ContextCompat.RECEIVER_EXPORTED
            )
        }
    }
}
