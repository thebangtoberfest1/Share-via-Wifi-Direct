package com.directbeam.wifishare

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat

/**
 * Main launcher screen for receiving incoming Wi-Fi Direct transfers
 * and verifying Android 15 runtime permissions.
 */
class MainActivity : ComponentActivity() {

    private lateinit var wifiDirectManager: WifiDirectManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        wifiDirectManager = WifiDirectManager(this)

        setContent {
            MaterialTheme(colorScheme = dynamicLightOrDefaultColorScheme(this)) {
                ReceiverHomeScreen(
                    wifiDirectManager = wifiDirectManager,
                    onStartReceiveService = {
                        val intent = Intent(this, FileTransferService::class.java).apply {
                            action = FileTransferService.ACTION_START_RECEIVER
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            startForegroundService(intent)
                        } else {
                            startService(intent)
                        }
                    }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        wifiDirectManager.register()
    }

    override fun onPause() {
        super.onPause()
        wifiDirectManager.unregister()
    }
}

@Composable
private fun dynamicLightOrDefaultColorScheme(context: android.content.Context): ColorScheme {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        dynamicLightColorScheme(context)
    } else {
        lightColorScheme()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReceiverHomeScreen(
    wifiDirectManager: WifiDirectManager,
    onStartReceiveService: () -> Unit
) {
    val context = LocalContext.current
    val peers by wifiDirectManager.peers.collectAsState()
    val isP2pEnabled by wifiDirectManager.isP2pEnabled.collectAsState()
    val transferState by TransferStateBus.state.collectAsState()
    var isListening by remember { mutableStateOf(false) }

    val requiredPermissions = remember {
        buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.NEARBY_WIFI_DEVICES)
                add(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
            }
        }.toTypedArray()
    }

    var hasPermissions by remember {
        mutableStateOf(
            requiredPermissions.all {
                ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
            }
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        hasPermissions = results.values.all { it }
        if (hasPermissions) {
            wifiDirectManager.discoverPeers()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("DirectBeam") })
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = "Share from any app using \"Share via Wi-Fi Direct\" in the Android 15 Share Sheet, or enable Receive Mode below.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (!hasPermissions) {
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Nearby Wi-Fi permission required",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Android 15 uses NEARBY_WIFI_DEVICES (neverForLocation) to discover peers without accessing your GPS location.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Button(onClick = { permissionLauncher.launch(requiredPermissions) }) {
                            Text("Grant Nearby Wi-Fi Access")
                        }
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Button(
                        onClick = {
                            isListening = true
                            wifiDirectManager.createGroupAsReceiver()
                            onStartReceiveService()
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (isListening) "Listening on Port 8988" else "Enable Receive Mode")
                    }
                    OutlinedButton(
                        onClick = { wifiDirectManager.discoverPeers() }
                    ) {
                        Text("Scan Peers")
                    }
                }
            }

            if (transferState.statusMessage.isNotEmpty()) {
                OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = transferState.statusMessage,
                            style = MaterialTheme.typography.titleSmall
                        )
                        if (transferState.progress in 0.01f..0.99f) {
                            LinearProgressIndicator(
                                progress = { transferState.progress },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }

            Text(
                text = if (isP2pEnabled) "Nearby Wi-Fi Direct Devices (${peers.size})" else "Turn on Wi-Fi to discover devices",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )

            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(peers, key = { it.deviceAddress }) { peer ->
                    ListItem(
                        headlineContent = { Text(peer.deviceName) },
                        supportingContent = { Text(peer.deviceAddress) },
                        trailingContent = {
                            Text(
                                text = "Ready",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    )
                    HorizontalDivider()
                }
            }
        }
    }
}
