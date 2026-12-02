package com.carmap.bridge.ui.screens

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.carmap.bridge.data.BridgeRepository
import com.carmap.bridge.data.BridgeUiState
import com.carmap.bridge.model.ConnectionMode
import com.carmap.bridge.model.DeviceRole
import com.carmap.bridge.model.DiscoveredBox
import com.carmap.bridge.model.MapProvider
import com.carmap.bridge.model.ThemeMode
import com.carmap.bridge.model.TransportChannel
import com.carmap.bridge.network.BleStatus
import com.carmap.bridge.network.CarBridgeConnectionManager
import com.carmap.bridge.parser.MediaAppTarget
import com.carmap.bridge.parser.MediaLinkHelper
import com.carmap.bridge.service.BoxReceiverService
import com.carmap.bridge.ui.components.BoxQrPairingDialog
import com.carmap.bridge.ui.components.CockpitPill
import com.carmap.bridge.ui.components.PhoneQrPairInputDialog
import com.carmap.bridge.ui.components.QrCameraScannerDialog
import com.carmap.bridge.ui.components.SettingsActionRow
import com.carmap.bridge.ui.components.SettingsDivider
import com.carmap.bridge.ui.components.SettingsGroupCard
import com.carmap.bridge.ui.components.cockpitTextFieldColors
import com.carmap.bridge.ui.theme.AdaptiveMetrics
import com.carmap.bridge.ui.theme.CockpitAccents
import com.carmap.bridge.ui.theme.LocalAdaptiveMetrics
import com.carmap.bridge.ui.theme.LocalCockpitAccents
import com.carmap.bridge.update.AppUpdater
import com.carmap.bridge.update.RemoteReleaseInfo
import com.carmap.bridge.util.RootHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen(
    state: BridgeUiState,
    canDrawOverlays: Boolean,
    isBatteryIgnored: Boolean,
    hasNotificationPerm: Boolean,
    installedMaps: Map<MapProvider, Boolean>,
    bleStatus: BleStatus,
    availableUpdate: RemoteReleaseInfo?,
    onCheckUpdate: () -> Unit,
    onToggleBoxService: (Boolean) -> Unit,
    onToggleAutoStartOnBoot: (Boolean) -> Unit,
    onSelectConnectionMode: (ConnectionMode) -> Unit,
    onToggleProximity2m: (Boolean) -> Unit,
    onToggleAutoConnectOnCarBt: (Boolean) -> Unit,
    onReconnectNow: () -> Unit,
    onRequestBlePermissions: () -> Unit,
    onRequestOverlayPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onRefreshPermissions: () -> Unit,
    onRequestBatteryOptimization: () -> Unit
) {
    val context = LocalContext.current
    val accents = LocalCockpitAccents.current
    val adaptive = LocalAdaptiveMetrics.current
    val installedVersion = remember { AppUpdater.getInstalledVersion(context) }
    val isPhone = state.role == DeviceRole.PHONE_SENDER

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        if (adaptive.isTwoColumn) {
            Column(
                modifier = Modifier
                    .widthIn(max = 1140.dp)
                    .fillMaxSize()
                    .padding(horizontal = adaptive.screenPadding)
                    .padding(top = 8.dp),
                verticalArrangement = Arrangement.spacedBy(adaptive.sectionGap)
            ) {
                SettingsHeader(installedVersion.versionName, state.role, adaptive, accents)
                if (availableUpdate != null) {
                    OtaUpdateCard(
                        versionName = installedVersion.versionName,
                        availableUpdate = availableUpdate,
                        accents = accents,
                        onCheckUpdate = onCheckUpdate
                    )
                }
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(adaptive.sectionGap)
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .verticalScroll(rememberScrollState())
                            .padding(bottom = adaptive.navBottomPadding),
                        verticalArrangement = Arrangement.spacedBy(adaptive.sectionGap)
                    ) {
                        if (isPhone) {
                            PhoneDevicesAndPairingCard(
                                state = state,
                                accents = accents,
                                adaptive = adaptive,
                                onReconnectNow = onReconnectNow
                            )
                            PhoneConnectionModeCard(
                                state = state,
                                accents = accents,
                                adaptive = adaptive,
                                onSelectConnectionMode = onSelectConnectionMode,
                                onToggleProximity2m = onToggleProximity2m,
                                onToggleAutoConnectOnCarBt = onToggleAutoConnectOnCarBt
                            )
                        } else {
                            BoxIdentityAndConnectionCard(
                                state = state,
                                accents = accents,
                                adaptive = adaptive,
                                onSelectConnectionMode = onSelectConnectionMode,
                                onToggleBoxService = onToggleBoxService,
                                onToggleAutoStartOnBoot = onToggleAutoStartOnBoot
                            )
                            AppearanceAndUpdateCard(
                                state = state,
                                versionName = installedVersion.versionName,
                                availableUpdate = availableUpdate,
                                accents = accents,
                                adaptive = adaptive,
                                onCheckUpdate = onCheckUpdate
                            )
                        }
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .verticalScroll(rememberScrollState())
                            .padding(bottom = adaptive.navBottomPadding),
                        verticalArrangement = Arrangement.spacedBy(adaptive.sectionGap)
                    ) {
                        if (isPhone) {
                            PhonePermissionsCard(
                                bleStatus = bleStatus,
                                hasNotificationPerm = hasNotificationPerm,
                                isBatteryIgnored = isBatteryIgnored,
                                accents = accents,
                                onRequestBlePermissions = onRequestBlePermissions,
                                onRequestNotificationPermission = onRequestNotificationPermission,
                                onRequestBatteryOptimization = onRequestBatteryOptimization
                            )
                            AppearanceAndUpdateCard(
                                state = state,
                                versionName = installedVersion.versionName,
                                availableUpdate = availableUpdate,
                                accents = accents,
                                adaptive = adaptive,
                                onCheckUpdate = onCheckUpdate
                            )
                        } else {
                            BoxMapsAndMediaCard(
                                state = state,
                                installedMaps = installedMaps,
                                accents = accents,
                                adaptive = adaptive
                            )
                            RootSettingsCard(state, accents, adaptive, onRefreshPermissions)
                            BoxPermissionsCard(
                                canDrawOverlays = canDrawOverlays,
                                hasNotificationPerm = hasNotificationPerm,
                                isBatteryIgnored = isBatteryIgnored,
                                bleStatus = bleStatus,
                                accents = accents,
                                onRequestOverlayPermission = onRequestOverlayPermission,
                                onRequestNotificationPermission = onRequestNotificationPermission,
                                onRequestBatteryOptimization = onRequestBatteryOptimization,
                                onRequestBlePermissions = onRequestBlePermissions
                            )
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = adaptive.screenPadding,
                    top = 6.dp,
                    end = adaptive.screenPadding,
                    bottom = adaptive.navBottomPadding
                ),
                verticalArrangement = Arrangement.spacedBy(adaptive.sectionGap)
            ) {
                item { SettingsHeader(installedVersion.versionName, state.role, adaptive, accents) }
                if (availableUpdate != null) {
                    item {
                        OtaUpdateCard(
                            versionName = installedVersion.versionName,
                            availableUpdate = availableUpdate,
                            accents = accents,
                            onCheckUpdate = onCheckUpdate
                        )
                    }
                }
                if (isPhone) {
                    item {
                        PhoneDevicesAndPairingCard(
                            state = state,
                            accents = accents,
                            adaptive = adaptive,
                            onReconnectNow = onReconnectNow
                        )
                    }
                    item {
                        PhoneConnectionModeCard(
                            state = state,
                            accents = accents,
                            adaptive = adaptive,
                            onSelectConnectionMode = onSelectConnectionMode,
                            onToggleProximity2m = onToggleProximity2m,
                            onToggleAutoConnectOnCarBt = onToggleAutoConnectOnCarBt
                        )
                    }
                    item {
                        PhonePermissionsCard(
                            bleStatus = bleStatus,
                            hasNotificationPerm = hasNotificationPerm,
                            isBatteryIgnored = isBatteryIgnored,
                            accents = accents,
                            onRequestBlePermissions = onRequestBlePermissions,
                            onRequestNotificationPermission = onRequestNotificationPermission,
                            onRequestBatteryOptimization = onRequestBatteryOptimization
                        )
                    }
                } else {
                    item {
                        BoxIdentityAndConnectionCard(
                            state = state,
                            accents = accents,
                            adaptive = adaptive,
                            onSelectConnectionMode = onSelectConnectionMode,
                            onToggleBoxService = onToggleBoxService,
                            onToggleAutoStartOnBoot = onToggleAutoStartOnBoot
                        )
                    }
                    item {
                        BoxMapsAndMediaCard(
                            state = state,
                            installedMaps = installedMaps,
                            accents = accents,
                            adaptive = adaptive
                        )
                    }
                    item { RootSettingsCard(state, accents, adaptive, onRefreshPermissions) }
                    item {
                        BoxPermissionsCard(
                            canDrawOverlays = canDrawOverlays,
                            hasNotificationPerm = hasNotificationPerm,
                            isBatteryIgnored = isBatteryIgnored,
                            bleStatus = bleStatus,
                            accents = accents,
                            onRequestOverlayPermission = onRequestOverlayPermission,
                            onRequestNotificationPermission = onRequestNotificationPermission,
                            onRequestBatteryOptimization = onRequestBatteryOptimization,
                            onRequestBlePermissions = onRequestBlePermissions
                        )
                    }
                }
                item {
                    AppearanceAndUpdateCard(
                        state = state,
                        versionName = installedVersion.versionName,
                        availableUpdate = availableUpdate,
                        accents = accents,
                        adaptive = adaptive,
                        onCheckUpdate = onCheckUpdate
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsHeader(
    versionName: String,
    role: DeviceRole,
    adaptive: AdaptiveMetrics,
    accents: CockpitAccents
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column {
            Text(
                text = "Cài đặt",
                fontSize = adaptive.sp(20f),
                fontWeight = FontWeight.ExtraBold,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                text = if (role == DeviceRole.PHONE_SENDER) "Chế độ Điện thoại" else "Chế độ Android Box",
                fontSize = adaptive.sp(11.5f),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Surface(shape = RoundedCornerShape(999.dp), color = MaterialTheme.colorScheme.surface) {
            Text(
                text = "v$versionName",
                fontSize = adaptive.sp(11f),
                fontWeight = FontWeight.Bold,
                color = accents.emerald,
                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
            )
        }
    }
}

@Composable
private fun OtaUpdateCard(
    versionName: String,
    availableUpdate: RemoteReleaseInfo?,
    accents: CockpitAccents,
    onCheckUpdate: () -> Unit
) {
    SettingsGroupCard(title = "CẬP NHẬT OTA") {
        SettingsActionRow(
            icon = Icons.Rounded.SystemUpdate,
            tint = if (availableUpdate != null) accents.emerald else accents.cyan,
            bg = if (availableUpdate != null) accents.emeraldContainer else accents.cyanContainer,
            title = if (availableUpdate != null) {
                "Có bản mới v${availableUpdate.versionName}"
            } else {
                "Cập nhật trực tuyến"
            },
            subtitle = if (availableUpdate != null) {
                "Nhấn để tải và cài đè từ GitHub Releases"
            } else {
                "Hiện tại: CarBridge v$versionName · GitHub Releases"
            },
            trailingText = if (availableUpdate != null) "Cập nhật" else "Kiểm tra",
            trailingHighlight = availableUpdate != null,
            onClick = onCheckUpdate
        )
    }
}

@Composable
private fun ConnectionModeSelector(
    selectedMode: ConnectionMode,
    accents: CockpitAccents,
    adaptive: AdaptiveMetrics,
    onSelect: (ConnectionMode) -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .height(38.dp),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ConnectionMode.entries.forEach { mode ->
                val selected = selectedMode == mode
                val activeBg = when {
                    !selected -> Color.Transparent
                    mode == ConnectionMode.BLE_ONLY -> accents.cyan
                    else -> accents.emerald
                }
                val icon = when (mode) {
                    ConnectionMode.AUTO -> Icons.Rounded.Bolt
                    ConnectionMode.LAN_ONLY -> Icons.Rounded.Wifi
                    ConnectionMode.BLE_ONLY -> Icons.Rounded.Bluetooth
                }
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(9.dp))
                        .background(activeBg)
                        .clickable { onSelect(mode) },
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = if (selected) Color(0xFF042116) else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(13.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = mode.shortLabel,
                        style = TextStyle(
                            fontSize = adaptive.sp(11.5f),
                            lineHeight = adaptive.sp(13f),
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            platformStyle = PlatformTextStyle(includeFontPadding = false)
                        ),
                        color = if (selected) Color(0xFF042116) else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            }
        }
    }
    Spacer(Modifier.height(5.dp))
    Text(
        text = selectedMode.subtitle,
        fontSize = adaptive.sp(11f),
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun AppearanceAndUpdateCard(
    state: BridgeUiState,
    versionName: String,
    availableUpdate: RemoteReleaseInfo?,
    accents: CockpitAccents,
    adaptive: AdaptiveMetrics,
    onCheckUpdate: () -> Unit
) {
    SettingsGroupCard(title = "GIAO DIỆN & CẬP NHẬT") {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .height(38.dp),
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ThemeMode.entries.forEach { mode ->
                    val selected = state.themeMode == mode
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(9.dp))
                            .background(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent)
                            .clickable { BridgeRepository.setThemeMode(mode) },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = mode.label,
                            style = TextStyle(
                                fontFeatureSettings = "tnum",
                                fontSize = adaptive.sp(12f),
                                lineHeight = adaptive.sp(14f),
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                platformStyle = PlatformTextStyle(includeFontPadding = false)
                            ),
                            textAlign = TextAlign.Center,
                            color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                }
            }
        }
        if (availableUpdate == null) {
            SettingsDivider()
            SettingsActionRow(
                icon = Icons.Rounded.SystemUpdate,
                tint = accents.cyan,
                bg = accents.cyanContainer,
                title = "Kiểm tra cập nhật OTA",
                subtitle = "Phiên bản hiện tại: v$versionName · GitHub Releases",
                trailingText = "Kiểm tra",
                trailingHighlight = false,
                onClick = onCheckUpdate
            )
        }
    }
}

private val ipv4Regex = Regex("""^((25[0-5]|2[0-4]\d|[01]?\d\d?)\.){3}(25[0-5]|2[0-4]\d|[01]?\d\d?)$""")
private val macRegex = Regex("""^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$""")

@Composable
private fun AddRecentDeviceDialog(
    accents: CockpitAccents,
    onAdd: (name: String, endpoint: String, channel: TransportChannel) -> Unit,
    onOpenQrScanner: () -> Unit,
    onDismiss: () -> Unit
) {
    var selectedChannel by remember { mutableStateOf(TransportChannel.LAN) }
    var deviceName by remember { mutableStateOf("") }
    var endpoint by remember { mutableStateOf("") }
    val trimmedEndpoint = endpoint.trim()
    val isEndpointValid = when (selectedChannel) {
        TransportChannel.LAN -> ipv4Regex.matches(trimmedEndpoint) && trimmedEndpoint != "127.0.0.1" && trimmedEndpoint != "0.0.0.0"
        TransportChannel.BLE -> macRegex.matches(trimmedEndpoint)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(22.dp),
        containerColor = MaterialTheme.colorScheme.surface,
        title = {
            Text("Thêm thiết bị gần đây", fontWeight = FontWeight.ExtraBold)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(
                        TransportChannel.LAN to "Wi-Fi / LAN (IP)",
                        TransportChannel.BLE to "Bluetooth LE (MAC)"
                    ).forEach { (ch, label) ->
                        val active = selectedChannel == ch
                        CockpitPill(
                            onClick = { selectedChannel = ch },
                            shape = RoundedCornerShape(12.dp),
                            color = if (active) {
                                if (ch == TransportChannel.BLE) accents.cyanContainer else accents.emeraldContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                            border = if (active) {
                                BorderStroke(1.dp, if (ch == TransportChannel.BLE) accents.cyan else accents.emerald)
                            } else null,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                text = label,
                                fontSize = 12.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                color = if (active) {
                                    if (ch == TransportChannel.BLE) accents.cyan else accents.emerald
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp)
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = deviceName,
                    onValueChange = { deviceName = it },
                    label = { Text("Tên thiết bị (tùy chọn)") },
                    placeholder = { Text("VD: Android Box Mazda CX-5") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    colors = cockpitTextFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = endpoint,
                    onValueChange = { endpoint = it },
                    label = {
                        Text(
                            if (selectedChannel == TransportChannel.LAN) "Địa chỉ IP Box" else "Địa chỉ MAC Bluetooth LE"
                        )
                    },
                    placeholder = {
                        Text(
                            if (selectedChannel == TransportChannel.LAN) "VD: 192.168.1.20" else "VD: AA:BB:CC:DD:EE:FF"
                        )
                    },
                    isError = trimmedEndpoint.isNotEmpty() && !isEndpointValid,
                    supportingText = if (trimmedEndpoint.isNotEmpty() && !isEndpointValid) {
                        {
                            Text(
                                text = if (selectedChannel == TransportChannel.LAN) {
                                    "Định dạng IPv4 không hợp lệ (VD: 192.168.1.20)"
                                } else {
                                    "Định dạng MAC không hợp lệ (VD: AA:BB:CC:DD:EE:FF)"
                                },
                                color = accents.coral,
                                fontSize = 11.sp
                            )
                        }
                    } else null,
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    colors = cockpitTextFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedButton(
                    onClick = {
                        onDismiss()
                        onOpenQrScanner()
                    },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Rounded.QrCode2, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Hoặc quét mã QR trên màn hình Box", fontWeight = FontWeight.SemiBold)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (isEndpointValid) {
                        onAdd(deviceName.trim(), trimmedEndpoint, selectedChannel)
                        onDismiss()
                    }
                },
                enabled = isEndpointValid,
                shape = RoundedCornerShape(999.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = accents.emerald,
                    contentColor = Color(0xFF042116)
                )
            ) {
                Text("Thêm & Chọn", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Huỷ")
            }
        }
    )
}

@Composable
private fun PhoneDevicesAndPairingCard(
    state: BridgeUiState,
    accents: CockpitAccents,
    adaptive: AdaptiveMetrics,
    onReconnectNow: () -> Unit
) {
    val context = LocalContext.current
    var showAddDialog by remember { mutableStateOf(false) }
    var showCameraScanner by remember { mutableStateOf(false) }
    var showQrInput by remember { mutableStateOf(false) }

    if (showAddDialog) {
        AddRecentDeviceDialog(
            accents = accents,
            onAdd = { name, endpoint, channel ->
                BridgeRepository.addRecentBox(context, name, endpoint, channel)
                if ((channel == TransportChannel.LAN && !state.connectionMode.allowsLan) ||
                    (channel == TransportChannel.BLE && !state.connectionMode.allowsBle)
                ) {
                    BridgeRepository.setConnectionMode(ConnectionMode.AUTO)
                    CarBridgeConnectionManager.applyConnectionMode(context, ConnectionMode.AUTO)
                } else {
                    CarBridgeConnectionManager.applyConnectionMode(context, state.connectionMode)
                }
            },
            onOpenQrScanner = { showCameraScanner = true },
            onDismiss = { showAddDialog = false }
        )
    }

    if (showCameraScanner) {
        QrCameraScannerDialog(
            onScanned = { parsed ->
                if (parsed.pin.isNotBlank()) {
                    BridgeRepository.updateSettings(pin = parsed.pin)
                }
                BridgeRepository.upsertDiscoveredBox(parsed.box)
                BridgeRepository.selectPairedBox(context, parsed.box)
                if (BridgeRepository.state.value.connectionMode == ConnectionMode.BLE_ONLY) {
                    BridgeRepository.setConnectionMode(ConnectionMode.AUTO)
                    CarBridgeConnectionManager.applyConnectionMode(context, ConnectionMode.AUTO)
                }
            },
            onFallbackManual = { showQrInput = true },
            onDismiss = { showCameraScanner = false }
        )
    }

    if (showQrInput) {
        PhoneQrPairInputDialog(
            onParsed = { parsed ->
                if (parsed.pin.isNotBlank()) {
                    BridgeRepository.updateSettings(pin = parsed.pin)
                }
                BridgeRepository.upsertDiscoveredBox(parsed.box)
                BridgeRepository.selectPairedBox(context, parsed.box)
                if (BridgeRepository.state.value.connectionMode == ConnectionMode.BLE_ONLY) {
                    BridgeRepository.setConnectionMode(ConnectionMode.AUTO)
                    CarBridgeConnectionManager.applyConnectionMode(context, ConnectionMode.AUTO)
                }
            },
            onDismiss = { showQrInput = false }
        )
    }

    val onlineMap = state.discoveredBoxes
        .filterNot { it.isLocalDemo }
        .associateBy { "${it.channel.name}:${it.host}:${it.port}" }
    val allDevices = (state.recentBoxes + state.discoveredBoxes.filterNot { it.isLocalDemo })
        .distinctBy { "${it.channel.name}:${it.host}:${it.port}" }

    SettingsGroupCard(title = "THIẾT BỊ & GHÉP NỐI") {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Thiết bị gần đây (${allDevices.size})",
                fontSize = adaptive.sp(12f),
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (state.recentBoxes.size >= 2) {
                    CockpitPill(
                        onClick = { BridgeRepository.clearAllRecentBoxes(context) },
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Text(
                            text = "Xoá hết",
                            fontSize = adaptive.sp(11f),
                            fontWeight = FontWeight.SemiBold,
                            color = accents.coral,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                        )
                    }
                }
                CockpitPill(
                    onClick = { showAddDialog = true },
                    shape = RoundedCornerShape(999.dp),
                    color = accents.emeraldContainer
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Rounded.Add,
                            contentDescription = null,
                            tint = accents.emerald,
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(Modifier.width(3.dp))
                        Text(
                            text = "Thêm",
                            fontSize = adaptive.sp(11f),
                            fontWeight = FontWeight.Bold,
                            color = accents.emerald
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        if (allDevices.isEmpty()) {
            Text(
                text = "Chưa có thiết bị nào. Nhấn \"+ Thêm\", quét QR hoặc mở CarBridge trên Android Box.",
                fontSize = adaptive.sp(11.5f),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                allDevices.forEach { box ->
                    val key = "${box.channel.name}:${box.host}:${box.port}"
                    val liveBox = onlineMap[key]
                    val isOnline = liveBox != null
                    val selected = state.pairedBox?.host == box.host && state.pairedBox.channel == box.channel
                    val effectiveBox = liveBox ?: box
                    val channelTint = if (box.channel == TransportChannel.BLE) accents.cyan else accents.emerald

                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (selected) accents.emeraldContainer.copy(alpha = 0.55f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                        border = if (selected) BorderStroke(1.dp, accents.emerald) else null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .clickable {
                                BridgeRepository.selectPairedBox(context, effectiveBox)
                                if ((effectiveBox.channel == TransportChannel.LAN && !state.connectionMode.allowsLan) ||
                                    (effectiveBox.channel == TransportChannel.BLE && !state.connectionMode.allowsBle)
                                ) {
                                    BridgeRepository.setConnectionMode(ConnectionMode.AUTO)
                                    CarBridgeConnectionManager.applyConnectionMode(context, ConnectionMode.AUTO)
                                } else {
                                    CarBridgeConnectionManager.applyConnectionMode(context, state.connectionMode)
                                }
                            }
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 7.dp, bottom = 7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(channelTint.copy(alpha = 0.16f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = if (box.channel == TransportChannel.BLE) Icons.Rounded.Bluetooth else Icons.Rounded.Wifi,
                                    contentDescription = null,
                                    tint = channelTint,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            Spacer(Modifier.width(9.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(if (isOnline) accents.emerald else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f))
                                    )
                                    Text(
                                        text = box.name,
                                        fontSize = adaptive.sp(12.5f),
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    if (selected) {
                                        Surface(
                                            shape = RoundedCornerShape(999.dp),
                                            color = accents.emeraldContainer
                                        ) {
                                            Text(
                                                text = "Đang chọn",
                                                fontSize = adaptive.sp(9.5f),
                                                fontWeight = FontWeight.Bold,
                                                color = accents.emerald,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                }
                                val distTag = liveBox?.estimatedDistanceMeters?.let { " · ~${it}m" }.orEmpty()
                                val statusTag = if (isOnline) "Trực tuyến" else "Đã lưu"
                                Text(
                                    text = "${box.channel.label} · ${box.host}$distTag · $statusTag",
                                    fontSize = adaptive.sp(10.5f),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            IconButton(
                                onClick = { BridgeRepository.removeRecentBox(context, box) },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = "Xoá thiết bị",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        SettingsDivider()
        SettingsActionRow(
            icon = Icons.Rounded.QrCode2,
            tint = accents.emerald,
            bg = accents.emeraldContainer,
            title = "Quét mã QR ghép Box",
            subtitle = "Quét mã trên màn hình Box để ghép IP & PIN ngay",
            trailingText = "Quét QR",
            trailingHighlight = true,
            onClick = { showCameraScanner = true }
        )

        val rememberedChannels = listOfNotNull(
            state.lastKnownLanHost?.let { "LAN: $it" },
            state.lastKnownBleAddress?.let { "BLE: $it" }
        ).joinToString(" · ").ifBlank { "Chưa lưu kênh LAN / BLE" }
        SettingsDivider()
        SettingsActionRow(
            icon = Icons.Rounded.Refresh,
            tint = if (state.lastKnownLanHost != null || state.lastKnownBleAddress != null) accents.cyan else accents.amber,
            bg = if (state.lastKnownLanHost != null || state.lastKnownBleAddress != null) accents.cyanContainer else accents.amberContainer,
            title = "Kết nối lại kênh đã nhớ",
            subtitle = rememberedChannels,
            trailingText = "Kết nối lại",
            trailingHighlight = false,
            onClick = onReconnectNow
        )
    }
}

@Composable
private fun PhoneConnectionModeCard(
    state: BridgeUiState,
    accents: CockpitAccents,
    adaptive: AdaptiveMetrics,
    onSelectConnectionMode: (ConnectionMode) -> Unit,
    onToggleProximity2m: (Boolean) -> Unit,
    onToggleAutoConnectOnCarBt: (Boolean) -> Unit
) {
    SettingsGroupCard(title = "PHƯƠNG THỨC KẾT NỐI") {
        Text(
            text = "Kênh truyền ưu tiên",
            fontSize = adaptive.sp(11.5f),
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(6.dp))
        ConnectionModeSelector(
            selectedMode = state.connectionMode,
            accents = accents,
            adaptive = adaptive,
            onSelect = onSelectConnectionMode
        )

        if (state.connectionMode.allowsBle) {
            SettingsDivider()
            SettingsToggleRow(
                title = "Chỉ quét & kết nối gần (~2m)",
                subtitle = "Chỉ nhận Box trong cabin xe qua sóng BLE (tránh bắt nhầm xe bên cạnh)",
                checked = state.proximityOnly2m,
                adaptive = adaptive,
                onCheckedChange = onToggleProximity2m
            )
        }

        SettingsDivider()
        SettingsToggleRow(
            title = "Tự kết nối nền khi lên xe",
            subtitle = state.lastAutoConnectNote?.let { "Tự kết nối gần nhất: $it · Tự xả Smart Queue" }
                ?: "Tự bắt tay Box khi điện thoại nối Bluetooth xe / Wi-Fi và tự xả Smart Queue",
            checked = state.autoConnectOnCarBt,
            adaptive = adaptive,
            onCheckedChange = onToggleAutoConnectOnCarBt
        )
    }
}

@Composable
private fun PhonePermissionsCard(
    bleStatus: BleStatus,
    hasNotificationPerm: Boolean,
    isBatteryIgnored: Boolean,
    accents: CockpitAccents,
    onRequestBlePermissions: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onRequestBatteryOptimization: () -> Unit
) {
    SettingsGroupCard(title = "QUYỀN & CHẠY NỀN") {
        SettingsActionRow(
            icon = Icons.Rounded.Bluetooth,
            tint = if (bleStatus.permissionsGranted && bleStatus.hardwareSupported) accents.emerald else accents.amber,
            bg = if (bleStatus.permissionsGranted && bleStatus.hardwareSupported) accents.emeraldContainer else accents.amberContainer,
            title = "Bluetooth LE",
            subtitle = bleStatus.note,
            trailingText = when {
                !bleStatus.hardwareSupported -> "Không có HW"
                !bleStatus.permissionsGranted -> "Cấp quyền"
                bleStatus.scanningActive -> "Đang quét"
                else -> "Sẵn sàng"
            },
            trailingHighlight = bleStatus.permissionsGranted && bleStatus.hardwareSupported,
            onClick = onRequestBlePermissions
        )
        SettingsDivider()
        SettingsActionRow(
            icon = Icons.Rounded.BatteryChargingFull,
            tint = if (isBatteryIgnored) accents.emerald else accents.amber,
            bg = if (isBatteryIgnored) accents.emeraldContainer else accents.amberContainer,
            title = "Chạy nền bền bỉ (Không tối ưu pin)",
            subtitle = "Giúp điện thoại tự bắt tay Box ngay khi Bluetooth xe kết nối",
            trailingText = if (isBatteryIgnored) "Đã bật" else "Cấp quyền",
            trailingHighlight = isBatteryIgnored,
            onClick = onRequestBatteryOptimization
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            SettingsDivider()
            SettingsActionRow(
                icon = Icons.Rounded.NotificationsActive,
                tint = if (hasNotificationPerm) accents.emerald else accents.amber,
                bg = if (hasNotificationPerm) accents.emeraldContainer else accents.amberContainer,
                title = "Thông báo OTA & kết nối Box",
                subtitle = "Báo khi có bản cập nhật mới hoặc khi kết nối Box",
                trailingText = if (hasNotificationPerm) "Đã bật" else "Cấp quyền",
                trailingHighlight = hasNotificationPerm,
                onClick = onRequestNotificationPermission
            )
        }
    }
}

@Composable
private fun BoxIdentityAndConnectionCard(
    state: BridgeUiState,
    accents: CockpitAccents,
    adaptive: AdaptiveMetrics,
    onSelectConnectionMode: (ConnectionMode) -> Unit,
    onToggleBoxService: (Boolean) -> Unit,
    onToggleAutoStartOnBoot: (Boolean) -> Unit
) {
    val context = LocalContext.current
    var previousBoxName by remember { mutableStateOf(state.boxName) }
    LaunchedEffect(state.boxName) {
        if (state.boxName != previousBoxName) {
            previousBoxName = state.boxName
            if (BridgeRepository.state.value.boxServiceRunning) {
                delay(500L)
                BoxReceiverService.refreshTransport(context)
            }
        }
    }

    SettingsGroupCard(title = "DANH TÍNH & KẾT NỐI") {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = state.boxName,
                onValueChange = { BridgeRepository.updateSettings(boxName = it) },
                label = { Text("Tên Android Box") },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                colors = cockpitTextFieldColors(),
                modifier = Modifier.weight(1.65f)
            )
            OutlinedTextField(
                value = state.pairingPin,
                onValueChange = { BridgeRepository.updateSettings(pin = it.take(6)) },
                label = { Text("PIN") },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                colors = cockpitTextFieldColors(),
                modifier = Modifier.weight(0.55f)
            )
        }
        SettingsDivider()
        var showBoxQr by remember { mutableStateOf(false) }
        if (showBoxQr) {
            BoxQrPairingDialog(
                boxName = state.boxName,
                pin = state.pairingPin,
                onDismiss = { showBoxQr = false }
            )
        }
        SettingsActionRow(
            icon = Icons.Rounded.QrCode2,
            tint = accents.emerald,
            bg = accents.emeraldContainer,
            title = "Hiện mã QR ghép nối",
            subtitle = "Để điện thoại quét ghép IP & PIN nhanh trong 1 giây",
            trailingText = "Hiện QR",
            trailingHighlight = true,
            onClick = { showBoxQr = true }
        )
        SettingsDivider()
        Text(
            text = "Kênh nhận trên Box",
            fontSize = adaptive.sp(11.5f),
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(6.dp))
        ConnectionModeSelector(
            selectedMode = state.connectionMode,
            accents = accents,
            adaptive = adaptive,
            onSelect = onSelectConnectionMode
        )
        SettingsDivider()
        SettingsToggleRow(
            title = "Dịch vụ lắng nghe trên Box",
            subtitle = "Chờ link & tệp gửi tới từ điện thoại",
            checked = state.boxServiceRunning,
            adaptive = adaptive,
            onCheckedChange = onToggleBoxService
        )
        SettingsDivider()
        SettingsToggleRow(
            title = "Tự khởi động ngầm khi Box bật nguồn",
            subtitle = state.lastBootStartNote?.let { "Tự bật gần nhất: $it · DirectBoot + ACC + NetWake" }
                ?: "DirectBoot + ACC + Network Watchdog + tự phục hồi khi xóa Recents",
            checked = state.autoStartOnBoot,
            adaptive = adaptive,
            onCheckedChange = onToggleAutoStartOnBoot
        )
        SettingsDivider()
        SettingsToggleRow(
            title = "Tự mở giao diện app khi Box khởi động",
            subtitle = "Tự mở màn hình CarBridge lên khi Android Box vừa khởi động xong",
            checked = state.autoLaunchUiOnBoot,
            adaptive = adaptive,
            onCheckedChange = { BridgeRepository.setAutoLaunchUiOnBoot(it) }
        )
    }
}

@Composable
private fun BoxMapsAndMediaCard(
    state: BridgeUiState,
    installedMaps: Map<MapProvider, Boolean>,
    accents: CockpitAccents,
    adaptive: AdaptiveMetrics
) {
    val context = LocalContext.current
    val detectedYtMusic by produceState<MediaAppTarget?>(initialValue = null, key1 = context) {
        value = withContext(Dispatchers.IO) {
            MediaLinkHelper.resolveBestYouTubeMusicApp(context)
        }
    }

    SettingsGroupCard(title = "BẢN ĐỒ & GIẢI TRÍ") {
        SettingsToggleRow(
            title = "Tự động mở bản đồ khi nhận link",
            subtitle = "Gửi là màn hình xe tự nhảy vào dẫn đường ngay",
            checked = state.autoOpenOnBox,
            adaptive = adaptive,
            onCheckedChange = { BridgeRepository.updateSettings(autoOpen = it) }
        )
        SettingsDivider()
        Text(
            text = "App bản đồ ưu tiên mặc định trên Box",
            fontSize = adaptive.sp(11.5f),
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            listOf(MapProvider.AUTO, MapProvider.GOOGLE_MAPS, MapProvider.WAZE, MapProvider.VIETMAP).forEach { target ->
                val active = state.boxPreferredTarget == target
                CockpitPill(
                    onClick = { BridgeRepository.updateSettings(boxPreferredTarget = target) },
                    shape = RoundedCornerShape(999.dp),
                    color = if (active) accents.emeraldContainer else MaterialTheme.colorScheme.surfaceVariant
                ) {
                    Text(
                        text = target.displayName,
                        fontSize = adaptive.sp(11f),
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        color = if (active) accents.emerald else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }
        }
        SettingsDivider()
        SettingsToggleRow(
            title = "Chuyển link YouTube sang YT Music",
            subtitle = detectedYtMusic?.let {
                "Đang dùng: ${it.displayName} • Mở link YouTube / YT Music trực tiếp vào app"
            } ?: "Tự chuyển link YouTube / YT Music sang app YT Music (Morphe / ReVanced / gốc) trên Box",
            checked = state.preferYouTubeMusicOnBox,
            adaptive = adaptive,
            onCheckedChange = { BridgeRepository.updateSettings(preferYouTubeMusicOnBox = it) }
        )
        SettingsDivider()
        SettingsActionRow(
            icon = Icons.Rounded.Map,
            tint = accents.cyan,
            bg = accents.cyanContainer,
            title = "Ứng dụng bản đồ trên Box",
            subtitle = installedMaps.entries.joinToString(" · ") { (k, v) ->
                "${k.displayName}: ${if (v) "Có" else "Chưa cài"}"
            },
            trailingText = "${installedMaps.count { it.value }}/3 app",
            trailingHighlight = installedMaps.any { it.value },
            onClick = null
        )
    }
}

@Composable
private fun BoxPermissionsCard(
    canDrawOverlays: Boolean,
    hasNotificationPerm: Boolean,
    isBatteryIgnored: Boolean,
    bleStatus: BleStatus,
    accents: CockpitAccents,
    onRequestOverlayPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onRequestBatteryOptimization: () -> Unit,
    onRequestBlePermissions: () -> Unit
) {
    SettingsGroupCard(title = "QUYỀN HỆ THỐNG") {
        SettingsActionRow(
            icon = Icons.Rounded.Layers,
            tint = if (canDrawOverlays) accents.emerald else accents.amber,
            bg = if (canDrawOverlays) accents.emeraldContainer else accents.amberContainer,
            title = "Hiển thị trên ứng dụng khác",
            subtitle = "Bắt buộc trên Android 10+ để tự bật bản đồ từ nền",
            trailingText = if (canDrawOverlays) "Đã cấp" else "Cấp quyền",
            trailingHighlight = canDrawOverlays,
            onClick = onRequestOverlayPermission
        )
        SettingsDivider()
        SettingsActionRow(
            icon = Icons.Rounded.BatteryChargingFull,
            tint = if (isBatteryIgnored) accents.emerald else accents.amber,
            bg = if (isBatteryIgnored) accents.emeraldContainer else accents.amberContainer,
            title = "Tự khởi động & chạy ngầm bền bỉ",
            subtitle = "Không tối ưu pin để Box tự bật ngầm khi nổ máy",
            trailingText = if (isBatteryIgnored) "Đã bật" else "Cấp quyền",
            trailingHighlight = isBatteryIgnored,
            onClick = onRequestBatteryOptimization
        )
        SettingsDivider()
        val ctx = LocalContext.current
        SettingsActionRow(
            icon = Icons.Rounded.PowerSettingsNew,
            tint = accents.cyan,
            bg = accents.cyanContainer,
            title = "Cài đặt tự chạy (Auto-Start ROM Box)",
            subtitle = "Mở mục cho phép chạy ngầm trên ROM Android Box",
            trailingText = "Mở",
            trailingHighlight = false,
            onClick = { com.carmap.bridge.util.OemAutoStartHelper.openAutoStartSettings(ctx) }
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            SettingsDivider()
            SettingsActionRow(
                icon = Icons.Rounded.NotificationsActive,
                tint = if (hasNotificationPerm) accents.emerald else accents.coral,
                bg = if (hasNotificationPerm) accents.emeraldContainer else accents.coralContainer,
                title = "Thông báo dịch vụ nền",
                subtitle = "Giữ Box Receiver hoạt động liên tục",
                trailingText = if (hasNotificationPerm) "Đã bật" else "Xin quyền",
                trailingHighlight = hasNotificationPerm,
                onClick = onRequestNotificationPermission
            )
        }
        SettingsDivider()
        SettingsActionRow(
            icon = Icons.Rounded.Bluetooth,
            tint = if (bleStatus.permissionsGranted && bleStatus.hardwareSupported) accents.emerald else accents.amber,
            bg = if (bleStatus.permissionsGranted && bleStatus.hardwareSupported) accents.emeraldContainer else accents.amberContainer,
            title = "Bluetooth LE",
            subtitle = bleStatus.note,
            trailingText = when {
                !bleStatus.hardwareSupported -> "Không có HW"
                !bleStatus.permissionsGranted -> "Cấp quyền"
                bleStatus.advertisingActive -> "Đang phát"
                else -> "Sẵn sàng"
            },
            trailingHighlight = bleStatus.permissionsGranted && bleStatus.hardwareSupported,
            onClick = onRequestBlePermissions
        )
    }
}

@Composable
private fun RootSettingsCard(
    state: BridgeUiState,
    accents: CockpitAccents,
    adaptive: AdaptiveMetrics,
    onRefreshPermissions: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    SettingsGroupCard(title = "CHẾ ĐỘ ROOT NÂNG CAO (SU / MAGISK)") {
        SettingsActionRow(
            icon = Icons.Rounded.Security,
            tint = if (state.rootDetected) accents.emerald else accents.amber,
            bg = if (state.rootDetected) accents.emeraldContainer else accents.amberContainer,
            title = if (state.rootDetected) "Đã phát hiện quyền Root (su)" else "Kiểm tra quyền Root trên Box",
            subtitle = if (state.rootDetected) {
                "Có thể ép mở bản đồ, giữ/tự chia đôi màn hình, cài ngầm APK/OTA"
            } else {
                "Chỉ dành cho Android Box đã Root (Magisk / SuperSU)"
            },
            trailingText = if (state.rootDetected) "Cấp quyền" else "Kiểm tra",
            trailingHighlight = state.rootDetected,
            onClick = {
                scope.launch {
                    val granted = RootHelper.checkRootAccess()
                    BridgeRepository.setRootDetected(granted)
                    if (granted) {
                        val (ok, msg) = RootHelper.applySystemPrivileges(context.packageName)
                        if (ok) onRefreshPermissions()
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(context, "Chưa thấy hoặc bị từ chối quyền Root (su)", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        )
        SettingsDivider()
        SettingsToggleRow(
            title = "Bật Chế độ Root nâng cao",
            subtitle = "Tự cấp quyền nền, Overlay, Clipboard nền và mở app qua su",
            checked = state.rootModeEnabled,
            adaptive = adaptive,
            onCheckedChange = { enable ->
                if (enable) {
                    scope.launch {
                        val granted = RootHelper.checkRootAccess()
                        BridgeRepository.setRootDetected(granted)
                        if (granted) {
                            BridgeRepository.setRootModeEnabled(true)
                            val (ok, msg) = RootHelper.applySystemPrivileges(context.packageName)
                            if (ok) onRefreshPermissions()
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        } else {
                            BridgeRepository.setRootModeEnabled(false)
                            Toast.makeText(context, "Box chưa cấp quyền su cho CarBridge", Toast.LENGTH_SHORT).show()
                        }
                    }
                } else {
                    BridgeRepository.setRootModeEnabled(false)
                }
            }
        )
        if (state.rootModeEnabled) {
            if (state.pairingPin.isBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Khuyến nghị đặt mã PIN ghép nối ở mục trên để bảo vệ lệnh Root & cài APK ngầm.",
                    fontSize = adaptive.sp(11f),
                    color = accents.amber,
                    fontWeight = FontWeight.SemiBold
                )
            }
            SettingsDivider()
            SettingsToggleRow(
                title = "Giữ / Tự chia đôi màn hình (Split-Screen)",
                subtitle = "Giữ nguyên chia đôi sẵn có; thử tự chia đôi khi đang mở app nhạc/video",
                checked = state.rootAutoSplitScreen,
                adaptive = adaptive,
                onCheckedChange = { BridgeRepository.setRootAutoSplitScreen(it) }
            )
            SettingsDivider()
            SettingsToggleRow(
                title = "Cài đặt APK & OTA im lặng",
                subtitle = "Tự cài đè file APK gửi từ điện thoại và bản cập nhật mới không cần bấm tay",
                checked = state.rootSilentInstall,
                adaptive = adaptive,
                onCheckedChange = { BridgeRepository.setRootSilentInstall(it) }
            )
            SettingsDivider()
            SettingsToggleRow(
                title = "Tự bật Wi-Fi & Bluetooth khi nổ máy",
                subtitle = "Tự bật lại Wi-Fi/BT nếu ROM Box tắt sau khi ngủ ACC",
                checked = state.rootAutoEnableRadios,
                adaptive = adaptive,
                onCheckedChange = { enable ->
                    BridgeRepository.setRootAutoEnableRadios(enable)
                    if (enable) {
                        scope.launch { RootHelper.ensureRadiosEnabled(context) }
                    }
                }
            )
        }
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    adaptive: AdaptiveMetrics,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Text(title, fontSize = adaptive.sp(13.5f), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
            Text(subtitle, fontSize = adaptive.sp(11f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
