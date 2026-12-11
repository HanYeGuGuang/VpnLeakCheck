package com.example.vpnleaktest

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.Inet6Address
import java.net.NetworkInterface
import java.net.URL
import java.util.Collections
import java.util.TimeZone

enum class Level { OK, WARN, FAIL, INFO }

data class CheckResult(val title: String, val level: Level, val detail: String)

data class Geo(val ip: String, val country: String, val isp: String, val asn: Int, val tz: String) {
    fun pretty(): String {
        val extra = listOf(country, isp, if (asn > 0) "AS$asn" else "").filter { it.isNotBlank() }
        return if (extra.isEmpty()) ip else "$ip  (${extra.joinToString(" · ")})"
    }
}

object Net {
    /** 通过指定网络（null = 进程默认网络）发起 HTTPS GET，失败返回 null。 */
    fun get(net: Network?, url: String, timeoutMs: Int): String? {
        var conn: HttpURLConnection? = null
        return try {
            val u = URL(url)
            conn = (net?.openConnection(u) ?: u.openConnection()) as HttpURLConnection
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.useCaches = false
            conn.setRequestProperty("User-Agent", "VpnLeakCheck/1.0")
            if (conn.responseCode !in 200..299) null
            else conn.inputStream.bufferedReader().use { it.readText() }.trim()
        } catch (e: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}

class LeakChecker(context: Context) {
    private val ctx: Context = context.applicationContext
    private val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private val v4Services = listOf(
        "https://api.ipify.org",
        "https://ipv4.icanhazip.com",
        "https://api.ip.sb/ip"
    )
    private val v6Services = listOf(
        "https://api6.ipify.org",
        "https://ipv6.icanhazip.com"
    )
    private val stunServers = listOf(
        "stun.l.google.com" to 19302,
        "stun.cloudflare.com" to 3478
    )
    private val tunRegex = Regex("^(tun|tap|ppp|wg|ipsec|utun|vpn|tailscale|zt).*", RegexOption.IGNORE_CASE)
    private val ipRegex = Regex("^[0-9a-fA-F:.]{2,45}$")
    private val geoCache = HashMap<String, Geo>()

    // ---------- 工具 ----------

    @Suppress("DEPRECATION")
    private fun findPhysical(): Network? =
        cm.allNetworks
            .mapNotNull { n -> cm.getNetworkCapabilities(n)?.let { c -> n to c } }
            .filter { (_, c) ->
                !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                    c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            }
            .sortedByDescending { (_, c) -> c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) }
            .firstOrNull()?.first

    private fun transportName(c: NetworkCapabilities?): String {
        if (c == null) return "未知"
        val names = ArrayList<String>()
        if (c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) names.add("VPN")
        if (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) names.add("Wi-Fi")
        if (c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) names.add("蜂窝网络")
        if (c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) names.add("以太网")
        if (c.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH)) names.add("蓝牙")
        return if (names.isEmpty()) "其他" else names.joinToString("+")
    }

    private fun fetchIp(net: Network?, services: List<String>, timeoutMs: Int): String? {
        for (s in services) {
            val r = Net.get(net, s, timeoutMs)?.trim()
            if (r != null && ipRegex.matches(r)) return r
        }
        return null
    }

    private fun geo(ip: String): Geo? {
        geoCache[ip]?.let { return it }
        val body = Net.get(null, "https://ipwho.is/$ip", 6000) ?: return null
        return try {
            val j = JSONObject(body)
            if (!j.optBoolean("success", false)) return null
            val c = j.optJSONObject("connection")
            val t = j.optJSONObject("timezone")
            Geo(
                ip,
                j.optString("country", ""),
                c?.optString("isp", "") ?: "",
                c?.optInt("asn", 0) ?: 0,
                t?.optString("id", "") ?: ""
            ).also { geoCache[ip] = it }
        } catch (e: Exception) {
            null
        }
    }

    private fun fmt(ip: String): String = geo(ip)?.pretty() ?: ip

    private fun dnsOf(n: Network): List<String> =
        cm.getLinkProperties(n)?.dnsServers?.mapNotNull { it.hostAddress?.substringBefore('%') } ?: emptyList()

    /** 某网络的接口名与本机（内网）地址 */
    private fun addrsOf(n: Network?): String {
        val lp = n?.let { cm.getLinkProperties(it) } ?: return "（无）"
        val addrs = lp.linkAddresses
            .mapNotNull { it.address.hostAddress?.substringBefore('%') }
            .filterNot { it.startsWith("fe80", ignoreCase = true) }
        return "${lp.interfaceName ?: "?"}: ${if (addrs.isEmpty()) "（无）" else addrs.joinToString(", ")}"
    }

    private fun privateDns(n: Network): String? {
        if (Build.VERSION.SDK_INT < 28) return null
        val lp = cm.getLinkProperties(n) ?: return null
        return if (lp.isPrivateDnsActive) (lp.privateDnsServerName ?: "自动") else null
    }

    /** 借助 whoami.akamai.net 得知"递归 DNS 解析器"在公网上的出口 IP。 */
    private fun resolverEgress(n: Network): String? = try {
        n.getAllByName("whoami.akamai.net").firstOrNull()?.hostAddress
    } catch (e: Exception) {
        null
    }

    private fun stun(n: Network): String? {
        for ((h, p) in stunServers) {
            try {
                Stun.mapped(n, h, p)?.let { return it }
            } catch (e: Exception) {
                // 试下一个
            }
        }
        return null
    }

    // ---------- 主流程 ----------

    fun run(emit: (CheckResult) -> Unit): List<CheckResult> {
        val out = ArrayList<CheckResult>()
        fun add(title: String, level: Level, detail: String) {
            val r = CheckResult(title, level, detail)
            out.add(r)
            emit(r)
        }

        val active = cm.activeNetwork
        if (active == null) {
            add("网络连接", Level.FAIL, "当前没有可用网络。")
            return out
        }
        val activeCaps = cm.getNetworkCapabilities(active)
        val vpn = activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        val physical = findPhysical()
        val physCaps = physical?.let { cm.getNetworkCapabilities(it) }

        // 1. VPN 状态 ------------------------------------------------------
        val ifaces: List<NetworkInterface> = try {
            NetworkInterface.getNetworkInterfaces()?.let { Collections.list(it) } ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
        val vpnIfaces = ifaces.filter {
            try { it.isUp && !it.isLoopback && tunRegex.matches(it.name) } catch (e: Exception) { false }
        }.map { it.name }

        if (vpn) {
            add(
                "VPN 连接状态", Level.OK,
                "默认网络为 VPN，底层物理网络：${transportName(physCaps)}。\n" +
                    "VPN 虚拟接口：${if (vpnIfaces.isEmpty()) "（系统未暴露）" else vpnIfaces.joinToString(", ")}"
            )
        } else {
            add(
                "VPN 连接状态", Level.FAIL,
                "未检测到活动的 VPN（当前网络：${transportName(activeCaps)}）。\n" +
                    "以下结果是「未使用 VPN」时的基线，请先连接 VPN 后重新检测。"
            )
        }

        // 真实 IP 基线：未开 VPN 时自动保存，开 VPN 且无法直连时用它对比 ----------
        val prefs = ctx.getSharedPreferences("real_ip_baseline", Context.MODE_PRIVATE)
        val b4 = prefs.getString("ip4", null)
        val b6 = prefs.getString("ip6", null)
        val bNet = prefs.getString("net", "") ?: ""
        val bTs = prefs.getLong("ts", 0L)

        // 2. IPv4 出口 -----------------------------------------------------
        val defIp4 = fetchIp(active, v4Services, 6000)
        val directIp4 = if (vpn && physical != null) fetchIp(physical, v4Services, 6000) else null
        val phyIp4 = directIp4 ?: (if (vpn) b4 else null)

        when {
            defIp4 == null ->
                add("公网 IPv4 出口", Level.WARN, "无法获取公网 IPv4（网络不通、被拦截或超时）。")
            !vpn ->
                add("公网 IPv4 出口", Level.INFO, "当前出口（无 VPN）：${fmt(defIp4)}")
            physical == null ->
                add("公网 IPv4 出口", Level.INFO, "VPN 出口：${fmt(defIp4)}\n找不到底层物理网络，无法与真实 IP 对比。")
            phyIp4 == null ->
                add(
                    "公网 IPv4 出口", Level.INFO,
                    "VPN 出口：${fmt(defIp4)}\n无法取得真实 IP：当前 VPN 不允许应用绕过隧道（系统把所有请求都强制送进 VPN），所以无法直连测出物理 IP，也还没有基线。这说明普通应用绕不过 VPN，是好事。\n" +
                        "👉 获取真实 IP 的办法：先断开 VPN，打开本工具检测一次（会自动保存真实 IP 基线），再连接 VPN 重新检测，即可对比。"
                )
            defIp4 == phyIp4 ->
                add(
                    "公网 IPv4 出口", Level.FAIL,
                    "⚠ 默认出口 IP 与物理网络真实 IP 相同：${fmt(defIp4)}\nVPN 没有接管流量，或你的流量被分流（split tunnel）到了物理网络。"
                )
            else -> {
                val gd = geo(defIp4)
                val gp = geo(phyIp4)
                val sameAsn = gd != null && gp != null && gd.asn > 0 && gd.asn == gp.asn
                if (sameAsn) {
                    add(
                        "公网 IPv4 出口", Level.WARN,
                        "VPN 出口：${gd!!.pretty()}\n真实 IP：${gp!!.pretty()}\n两者 IP 不同，但属于同一运营商/ASN，请确认这确实是 VPN 出口而非运营商 NAT。"
                    )
                } else {
                    add(
                        "公网 IPv4 出口", Level.OK,
                        "VPN 出口：${fmt(defIp4)}\n真实 IP：${fmt(phyIp4)}${if (directIp4 == null) "（来自未开 VPN 时保存的基线）" else ""}\n两者不同，IPv4 流量已走 VPN。"
                    )
                }
            }
        }

        // 3. IPv6 ----------------------------------------------------------
        val defIp6 = fetchIp(active, v6Services, 4000)
        val directIp6 = if (vpn && physical != null) fetchIp(physical, v6Services, 4000) else null
        val phyIp6 = directIp6 ?: (if (vpn) b6 else null)

        // 保存/更新基线（只在拿到"真实"地址时：无 VPN，或 VPN 允许直连）
        fun saveBaseline(v4: String?, v6: String?, netName: String) {
            if (v4 == null && v6 == null) return
            prefs.edit()
                .putString("ip4", v4).putString("ip6", v6)
                .putString("net", netName).putLong("ts", System.currentTimeMillis())
                .apply()
        }
        if (!vpn) saveBaseline(defIp4, defIp6, transportName(activeCaps))
        else if (directIp4 != null || directIp6 != null) saveBaseline(directIp4, directIp6, transportName(physCaps))

        val fromBaseline = vpn && directIp4 == null && directIp6 == null && (b4 != null || b6 != null)
        val baseNote = if (fromBaseline) {
            val t = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date(bTs))
            val diff = if (bNet.isNotEmpty() && bNet != transportName(physCaps)) "；当时网络为 $bNet，与当前底层网络不同，仅供参考" else ""
            "（取自 $t 未开 VPN 时保存的基线$diff）"
        } else ""
        when {
            !vpn ->
                add("IPv6 泄露", Level.INFO, if (defIp6 != null) "当前 IPv6 出口：${fmt(defIp6)}" else "未获取到 IPv6 出口（网络无 IPv6 或不可达）。")
            defIp6 == null ->
                add(
                    "IPv6 泄露", Level.OK,
                    "默认网络上没有可用的 IPv6 出口" +
                        (if (phyIp6 != null) "（物理网络本有 IPv6：$phyIp6，已被 VPN 阻断/不可达）。" else "（物理网络亦无 IPv6）。")
                )
            phyIp6 != null && defIp6 == phyIp6 ->
                add(
                    "IPv6 泄露", Level.FAIL,
                    "⚠ IPv6 流量绕过 VPN，直接暴露真实 IPv6：${fmt(defIp6)}\n请在 VPN 客户端开启「阻止 IPv6 泄露」，或在系统/路由器关闭 IPv6。"
                )
            else ->
                add("IPv6 泄露", Level.OK, "IPv6 出口：${fmt(defIp6)}\n与物理网络不同，请确认其属于 VPN 服务商。")
        }

        // 3.5 IP 地址概览：当前 IP vs 物理 IP ------------------------------
        kotlin.run {
            fun line(v4: String?, v6: String?): String {
                val a = if (v4 != null) "IPv4  ${fmt(v4)}" else "IPv4  （无法获取）"
                val b = if (v6 != null) "IPv6  ${fmt(v6)}" else "IPv6  （无）"
                return "$a\n$b"
            }
            val sb = StringBuilder()
            sb.append("【当前 IP】应用实际使用的出口（默认网络：${transportName(activeCaps)}）\n")
            sb.append(line(defIp4, defIp6)).append("\n")
            sb.append("  内网地址  ${addrsOf(active)}\n\n")
            if (vpn) {
                sb.append("【物理 IP】绕过 VPN、经底层网络（${transportName(physCaps)}）直连看到的真实出口\n")
                if (physical == null) {
                    sb.append("找不到底层物理网络。\n")
                } else {
                    sb.append(line(phyIp4, phyIp6)).append("\n")
                    sb.append("  内网地址  ${addrsOf(physical)}\n")
                    if (fromBaseline) {
                        sb.append("来源：$baseNote\n")
                    } else if (phyIp4 == null && phyIp6 == null) {
                        sb.append("无法获取：VPN 禁止应用绕过隧道（这是好事），且还没有基线。\n")
                        sb.append("👉 先断开 VPN 打开本工具检测一次，自动保存真实 IP 后再连 VPN 检测。\n")
                    }
                }
            } else {
                sb.append("【物理 IP】未使用 VPN，物理 IP 即当前 IP。\n")
                sb.append("  内网地址  ${addrsOf(active)}\n")
            }
            val leaked = vpn && ((defIp4 != null && defIp4 == phyIp4) || (defIp6 != null && defIp6 == phyIp6))
            if (leaked) sb.append("\n⚠ 当前 IP 与物理 IP 相同：真实地址已暴露。")
            add("IP 地址概览", if (leaked) Level.FAIL else Level.INFO, sb.toString().trimEnd())
        }

        // 4. DNS 服务器配置 -------------------------------------------------
        val actDns = dnsOf(active)
        val phyDns = if (vpn && physical != null) dnsOf(physical) else emptyList()
        val pdns = privateDns(active)
        val dnsLine = "当前网络 DNS：${if (actDns.isEmpty()) "（无）" else actDns.joinToString(", ")}" +
            (if (pdns != null) "\n私有 DNS(DoT)：$pdns" else "")
        when {
            !vpn -> add("DNS 服务器配置", Level.INFO, dnsLine)
            actDns.isEmpty() && pdns == null ->
                add("DNS 服务器配置", Level.WARN, "VPN 网络没有下发任何 DNS，系统可能回落到运营商 DNS。")
            actDns.any { it in phyDns } ->
                add(
                    "DNS 服务器配置", Level.FAIL,
                    "⚠ VPN 网络使用了与物理网络相同的 DNS：${actDns.filter { it in phyDns }.joinToString(", ")}\n" +
                        "域名查询很可能被发往本地运营商/路由器。\n物理网络 DNS：${phyDns.joinToString(", ")}"
                )
            else ->
                add("DNS 服务器配置", Level.OK, dnsLine + "\n物理网络 DNS：${if (phyDns.isEmpty()) "（无）" else phyDns.joinToString(", ")}\n与物理网络 DNS 不重叠。")
        }

        // 5. DNS 实际解析出口 ----------------------------------------------
        val defRes = resolverEgress(active)
        val phyRes = if (vpn && physical != null) resolverEgress(physical) else null
        when {
            defRes == null ->
                add("DNS 解析出口（实测）", Level.WARN, "无法通过 whoami.akamai.net 取得解析器出口 IP（DNS 被拦截或超时）。")
            !vpn ->
                add("DNS 解析出口（实测）", Level.INFO, "解析器出口：${fmt(defRes)}")
            else -> {
                val gd = geo(defRes)
                val gReal = phyIp4?.let { geo(it) }
                val gPhyRes = phyRes?.let { geo(it) }
                val sameResolver = phyRes != null && defRes == phyRes
                val sameIsp = gd != null && gd.asn > 0 && (gd.asn == gReal?.asn || gd.asn == gPhyRes?.asn)
                val detail = "VPN 网络解析器出口：${gd?.pretty() ?: defRes}" +
                    (if (phyRes != null) "\n物理网络解析器出口：${gPhyRes?.pretty() ?: phyRes}" else "")
                when {
                    sameResolver ->
                        add("DNS 解析出口（实测）", Level.FAIL, "⚠ DNS 泄露：VPN 与物理网络使用同一个解析器出口。\n$detail")
                    sameIsp ->
                        add("DNS 解析出口（实测）", Level.FAIL, "⚠ DNS 泄露：解析请求由你本地运营商的解析器处理（ASN 相同）。\n$detail")
                    else ->
                        add("DNS 解析出口（实测）", Level.OK, "$detail\n解析器不属于本地运营商。")
                }
            }
        }

        // 6. UDP / STUN（WebRTC 同类）-------------------------------------
        val stDef = stun(active)
        val stPhy = if (vpn && physical != null) stun(physical) else null
        when {
            stDef == null ->
                add("UDP / WebRTC(STUN) 泄露", Level.WARN, "STUN 请求无响应：UDP 可能被 VPN 阻断或网络拦截，无法验证 UDP 路径（WebRTC 可能无法工作，但这不代表泄露）。")
            !vpn ->
                add("UDP / WebRTC(STUN) 泄露", Level.INFO, "UDP 出口：$stDef")
            (stPhy != null && stDef == stPhy) || (phyIp4 != null && stDef == phyIp4) ->
                add(
                    "UDP / WebRTC(STUN) 泄露", Level.FAIL,
                    "⚠ UDP 流量暴露真实 IP：${fmt(stDef)}\n浏览器 WebRTC、语音/视频通话、游戏可能因此泄露。请检查 VPN 是否代理 UDP。"
                )
            defIp4 != null && stDef != defIp4 ->
                add(
                    "UDP / WebRTC(STUN) 泄露", Level.WARN,
                    "UDP 出口：${fmt(stDef)}\nTCP 出口：${fmt(defIp4)}\n两者不一致（多出口节点的 VPN 较常见），未发现真实 IP 暴露，但请确认二者都属于 VPN 服务商。"
                )
            else ->
                add("UDP / WebRTC(STUN) 泄露", Level.OK, "UDP 出口：${fmt(stDef)}\n与 TCP 出口一致，未暴露真实 IP。")
        }

        // 7. 时区 vs IP 归属 -----------------------------------------------
        val g = defIp4?.let { geo(it) }
        if (g != null && g.tz.isNotBlank()) {
            val now = System.currentTimeMillis()
            val dev = TimeZone.getDefault()
            val ipTz = TimeZone.getTimeZone(g.tz)
            val match = dev.getOffset(now) == ipTz.getOffset(now)
            val detail = "设备时区：${dev.id}\nIP 所在地时区：${g.tz}"
            when {
                !vpn -> add("时区一致性", Level.INFO, detail)
                match -> add("时区一致性", Level.OK, "$detail\n一致。")
                else -> add(
                    "时区一致性", Level.WARN,
                    "$detail\n不一致：网站可通过 JavaScript 读取设备时区，与 IP 归属地对比后能推断你在使用 VPN，并暴露大致真实所在地。"
                )
            }
        }

        // 8. 本机接口地址 --------------------------------------------------
        try {
            val lines = ArrayList<String>()
            var physGlobalV6 = false
            for (ni in ifaces) {
                if (!ni.isUp || ni.isLoopback) continue
                val addrs = Collections.list(ni.inetAddresses)
                lines.add("${ni.name}: " + addrs.joinToString(", ") { it.hostAddress?.substringBefore('%') ?: "?" })
                val isTun = tunRegex.matches(ni.name)
                if (!isTun && addrs.any { it is Inet6Address && (it.address[0].toInt() and 0xe0) == 0x20 }) {
                    physGlobalV6 = true
                }
            }
            val hint = if (vpn && physGlobalV6) "\n提示：物理接口持有公网 IPv6 地址，请结合上面的 IPv6 检测确认没有绕过 VPN。" else ""
            add("本机网络接口（WebRTC 本地地址）", Level.INFO, lines.joinToString("\n") + hint)
        } catch (e: Exception) {
            // 部分系统版本限制枚举接口，忽略
        }

        return out
    }
}
