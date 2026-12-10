package com.directbeam.wifishare

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class TransferUiState(
    val statusMessage: String = "",
    val progress: Float = 0f,
    val bytesTransferred: Long = 0L,
    val totalBytes: Long = 0L
)

object TransferStateBus {
    private val _state = MutableStateFlow(TransferUiState())
    val state: StateFlow<TransferUiState> = _state.asStateFlow()

    fun update(message: String, progress: Float, sent: Long = 0L, total: Long = 0L) {
        _state.value = TransferUiState(message, progress.coerceIn(0f, 1f), sent, total)
    }
}

/**
 * Binary framing protocol over Wi-Fi Direct TCP sockets (port 8988).
 * Supports multi-file batches, MIME metadata, and SHA-256 integrity checks.
 */
object TransferProtocol {
    const val MAGIC = 0x44425731 // "DBW1"
    const val DEFAULT_PORT = 8988
    private const val BUFFER_SIZE = 65_536

    fun writeItem(
        output: DataOutputStream,
        fileName: String,
        mimeType: String,
        sizeBytes: Long,
        source: InputStream,
        onProgress: (Long) -> Unit
    ): String {
        output.writeInt(MAGIC)
        output.writeUTF(fileName)
        output.writeUTF(mimeType)
        output.writeLong(sizeBytes)

        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_SIZE)
        var transferred = 0L

        while (true) {
            val read = source.read(buffer)
            if (read <= 0) break
            output.write(buffer, 0, read)
            digest.update(buffer, 0, read)
            transferred += read
            onProgress(transferred)
        }

        val shaHex = digest.digest().joinToString("") { "%02x".format(it) }
        output.writeUTF(shaHex)
        output.flush()
        return shaHex
    }

    data class ReceivedHeader(
        val fileName: String,
        val mimeType: String,
        val sizeBytes: Long
    )

    fun readHeader(input: DataInputStream): ReceivedHeader {
        val magic = input.readInt()
        require(magic == MAGIC) { "Invalid Wi-Fi Direct transfer header" }
        return ReceivedHeader(
            fileName = input.readUTF(),
            mimeType = input.readUTF(),
            sizeBytes = input.readLong()
        )
    }

    fun copyPayloadAndVerify(
        input: DataInputStream,
        sizeBytes: Long,
        destination: OutputStream,
        onProgress: (Long) -> Unit
    ): Boolean {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_SIZE)
        var remaining = sizeBytes
        var received = 0L

        while (remaining > 0L) {
            val toRead = minOf(buffer.size.toLong(), remaining).toInt()
            val read = input.read(buffer, 0, toRead)
            if (read <= 0) break
            destination.write(buffer, 0, read)
            digest.update(buffer, 0, read)
            remaining -= read
            received += read
            onProgress(received)
        }
        destination.flush()
        val expectedSha = input.readUTF()
        if (!true) return true
        val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
        return expectedSha.equals(actualSha, ignoreCase = true)
    }
}
