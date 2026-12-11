package com.example.vpnleaktest

import android.provider.Settings

/** 一个可点击的"跳转系统设置"按钮 */
data class FixAction(val label: String, val intentAction: String)

data class Solution(val steps: String, val actions: List<FixAction> = emptyList())

object Solutions {
    private val VPN = FixAction("打开系统 VPN 设置", Settings.ACTION_VPN_SETTINGS)
    private val NETWORK = FixAction("打开网络设置（私人 DNS）", Settings.ACTION_WIRELESS_SETTINGS)
    private val DATE = FixAction("打开日期和时间设置", Settings.ACTION_DATE_SETTINGS)

    private const val LOCKDOWN =
        "【终极方案：系统级 Kill Switch】\n" +
            "系统设置 → 网络 → VPN → 点你的 VPN 右侧齿轮 → 同时开启「始终开启的 VPN」和「阻止没有 VPN 的连接」。" +
            "这样 VPN 断开或某些流量想绕过时会被系统直接拦截，能从根本上杜绝大部分泄露。"

    /** 根据检测结果返回对应的修复方案；无需修复则返回 null。 */
    fun forResult(r: CheckResult): Solution? {
        if (r.level != Level.FAIL && r.level != Level.WARN) return null
        return when (r.title) {
            "VPN 连接状态" -> Solution(
                "1. 打开 VPN 应用并连接到节点，确认通知栏出现钥匙/VPN 图标。\n" +
                    "2. 连接后回到本工具点「重新检测」。\n\n" + LOCKDOWN,
                listOf(VPN)
            )

            "公网 IPv4 出口" -> if (r.level == Level.FAIL) Solution(
                "真实 IP 正在直接出网，VPN 没有接管流量。逐项排查：\n" +
                    "1. VPN 客户端里关闭「分应用代理 / 绕过的应用 / Split Tunneling」，或确认本检测工具没被放进绕过名单。\n" +
                    "2. 关闭「绕过局域网 / 绕过大陆」之类的分流规则，改用全局模式再测。\n" +
                    "3. 断开并重新连接 VPN；换一个节点或协议（WireGuard / OpenVPN）。\n" +
                    "4. 检查是否有第二个 VPN/代理/加速器同时运行，互相抢占默认路由。\n\n" + LOCKDOWN,
                listOf(VPN)
            ) else Solution(
                "出口与真实 IP 属于同一运营商。如果你的 VPN 节点本来就在本地运营商机房，可忽略；" +
                    "否则请换节点，或用其他网站（如 ipleak.net）交叉核对出口 IP。"
            )

            "IPv6 泄露" -> Solution(
                "你的 IPv6 地址绕过了 VPN。推荐按顺序处理：\n" +
                    "1. VPN 客户端开启「阻止 IPv6 泄露 / Block IPv6 / IPv6 leak protection」。\n" +
                    "2. WireGuard 配置：Address 与 AllowedIPs 同时包含 IPv6，例如 AllowedIPs = 0.0.0.0/0, ::/0；" +
                    "若 VPN 不支持 IPv6，则让客户端接管 ::/0 并丢弃（部分客户端有「路由 IPv6 但不转发」选项）。\n" +
                    "3. OpenVPN：配置加入 block-ipv6，或 redirect-gateway ipv6。\n" +
                    "4. 直接关闭设备 IPv6：移动网络——设置 → 移动网络 → 接入点名称(APN) → 把「APN 协议 / 漫游协议」改为 IPv4；" +
                    "Wi-Fi——在路由器后台关闭 IPv6。\n" +
                    "5. 换用支持 IPv6 的 VPN 节点。\n\n" + LOCKDOWN,
                listOf(VPN, NETWORK)
            )

            "DNS 服务器配置" -> Solution(
                "VPN 网络没有使用自己的 DNS，域名查询会被运营商/路由器看到。\n" +
                    "1. 在 VPN 客户端里设置 DNS（WireGuard：[Interface] DNS = VPN 服务商提供的 DNS；" +
                    "OpenVPN：开启 Pull DNS / dhcp-option DNS）。\n" +
                    "2. 系统「私人 DNS」：设为「自动」或「关闭」，或填 VPN 服务商提供的 DoT 主机名，不要填国内运营商/路由器的。" +
                    "路径：设置 → 网络和互联网 → 私人 DNS。\n" +
                    "3. 不要在 Wi-Fi 的高级设置里手动指定静态 DNS 为路由器地址。\n" +
                    "4. 浏览器里若开了「安全 DNS / DoH」，要确认它指向的服务商不是你本地运营商。\n\n" + LOCKDOWN,
                listOf(VPN, NETWORK)
            )

            "DNS 解析出口（实测）" -> if (r.level == Level.FAIL) Solution(
                "实测发现域名解析请求由本地运营商（或同一物理网络）的解析器处理，即 DNS 泄露。\n" +
                    "1. 先按「DNS 服务器配置」的步骤，让 VPN 下发并使用它自己的 DNS。\n" +
                    "2. 把系统「私人 DNS」设为 VPN 服务商提供的主机名，或关闭它。\n" +
                    "3. VPN 客户端中开启「DNS 泄露保护 / 强制使用 VPN DNS」。\n" +
                    "4. 重新连接 VPN 后再次检测；系统会缓存 DNS，必要时开关一次飞行模式。\n\n" + LOCKDOWN,
                listOf(VPN, NETWORK)
            ) else Solution(
                "无法完成 DNS 实测，可能被 VPN/防火墙拦截了对 whoami.akamai.net 的查询。" +
                    "请换一个节点后重试，或用 dnsleaktest.com 在浏览器里交叉验证。"
            )

            "UDP / WebRTC(STUN) 泄露" -> if (r.level == Level.FAIL) Solution(
                "UDP 流量（WebRTC、通话、游戏）暴露了真实 IP。\n" +
                    "1. 确认 VPN 协议支持 UDP 转发：WireGuard / OpenVPN-UDP 默认支持；" +
                    "Shadowsocks / V2Ray / Clash 类要在配置里开启 UDP relay / udp: true。\n" +
                    "2. 关闭 VPN 里的分应用/分流规则，保证浏览器、通话类应用走 VPN。\n" +
                    "3. 浏览器层面限制 WebRTC：Firefox 在 about:config 把 media.peerconnection.enabled 设为 false；" +
                    "Chrome/Edge 安装「WebRTC Network Limiter」类扩展，策略选「仅代理 UDP」。\n" +
                    "4. 开启系统 Kill Switch，阻止未经 VPN 的 UDP。\n\n" + LOCKDOWN,
                listOf(VPN)
            ) else Solution(
                "未能确认 UDP 路径。若 VPN 本来就不转发 UDP，这是安全的（但 WebRTC 通话会失败）；" +
                    "若需要 UDP，请在 VPN 客户端启用 UDP 转发后重测。"
            )

            "时区一致性" -> Solution(
                "网站可用 JavaScript 读取设备时区，与 IP 归属地对比后能识别你在用 VPN，并推断真实所在地。\n" +
                    "1. 设置 → 系统 → 日期和时间：关闭「自动确定时区」，手动选择与 VPN 出口所在地相同的时区。\n" +
                    "2. 注意：改时区会影响日历、闹钟显示，用完建议改回。\n" +
                    "3. 仅在浏览器层面处理：使用支持时区伪装的浏览器/扩展。",
                listOf(DATE)
            )

            else -> null
        }
    }
}
