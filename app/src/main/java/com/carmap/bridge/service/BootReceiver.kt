package com.carmap.bridge.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import com.carmap.bridge.MainActivity
import com.carmap.bridge.data.AppPreferences
import com.carmap.bridge.data.BridgeRepository
import com.carmap.bridge.network.CarBridgeConnectionManager
import com.carmap.bridge.util.RootHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action !in SUPPORTED_ACTIONS) return

        // Ignore Bluetooth turning OFF
        if (action == BluetoothAdapter.ACTION_STATE_CHANGED) {
            val btState = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
            if (btState != BluetoothAdapter.STATE_ON) return
        }

        // Upgrade repository from Direct Boot mirror to full CE storage as soon as unlocked
        if (AppPreferences.isUserUnlocked(context)) {
            runCatching { BridgeRepository.init(context) }
        }

        // 1) Android Box role: auto-start & keep BoxReceiverService alive (+ optional UI auto-open)
        if (AppPreferences.shouldAutoStartOnBoot(context)) {
            var directStartOk = false
            runCatching {
                runCatching { BridgeRepository.init(context) }
                if (!BoxReceiverService.isRunning) {
                    Log.i("CarBridgeBoot", "Auto-starting BoxReceiverService on $action")
                    BoxReceiverService.start(context)
                    AppPreferences.recordBootAutoStart(context, shortTriggerName(action))
                } else if (action == BluetoothAdapter.ACTION_STATE_CHANGED || action == Intent.ACTION_USER_UNLOCKED) {
                    BoxReceiverService.refreshBle(context)
                }
                BoxWatchdogJobService.schedule(context)
                directStartOk = true
            }.onFailure { err ->
                Log.w("CarBridgeBoot", "Direct FGS start deferred on $action: ${err.message}")
                BoxWatchdogJobService.schedule(context)
                BoxWatchdogJobService.triggerImmediate(context, delayMs = 2_000L)
                scheduleAlarmRetry(context, delayMs = 5_000L)
            }

            val shouldLaunchUi = action in UI_BOOT_LAUNCH_ACTIONS &&
                AppPreferences.isUserUnlocked(context) &&
                AppPreferences.shouldAutoLaunchUiOnBoot(context)
            val useRootFallback = (!directStartOk || shouldLaunchUi) &&
                AppPreferences.isRootModeEnabledForBoot(context)

            var uiLaunchedDirectly = false
            if (shouldLaunchUi && (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || Settings.canDrawOverlays(context))) {
                uiLaunchedDirectly = runCatching {
                    val launchIntent = Intent(context, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    }
                    context.startActivity(launchIntent)
                    true
                }.getOrDefault(false)
            }

            if (useRootFallback && (!directStartOk || (shouldLaunchUi && !uiLaunchedDirectly))) {
                val pending = goAsync()
                val appCtx = context.applicationContext
                CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                    try {
                        withTimeoutOrNull(8_000L) {
                            if (!directStartOk && !BoxReceiverService.isRunning) {
                                val rootOk = RootHelper.startBoxServiceViaRoot(appCtx.packageName)
                                if (rootOk) {
                                    AppPreferences.recordBootAutoStart(appCtx, "${shortTriggerName(action)}·Root")
                                }
                            }
                            if (shouldLaunchUi && !uiLaunchedDirectly) {
                                RootHelper.launchMainActivityViaRoot(appCtx.packageName)
                            }
                        }
                    } finally {
                        pending.finish()
                    }
                }
            }
            return
        }

        // 2) Phone role: zero-touch background auto-connect when entering car (BT ACL / BT ON / Boot)
        if (action in PHONE_AUTO_CONNECT_ACTIONS && AppPreferences.shouldAutoConnectOnPhone(context)) {
            val pending = goAsync()
            val appCtx = context.applicationContext
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                try {
                    withTimeoutOrNull(8_500L) {
                        BridgeRepository.init(appCtx)
                        CarBridgeConnectionManager.triggerBackgroundAutoConnect(
                            context = appCtx,
                            trigger = shortTriggerName(action)
                        )
                    }
                } catch (e: Exception) {
                    Log.w("CarBridgeBoot", "Phone auto-connect burst failed: ${e.message}")
                } finally {
                    pending.finish()
                }
            }
        }
    }

    private fun scheduleAlarmRetry(context: Context, delayMs: Long) {
        runCatching {
            val restartIntent = Intent(context, BootReceiver::class.java).apply {
                action = ACTION_SERVICE_RESTART
            }
            val pi = PendingIntent.getBroadcast(
                context,
                48292,
                restartIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            am?.setAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + delayMs,
                pi
            )
        }
    }

    private fun shortTriggerName(action: String): String = when (action) {
        BluetoothDevice.ACTION_ACL_CONNECTED -> "BT_CAR"
        BluetoothAdapter.ACTION_STATE_CHANGED -> "BT_ON"
        Intent.ACTION_LOCKED_BOOT_COMPLETED -> "DIRECT_BOOT"
        Intent.ACTION_BOOT_COMPLETED -> "BOOT"
        Intent.ACTION_USER_UNLOCKED -> "UNLOCK"
        Intent.ACTION_POWER_CONNECTED -> "ACC_POWER"
        Intent.ACTION_MY_PACKAGE_REPLACED -> "OTA_UPDATE"
        ACTION_SERVICE_RESTART -> "RESTART"
        else -> action.substringAfterLast('.')
    }

    companion object {
        const val ACTION_SERVICE_RESTART = "com.carmap.bridge.ACTION_SERVICE_RESTART"

        private val UI_BOOT_LAUNCH_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_USER_UNLOCKED,
            "android.intent.action.QUICKBOOT_POWERON",
            "com.htc.intent.action.QUICKBOOT_POWERON"
        )

        private val PHONE_AUTO_CONNECT_ACTIONS = setOf(
            BluetoothDevice.ACTION_ACL_CONNECTED,
            BluetoothAdapter.ACTION_STATE_CHANGED,
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED
        )

        private val SUPPORTED_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            Intent.ACTION_USER_UNLOCKED,
            Intent.ACTION_POWER_CONNECTED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            BluetoothDevice.ACTION_ACL_CONNECTED,
            BluetoothAdapter.ACTION_STATE_CHANGED,
            ACTION_SERVICE_RESTART,
            "android.intent.action.QUICKBOOT_POWERON",
            "com.htc.intent.action.QUICKBOOT_POWERON"
        )
    }
}
