package com.magnostico.radarrio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DirectionsBus
import androidx.compose.material.icons.filled.Flight
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.NightsStay
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.core.content.ContextCompat
import com.magnostico.radarrio.ui.components.MapCameraCommand
import com.magnostico.radarrio.ui.screens.BusesTabScreen
import com.magnostico.radarrio.ui.screens.DronesTabScreen
import com.magnostico.radarrio.ui.screens.FlightsTabScreen
import com.magnostico.radarrio.ui.screens.MapTabScreen
import com.magnostico.radarrio.ui.screens.SettingsHistoryScreen
import com.magnostico.radarrio.ui.screens.SkyTabScreen
import com.magnostico.radarrio.ui.theme.RadarColors
import com.magnostico.radarrio.ui.theme.RadarRioTheme

class MainActivity : ComponentActivity() {
    private val viewModel: RadarViewModel by viewModels()
    private var pendingCameraCallback: ((MapCameraCommand) -> Unit)? = null

    private val locationPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        val granted = perms[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            perms[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (granted) {
            fetchCurrentGpsLocation()
        } else {
            Toast.makeText(this, "Permissão de localização negada.", Toast.LENGTH_SHORT).show()
        }
        viewModel.onDronePermissionsUpdated()
    }

    private val dronePermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        viewModel.onDronePermissionsUpdated()
    }

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            Toast.makeText(this, "Permissão de notificação negada — alertas ficarão só na tela.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun ensureNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun requestDronePermissions() {
        val perms = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_SCAN)
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.NEARBY_WIFI_DEVICES)
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        dronePermLauncher.launch(perms.toTypedArray())
    }

    private fun openWifiThrottleSettings() {
        val devIntent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
        val ok = runCatching {
            startActivity(devIntent)
            true
        }.getOrDefault(false)
        if (!ok) {
            runCatching { startActivity(Intent(Settings.ACTION_SETTINGS)) }
            Toast.makeText(
                this,
                "Ative 'Opções do desenvolvedor' em Sobre o telefone para ajustar a limitação de Wi-Fi.",
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }

        val openSkyOnLaunch = intent?.getBooleanExtra(com.magnostico.radarrio.alerts.SkyAlertWorker.EXTRA_OPEN_SKY_TAB, false) == true
        val openDronesOnLaunch = intent?.getBooleanExtra(com.magnostico.radarrio.alerts.DroneAlertNotifier.EXTRA_OPEN_DRONES_TAB, false) == true

        setContent {
            RadarRioTheme {
                val snapshot by viewModel.snapshot.collectAsState()
                val skySnapshot by viewModel.skySnapshot.collectAsState()
                val droneSnapshot by viewModel.droneSnapshot.collectAsState()
                var currentTab by remember {
                    mutableIntStateOf(
                        when {
                            openDronesOnLaunch -> 3
                            openSkyOnLaunch -> 4
                            else -> 0
                        }
                    )
                }
                var cameraCommand by remember { mutableStateOf<MapCameraCommand?>(null) }
                var pendingSkyPointTargetId by remember { mutableStateOf<String?>(null) }

                LaunchedEffect(snapshot.config.manterTelaLigada) {
                    if (snapshot.config.manterTelaLigada) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                }

                Scaffold(
                    containerColor = RadarColors.Bg,
                    topBar = {
                        if (currentTab == 3 || currentTab == 4) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(RadarColors.Panel)
                                    .statusBarsPadding(),
                            )
                        } else {
                            RadarTopBar(
                                snapshot = snapshot,
                                onSelectMode = { mode ->
                                    viewModel.updateConfig { it.copy(modoOled = mode) }
                                    when (mode) {
                                        com.magnostico.radarrio.data.OledMode.SO_AVIOES -> {
                                            cameraCommand = MapCameraCommand.FitAirAlertCircle(
                                                snapshot.config.homeLat,
                                                snapshot.config.homeLon,
                                                snapshot.config.alertaAviaoM,
                                            )
                                        }
                                        com.magnostico.radarrio.data.OledMode.SO_ONIBUS -> {
                                            cameraCommand = MapCameraCommand.CenterZoom(
                                                snapshot.config.homeLat,
                                                snapshot.config.homeLon,
                                                16.0,
                                            )
                                        }
                                        com.magnostico.radarrio.data.OledMode.MISTO -> Unit
                                    }
                                },
                            )
                        }
                    },
                    bottomBar = {
                        NavigationBar(
                            containerColor = RadarColors.Panel,
                            tonalElevation = 0.dp,
                        ) {
                            NavigationBarItem(
                                selected = currentTab == 0,
                                onClick = { currentTab = 0 },
                                icon = { Icon(Icons.Default.Map, null) },
                                label = { Text("Mapa", fontSize = 9.5.sp, maxLines = 1) },
                            )
                            NavigationBarItem(
                                selected = currentTab == 1,
                                onClick = { currentTab = 1 },
                                icon = {
                                    BadgedBox(
                                        badge = {
                                            if (snapshot.buses.any { it.emAlerta }) {
                                                Badge(containerColor = RadarColors.Red) {
                                                    Text("${snapshot.buses.size}", fontSize = 8.sp)
                                                }
                                            } else if (snapshot.buses.isNotEmpty()) {
                                                Badge(containerColor = RadarColors.Border) {
                                                    Text("${snapshot.buses.size}", fontSize = 8.sp)
                                                }
                                            }
                                        },
                                    ) {
                                        Icon(Icons.Default.DirectionsBus, null)
                                    }
                                },
                                label = { Text("Ônibus", fontSize = 9.5.sp, maxLines = 1) },
                            )
                            NavigationBarItem(
                                selected = currentTab == 2,
                                onClick = { currentTab = 2 },
                                icon = {
                                    BadgedBox(
                                        badge = {
                                            if (snapshot.flights.any { it.emAlerta }) {
                                                Badge(containerColor = RadarColors.Magenta) {
                                                    Text("${snapshot.flights.size}", fontSize = 8.sp)
                                                }
                                            } else if (snapshot.flights.isNotEmpty()) {
                                                Badge(containerColor = RadarColors.Border) {
                                                    Text("${snapshot.flights.size}", fontSize = 8.sp)
                                                }
                                            }
                                        },
                                    ) {
                                        Icon(Icons.Default.Flight, null)
                                    }
                                },
                                label = { Text("Aviões", fontSize = 9.5.sp, maxLines = 1) },
                            )
                            NavigationBarItem(
                                selected = currentTab == 3,
                                onClick = { currentTab = 3 },
                                icon = {
                                    BadgedBox(
                                        badge = {
                                            val activeDrones = droneSnapshot.drones.count { !it.signalLost }
                                            if (activeDrones > 0) {
                                                Badge(
                                                    containerColor = if (droneSnapshot.drones.any { it.inAlertRadius }) Color(0xFF10B981) else RadarColors.Cyan,
                                                ) {
                                                    Text("$activeDrones", fontSize = 8.sp)
                                                }
                                            }
                                        },
                                    ) {
                                        Icon(Icons.Default.Sensors, null)
                                    }
                                },
                                label = { Text("Drones", fontSize = 9.5.sp, maxLines = 1) },
                            )
                            NavigationBarItem(
                                selected = currentTab == 4,
                                onClick = { currentTab = 4 },
                                icon = {
                                    BadgedBox(
                                        badge = {
                                            if (skySnapshot.tonightEvents.any {
                                                    (it.visibility?.score ?: 0.0) >= skySnapshot.skyConfig.alertMinScore.toDouble()
                                                }
                                            ) {
                                                Badge(containerColor = RadarColors.Cyan)
                                            }
                                        },
                                    ) {
                                        Icon(Icons.Default.NightsStay, null)
                                    }
                                },
                                label = { Text("Céu", fontSize = 9.5.sp, maxLines = 1) },
                            )
                            NavigationBarItem(
                                selected = currentTab == 5,
                                onClick = { currentTab = 5 },
                                icon = { Icon(Icons.Default.Tune, null) },
                                label = { Text("Ajustes", fontSize = 9.5.sp, maxLines = 1) },
                            )
                        }
                    },
                ) { innerPadding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding),
                    ) {
                        // Keep the single MapView alive across tab switches (zero leaks, zero SQLite stalls, instant switching!)
                        MapTabScreen(
                            snapshot = snapshot,
                            droneSnapshot = droneSnapshot,
                            isVisible = currentTab == 0,
                            cameraCommand = cameraCommand,
                            onIssueCamera = { cameraCommand = it },
                            onRequestGpsHome = {
                                pendingCameraCallback = { cameraCommand = it }
                                requestGpsHome()
                            },
                            onSetHomeCoords = { lat, lon, label ->
                                viewModel.updateConfig {
                                    it.copy(homeLat = lat, homeLon = lon, homeLabel = label)
                                }
                                Toast.makeText(this@MainActivity, "Ponto de referência atualizado!", Toast.LENGTH_SHORT).show()
                            },
                            onChangeMapStyle = { style ->
                                viewModel.updateConfig { it.copy(mapStyle = style) }
                            },
                            onForceRefresh = { viewModel.forceRefresh() },
                            onPointDroneInSky = { drone ->
                                pendingSkyPointTargetId = "drone_${drone.id}"
                                currentTab = 4
                            },
                        )

                        if (currentTab != 0) {
                            Surface(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .zIndex(2f),
                                color = RadarColors.Bg,
                            ) {
                                when (currentTab) {
                                    1 -> BusesTabScreen(
                                        snapshot = snapshot,
                                        onFocusBusOnMap = { bus ->
                                            cameraCommand = MapCameraCommand.CenterZoom(bus.lat, bus.lon, 17.0)
                                            currentTab = 0
                                        },
                                        onTestBus = { viewModel.triggerTestBus() },
                                        onTestFlight = { viewModel.triggerTestFlight() },
                                        onToggleMute = {
                                            viewModel.updateConfig { it.copy(silenciarAlertas = !it.silenciarAlertas) }
                                        },
                                    )
                                    2 -> FlightsTabScreen(
                                        snapshot = snapshot,
                                        onFocusFlightOnMap = { fl ->
                                            cameraCommand = MapCameraCommand.CenterZoom(fl.lat, fl.lon, 12.5)
                                            currentTab = 0
                                        },
                                    )
                                    3 -> DronesTabScreen(
                                        snapshot = droneSnapshot,
                                        observerLabel = snapshot.config.homeLabel,
                                        onRequestPermissions = { requestDronePermissions() },
                                        onOpenWifiThrottleSettings = { openWifiThrottleSettings() },
                                        onRequestGpsLocation = {
                                            pendingCameraCallback = null
                                            requestGpsHome()
                                        },
                                        onPickLocationOnMap = {
                                            currentTab = 0
                                            Toast.makeText(
                                                this@MainActivity,
                                                "Toque em 📌 Mover e depois no local desejado no mapa.",
                                                Toast.LENGTH_LONG,
                                            ).show()
                                        },
                                        onUpdateConfig = { transform ->
                                            val next = transform(droneSnapshot.config)
                                            if (next.alertsEnabled && !droneSnapshot.config.alertsEnabled) {
                                                ensureNotificationPermissionIfNeeded()
                                            }
                                            viewModel.updateDroneConfig(transform)
                                        },
                                        onFocusDroneOnMap = { drone ->
                                            if (drone.lat != null && drone.lon != null) {
                                                cameraCommand = MapCameraCommand.CenterZoom(drone.lat, drone.lon, 16.5)
                                                currentTab = 0
                                            }
                                        },
                                        onPointDroneInSky = { drone ->
                                            pendingSkyPointTargetId = "drone_${drone.id}"
                                            currentTab = 4
                                        },
                                    )
                                    4 -> SkyTabScreen(
                                        snapshot = skySnapshot,
                                        trackedSatellites = viewModel.getTrackedSatellites(),
                                        flights = snapshot.flights,
                                        drones = if (droneSnapshot.config.showInSkyView) droneSnapshot.drones else emptyList(),
                                        externalPointTargetId = pendingSkyPointTargetId,
                                        onExternalTargetConsumed = { pendingSkyPointTargetId = null },
                                        onSelectInstrument = { inst ->
                                            viewModel.updateSkyConfig { it.copy(instrument = inst) }
                                        },
                                        onToggleWatchEvent = { ev ->
                                            if (!ev.isWatched) ensureNotificationPermissionIfNeeded()
                                            viewModel.toggleWatchSkyEvent(ev.id)
                                        },
                                        onRequestGpsLocation = {
                                            pendingCameraCallback = null
                                            requestGpsHome()
                                        },
                                        onPickLocationOnMap = {
                                            currentTab = 0
                                            Toast.makeText(
                                                this@MainActivity,
                                                "Toque em 📌 Mover e depois no local desejado no mapa.",
                                                Toast.LENGTH_LONG,
                                            ).show()
                                        },
                                        onForceRefresh = { viewModel.forceRefreshSky() },
                                        onUpdateSkyConfig = { transform ->
                                            val preview = transform(skySnapshot.skyConfig)
                                            if (preview.alertsEnabled && !skySnapshot.skyConfig.alertsEnabled) {
                                                ensureNotificationPermissionIfNeeded()
                                            }
                                            viewModel.updateSkyConfig(transform)
                                        },
                                    )
                                    5 -> SettingsHistoryScreen(
                                        snapshot = snapshot,
                                        onUpdateConfig = { viewModel.updateConfig(it) },
                                        onRequestGpsHome = {
                                            pendingCameraCallback = {
                                                cameraCommand = it
                                                currentTab = 0
                                            }
                                            requestGpsHome()
                                        },
                                        onResetBusCounter = { viewModel.resetBusCounter() },
                                        onResetFlightCounter = { viewModel.resetFlightCounter() },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun requestGpsHome() {
        val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (fine || coarse) {
            fetchCurrentGpsLocation()
        } else {
            locationPermLauncher.launch(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            )
        }
    }

    @SuppressLint("MissingPermission")
    private fun fetchCurrentGpsLocation() {
        val lm = getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .filter { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }

        val bestLast: Location? = providers
            .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.time }

        if (bestLast != null && (System.currentTimeMillis() - bestLast.time) < 120_000L) {
            applyGpsLocation(bestLast)
            return
        }

        val provider = providers.firstOrNull()
        if (provider == null) {
            Toast.makeText(this, "Ative o GPS do celular para usar sua localização.", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, "Obtendo localização GPS...", Toast.LENGTH_SHORT).show()
        val listener = object : LocationListener {
            override fun onLocationChanged(loc: Location) {
                lm.removeUpdates(this)
                applyGpsLocation(loc)
            }
            @Deprecated("Deprecated in Android API")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        }
        runCatching { lm.requestLocationUpdates(provider, 0L, 0f, listener) }
    }

    private fun applyGpsLocation(loc: Location) {
        viewModel.updateConfig {
            it.copy(
                homeLat = loc.latitude,
                homeLon = loc.longitude,
                homeLabel = "GPS do celular (${"%.4f".format(loc.latitude)}, ${"%.4f".format(loc.longitude)})",
            )
        }
        if (loc.hasAltitude()) {
            viewModel.onUserAltitudeUpdated(loc.altitude)
        }
        pendingCameraCallback?.invoke(MapCameraCommand.CenterZoom(loc.latitude, loc.longitude, 16.0))
        pendingCameraCallback = null
        Toast.makeText(this, "Ponto atualizado para seu GPS atual!", Toast.LENGTH_SHORT).show()
    }
}

@Composable
private fun RadarTopBar(
    snapshot: com.magnostico.radarrio.data.RadarSnapshot,
    onSelectMode: (com.magnostico.radarrio.data.OledMode) -> Unit,
) {
    Surface(
        color = RadarColors.Panel,
        shadowElevation = 2.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "Radar ${snapshot.config.filtroLinha.ifBlank { "Rio" }} + Aviões",
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 15.5.sp,
                            color = RadarColors.Text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Surface(color = RadarColors.Green, shape = CircleShape) {
                            Text(
                                "1Hz",
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color(0xFF04220E),
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                            )
                        }
                    }
                    Text(
                        snapshot.config.homeLabel,
                        fontSize = 11.sp,
                        color = RadarColors.Muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    StatusDotPill("🚌", snapshot.busStatus.ok)
                    StatusDotPill("✈", snapshot.flightStatus.ok)
                }
            }

            // Instant Mode Switcher (Só Ônibus | Só Aviões | Ambos)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
                    .background(RadarColors.Bg)
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                ModeSwitchPill(
                    label = "🚌 Só Ônibus",
                    selected = snapshot.config.modoOled == com.magnostico.radarrio.data.OledMode.SO_ONIBUS,
                    activeBg = Color(0xFF1D4ED8),
                    activeBorder = Color(0xFF60A5FA),
                    modifier = Modifier.weight(1f),
                    onClick = { onSelectMode(com.magnostico.radarrio.data.OledMode.SO_ONIBUS) },
                )
                ModeSwitchPill(
                    label = "✈️ Só Aviões",
                    selected = snapshot.config.modoOled == com.magnostico.radarrio.data.OledMode.SO_AVIOES,
                    activeBg = Color(0xFF7E22CE),
                    activeBorder = Color(0xFFD8B4FE),
                    modifier = Modifier.weight(1f),
                    onClick = { onSelectMode(com.magnostico.radarrio.data.OledMode.SO_AVIOES) },
                )
                ModeSwitchPill(
                    label = "🔀 Ambos",
                    selected = snapshot.config.modoOled == com.magnostico.radarrio.data.OledMode.MISTO,
                    activeBg = Color(0xFF0F766E),
                    activeBorder = Color(0xFF5EEAD4),
                    modifier = Modifier.weight(1f),
                    onClick = { onSelectMode(com.magnostico.radarrio.data.OledMode.MISTO) },
                )
            }
        }
    }
}

@Composable
private fun ModeSwitchPill(
    label: String,
    selected: Boolean,
    activeBg: Color,
    activeBorder: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
        color = if (selected) activeBg else Color.Transparent,
        border = if (selected) androidx.compose.foundation.BorderStroke(1.dp, activeBorder) else null,
    ) {
        Box(
            modifier = Modifier.padding(vertical = 6.dp, horizontal = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                fontSize = 11.5.sp,
                fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold,
                color = if (selected) Color.White else RadarColors.Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun StatusDotPill(icon: String, ok: Boolean) {
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(RadarColors.Card)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(if (ok) RadarColors.Green else RadarColors.Amber),
        )
        Text(icon, fontSize = 11.sp, color = RadarColors.Text)
    }
}
