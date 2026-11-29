package com.carmap.bridge.model

import androidx.compose.runtime.Immutable

enum class ThemeMode(val label: String) {
    SYSTEM("Hệ thống"),
    LIGHT("Sáng"),
    DARK("Tối")
}

enum class DeviceRole(val title: String) {
    PHONE_SENDER("Điện thoại (Gửi)"),
    CAR_BOX_RECEIVER("Android Box (Nhận)")
}

enum class BridgeAction {
    MAP,
    MEDIA_LINK,
    WEB_LINK,
    CLIPBOARD,
    PULL_CLIPBOARD,
    PING,
    BOX_SYSTEM_CMD
}

enum class MapProvider(
    val displayName: String,
    val packageNames: List<String>
) {
    AUTO("Theo app gốc", emptyList()),
    GOOGLE_MAPS("Google Maps", listOf("com.google.android.apps.maps")),
    WAZE("Waze", listOf("com.waze")),
    VIETMAP("Vietmap", listOf("vn.vietmap.live", "vn.vietmap.s2")),
    UNKNOWN("Bản đồ khác", emptyList())
}

enum class LinkKind(val label: String) {
    PLACE("Địa điểm"),
    COORDINATES("Tọa độ"),
    ROUTE("Lộ trình đã lập"),
    MEDIA("Video / Nhạc"),
    WEB("Trang web"),
    CLIPBOARD("Clipboard"),
    FILE("Tệp / APK"),
    UNKNOWN("Liên kết")
}

@Immutable
data class MapWaypoint(
    val label: String,
    val lat: Double? = null,
    val lng: Double? = null
) {
    fun hasCoords(): Boolean = lat != null && lng != null
    fun coordString(): String = if (lat != null && lng != null) {
        String.format(java.util.Locale.US, "%.6f, %.6f", lat, lng)
    } else {
        label
    }
}

@Immutable
data class ParsedMapLink(
    val rawInput: String,
    val extractedUrl: String?,
    val resolvedUrl: String,
    val sourceProvider: MapProvider,
    val kind: LinkKind,
    val title: String,
    val origin: MapWaypoint? = null,
    val destination: MapWaypoint? = null,
    val waypoints: List<MapWaypoint> = emptyList(),
    val primaryLat: Double? = null,
    val primaryLng: Double? = null
)

enum class TransportChannel(val label: String) {
    LAN("LAN / Hotspot"),
    BLE("Bluetooth LE")
}

enum class ConnectionMode(
    val label: String,
    val shortLabel: String,
    val subtitle: String
) {
    AUTO(
        label = "Tự động (LAN + BLE)",
        shortLabel = "Tự động",
        subtitle = "Ưu tiên Wi-Fi / LAN tốc độ cao, tự chuyển BLE khi không chung Wi-Fi"
    ),
    LAN_ONLY(
        label = "Chỉ Wi-Fi / LAN",
        shortLabel = "Wi-Fi / LAN",
        subtitle = "Chỉ dùng Wi-Fi / Hotspot LAN, tắt quét & phát Bluetooth LE"
    ),
    BLE_ONLY(
        label = "Chỉ Bluetooth LE",
        shortLabel = "BLE",
        subtitle = "Chỉ dùng Bluetooth LE khi 2 máy dùng SIM 4G riêng"
    );

    val allowsLan: Boolean get() = this != BLE_ONLY
    val allowsBle: Boolean get() = this != LAN_ONLY
}

@Immutable
data class DiscoveredBox(
    val id: String,
    val name: String,
    val host: String,
    val port: Int,
    val channel: TransportChannel = TransportChannel.LAN,
    val bleAddress: String? = null,
    val isLocalDemo: Boolean = false,
    val lastSeenMs: Long = System.currentTimeMillis(),
    val rssiDbm: Int? = null,
    val estimatedDistanceMeters: Float? = null
)

@Immutable
data class SavedPlace(
    val id: String,
    val label: String,
    val rawLink: String
)

@Immutable
data class ParkingPin(
    val lat: Double,
    val lng: Double,
    val savedAtMs: Long,
    val label: String = "Vị trí đỗ xe"
)

@Immutable
data class SharedTransferRecord(
    val id: String,
    val timestampMs: Long,
    val direction: String,
    val peerName: String,
    val parsed: ParsedMapLink,
    val targetProvider: MapProvider,
    val intentUri: String,
    val transportUsed: String,
    val status: String
)
