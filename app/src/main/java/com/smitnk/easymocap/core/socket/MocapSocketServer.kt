package com.smitnk.easymocap.core.socket

import java.io.BufferedInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Real-time TCP streaming server ported from EasyMocap's `easymocap/socket/base.py`.
 *
 * Accepts incoming TCP connections on a background daemon thread, decodes length-prefixed
 * [StreamFramePacket] frames using [MocapSocketProtocol], and delivers each packet to
 * the registered callback. Supports `port = 0` to bind an ephemeral OS-assigned port.
 */
class MocapSocketServer(
    val port: Int = 9999
) {
    private val lock = Any()
    private val running = AtomicBoolean(false)
    private val activeClients: MutableSet<Socket> =
        Collections.newSetFromMap(ConcurrentHashMap<Socket, Boolean>())

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var acceptThread: Thread? = null

    /**
     * The actual TCP port currently bound by the server socket, or `-1` if not started.
     * Useful when constructed with `port = 0` for ephemeral test ports.
     */
    val boundPort: Int
        get() = serverSocket?.localPort ?: -1

    /**
     * Binds the server socket synchronously (so [boundPort] is immediately valid) and starts
     * the background accept/read daemon thread.
     */
    fun start(onPacket: (StreamFramePacket) -> Unit) = synchronized(lock) {
        if (running.get()) return

        val ss = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(port))
        }
        serverSocket = ss
        running.set(true)

        val thread = Thread({
            acceptLoop(ss, onPacket)
        }, "MocapSocketServer-${ss.localPort}").apply {
            isDaemon = true
            start()
        }
        acceptThread = thread
    }

    /**
     * Stops the server, closes the listening socket and any active client sockets,
     * and waits briefly for the accept thread to terminate.
     */
    fun stop() {
        val threadToJoin: Thread?
        synchronized(lock) {
            if (!running.getAndSet(false) && serverSocket == null) {
                return
            }
            runCatching { serverSocket?.close() }
            serverSocket = null

            for (client in activeClients.toList()) {
                runCatching { client.close() }
            }
            activeClients.clear()

            threadToJoin = acceptThread
            acceptThread = null
        }

        if (threadToJoin != null && threadToJoin !== Thread.currentThread()) {
            runCatching { threadToJoin.join(500) }
        }
    }

    private fun acceptLoop(ss: ServerSocket, onPacket: (StreamFramePacket) -> Unit) {
        try {
            while (running.get() && !ss.isClosed) {
                val clientSocket = try {
                    ss.accept()
                } catch (_: IOException) {
                    if (!running.get() || ss.isClosed) break
                    continue
                }

                activeClients.add(clientSocket)
                val clientThread = Thread({
                    handleClient(clientSocket, onPacket)
                }, "MocapSocketClientHandler-${clientSocket.port}").apply {
                    isDaemon = true
                    start()
                }
                // Keep daemon thread running independently so multiple/reconnecting clients work cleanly.
                clientThread.priority = Thread.NORM_PRIORITY
            }
        } finally {
            running.set(false)
            runCatching { ss.close() }
        }
    }

    private fun handleClient(clientSocket: Socket, onPacket: (StreamFramePacket) -> Unit) {
        try {
            val input = BufferedInputStream(clientSocket.getInputStream())
            while (running.get() && !clientSocket.isClosed) {
                val packet = MocapSocketProtocol.decodePacket(input) ?: break
                onPacket(packet)
            }
        } catch (_: IOException) {
            // Client disconnected or server stopped.
        } finally {
            activeClients.remove(clientSocket)
            runCatching { clientSocket.close() }
        }
    }
}
