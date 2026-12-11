package com.battleroyale.wordgrid.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import com.battleroyale.wordgrid.engine.NetworkPacket
import com.battleroyale.wordgrid.engine.Player
import com.battleroyale.wordgrid.engine.PlayerPalette
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections

/**
 * TCP / JSON-line host on port 8989. The host process owns the authoritative GameState;
 * this class only moves packets and keeps the lobby roster (host = p0, clients = p1..p5).
 */
class HotspotHostServer(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onClaim: (playerId: String, path: List<Int>) -> Unit
) {
    companion object {
        const val PORT = 8989
        const val SERVICE_TYPE = "_wordgrid._tcp."
        const val MAX_PLAYERS = PlayerPalette.MAX_PLAYERS

        /** Local IPv4, prioritising 192.168.43.x (Android hotspot), then 192.168.x.x. */
        fun localIpv4(): String? {
            val found = ArrayList<String>()
            try {
                val ifaces = NetworkInterface.getNetworkInterfaces() ?: return null
                for (nif in Collections.list(ifaces)) {
                    if (!nif.isUp || nif.isLoopback) continue
                    for (addr in Collections.list(nif.inetAddresses)) {
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            addr.hostAddress?.let { found.add(it) }
                        }
                    }
                }
            } catch (_: Exception) {
            }
            return found.firstOrNull { it.startsWith("192.168.43.") }
                ?: found.firstOrNull { it.startsWith("192.168.") }
                ?: found.firstOrNull { it.startsWith("10.") || it.startsWith("172.") }
                ?: found.firstOrNull()
        }
    }

    private class Conn(val socket: Socket, val player: Player) {
        val out = Channel<String>(Channel.UNLIMITED)
    }

    private val lock = Any()
    private val conns = LinkedHashMap<String, Conn>()
    private var hostPlayer: Player? = null

    private val _players = MutableStateFlow<List<Player>>(emptyList())
    val players: StateFlow<List<Player>> = _players.asStateFlow()

    /** False while a round is running, so late joiners are refused. */
    @Volatile
    var acceptingJoins: Boolean = true

    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private var nsdManager: NsdManager? = null
    private var registrationListener: NsdManager.RegistrationListener? = null

    /**
     * Stops accepting joins and returns the roster, as ONE step under the join lock: nobody can slip in
     * between "close" and "snapshot". Returns null if joins were already closed (a round is starting).
     */
    fun closeJoins(): List<Player>? = synchronized(lock) {
        if (!acceptingJoins) null else {
            acceptingJoins = false
            _players.value
        }
    }

    /** Must be called with [lock] held. */
    private fun refreshPlayers() {
        _players.value = listOfNotNull(hostPlayer) + conns.values.map { it.player }.sortedBy { it.id }
    }

    suspend fun start(hostName: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val ss = ServerSocket()
            ss.reuseAddress = true
            ss.bind(InetSocketAddress(PORT))
            serverSocket = ss
            synchronized(lock) {
                hostPlayer = Player("p0", hostName, PlayerPalette.colors[0])
                refreshPlayers()
            }
            acceptJob = scope.launch(Dispatchers.IO) { acceptLoop(ss) }
            registerNsd(hostName)
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (!ss.isClosed) {
            val s = try {
                ss.accept()
            } catch (_: IOException) {
                break
            }
            scope.launch(Dispatchers.IO) { handleClient(s) }
        }
    }

    private fun handleClient(socket: Socket) {
        var conn: Conn? = null
        try {
            socket.tcpNoDelay = true
            val reader = socket.getInputStream().bufferedReader(Charsets.UTF_8)
            val writer = socket.getOutputStream().bufferedWriter(Charsets.UTF_8)

            val hello = reader.readLine()?.let { PacketCodec.decode(it) }
            if (hello == null || hello.type != NetworkPacket.HELLO) return

            val created: Conn? = synchronized(lock) {
                if (!acceptingJoins || hostPlayer == null || 1 + conns.size >= MAX_PLAYERS) {
                    null
                } else {
                    val slot = (1 until MAX_PLAYERS).first { "p$it" !in conns }
                    val raw = hello.name?.trim()?.take(14)
                    val name = if (raw.isNullOrEmpty()) "Player ${slot + 1}" else raw
                    val c = Conn(socket, Player("p$slot", name, PlayerPalette.colors[slot]))
                    conns[c.player.id] = c
                    refreshPlayers()
                    c
                }
            }
            if (created == null) {
                writer.write(
                    PacketCodec.encode(
                        NetworkPacket(NetworkPacket.ERROR, message = "Room is full or the game has already started")
                    )
                )
                writer.write("\n")
                writer.flush()
                return
            }
            conn = created

            scope.launch(Dispatchers.IO) {
                try {
                    for (line in created.out) {
                        writer.write(line)
                        writer.write("\n")
                        writer.flush()
                    }
                } catch (_: IOException) {
                }
            }

            created.out.trySend(
                PacketCodec.encode(
                    NetworkPacket(NetworkPacket.WELCOME, playerId = created.player.id, players = _players.value)
                )
            )
            broadcast(NetworkPacket(NetworkPacket.LOBBY, players = _players.value))

            while (true) {
                val line = reader.readLine() ?: break
                val p = PacketCodec.decode(line) ?: continue
                val path = p.path
                if (p.type == NetworkPacket.CLAIM_WORD && path != null) {
                    // The playerId comes from the socket, never from the packet.
                    onClaim(created.player.id, path)
                }
            }
        } catch (_: IOException) {
        } finally {
            conn?.let { dead ->
                synchronized(lock) {
                    conns.remove(dead.player.id)
                    refreshPlayers()
                }
                dead.out.close()
                broadcast(NetworkPacket(NetworkPacket.LOBBY, players = _players.value))
            }
            try {
                socket.close()
            } catch (_: IOException) {
            }
        }
    }

    /** Thread-safe; ordering per client is preserved by each client's channel. */
    fun broadcast(packet: NetworkPacket) {
        val line = PacketCodec.encode(packet)
        val targets = synchronized(lock) { conns.values.toList() }
        targets.forEach { it.out.trySend(line) }
    }

    /** Like [broadcast] but for one player (same per-client ordering). Unknown / gone players are ignored. */
    fun sendTo(playerId: String, packet: NetworkPacket) {
        val line = PacketCodec.encode(packet)
        synchronized(lock) { conns[playerId] }?.out?.trySend(line)
    }

    fun stop() {
        acceptJob?.cancel()
        try {
            serverSocket?.close()
        } catch (_: IOException) {
        }
        serverSocket = null
        val targets = synchronized(lock) {
            val l = conns.values.toList()
            conns.clear()
            hostPlayer = null
            refreshPlayers()
            l
        }
        targets.forEach {
            it.out.close()
            try {
                it.socket.close()
            } catch (_: IOException) {
            }
        }
        unregisterNsd()
    }

    private fun registerNsd(hostName: String) {
        try {
            val mgr = context.getSystemService(Context.NSD_SERVICE) as NsdManager
            val info = NsdServiceInfo().apply {
                serviceName = "WordGrid-$hostName"
                serviceType = SERVICE_TYPE
                port = PORT
            }
            val listener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {}
                override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {}
                override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
            }
            mgr.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
            nsdManager = mgr
            registrationListener = listener
        } catch (_: Exception) {
            // NSD is a convenience; manual IP entry still works.
        }
    }

    private fun unregisterNsd() {
        try {
            registrationListener?.let { nsdManager?.unregisterService(it) }
        } catch (_: Exception) {
        }
        registrationListener = null
        nsdManager = null
    }
}
