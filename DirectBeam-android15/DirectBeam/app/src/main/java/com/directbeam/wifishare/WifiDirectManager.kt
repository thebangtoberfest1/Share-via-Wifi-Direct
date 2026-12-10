package com.directbeam.wifishare

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Manages Android 15 WifiP2pManager discovery, receiver registration
 * (using RECEIVER_NOT_EXPORTED), group negotiation, and peer lists.
 */
class WifiDirectManager(private val context: Context) {

    private val manager: WifiP2pManager =
        context.getSystemService(Context.WIFI_P2P_SERVICE) as WifiP2pManager
    private val channel: WifiP2pManager.Channel =
        manager.initialize(context, context.mainLooper, null)

    private val _isP2pEnabled = MutableStateFlow(true)
    val isP2pEnabled: StateFlow<Boolean> = _isP2pEnabled.asStateFlow()

    private val _peers = MutableStateFlow<List<WifiP2pDevice>>(emptyList())
    val peers: StateFlow<List<WifiP2pDevice>> = _peers.asStateFlow()

    private var onConnectedCallback: ((WifiP2pInfo) -> Unit)? = null
    private var isRegistered = false

    private val intentFilter = IntentFilter().apply {
        addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
        addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
        addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
        addAction(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION)
    }

    private val receiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                    val state = intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, -1)
                    _isP2pEnabled.value = (state == WifiP2pManager.WIFI_P2P_STATE_ENABLED)
                }

                WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> {
                    manager.requestPeers(channel) { peerList ->
                        _peers.value = peerList.deviceList.toList()
                    }
                }

                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                    manager.requestConnectionInfo(channel) { info ->
                        if (info.groupFormed) {
                            onConnectedCallback?.invoke(info)
                            onConnectedCallback = null
                        }
                    }
                }
            }
        }
    }

    fun register() {
        if (isRegistered) return
        // Android 14/15 requires explicit RECEIVER_NOT_EXPORTED flag for runtime receivers
        ContextCompat.registerReceiver(
            context,
            receiver,
            intentFilter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        isRegistered = true
    }

    fun unregister() {
        if (!isRegistered) return
        runCatching { context.unregisterReceiver(receiver) }
        isRegistered = false
    }

    @SuppressLint("MissingPermission")
    fun discoverPeers() {
        manager.discoverPeers(channel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                TransferStateBus.update("Scanning for nearby Wi-Fi Direct peers…", 0f)
            }

            override fun onFailure(reasonCode: Int) {
                TransferStateBus.update("Peer discovery failed (code $reasonCode)", 0f)
            }
        })
    }

    @SuppressLint("MissingPermission")
    fun connectToPeer(device: WifiP2pDevice, onConnected: (WifiP2pInfo) -> Unit) {
        onConnectedCallback = onConnected
        val config = WifiP2pConfig().apply {
            deviceAddress = device.deviceAddress
            wps.setup = WpsInfo.PBC
            groupOwnerIntent = 0 // Prefer receiver as Group Owner (192.168.49.1)
        }
        TransferStateBus.update("Connecting to ${device.deviceName}…", 0.05f)
        manager.connect(channel, config, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                TransferStateBus.update("Negotiating P2P link with ${device.deviceName}…", 0.1f)
            }

            override fun onFailure(reason: Int) {
                TransferStateBus.update("Connection failed (code $reason)", 0f)
            }
        })
    }

    @SuppressLint("MissingPermission")
    fun createGroupAsReceiver() {
        manager.createGroup(channel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                TransferStateBus.update("Ready to receive on port 8988", 0f)
            }

            override fun onFailure(reason: Int) {
                TransferStateBus.update("Waiting for incoming P2P connection…", 0f)
            }
        })
    }
}
