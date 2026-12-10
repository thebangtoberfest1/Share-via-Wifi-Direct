package com.directbeam.wifishare

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.IntentCompat
import kotlinx.coroutines.*
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * Android 15 Foreground Service (dataSync) handling Wi-Fi Direct TCP socket
 * transmission and MediaStore.Downloads saving without legacy storage permissions.
 */
class FileTransferService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureNotificationChannel()
        promoteToForeground("Preparing Wi-Fi Direct transfer…", 0)

        when (intent?.action) {
            ACTION_SEND_FILES -> {
                val host = intent.getStringExtra(EXTRA_HOST_ADDRESS) ?: return START_NOT_STICKY
                val peerName = intent.getStringExtra(EXTRA_PEER_NAME) ?: "Nearby Device"
                val uris = IntentCompat.getParcelableArrayListExtra(
                    intent,
                    EXTRA_URIS,
                    Uri::class.java
                ) ?: emptyList()
                val textPayload = intent.getStringExtra(EXTRA_TEXT_PAYLOAD)

                scope.launch {
                    sendToPeer(host, peerName, uris, textPayload)
                    stopSelf(startId)
                }
            }

            ACTION_START_RECEIVER -> {
                scope.launch {
                    listenForIncomingFiles()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun sendToPeer(
        hostAddress: String,
        peerName: String,
        uris: List<Uri>,
        textPayload: String?
    ) {
        runCatching {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(hostAddress, TransferProtocol.DEFAULT_PORT), 12_000)
                val out = DataOutputStream(socket.getOutputStream())
                val itemCount = uris.size + if (!textPayload.isNullOrBlank() && uris.isEmpty()) 1 else 0
                out.writeInt(itemCount)

                if (uris.isNotEmpty()) {
                    uris.forEachIndexed { index, uri ->
                        val meta = queryMeta(uri)
                        val mime = contentResolver.getType(uri) ?: "application/octet-stream"
                        contentResolver.openInputStream(uri)?.use { stream ->
                            TransferProtocol.writeItem(
                                output = out,
                                fileName = meta.first,
                                mimeType = mime,
                                sizeBytes = meta.second,
                                source = stream
                            ) { sent ->
                                val pct = if (meta.second > 0) sent.toFloat() / meta.second else 1f
                                TransferStateBus.update(
                                    "Sending ${meta.first} (${index + 1}/${uris.size}) to $peerName",
                                    pct,
                                    sent,
                                    meta.second
                                )
                            }
                        }
                    }
                } else if (!textPayload.isNullOrBlank()) {
                    val bytes = textPayload.toByteArray(Charsets.UTF_8)
                    TransferProtocol.writeItem(
                        output = out,
                        fileName = "shared-note.txt",
                        mimeType = "text/plain",
                        sizeBytes = bytes.size.toLong(),
                        source = ByteArrayInputStream(bytes)
                    ) { _ -> }
                }

                TransferStateBus.update("Sent to $peerName via Wi-Fi Direct", 1f)
            }
        }.onFailure { error ->
            TransferStateBus.update("Transfer failed: ${error.localizedMessage}", 0f)
        }
    }

    private fun listenForIncomingFiles() {
        runCatching {
            ServerSocket(TransferProtocol.DEFAULT_PORT).use { server ->
                TransferStateBus.update("Listening on port ${TransferProtocol.DEFAULT_PORT}…", 0f)
                while (scope.isActive) {
                    val client = server.accept()
                    client.use { socket ->
                        val input = DataInputStream(socket.getInputStream())
                        val count = input.readInt()
                        repeat(count) { idx ->
                            val header = TransferProtocol.readHeader(input)
                            val saved = saveToDownloads(header.fileName, header.mimeType, header.sizeBytes, input)
                            val label = if (saved) {
                                "Saved ${header.fileName} (${idx + 1}/$count) to Downloads"
                            } else {
                                "Checksum mismatch for ${header.fileName}"
                            }
                            TransferStateBus.update(label, 1f)
                        }
                    }
                }
            }
        }
    }

    private fun saveToDownloads(
        fileName: String,
        mimeType: String,
        sizeBytes: Long,
        input: DataInputStream
    ): Boolean {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, mimeType)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/DirectBeam")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
        }
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: return false

        val verified = contentResolver.openOutputStream(uri)?.use { output ->
            TransferProtocol.copyPayloadAndVerify(input, sizeBytes, output) { received ->
                val pct = if (sizeBytes > 0) received.toFloat() / sizeBytes else 1f
                TransferStateBus.update("Receiving $fileName…", pct, received, sizeBytes)
            }
        } ?: false

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            contentResolver.update(uri, values, null, null)
        }
        return verified
    }

    private fun queryMeta(uri: Uri): Pair<String, Long> {
        var name = "shared_file"
        var size = 0L
        contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0) name = cursor.getString(nameIdx) ?: name
                if (sizeIdx >= 0) size = cursor.getLong(sizeIdx)
            }
        }
        return name to size
    }

    private fun promoteToForeground(text: String, progress: Int) {
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_wifi_direct)
            .setContentTitle("Share via Wi-Fi Direct")
            .setContentText(text)
            .setOngoing(true)
            .setProgress(100, progress, progress == 0)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.transfer_channel_name),
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_ID = "wifi_direct_transfers"
        const val NOTIFICATION_ID = 1501
        const val ACTION_SEND_FILES = "com.directbeam.wifishare.ACTION_SEND_FILES"
        const val ACTION_START_RECEIVER = "com.directbeam.wifishare.ACTION_START_RECEIVER"
        const val EXTRA_HOST_ADDRESS = "extra_host_address"
        const val EXTRA_PEER_NAME = "extra_peer_name"
        const val EXTRA_URIS = "extra_uris"
        const val EXTRA_TEXT_PAYLOAD = "extra_text_payload"
    }
}
