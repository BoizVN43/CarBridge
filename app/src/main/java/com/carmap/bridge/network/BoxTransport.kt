package com.carmap.bridge.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.util.Log
import com.carmap.bridge.model.BridgeAction
import com.carmap.bridge.model.ConnectionMode
import com.carmap.bridge.model.DiscoveredBox
import com.carmap.bridge.model.MapProvider
import com.carmap.bridge.model.TransportChannel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

object BoxNetworkConstants {
    const val TCP_PORT = 48291
    const val UDP_DISCOVERY_PORT = 48292
    const val UDP_PROBE_PORT = 48293
    const val NSD_SERVICE_TYPE = "_carmap._tcp."
    const val TAG = "CarBridgeNet"
}

data class IncomingMapPacket(
    val pin: String,
    val senderName: String,
    val rawText: String,
    val resolvedUrl: String = "",
    val preferredTarget: MapProvider = MapProvider.AUTO,
    val action: BridgeAction = BridgeAction.MAP
)

internal object LanBroadcastHelper {
    fun localIpv4Address(): String? {
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            var fallback: String? = null
            for (intf in interfaces) {
                if (!intf.isUp || intf.isLoopback) continue
                for (addr in intf.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("172.")) {
                            return ip
                        }
                        if (fallback == null) fallback = ip
                    }
                }
            }
            fallback
        }.getOrNull()
    }
    fun broadcastAddresses(): List<InetAddress> {
        val result = linkedSetOf<InetAddress>()
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            for (intf in interfaces) {
                if (!intf.isUp || intf.isLoopback) continue
                for (ifAddr in intf.interfaceAddresses) {
                    val addr = ifAddr.address
                    if (addr is Inet4Address) {
                        ifAddr.broadcast?.let { result.add(it) }
                    }
                }
            }
        }
        runCatching { result.add(InetAddress.getByName("255.255.255.255")) }
        return result.toList()
    }

    fun subnetGatewayCandidates(): List<String> {
        val out = linkedSetOf<String>()
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            for (intf in interfaces) {
                if (!intf.isUp || intf.isLoopback) continue
                for (addr in intf.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        val parts = ip.split('.')
                        if (parts.size == 4) {
                            val gw = "${parts[0]}.${parts[1]}.${parts[2]}.1"
                            if (gw != ip) out.add(gw)
                        }
                    }
                }
            }
        }
        return out.toList()
    }

    fun isLocalDeviceIp(ip: String): Boolean {
        if (ip == "127.0.0.1") return true
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return false
            for (intf in interfaces) {
                for (addr in intf.inetAddresses) {
                    if (addr.hostAddress == ip) return true
                }
            }
            false
        }.getOrDefault(false)
    }
}

class BoxServerTransport(
    private val context: Context,
    private val scope: CoroutineScope,
    private val boxIdProvider: () -> String,
    private val boxNameProvider: () -> String,
    private val onPacketReceived: suspend (IncomingMapPacket, String) -> Pair<Boolean, String>,
    private val onFilePinCheck: (pin: String) -> Boolean = { true },
    private val onFileReceived: suspend (fileName: String, mimeType: String, file: File, pin: String, remoteIp: String) -> Pair<Boolean, String> = { _, _, _, _, _ -> false to "Chưa hỗ trợ nhận tệp" }
) {
    private val transportLock = Any()
    private val pinFailures = ConcurrentHashMap<String, Pair<Int, Long>>()
    private var serverSocket: ServerSocket? = null
    private var udpBeaconSocket: DatagramSocket? = null
    private var udpProbeSocket: DatagramSocket? = null
    private var serverJob: Job? = null
    private var beaconJob: Job? = null
    private var probeJob: Job? = null
    private var nsdManager: NsdManager? = null
    private var regListener: NsdManager.RegistrationListener? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private val fileTransferSemaphore = Semaphore(2)

    fun start() {
        synchronized(transportLock) {
            if (serverJob?.isActive == true) return
            scope.launch(Dispatchers.IO) {
                acquireMulticastLock()
                registerNsd()
            }

            // TCP Accept loop with automatic recovery if network interface resets
            serverJob = scope.launch(Dispatchers.IO) {
                while (isActive) {
                    runCatching {
                        val ss = ServerSocket().apply {
                            reuseAddress = true
                            bind(InetSocketAddress(BoxNetworkConstants.TCP_PORT))
                        }
                        serverSocket = ss
                        while (isActive && !ss.isClosed) {
                            val client = ss.accept()
                            launch {
                                runCatching { handleClient(client) }
                                    .onFailure { Log.w(BoxNetworkConstants.TAG, "Client handler error: ${it.message}") }
                            }
                        }
                    }.onFailure {
                        if (isActive) {
                            Log.w(BoxNetworkConstants.TAG, "TCP server restarting: ${it.message}")
                        }
                    }
                    runCatching { serverSocket?.close() }
                    serverSocket = null
                    if (isActive) delay(1500L)
                }
            }

            // Periodic UDP Beacon across all active subnet broadcasts + 255.255.255.255
            beaconJob = scope.launch(Dispatchers.IO) {
                while (isActive) {
                    runCatching {
                        val ds = DatagramSocket().apply { broadcast = true }
                        udpBeaconSocket = ds
                        while (isActive && !ds.isClosed) {
                            sendBeacon(ds, null)
                            delay(2000L)
                        }
                    }.onFailure {
                        Log.w(BoxNetworkConstants.TAG, "UDP beacon restarting: ${it.message}")
                    }
                    runCatching { udpBeaconSocket?.close() }
                    udpBeaconSocket = null
                    if (isActive) delay(1500L)
                }
            }

            // Active Probe Responder: instant <20ms reply when phone sends CARMAP_PROBE
            probeJob = scope.launch(Dispatchers.IO) {
                while (isActive) {
                    runCatching {
                        val ds = DatagramSocket(null).apply {
                            reuseAddress = true
                            broadcast = true
                            bind(InetSocketAddress(BoxNetworkConstants.UDP_PROBE_PORT))
                        }
                        udpProbeSocket = ds
                        val buf = ByteArray(512)
                        while (isActive && !ds.isClosed) {
                            val dp = DatagramPacket(buf, buf.size)
                            ds.receive(dp)
                            val msg = String(dp.data, 0, dp.length, Charsets.UTF_8)
                            if (msg.contains("CARMAP_PROBE")) {
                                val senderIp = dp.address
                                if (senderIp != null) {
                                    sendBeacon(ds, senderIp)
                                }
                            }
                        }
                    }.onFailure {
                        if (isActive) {
                            Log.w(BoxNetworkConstants.TAG, "UDP probe listener restarting: ${it.message}")
                        }
                    }
                    runCatching { udpProbeSocket?.close() }
                    udpProbeSocket = null
                    if (isActive) delay(1500L)
                }
            }
        }
    }

    fun sendImmediateBeaconBurst(reRegisterNsd: Boolean = true) {
        scope.launch(Dispatchers.IO) {
            runCatching {
                val ds = udpBeaconSocket ?: DatagramSocket().apply { broadcast = true }
                sendBeacon(ds, null)
                if (ds !== udpBeaconSocket) ds.close()
            }
            if (reRegisterNsd) {
                reRegisterNsd()
            }
        }
    }

    private fun sendBeacon(socket: DatagramSocket, unicastTarget: InetAddress?) {
        val payload = JSONObject().apply {
            put("type", "CARMAP_BOX_BEACON")
            put("id", boxIdProvider())
            put("name", boxNameProvider())
            put("port", BoxNetworkConstants.TCP_PORT)
        }.toString().toByteArray(Charsets.UTF_8)

        if (unicastTarget != null) {
            runCatching {
                socket.send(DatagramPacket(payload, payload.size, unicastTarget, BoxNetworkConstants.UDP_DISCOVERY_PORT))
            }
            return
        }

        for (target in LanBroadcastHelper.broadcastAddresses()) {
            runCatching {
                socket.send(DatagramPacket(payload, payload.size, target, BoxNetworkConstants.UDP_DISCOVERY_PORT))
            }
        }
    }

    private suspend fun handleClient(socket: Socket) {
        socket.use { s ->
            s.tcpNoDelay = true
            s.soTimeout = 35_000
            val rawIn = BufferedInputStream(s.getInputStream(), 32 * 1024)
            val writer = BufferedWriter(OutputStreamWriter(s.getOutputStream(), Charsets.UTF_8))
            val line = readHeaderLine(rawIn) ?: return
            val json = JSONObject(line)
            val msgType = json.optString("type")
            if (msgType == "PING") {
                val pong = JSONObject().apply {
                    put("ok", true)
                    put("id", boxIdProvider())
                    put("boxName", boxNameProvider())
                }.toString()
                writer.write(pong)
                writer.newLine()
                writer.flush()
                return
            }

            if (msgType == "FILE_TRANSFER") {
                val pin = json.optString("pin", "")
                val rawName = json.optString("fileName", "carbridge_file.bin")
                val safeName = File(rawName).name
                    .replace(Regex("[^A-Za-z0-9._-]"), "_")
                    .trimStart('.')
                    .ifBlank { "file.bin" }
                val mimeType = json.optString("mimeType", "application/octet-stream")
                val fileSize = json.optLong("fileSize", -1L)
                val remoteIp = s.inetAddress?.hostAddress ?: "LAN"

                val blockedSecs = isPinBlocked(remoteIp)
                if (blockedSecs > 0L) {
                    val err = JSONObject().apply {
                        put("ok", false)
                        put("message", "Nhập sai PIN quá 5 lần, thử lại sau ${blockedSecs}s")
                    }.toString()
                    writer.write(err)
                    writer.newLine()
                    writer.flush()
                    return
                }

                if (!onFilePinCheck(pin)) {
                    recordPinFailure(remoteIp)
                    val err = JSONObject().apply {
                        put("ok", false)
                        put("message", "Sai mã PIN ghép nối")
                    }.toString()
                    writer.write(err)
                    writer.newLine()
                    writer.flush()
                    return
                }
                clearPinFailures(remoteIp)

                if (fileSize <= 0L || fileSize > 180L * 1024L * 1024L) {
                    val err = JSONObject().apply {
                        put("ok", false)
                        put("message", "Dung lượng tệp không hợp lệ (tối đa 180MB)")
                    }.toString()
                    writer.write(err)
                    writer.newLine()
                    writer.flush()
                    return
                }

                if (!fileTransferSemaphore.tryAcquire()) {
                    val err = JSONObject().apply {
                        put("ok", false)
                        put("message", "Box đang nhận tệp khác, vui lòng thử lại sau vài giây")
                    }.toString()
                    writer.write(err)
                    writer.newLine()
                    writer.flush()
                    return
                }

                try {
                    val dir = File(context.cacheDir, "received_files").apply { mkdirs() }
                    val outFile = File(dir, "${System.currentTimeMillis()}_$safeName")
                    var remaining = fileSize
                    val buf = ByteArray(32 * 1024)
                    outFile.outputStream().buffered(32 * 1024).use { out ->
                        while (remaining > 0L) {
                            val toRead = minOf(buf.size.toLong(), remaining).toInt()
                            val n = rawIn.read(buf, 0, toRead)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            remaining -= n
                        }
                        out.flush()
                    }
                    val (ok, message) = if (remaining == 0L) {
                        onFileReceived(safeName, mimeType, outFile, pin, remoteIp)
                    } else {
                        outFile.delete()
                        false to "Truyền tệp bị gián đoạn giữa chừng"
                    }
                    val resp = JSONObject().apply {
                        put("ok", ok)
                        put("boxName", boxNameProvider())
                        put("message", message)
                    }.toString()
                    writer.write(resp)
                    writer.newLine()
                    writer.flush()
                } finally {
                    fileTransferSemaphore.release()
                }
                return
            }

            val packet = IncomingMapPacket(
                pin = json.optString("pin", ""),
                senderName = json.optString("senderName", "Điện thoại"),
                rawText = json.optString("rawText", ""),
                resolvedUrl = json.optString("resolvedUrl", ""),
                preferredTarget = runCatching {
                    MapProvider.valueOf(json.optString("preferredTarget", MapProvider.AUTO.name))
                }.getOrDefault(MapProvider.AUTO),
                action = runCatching {
                    BridgeAction.valueOf(json.optString("action", BridgeAction.MAP.name))
                }.getOrDefault(BridgeAction.MAP)
            )
            val remoteIp = s.inetAddress?.hostAddress ?: "LAN"
            val (ok, message) = if (packet.action != BridgeAction.PING && isPinBlocked(remoteIp) > 0L) {
                val secs = isPinBlocked(remoteIp)
                false to "Nhập sai PIN quá 5 lần, thử lại sau ${secs}s"
            } else {
                val res = onPacketReceived(packet, remoteIp)
                if (packet.action != BridgeAction.PING) {
                    if (res.first) {
                        clearPinFailures(remoteIp)
                    } else if (res.second.contains("Sai mã PIN", ignoreCase = true)) {
                        recordPinFailure(remoteIp)
                    }
                }
                res
            }
            val resp = JSONObject().apply {
                put("ok", ok)
                put("boxName", boxNameProvider())
                put("message", message)
            }.toString()
            writer.write(resp)
            writer.newLine()
            writer.flush()
        }
    }

    private fun isPinBlocked(remoteIp: String): Long {
        val now = System.currentTimeMillis()
        val entry = pinFailures[remoteIp] ?: return 0L
        if (entry.first >= 5 && entry.second > now) {
            return ((entry.second - now) / 1000L).coerceAtLeast(1L)
        }
        if (entry.second in 1L..now) {
            pinFailures.remove(remoteIp)
        }
        return 0L
    }

    private fun recordPinFailure(remoteIp: String) {
        val now = System.currentTimeMillis()
        pinFailures.compute(remoteIp) { _, prev ->
            val prevCount = if (prev != null && (prev.second == 0L || prev.second > now)) prev.first else 0
            val nextCount = prevCount + 1
            val lockUntil = if (nextCount >= 5) now + 60_000L else 0L
            nextCount to lockUntil
        }
    }

    private fun clearPinFailures(remoteIp: String) {
        pinFailures.remove(remoteIp)
    }

    private fun readHeaderLine(input: InputStream): String? {
        val baos = ByteArrayOutputStream(256)
        while (baos.size() < 65_536) {
            val b = input.read()
            if (b == -1) return if (baos.size() == 0) null else baos.toString("UTF-8")
            if (b == '\n'.code) break
            if (b != '\r'.code) baos.write(b)
        }
        return baos.toString("UTF-8")
    }

    private fun reRegisterNsd() {
        runCatching { regListener?.let { nsdManager?.unregisterService(it) } }
        regListener = null
        registerNsd()
    }

    private fun registerNsd() {
        runCatching {
            val mgr = context.getSystemService(Context.NSD_SERVICE) as NsdManager
            nsdManager = mgr
            val info = NsdServiceInfo().apply {
                serviceName = boxNameProvider()
                serviceType = BoxNetworkConstants.NSD_SERVICE_TYPE
                port = BoxNetworkConstants.TCP_PORT
                setAttribute("id", boxIdProvider())
            }
            val listener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(serviceInfo: NsdServiceInfo) = Unit
                override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
                override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) = Unit
                override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
            }
            regListener = listener
            mgr.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        }
    }

    fun stop() {
        synchronized(transportLock) {
            serverJob?.cancel()
            beaconJob?.cancel()
            probeJob?.cancel()
            serverJob = null
            beaconJob = null
            probeJob = null
            val ss = serverSocket
            val bs = udpBeaconSocket
            val ps = udpProbeSocket
            val reg = regListener
            val mgr = nsdManager
            val lock = multicastLock
            serverSocket = null
            udpBeaconSocket = null
            udpProbeSocket = null
            regListener = null
            multicastLock = null
            runCatching { ss?.close() }
            runCatching { bs?.close() }
            runCatching { ps?.close() }
            runCatching { reg?.let { mgr?.unregisterService(it) } }
            runCatching { if (lock?.isHeld == true) lock.release() }
        }
    }

    private fun acquireMulticastLock() {
        runCatching {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val lock = multicastLock ?: wm?.createMulticastLock("CarBridgeBoxMulticast")?.apply {
                setReferenceCounted(false)
            }
            multicastLock = lock
            if (lock != null && !lock.isHeld) lock.acquire()
        }
    }

    companion object {
        fun cleanupOldReceivedFiles(context: Context, maxAgeMs: Long = 24L * 3600_000L) {
            if (!com.carmap.bridge.data.AppPreferences.isUserUnlocked(context)) return
            runCatching {
                val dir = File(context.cacheDir, "received_files")
                if (!dir.exists()) return
                val now = System.currentTimeMillis()
                dir.listFiles()?.forEach { file ->
                    if (now - file.lastModified() > maxAgeMs) {
                        file.delete()
                    }
                }
            }
        }
    }
}

class PhoneDiscoveryAndClient(
    private val context: Context,
    private val scope: CoroutineScope,
    private val selfInstanceIdProvider: () -> String = { "" },
    private val proximityOnly2mProvider: () -> Boolean = { false },
    private val onBoxFound: (DiscoveredBox) -> Unit,
    private val onBleScanStateChanged: (Boolean) -> Unit = {}
) {
    private val discoveryLock = Any()
    private val discoveryActive = AtomicBoolean(false)
    private val discoveryGeneration = AtomicLong(0L)
    private var udpListenJob: Job? = null
    private var udpSocket: DatagramSocket? = null
    private var nsdManager: NsdManager? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private val nsdQueue = ConcurrentLinkedQueue<NsdServiceInfo>()
    private val nsdResolving = AtomicBoolean(false)
    private val bleClient = BlePhoneClient(
        context = context,
        onBoxFound = onBoxFound,
        onScanStateChanged = onBleScanStateChanged,
        proximityOnly2mProvider = proximityOnly2mProvider
    )

    fun hasRecentNearbyBleSighting(maxAgeMs: Long = 12_000L): Boolean =
        bleClient.hasRecentNearbyBleSighting(maxAgeMs)

    fun nearestBleDistanceMeters(maxAgeMs: Long = 12_000L): Float? =
        bleClient.nearestBleDistanceMeters(maxAgeMs)

    fun setBleBalancedMode(balanced: Boolean) {
        scope.launch(Dispatchers.IO) {
            bleClient.setBatterySavingScanMode(balanced)
        }
    }

    fun pruneBleCache(maxAgeMs: Long = 120_000L) {
        bleClient.pruneStaleCache(maxAgeMs)
    }

    fun startDiscovery(enableLan: Boolean = true, enableBle: Boolean = true) {
        discoveryActive.set(true)
        val gen = discoveryGeneration.incrementAndGet()
        scope.launch(Dispatchers.IO) {
            if (!discoveryActive.get() || discoveryGeneration.get() != gen) return@launch
            if (enableBle) {
                bleClient.startScan(balancedMode = false)
            } else {
                bleClient.stopScan()
            }
            if (!discoveryActive.get() || discoveryGeneration.get() != gen) return@launch
            if (enableLan) {
                acquireMulticastLock()
                startNsdDiscovery()
                sendActiveProbe()
            } else {
                stopLanDiscoveryOnly()
            }
        }
        if (enableLan) {
            synchronized(discoveryLock) {
                if (udpListenJob?.isActive == true) return
                udpListenJob = scope.launch(Dispatchers.IO) {
                    while (isActive && discoveryActive.get()) {
                        runCatching {
                            val ds = DatagramSocket(null).apply {
                                reuseAddress = true
                                broadcast = true
                                bind(InetSocketAddress(BoxNetworkConstants.UDP_DISCOVERY_PORT))
                            }
                            synchronized(discoveryLock) {
                                if (!discoveryActive.get()) {
                                    runCatching { ds.close() }
                                    return@launch
                                }
                                udpSocket = ds
                            }
                            val buf = ByteArray(1024)
                            while (isActive && !ds.isClosed && discoveryActive.get()) {
                                val dp = DatagramPacket(buf, buf.size)
                                ds.receive(dp)
                                val msg = String(dp.data, 0, dp.length, Charsets.UTF_8)
                                val json = runCatching { JSONObject(msg) }.getOrNull() ?: continue
                                if (json.optString("type") == "CARMAP_BOX_BEACON") {
                                    val host = dp.address?.hostAddress ?: continue
                                    val boxId = json.optString("id", host)
                                    if (boxId == selfInstanceIdProvider() || LanBroadcastHelper.isLocalDeviceIp(host)) continue
                                    onBoxFound(
                                        DiscoveredBox(
                                            id = boxId,
                                            name = json.optString("name", "Android Box"),
                                            host = host,
                                            port = json.optInt("port", BoxNetworkConstants.TCP_PORT),
                                            isLocalDemo = host == "127.0.0.1"
                                        )
                                    )
                                }
                            }
                        }.onFailure {
                            if (isActive && discoveryActive.get()) {
                                Log.w(BoxNetworkConstants.TAG, "UDP discovery restarting: ${it.message}")
                            }
                        }
                        synchronized(discoveryLock) {
                            runCatching { udpSocket?.close() }
                            udpSocket = null
                        }
                        if (isActive && discoveryActive.get()) delay(1500L)
                    }
                }
            }
        } else {
            stopLanDiscoveryOnly()
        }
    }

    private fun stopLanDiscoveryOnly() {
        val us: DatagramSocket?
        val dl: NsdManager.DiscoveryListener?
        val mgr: NsdManager?
        val lock: WifiManager.MulticastLock?
        synchronized(discoveryLock) {
            udpListenJob?.cancel()
            udpListenJob = null
            us = udpSocket
            dl = discoveryListener
            mgr = nsdManager
            lock = multicastLock
            udpSocket = null
            discoveryListener = null
            multicastLock = null
        }
        runCatching { us?.close() }
        runCatching { dl?.let { mgr?.stopServiceDiscovery(it) } }
        runCatching { if (lock?.isHeld == true) lock.release() }
    }

    fun sendActiveProbe(extraUnicastHosts: List<String> = emptyList()) {
        scope.launch(Dispatchers.IO) {
            val probeBytes = """{"type":"CARMAP_PROBE"}""".toByteArray(Charsets.UTF_8)
            runCatching {
                DatagramSocket().use { ds ->
                    ds.broadcast = true
                    for (target in LanBroadcastHelper.broadcastAddresses()) {
                        runCatching {
                            ds.send(DatagramPacket(probeBytes, probeBytes.size, target, BoxNetworkConstants.UDP_PROBE_PORT))
                        }
                    }
                    val unicastHosts = (extraUnicastHosts + LanBroadcastHelper.subnetGatewayCandidates())
                        .map { it.trim() }
                        .filter { it.isNotBlank() && it != "127.0.0.1" }
                        .distinct()
                    for (host in unicastHosts) {
                        runCatching {
                            val addr = InetAddress.getByName(host)
                            ds.send(DatagramPacket(probeBytes, probeBytes.size, addr, BoxNetworkConstants.UDP_PROBE_PORT))
                        }
                    }
                }
            }
        }
    }

    suspend fun probeDirectLanBox(
        host: String,
        port: Int = BoxNetworkConstants.TCP_PORT
    ): DiscoveredBox? = withContext(Dispatchers.IO) {
        val cleanHost = host.trim()
        if (cleanHost.isBlank() || (cleanHost != "127.0.0.1" && LanBroadcastHelper.isLocalDeviceIp(cleanHost))) {
            return@withContext null
        }
        runCatching {
            Socket().use { socket ->
                socket.tcpNoDelay = true
                socket.connect(InetSocketAddress(cleanHost, port), 900)
                socket.soTimeout = 1200
                val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))
                val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
                writer.write("""{"type":"PING"}""")
                writer.newLine()
                writer.flush()
                val respStr = reader.readLine() ?: return@withContext null
                val resp = JSONObject(respStr)
                if (!resp.optBoolean("ok", false)) return@withContext null
                val boxId = resp.optString("id", "").takeIf { it.isNotBlank() } ?: "direct-$cleanHost"
                if (boxId == selfInstanceIdProvider()) return@withContext null
                val boxName = resp.optString("boxName", "Android Box ($cleanHost)").ifBlank { "Android Box" }
                DiscoveredBox(
                    id = boxId,
                    name = boxName,
                    host = cleanHost,
                    port = port,
                    channel = TransportChannel.LAN,
                    isLocalDemo = cleanHost == "127.0.0.1"
                )
            }
        }.getOrNull()
    }

    fun restartNsdAndProbe() {
        scope.launch(Dispatchers.IO) {
            runCatching { discoveryListener?.let { nsdManager?.stopServiceDiscovery(it) } }
            discoveryListener = null
            startNsdDiscovery()
            sendActiveProbe()
        }
    }

    private fun startNsdDiscovery() {
        if (discoveryListener != null) return
        runCatching {
            val mgr = context.getSystemService(Context.NSD_SERVICE) as NsdManager
            nsdManager = mgr
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) = Unit
                override fun onServiceFound(service: NsdServiceInfo) {
                    if (!service.serviceType.contains("_carmap")) return
                    nsdQueue.add(service)
                    resolveNextNsd(mgr)
                }
                override fun onServiceLost(service: NsdServiceInfo) = Unit
                override fun onDiscoveryStopped(serviceType: String) = Unit
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                    discoveryListener = null
                }
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            }
            discoveryListener = listener
            mgr.discoverServices(BoxNetworkConstants.NSD_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        }
    }

    private fun resolveNextNsd(mgr: NsdManager) {
        if (!nsdResolving.compareAndSet(false, true)) return
        val next = nsdQueue.poll()
        if (next == null) {
            nsdResolving.set(false)
            return
        }
        @Suppress("DEPRECATION")
        runCatching {
            mgr.resolveService(next, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    nsdResolving.set(false)
                    resolveNextNsd(mgr)
                }

                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    @Suppress("DEPRECATION")
                    val hostAddr = serviceInfo.host
                    // Only accept IPv4 addresses; IPv6 link-local (fe80::) creates duplicate ghost devices
                    val host = if (hostAddr is Inet4Address) hostAddr.hostAddress else null
                    val attrId = serviceInfo.attributes?.get("id")?.toString(Charsets.UTF_8)
                    val resolvedId = attrId ?: "nsd-${serviceInfo.serviceName}"
                    if (!host.isNullOrBlank() && resolvedId != selfInstanceIdProvider() && !LanBroadcastHelper.isLocalDeviceIp(host)) {
                        onBoxFound(
                            DiscoveredBox(
                                id = resolvedId,
                                name = serviceInfo.serviceName,
                                host = host,
                                port = serviceInfo.port
                            )
                        )
                    }
                    nsdResolving.set(false)
                    resolveNextNsd(mgr)
                }
            })
        }.onFailure {
            nsdResolving.set(false)
            resolveNextNsd(mgr)
        }
    }

    fun refreshBleScan(enableBle: Boolean) {
        scope.launch(Dispatchers.IO) {
            if (enableBle) bleClient.startScan() else bleClient.stopScan()
        }
    }

    fun stopDiscovery() {
        discoveryActive.set(false)
        val stopGen = discoveryGeneration.incrementAndGet()
        val us: DatagramSocket?
        val dl: NsdManager.DiscoveryListener?
        val mgr: NsdManager?
        val lock: WifiManager.MulticastLock?
        synchronized(discoveryLock) {
            udpListenJob?.cancel()
            udpListenJob = null
            us = udpSocket
            dl = discoveryListener
            mgr = nsdManager
            lock = multicastLock
            udpSocket = null
            discoveryListener = null
            multicastLock = null
        }
        scope.launch(Dispatchers.IO) {
            if (discoveryGeneration.get() == stopGen) {
                runCatching { bleClient.stopScan() }
            }
            runCatching { us?.close() }
            runCatching { dl?.let { mgr?.stopServiceDiscovery(it) } }
            runCatching { if (lock?.isHeld == true) lock.release() }
        }
    }

    suspend fun pingBox(
        box: DiscoveredBox,
        onDiscoveredLanIpFromBle: (String) -> Unit = {}
    ): Result<Pair<String, Long>> = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        if (box.channel == TransportChannel.BLE && !box.bleAddress.isNullOrBlank()) {
            val res = bleClient.sendToBox(
                bleAddress = box.bleAddress,
                pin = "",
                senderName = "Ping",
                rawText = "PING",
                resolvedUrl = "",
                preferredTarget = MapProvider.AUTO,
                action = BridgeAction.PING
            )
            val rtt = (System.currentTimeMillis() - start).coerceAtLeast(1L)
            res.onSuccess { pongMsg ->
                val lanIp = pongMsg.substringAfter("PONG|", "").trim()
                if (lanIp.isNotBlank() && lanIp != "127.0.0.1") {
                    onDiscoveredLanIpFromBle(lanIp)
                }
            }
            return@withContext res.map { "BLE" to rtt }
        }
        runCatching {
            Socket().use { socket ->
                socket.tcpNoDelay = true
                socket.connect(InetSocketAddress(box.host, box.port), 1500)
                socket.soTimeout = 2000
                val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))
                val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
                writer.write("""{"type":"PING"}""")
                writer.newLine()
                writer.flush()
                val respStr = reader.readLine() ?: throw IllegalStateException("Box không phản hồi")
                val resp = JSONObject(respStr)
                if (!resp.optBoolean("ok", false)) throw IllegalStateException("Ping thất bại")
                val rtt = (System.currentTimeMillis() - start).coerceAtLeast(1L)
                "LAN" to rtt
            }
        }
    }

    private class BoxRejectedException(message: String) : IllegalStateException(message)

    suspend fun sendHybridToBox(
        primaryBox: DiscoveredBox,
        discoveredBoxes: List<DiscoveredBox>,
        preferBle: Boolean,
        connectionMode: ConnectionMode = ConnectionMode.AUTO,
        pin: String,
        senderName: String,
        rawText: String,
        resolvedUrl: String = "",
        preferredTarget: MapProvider,
        action: BridgeAction = BridgeAction.MAP,
        fallbackLanHost: String? = null,
        fallbackLanPort: Int = BoxNetworkConstants.TCP_PORT,
        fallbackBleAddress: String? = null,
        onWorkingBoxResolved: (DiscoveredBox) -> Unit = {}
    ): Result<String> {
        // Build ordered candidate list: handle DHCP IP change by matching box.id + remembered dual endpoints!
        val matchingLanById = discoveredBoxes.firstOrNull {
            it.channel == TransportChannel.LAN && it.id == primaryBox.id && it.host != primaryBox.host
        }
        val rememberedLan = fallbackLanHost?.takeIf { it.isNotBlank() && it != "127.0.0.1" }?.let { host ->
            DiscoveredBox(
                id = primaryBox.id,
                name = primaryBox.name,
                host = host,
                port = fallbackLanPort,
                channel = TransportChannel.LAN,
                bleAddress = fallbackBleAddress
            )
        }
        val bleCandidate = if (primaryBox.channel == TransportChannel.BLE && !primaryBox.bleAddress.isNullOrBlank()) {
            primaryBox
        } else {
            discoveredBoxes.firstOrNull { it.channel == TransportChannel.BLE && !it.bleAddress.isNullOrBlank() }
                ?: fallbackBleAddress?.takeIf { it.isNotBlank() }?.let { addr ->
                    DiscoveredBox(
                        id = "ble-$addr",
                        name = "${primaryBox.name} (BLE)",
                        host = addr,
                        port = 0,
                        channel = TransportChannel.BLE,
                        bleAddress = addr
                    )
                }
        }

        val rawCandidates = buildList {
            if ((preferBle || connectionMode == ConnectionMode.BLE_ONLY) && bleCandidate?.bleAddress != null) {
                add(bleCandidate)
            }
            add(primaryBox)
            if (matchingLanById != null) add(matchingLanById)
            if (rememberedLan != null) add(rememberedLan)
            if (bleCandidate != null && bleCandidate !in this) add(bleCandidate)
        }.distinctBy { "${it.channel}:${it.host}:${it.port}" }

        val orderedCandidates = when (connectionMode) {
            ConnectionMode.LAN_ONLY -> rawCandidates.filter { it.channel == TransportChannel.LAN }
            ConnectionMode.BLE_ONLY -> rawCandidates.filter {
                it.channel == TransportChannel.BLE && !it.bleAddress.isNullOrBlank()
            }
            ConnectionMode.AUTO -> rawCandidates
        }
        if (orderedCandidates.isEmpty()) {
            val missingMsg = when (connectionMode) {
                ConnectionMode.LAN_ONLY -> "Đang chọn chế độ Chỉ Wi-Fi / LAN nhưng chưa có địa chỉ LAN của Box"
                ConnectionMode.BLE_ONLY -> "Đang chọn chế độ Chỉ Bluetooth LE nhưng chưa thấy thiết bị BLE của Box"
                ConnectionMode.AUTO -> "Không thể kết nối tới Box"
            }
            return Result.failure(IllegalStateException(missingMsg))
        }

        var lastError: Throwable? = null
        for (candidate in orderedCandidates) {
            val res = if (candidate.channel == TransportChannel.BLE && !candidate.bleAddress.isNullOrBlank()) {
                bleClient.sendToBox(candidate.bleAddress, pin, senderName, rawText, resolvedUrl, preferredTarget, action)
            } else {
                sendToBoxWithRetry(candidate, pin, senderName, rawText, resolvedUrl, preferredTarget, action)
            }
            if (res.isSuccess) {
                if (candidate.host != primaryBox.host || candidate.channel != primaryBox.channel) {
                    onWorkingBoxResolved(candidate)
                }
                return res
            }
            val err = res.exceptionOrNull()
            lastError = err
            val msg = err?.message.orEmpty()
            if (err is BoxRejectedException ||
                msg.contains("Sai mã PIN", ignoreCase = true) ||
                msg.contains("Chế độ Root", ignoreCase = true)
            ) {
                return res
            }
        }
        return Result.failure(lastError ?: IllegalStateException("Không thể kết nối tới Box"))
    }

    private suspend fun sendToBoxWithRetry(
        box: DiscoveredBox,
        pin: String,
        senderName: String,
        rawText: String,
        resolvedUrl: String,
        preferredTarget: MapProvider,
        action: BridgeAction
    ): Result<String> {
        val first = sendToBox(box, pin, senderName, rawText, resolvedUrl, preferredTarget, action)
        if (first.isSuccess || first.exceptionOrNull() is BoxRejectedException) return first
        delay(180L)
        return sendToBox(box, pin, senderName, rawText, resolvedUrl, preferredTarget, action)
    }

    suspend fun sendToBox(
        box: DiscoveredBox,
        pin: String,
        senderName: String,
        rawText: String,
        resolvedUrl: String = "",
        preferredTarget: MapProvider,
        action: BridgeAction = BridgeAction.MAP
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            Socket().use { socket ->
                socket.tcpNoDelay = true
                socket.connect(InetSocketAddress(box.host, box.port), 1500)
                socket.soTimeout = 3500
                val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))
                val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
                val payload = JSONObject().apply {
                    put("pin", pin)
                    put("senderName", senderName)
                    put("rawText", rawText)
                    if (resolvedUrl.isNotBlank()) put("resolvedUrl", resolvedUrl)
                    put("preferredTarget", preferredTarget.name)
                    put("action", action.name)
                }.toString()
                writer.write(payload)
                writer.newLine()
                writer.flush()
                val respStr = reader.readLine() ?: throw IllegalStateException("Box không phản hồi")
                val resp = JSONObject(respStr)
                if (!resp.optBoolean("ok", false)) {
                    throw BoxRejectedException(resp.optString("message", "Box từ chối gói tin"))
                }
                resp.optString("message", "Đã gửi tới ${box.name}")
            }
        }
    }

    suspend fun sendFileToBox(
        box: DiscoveredBox,
        pin: String,
        fileName: String,
        mimeType: String,
        fileSize: Long,
        inputStream: InputStream,
        onProgress: (Float) -> Unit
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            Socket().use { socket ->
                socket.tcpNoDelay = true
                socket.connect(InetSocketAddress(box.host, box.port), 2500)
                socket.soTimeout = 60_000
                val out = BufferedOutputStream(socket.getOutputStream(), 32 * 1024)
                val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))

                val header = (JSONObject().apply {
                    put("type", "FILE_TRANSFER")
                    put("pin", pin)
                    put("fileName", fileName)
                    put("mimeType", mimeType)
                    put("fileSize", fileSize)
                }.toString() + "\n").toByteArray(Charsets.UTF_8)
                out.write(header)

                val buf = ByteArray(32 * 1024)
                var sent = 0L
                var lastEmit = 0L
                while (true) {
                    val n = inputStream.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    sent += n
                    val now = System.currentTimeMillis()
                    if (now - lastEmit >= 100L || sent >= fileSize) {
                        lastEmit = now
                        onProgress(if (fileSize > 0L) (sent.toFloat() / fileSize.toFloat()).coerceIn(0f, 1f) else 0.5f)
                    }
                }
                out.flush()

                val respStr = reader.readLine() ?: throw IllegalStateException("Box không phản hồi sau khi nhận tệp")
                val resp = JSONObject(respStr)
                if (!resp.optBoolean("ok", false)) {
                    throw IllegalStateException(resp.optString("message", "Box từ chối tệp"))
                }
                resp.optString("message", "Đã gửi tệp $fileName sang Box")
            }
        }
    }

    private fun acquireMulticastLock() {
        runCatching {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val lock = multicastLock ?: wm?.createMulticastLock("CarBridgePhoneMulticast")?.apply {
                setReferenceCounted(false)
            }
            multicastLock = lock
            if (lock != null && !lock.isHeld) lock.acquire()
        }
    }
}
