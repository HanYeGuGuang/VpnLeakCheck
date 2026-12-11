package com.example.vpnleaktest

import android.net.Network
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.security.SecureRandom

/**
 * 最小化的 STUN Binding 客户端（RFC 5389），用于测试 UDP 流量（WebRTC 同类）
 * 经指定网络出去时，对端看到的公网地址。
 */
object Stun {
    private val COOKIE = byteArrayOf(0x21, 0x12, 0xA4.toByte(), 0x42)

    fun mapped(net: Network, host: String, port: Int, timeoutMs: Int = 3000): String? {
        val addr = net.getAllByName(host).firstOrNull { it is Inet4Address } ?: return null
        val txId = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val req = ByteArray(20)
        req[0] = 0x00
        req[1] = 0x01 // Binding Request，消息长度为 0
        System.arraycopy(COOKIE, 0, req, 4, 4)
        System.arraycopy(txId, 0, req, 8, 12)

        val socket = DatagramSocket()
        try {
            net.bindSocket(socket)
            socket.soTimeout = timeoutMs
            socket.send(DatagramPacket(req, req.size, addr, port))
            val buf = ByteArray(1024)
            val pkt = DatagramPacket(buf, buf.size)
            socket.receive(pkt)
            return parse(buf, pkt.length, txId)
        } finally {
            socket.close()
        }
    }

    private fun u16(b: ByteArray, i: Int) = ((b[i].toInt() and 0xff) shl 8) or (b[i + 1].toInt() and 0xff)

    private fun parse(b: ByteArray, len: Int, txId: ByteArray): String? {
        if (len < 20) return null
        if (u16(b, 0) != 0x0101) return null // Binding Success Response
        val msgLen = u16(b, 2)
        val end = minOf(len, 20 + msgLen)
        var i = 20
        while (i + 4 <= end) {
            val type = u16(b, i)
            val l = u16(b, i + 2)
            val v = i + 4
            if (v + l > end) break
            if ((type == 0x0020 || type == 0x0001) && l >= 8) {
                val family = b[v + 1].toInt() and 0xff
                val addrLen = when (family) {
                    1 -> 4
                    2 -> 16
                    else -> return null
                }
                if (l < 4 + addrLen) return null
                val a = ByteArray(addrLen) { b[v + 4 + it] }
                if (type == 0x0020) { // XOR-MAPPED-ADDRESS
                    val mask = ByteArray(16)
                    System.arraycopy(COOKIE, 0, mask, 0, 4)
                    System.arraycopy(txId, 0, mask, 4, 12)
                    for (k in a.indices) {
                        a[k] = (a[k].toInt() xor mask[k].toInt()).toByte()
                    }
                }
                return InetAddress.getByAddress(a).hostAddress
            }
            i = v + ((l + 3) and 3.inv())
        }
        return null
    }
}
