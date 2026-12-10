package com.smitnk.easymocap.core.socket

import java.io.BufferedOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Real-time TCP streaming client ported from EasyMocap's `easymocap/socket/base_client.py`.
 *
 * Connects to a remote EasyMocap or Blender receiver over Wi-Fi/localhost and streams
 * length-prefixed [StreamFramePacket] frames encoded by [MocapSocketProtocol].
 */
class MocapSocketClient(
    val host: String,
    val port: Int = 9999
) {
    private val lock = Any()

    @Volatile
    private var socket: Socket? = null
    private var outputStream: OutputStream? = null

    /**
     * True when the underlying TCP socket is connected and open.
     */
    val isConnected: Boolean
        get() {
            val s = socket
            return s != null && s.isConnected && !s.isClosed
        }

    /**
     * Opens a TCP connection to [host]:[port] with the given [timeoutMs].
     * Supports `host == "auto"` (resolving local hostname), matching `BaseSocketClient`.
     *
     * @return `true` if connected successfully, `false` otherwise.
     */
    fun connect(timeoutMs: Int = 3000): Boolean = synchronized(lock) {
        disconnectInternal()
        var newSocket: Socket? = null
        return try {
            val resolvedHost = if (host.equals("auto", ignoreCase = true)) {
                InetAddress.getLocalHost().hostName
            } else {
                host
            }
            newSocket = Socket().apply {
                tcpNoDelay = true
            }
            newSocket.connect(InetSocketAddress(resolvedHost, port), timeoutMs)
            outputStream = BufferedOutputStream(newSocket.getOutputStream())
            socket = newSocket
            true
        } catch (_: IOException) {
            runCatching { newSocket?.close() }
            disconnectInternal()
            false
        } catch (_: IllegalArgumentException) {
            runCatching { newSocket?.close() }
            disconnectInternal()
            false
        }
    }

    /**
     * Encodes and transmits a single [StreamFramePacket] over the active TCP connection.
     *
     * @return `true` if the frame was written and flushed, `false` if disconnected or on I/O error.
     */
    fun sendFrame(packet: StreamFramePacket): Boolean = synchronized(lock) {
        val out = outputStream
        val s = socket
        if (out == null || s == null || !s.isConnected || s.isClosed) {
            return false
        }
        return try {
            val encoded = MocapSocketProtocol.encodePacket(packet)
            out.write(encoded)
            out.flush()
            true
        } catch (_: IOException) {
            disconnectInternal()
            false
        }
    }

    /**
     * Closes the active TCP connection and releases stream resources.
     */
    fun disconnect() = synchronized(lock) {
        disconnectInternal()
    }

    private fun disconnectInternal() {
        runCatching { outputStream?.close() }
        runCatching { socket?.close() }
        outputStream = null
        socket = null
    }
}
