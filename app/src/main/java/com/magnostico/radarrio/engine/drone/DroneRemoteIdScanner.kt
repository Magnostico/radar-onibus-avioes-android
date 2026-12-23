package com.magnostico.radarrio.engine.drone

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.net.wifi.aware.AttachCallback
import android.net.wifi.aware.DiscoverySessionCallback
import android.net.wifi.aware.PeerHandle
import android.net.wifi.aware.SubscribeConfig
import android.net.wifi.aware.SubscribeDiscoverySession
import android.net.wifi.aware.WifiAwareManager
import android.net.wifi.aware.WifiAwareSession
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import com.magnostico.radarrio.data.DroneScannerStatus
import com.magnostico.radarrio.data.DroneTransport
import java.nio.ByteBuffer

/**
 * Strictly passive OpenDroneID (Remote ID) hardware listener across:
 * 1) Bluetooth 4 Legacy + Bluetooth 5 Long Range (Coded PHY) Advertising (UUID 0xFFFA, AppCode 0x0D)
 * 2) Wi-Fi Beacon Vendor-Specific Information Elements (API 30+, EID 221, OUI FA:0B:BC, type 0x0D)
 * 3) Wi-Fi NAN / Wi-Fi Aware passive subscription ("org.opendroneid.remoteid")
 *
 * Gracefully degrades to whichever transports have hardware support + granted user permissions.
 * Never transmits, never connects, and never logs raw serial numbers.
 */
class DroneRemoteIdScanner(
    private val context: Context,
    private val onPacket: (sourceKey: String, transport: DroneTransport, rssiDbm: Int, packet: OpenDroneIdDecoder.DecodedPacket) -> Unit,
    private val onStatusChanged: (DroneScannerStatus) -> Unit,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val odidParcelUuid = ParcelUuid.fromString(OpenDroneIdDecoder.ODID_SERVICE_UUID_STR)

    private var running = false
    private var btScanner: BluetoothLeScanner? = null
    private var btCallback: ScanCallback? = null
    private var btActive = false

    private var wifiManager: WifiManager? = null
    private var wifiReceiver: BroadcastReceiver? = null
    private var wifiBeaconActive = false
    private var wifiThrottled = false
    private var wifiScanRunnable: Runnable? = null

    private var awareSession: WifiAwareSession? = null
    private var nanSubscribeSession: SubscribeDiscoverySession? = null
    private var wifiNanActive = false

    fun hasBluetoothPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun hasLocationPermission(): Boolean {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }

    fun hasNearbyWifiPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.NEARBY_WIFI_DEVICES) == PackageManager.PERMISSION_GRANTED
        } else {
            hasLocationPermission()
        }
    }

    fun currentStatus(): DroneScannerStatus {
        val pm = context.packageManager
        val btSupported = pm.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)
        val btAdapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        val btEnabled = runCatching { btAdapter?.isEnabled == true }.getOrDefault(false)
        val bt5Lr = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && btAdapter != null) {
                btAdapter.isLeCodedPhySupported && btAdapter.isLeExtendedAdvertisingSupported
            } else false
        }.getOrDefault(false)
        val wifiNanSupported = pm.hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE)

        val hasBtPerm = hasBluetoothPermission()
        val hasLocPerm = hasLocationPermission()
        val hasNearbyPerm = hasNearbyWifiPermission()

        val activeList = buildList {
            if (btActive) add(if (bt5Lr) "BT4+BT5 LR" else "BT4")
            if (wifiBeaconActive) add("Wi-Fi Beacon")
            if (wifiNanActive) add("Wi-Fi NAN")
        }

        val msg = when {
            !running -> "Escuta pausada pelo usuário"
            activeList.isNotEmpty() -> "Escutando Remote ID passivamente: ${activeList.joinToString(" • ")}"
            !hasBtPerm && !hasLocPerm -> "Conceda permissão de Bluetooth e/ou Localização para escutar Remote ID"
            !btEnabled && btSupported && !wifiBeaconActive -> "Ative o Bluetooth ou Wi-Fi para escutar sinais Remote ID"
            else -> "Nenhum transporte Bluetooth/Wi-Fi ativo no momento"
        }

        return DroneScannerStatus(
            scanning = running && activeList.isNotEmpty(),
            btSupported = btSupported,
            btEnabled = btEnabled,
            bt5LongRangeSupported = bt5Lr,
            btActive = btActive,
            wifiBeaconActive = wifiBeaconActive,
            wifiNanSupported = wifiNanSupported,
            wifiNanActive = wifiNanActive,
            hasBluetoothPermission = hasBtPerm,
            hasLocationPermission = hasLocPerm,
            hasNearbyWifiPermission = hasNearbyPerm,
            wifiThrottledHint = wifiThrottled,
            statusMessage = msg,
        )
    }

    fun start() {
        stop()
        running = true
        startBluetoothScan()
        startWifiBeaconScan()
        startWifiNanSubscribe()
        emitStatus()
    }

    fun stop() {
        running = false
        stopBluetoothScan()
        stopWifiBeaconScan()
        stopWifiNanSubscribe()
        emitStatus()
    }

    private fun emitStatus() {
        onStatusChanged(currentStatus())
    }

    @SuppressLint("MissingPermission")
    private fun startBluetoothScan() {
        btActive = false
        if (!hasBluetoothPermission()) return
        val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return
        val adapter = btManager.adapter ?: return
        if (!adapter.isEnabled) return
        val scanner = adapter.bluetoothLeScanner ?: return

        val supportsCodedPhy = runCatching {
            adapter.isLeCodedPhySupported && adapter.isLeExtendedAdvertisingSupported
        }.getOrDefault(false)

        val filter = ScanFilter.Builder()
            .setServiceData(
                odidParcelUuid,
                byteArrayOf(OpenDroneIdDecoder.ODID_APP_CODE),
                byteArrayOf(0xFF.toByte()),
            )
            .build()

        val settingsBuilder = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
        if (supportsCodedPhy) {
            settingsBuilder
                .setLegacy(false)
                .setPhy(ScanSettings.PHY_LE_ALL_SUPPORTED)
        }

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                handleBleResult(result)
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                results.forEach { handleBleResult(it) }
            }

            override fun onScanFailed(errorCode: Int) {
                btActive = false
                emitStatus()
            }
        }

        val started = runCatching {
            scanner.startScan(listOf(filter), settingsBuilder.build(), callback)
            true
        }.getOrElse {
            // Fallback to legacy-only BLE scan if extended PHY is rejected by chipset
            runCatching {
                val legacySettings = ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                    .build()
                scanner.startScan(listOf(filter), legacySettings, callback)
                true
            }.getOrDefault(false)
        }

        if (started) {
            btScanner = scanner
            btCallback = callback
            btActive = true
        }
    }

    private fun handleBleResult(result: ScanResult) {
        val record = result.scanRecord ?: return
        val data = record.getServiceData(odidParcelUuid) ?: return
        val decoded = OpenDroneIdDecoder.decodeBluetoothServiceData(data) ?: return
        val transport = if (!result.isLegacy) DroneTransport.BT5_LR else DroneTransport.BT4
        val sourceKey = "ble_${result.device?.address ?: "anon"}"
        onPacket(sourceKey, transport, result.rssi, decoded)
    }

    @SuppressLint("MissingPermission")
    private fun stopBluetoothScan() {
        val cb = btCallback
        val sc = btScanner
        btCallback = null
        btScanner = null
        btActive = false
        if (cb != null && sc != null) {
            runCatching { sc.stopScan(cb) }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startWifiBeaconScan() {
        wifiBeaconActive = false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        if (!hasLocationPermission()) return
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
        if (!wm.isWifiEnabled) return

        wifiManager = wm
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                parseWifiScanResults(wm)
            }
        }
        wifiReceiver = receiver
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION), Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.registerReceiver(receiver, IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION))
            }
            wifiBeaconActive = true
        }

        // Parse any cached scan results immediately, then poll gently respecting Android Wi-Fi throttling
        parseWifiScanResults(wm)
        val runnable = object : Runnable {
            override fun run() {
                if (!running) return
                @Suppress("DEPRECATION")
                val ok = runCatching { wm.startScan() }.getOrDefault(false)
                if (!ok) {
                    wifiThrottled = true
                    emitStatus()
                }
                parseWifiScanResults(wm)
                // Respect Android 9+ throttle (4 scans / 2 min = 1 scan every ~32 s unless user disabled throttle)
                mainHandler.postDelayed(this, 15_000L)
            }
        }
        wifiScanRunnable = runnable
        mainHandler.post(runnable)
    }

    @SuppressLint("MissingPermission")
    private fun parseWifiScanResults(wm: WifiManager) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val results = runCatching { wm.scanResults }.getOrNull() ?: return
        for (sr in results) {
            val ies = runCatching { sr.informationElements }.getOrNull() ?: continue
            for (ie in ies) {
                if (ie.id != OpenDroneIdDecoder.ODID_WIFI_BEACON_EID) continue
                val buf: ByteBuffer = ie.bytes ?: continue
                val bytes = ByteArray(buf.remaining())
                buf.duplicate().get(bytes)
                val decoded = OpenDroneIdDecoder.decodeWifiBeaconVendorIe(bytes) ?: continue
                val sourceKey = "wifi_${sr.BSSID ?: "anon"}"
                onPacket(sourceKey, DroneTransport.WIFI_BEACON, sr.level, decoded)
            }
        }
    }

    private fun stopWifiBeaconScan() {
        wifiScanRunnable?.let { mainHandler.removeCallbacks(it) }
        wifiScanRunnable = null
        wifiReceiver?.let { r -> runCatching { context.unregisterReceiver(r) } }
        wifiReceiver = null
        wifiManager = null
        wifiBeaconActive = false
    }

    @SuppressLint("MissingPermission")
    private fun startWifiNanSubscribe() {
        wifiNanActive = false
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE)) return
        if (!hasNearbyWifiPermission()) return
        val awareMgr = context.getSystemService(Context.WIFI_AWARE_SERVICE) as? WifiAwareManager ?: return
        if (!awareMgr.isAvailable) return

        runCatching {
            awareMgr.attach(object : AttachCallback() {
                override fun onAttached(session: WifiAwareSession) {
                    if (!running) {
                        runCatching { session.close() }
                        return
                    }
                    awareSession = session
                    val subCfg = SubscribeConfig.Builder()
                        .setServiceName(OpenDroneIdDecoder.ODID_NAN_SERVICE_NAME)
                        .setSubscribeType(SubscribeConfig.SUBSCRIBE_TYPE_PASSIVE)
                        .build()
                    runCatching {
                        session.subscribe(subCfg, object : DiscoverySessionCallback() {
                            override fun onSubscribeStarted(subSession: SubscribeDiscoverySession) {
                                nanSubscribeSession = subSession
                                wifiNanActive = true
                                emitStatus()
                            }

                            override fun onServiceDiscovered(
                                peerHandle: PeerHandle,
                                serviceSpecificInfo: ByteArray?,
                                matchFilter: MutableList<ByteArray>?,
                            ) {
                                val ssi = serviceSpecificInfo ?: return
                                val decoded = OpenDroneIdDecoder.decodeWifiNanServiceInfo(ssi) ?: return
                                val sourceKey = "nan_${peerHandle.hashCode()}"
                                onPacket(sourceKey, DroneTransport.WIFI_NAN, -70, decoded)
                            }

                            override fun onSessionTerminated() {
                                wifiNanActive = false
                                emitStatus()
                            }
                        }, mainHandler)
                    }
                }

                override fun onAttachFailed() {
                    wifiNanActive = false
                    emitStatus()
                }
            }, mainHandler)
        }
    }

    private fun stopWifiNanSubscribe() {
        runCatching { nanSubscribeSession?.close() }
        nanSubscribeSession = null
        runCatching { awareSession?.close() }
        awareSession = null
        wifiNanActive = false
    }
}
