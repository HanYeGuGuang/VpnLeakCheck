# VPN 泄露检测 (VpnLeakCheck)

检测 Android 上的 VPN 是否泄露：

| 检测项 | 方法 |
|---|---|
| VPN 状态 | `TRANSPORT_VPN` 能力 + tun/wg/ppp 接口 |
| IPv4 出口 | 分别经「默认网络(VPN)」与「底层物理网络」请求 ipify 等，对比两个 IP；相同 = 泄露 |
| IPv6 泄露 | 同上，使用仅 IPv6 的端点 |
| DNS 配置 | 对比 VPN 网络与物理网络下发的 DNS 服务器是否重叠 |
| DNS 实测 | 解析 `whoami.akamai.net` 得到递归解析器出口 IP，对比两条路径，并按 ASN 判断是否属于本地运营商 |
| UDP/WebRTC | 原生 STUN Binding 请求（UDP），对比两条路径看到的公网 IP |
| 时区一致性 | 设备时区 vs IP 归属地时区（网站可读取，暴露 VPN 使用/真实位置） |
| 本机接口 | 列出各接口地址（WebRTC 本地地址泄露面） |

## 下载安装

已编译好的 APK 在 [Releases · v1.3](https://github.com/HanYeGuGuang/VpnLeakCheck/releases/latest)：

- `VpnLeakCheck-1.3-debug.apk` — 安装包，813 KB，debug 签名，minSdk 24，versionCode 4 / versionName 1.3
- `VpnLeakCheck-1.3-source.zip` — 完整工程源码压缩包，版本号与 APK 一致（versionCode 4 / versionName 1.3）

下载直链：

```text
https://github.com/HanYeGuGuang/VpnLeakCheck/releases/download/v1.3/VpnLeakCheck-1.3-debug.apk
https://github.com/HanYeGuGuang/VpnLeakCheck/releases/download/v1.3/VpnLeakCheck-1.3-source.zip
```

```bash
adb install -r VpnLeakCheck-1.3-debug.apk
```

也可以不用发行版：每次 push 后由 GitHub Actions 自动构建，在 Actions 页面下载 `VpnLeakCheck-debug-apk` 制品即可。

## 构建 APK

### 方式一：本机（需要 JDK 17 + Android SDK）
```bash
# 设置 ANDROID_HOME，或在项目根目录创建 local.properties: sdk.dir=/path/to/Android/sdk
./gradlew assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk
```
也可直接用 Android Studio 打开本目录，点 Run / Build APK。

### 方式二：GitHub Actions（无需本地环境）
把本目录推送到一个 GitHub 仓库，Actions 会自动构建，
在 Actions 页面下载 `VpnLeakCheck-debug-apk` 即可。

## 使用
1. 先连接你的 VPN；2. 打开 App，自动检测；3. 看顶部结论与各项详情，可「复制报告」。
建议再关闭 VPN 跑一次，作为「基线」对照。

## 说明与局限
- Android 允许应用绑定到物理网络，所以本工具能模拟「绕过 VPN 的应用」。
  若 VPN 开了「始终开启 + 阻止没有 VPN 的连接」，真实 IP 请求会失败，此时显示为"无法对比"，属正常。
- 结果依赖第三方公共服务（ipify、ipwho.is、Akamai、Google/Cloudflare STUN），服务不可达时对应项会显示警告。
- 本工具只检测 IP/DNS/UDP 路径与时区，不检测浏览器指纹、账号登录等应用层暴露。
- 仅请求 HTTPS / UDP-STUN，不上传、不保存任何数据。

## 解决方案功能
检测结果为 ❌ / ⚠️ 的卡片底部会出现「🛠 查看解决方案」，展开后给出针对该项的具体修复步骤，
并提供一键跳转系统 VPN 设置 / 网络设置（私人 DNS）/ 日期时间设置的按钮。
「复制报告」也会附带对应的解决方案。方案文案集中在 `Solutions.kt`，可按需修改。

## IP 地址概览
结果顶部固定显示「IP 地址概览」：
- **当前 IP**：应用实际使用的出口（IPv4/IPv6 + 归属地/运营商）及本机内网地址；
- **物理 IP**：绕过 VPN、经底层 Wi-Fi/蜂窝网络直连得到的真实出口及内网地址。
两者相同即标红，表示真实地址已暴露。

## 真实 IP 基线（无法直连获取物理 IP 时）
多数 VPN 默认禁止应用绕过隧道，开着 VPN 时应用无法直连物理网络，因此测不到真实 IP。
本工具的做法：**未开 VPN 时自动保存真实 IP（基线）**；开 VPN 后若无法直连，就拿基线来对比。
使用步骤：① 先断开 VPN，打开本工具检测一次；② 再连接 VPN，重新检测。
注意：换了网络（Wi-Fi ↔ 蜂窝）或运营商重新分配 IP 后，基线可能过期，需重新保存。

## 版本历史
- **v1.3**（2026-12-11）：未开 VPN 时自动保存真实 IP 基线，开 VPN 无法直连时用基线对比；检测说明更明确
- **v1.2**（2026-12-11）：新增「IP 地址概览」并固定置顶，当前 IP / 物理 IP 与内网地址并列对照
- **v1.1**（2026-12-11）：新增「查看解决方案」与一键跳转系统设置；文案集中在 `Solutions.kt`
- **v1.0**（2026-12-11）：首个版本，8 项检测
