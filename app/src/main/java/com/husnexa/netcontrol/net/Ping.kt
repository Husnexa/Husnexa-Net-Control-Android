package com.husnexa.netcontrol.net

import android.net.Network
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import java.io.FileDescriptor
import java.net.InetAddress
import java.util.concurrent.TimeUnit

object Ping {
    /**
     * Round-trip time in ms, or null when the host did not answer. With a [network] the ping goes over exactly that
     * network (the Wi-Fi), also when mobile data or a VPN is the phone's default.
     */
    fun ms(host: String, timeoutSec: Int = 2, network: Network? = null): Double? {
        if (host.isBlank()) return null
        if (network != null) {
            try {
                return socketPing(host, timeoutSec * 1000, network)
            } catch (_: Exception) {
                // no ping sockets on this phone: use the system command
            }
        }
        return commandPing(host, timeoutSec)
    }

    /** ICMP echo through an unprivileged ping socket; the kernel fills in the id and the checksum. */
    private fun socketPing(host: String, timeoutMs: Int, network: Network): Double? {
        val address = InetAddress.getByName(host) // always a plain IPv4 address here, so nothing is looked up
        val fd: FileDescriptor = Os.socket(OsConstants.AF_INET, OsConstants.SOCK_DGRAM, OsConstants.IPPROTO_ICMP)
        try {
            network.bindSocket(fd)
            val packet = ByteArray(16)
            packet[0] = 8 // echo request
            packet[7] = 1 // sequence 1
            val start = System.nanoTime()
            try {
                Os.sendto(fd, packet, 0, packet.size, 0, address, 0)
            } catch (_: android.system.ErrnoException) {
                return null // host unreachable
            }
            val poll = StructPollfd().apply { this.fd = fd; events = OsConstants.POLLIN.toShort() }
            if (Os.poll(arrayOf(poll), timeoutMs) <= 0) return null
            val answer = ByteArray(64)
            val n = try { Os.read(fd, answer, 0, answer.size) } catch (_: android.system.ErrnoException) { return null }
            return if (n >= 8 && answer[0].toInt() == 0) (System.nanoTime() - start) / 1e6 else null
        } finally {
            runCatching { Os.close(fd) }
        }
    }

    private fun commandPing(host: String, timeoutSec: Int): Double? = try {
        val p = ProcessBuilder("/system/bin/ping", "-c", "1", "-W", timeoutSec.toString(), host)
            .redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor(timeoutSec + 2L, TimeUnit.SECONDS)
        Regex("time[=<]([0-9.]+)").find(out)?.groupValues?.get(1)?.toDoubleOrNull()
    } catch (_: Exception) {
        null
    }

    fun reachable(host: String, network: Network?): Boolean = ms(host, 1, network) != null
}
