package com.directbeam.wifishare

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.wifi.p2p.WifiP2pDevice
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat

/**
 * Entry point launched directly from the Android 15 System Share Sheet
 * when the user taps "Share via Wi-Fi Direct".
 */
class ShareDirectActivity : ComponentActivity() {

    private lateinit var wifiDirectManager: WifiDirectManager
    private var pendingUris: List<Uri> = emptyList()
    private var pendingText: String? = null
    private var preferredPeerAddress: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        wifiDirectManager = WifiDirectManager(this)
        extractIncomingSharePayload(intent)

        setContent {
            val scheme = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                dynamicLightColorScheme(this)
            } else {
                lightColorScheme()
            }

            MaterialTheme(colorScheme = scheme) {
                SharePickerScreen(
                    uris = pendingUris,
                    sharedText = pendingText,
                    preferredPeerAddress = preferredPeerAddress,
                    wifiDirectManager = wifiDirectManager,
                    onPeerSelected = { peer ->
                        connectAndSend(peer)
                    },
                    onDismiss = { finish() }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractIncomingSharePayload(intent)
    }

    override fun onResume() {
        super.onResume()
        wifiDirectManager.register()
        if (hasNearbyPermission()) {
            wifiDirectManager.discoverPeers()
        }
    }

    override fun onPause() {
        super.onPause()
        wifiDirectManager.unregister()
    }

    private fun extractIncomingSharePayload(intent: Intent?) {
        if (intent == null) return

        // If launched from a pinned Android 15 Direct Share shortcut
        preferredPeerAddress = intent.getStringExtra(Intent.EXTRA_SHORTCUT_ID)

        val uris = mutableListOf<Uri>()
        when (intent.action) {
            Intent.ACTION_SEND -> {
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                    ?.let { uris.add(it) }
                pendingText = intent.getStringExtra(Intent.EXTRA_TEXT)
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                IntentCompat.getParcelableArrayListExtra(
                    intent,
                    Intent.EXTRA_STREAM,
                    Uri::class.java
                )?.let { uris.addAll(it) }
            }
        }

        // Fallback to ClipData for Android 15 photo picker / multi-URI shares
        if (uris.isEmpty() && intent.clipData != null) {
            val clip = intent.clipData!!
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i).uri?.let { uris.add(it) }
            }
        }
        pendingUris = uris
    }

    private fun hasNearbyPermission(): Boolean {
        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.NEARBY_WIFI_DEVICES
        } else {
            Manifest.permission.ACCESS_FINE_LOCATION
        }
        return ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED
    }

    private fun connectAndSend(peer: WifiP2pDevice) {
        wifiDirectManager.connectToPeer(peer) { info ->
            val hostAddress = info.groupOwnerAddress?.hostAddress ?: return@connectToPeer
                    DirectShareShortcuts.publishPeerShortcut(
                        context = this@ShareDirectActivity,
                        deviceName = peer.deviceName,
                        deviceAddress = peer.deviceAddress
                    )
            val serviceIntent = Intent(this, FileTransferService::class.java).apply {
                action = FileTransferService.ACTION_SEND_FILES
                putExtra(FileTransferService.EXTRA_HOST_ADDRESS, hostAddress)
                putExtra(FileTransferService.EXTRA_PEER_NAME, peer.deviceName)
                putParcelableArrayListExtra(
                    FileTransferService.EXTRA_URIS,
                    ArrayList(pendingUris)
                )
                putExtra(FileTransferService.EXTRA_TEXT_PAYLOAD, pendingText)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(serviceIntent)
            } else {
                startService(serviceIntent)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SharePickerScreen(
    uris: List<Uri>,
    sharedText: String?,
    preferredPeerAddress: String?,
    wifiDirectManager: WifiDirectManager,
    onPeerSelected: (WifiP2pDevice) -> Unit,
    onDismiss: () -> Unit
) {
    val peers by wifiDirectManager.peers.collectAsState()
    val transferState by TransferStateBus.state.collectAsState()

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

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        if (granted.values.all { it }) {
            wifiDirectManager.discoverPeers()
        }
    }

    LaunchedEffect(Unit) {
        launcher.launch(requiredPermissions)
    }

    // Auto-select peer when launched via an Android 15 Direct Share shortcut
    LaunchedEffect(peers, preferredPeerAddress) {
        if (preferredPeerAddress != null) {
            peers.firstOrNull { it.deviceAddress == preferredPeerAddress }?.let { match ->
                onPeerSelected(match)
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Share via Wi-Fi Direct") },
                actions = {
                    TextButton(onClick = onDismiss) { Text("Close") }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            val summary = when {
                uris.size > 1 -> "${uris.size} files ready to beam over Wi-Fi Direct"
                uris.size == 1 -> "1 file ready to beam over Wi-Fi Direct"
                !sharedText.isNullOrBlank() -> "Text snippet ready to share"
                else -> "No share payload attached"
            }

            Text(
                text = summary,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )

            if (transferState.statusMessage.isNotEmpty()) {
                OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(transferState.statusMessage, style = MaterialTheme.typography.bodyMedium)
                        LinearProgressIndicator(
                            progress = { transferState.progress },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Select a nearby Android device",
                    style = MaterialTheme.typography.labelLarge
                )
                TextButton(onClick = { wifiDirectManager.discoverPeers() }) {
                    Text("Refresh")
                }
            }

            if (peers.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator()
                        Text(
                            text = "Scanning Wi-Fi Direct peers on 5/6 GHz…",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(peers, key = { it.deviceAddress }) { peer ->
                        ListItem(
                            headlineContent = { Text(peer.deviceName) },
                            supportingContent = { Text(peer.deviceAddress) },
                            trailingContent = { Text("Send") },
                            modifier = Modifier.clickable { onPeerSelected(peer) }
                        )
                        HorizontalDivider()
                    }
                }
            }
        }
    }
}
