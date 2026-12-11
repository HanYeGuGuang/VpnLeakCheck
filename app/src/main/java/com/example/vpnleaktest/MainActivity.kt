package com.example.vpnleaktest

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {

    private lateinit var verdictCard: LinearLayout
    private lateinit var verdictTitle: TextView
    private lateinit var verdictSub: TextView
    private lateinit var list: LinearLayout
    private lateinit var btnRun: Button
    private lateinit var btnCopy: Button

    private var results: List<CheckResult> = emptyList()
    private var verdictText: String = ""

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun colorOf(l: Level): Int = when (l) {
        Level.OK -> Color.parseColor("#2E7D32")
        Level.WARN -> Color.parseColor("#EF6C00")
        Level.FAIL -> Color.parseColor("#C62828")
        Level.INFO -> Color.parseColor("#546E7A")
    }

    private fun iconOf(l: Level): String = when (l) {
        Level.OK -> "✅"
        Level.WARN -> "⚠️"
        Level.FAIL -> "❌"
        Level.INFO -> "ℹ️"
    }

    private fun rounded(color: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val scroll = ScrollView(this).apply { setBackgroundColor(Color.parseColor("#F4F6F8")) }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(20), dp(16), dp(28))
        }
        scroll.addView(root)

        root.addView(TextView(this).apply {
            text = "VPN 泄露检测"
            textSize = 24f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#102A43"))
        })
        root.addView(TextView(this).apply {
            text = "检测 IP / IPv6 / DNS / UDP(WebRTC) 是否绕过 VPN"
            textSize = 13f
            setTextColor(Color.parseColor("#627D98"))
            setPadding(0, dp(2), 0, dp(14))
        })

        // 总体结论卡片
        verdictCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = rounded(colorOf(Level.INFO), 14)
        }
        verdictTitle = TextView(this).apply {
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
        }
        verdictSub = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#E8EEF3"))
            setPadding(0, dp(4), 0, 0)
        }
        verdictCard.addView(verdictTitle)
        verdictCard.addView(verdictSub)
        root.addView(verdictCard, matchWrap())

        // 按钮
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, 0)
        }
        btnRun = Button(this).apply {
            text = "重新检测"
            setOnClickListener { start() }
        }
        btnCopy = Button(this).apply {
            text = "复制报告"
            isEnabled = false
            setOnClickListener { copyReport() }
        }
        val half = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        btnRow.addView(btnRun, half)
        btnRow.addView(btnCopy, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(btnRow, matchWrap())

        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(list, matchWrap())

        root.addView(TextView(this).apply {
            text = "隐私说明：检测会向 ipify / icanhazip / ip.sb / ipwho.is / Akamai / Google STUN / Cloudflare STUN " +
                "发送网络请求以获取你的出口地址，结果只显示在本机，不会上传或保存。\n" +
                "提示：Android 允许应用绑定到物理网络，因此本工具能模拟「绕过 VPN 的应用」；真实风险请结合 VPN 的「始终开启 + 阻止无 VPN 连接」设置判断。"
            textSize = 11f
            setTextColor(Color.parseColor("#829AB1"))
            setPadding(0, dp(18), 0, 0)
        }, matchWrap())

        setContentView(scroll)
        start()
    }

    private fun matchWrap() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    )

    private fun setVerdict(level: Level, title: String, sub: String) {
        verdictCard.background = rounded(colorOf(level), 14)
        verdictTitle.text = title
        verdictSub.text = sub
    }

    private fun start() {
        btnRun.isEnabled = false
        btnCopy.isEnabled = false
        list.removeAllViews()
        results = emptyList()
        setVerdict(Level.INFO, "检测中…", "正在测试出口 IP、DNS 与 UDP 路径，最长约 30 秒")

        Thread {
            val all = try {
                LeakChecker(applicationContext).run { r -> runOnUiThread { addCard(r) } }
            } catch (e: Exception) {
                runOnUiThread { addCard(CheckResult("检测异常", Level.FAIL, e.toString())) }
                emptyList()
            }
            runOnUiThread { showVerdict(all) }
        }.start()
    }

    private fun showVerdict(all: List<CheckResult>) {
        results = all
        val vpnOk = all.firstOrNull { it.title == "VPN 连接状态" }?.level == Level.OK
        val fails = all.filter { it.level == Level.FAIL && it.title != "VPN 连接状态" }
        val warns = all.filter { it.level == Level.WARN }
        when {
            all.isEmpty() -> setVerdict(Level.FAIL, "检测失败", "请检查网络后重试")
            !vpnOk -> setVerdict(Level.WARN, "未检测到 VPN", "请先连接 VPN，再点「重新检测」")
            fails.isNotEmpty() -> setVerdict(
                Level.FAIL, "发现泄露风险",
                fails.joinToString("、") { it.title } + " 存在问题"
            )
            warns.isNotEmpty() -> setVerdict(
                Level.WARN, "基本正常，有 ${warns.size} 项需留意",
                warns.joinToString("、") { it.title }
            )
            else -> setVerdict(Level.OK, "未发现泄露", "IP、IPv6、DNS、UDP 均已走 VPN")
        }
        verdictText = verdictTitle.text.toString() + " — " + verdictSub.text
        btnRun.isEnabled = true
        btnCopy.isEnabled = all.isNotEmpty()
    }

    private fun addCard(r: CheckResult) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = rounded(Color.WHITE, 12)
        }
        card.addView(TextView(this).apply {
            text = "${iconOf(r.level)}  ${r.title}"
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            setTextColor(colorOf(r.level))
        })
        card.addView(TextView(this).apply {
            text = r.detail
            textSize = 13f
            setTextColor(Color.parseColor("#37474F"))
            setTextIsSelectable(true)
            setPadding(0, dp(6), 0, 0)
        })
        Solutions.forResult(r)?.let { addSolution(card, it) }
        val lp = matchWrap().apply { topMargin = dp(10) }
        // IP 地址概览固定置顶
        if (r.title == "IP 地址概览") list.addView(card, 0, lp) else list.addView(card, lp)
    }

    /** 在卡片底部加一个可展开的「解决方案」区域。 */
    private fun addSolution(card: LinearLayout, s: Solution) {
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = rounded(Color.parseColor("#EAF2FB"), 10)
        }
        body.addView(TextView(this).apply {
            text = s.steps
            textSize = 13f
            setTextColor(Color.parseColor("#1F3B57"))
            setTextIsSelectable(true)
        })
        for (a in s.actions) {
            body.addView(Button(this).apply {
                text = a.label
                setOnClickListener {
                    try {
                        startActivity(Intent(a.intentAction))
                    } catch (e: Exception) {
                        Toast.makeText(this@MainActivity, "无法打开该设置页，请手动前往系统设置", Toast.LENGTH_SHORT).show()
                    }
                }
            }, matchWrap().apply { topMargin = dp(8) })
        }

        val toggle = TextView(this).apply {
            text = "🛠 查看解决方案 ▾"
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#1565C0"))
            setPadding(0, dp(10), 0, dp(4))
            setOnClickListener {
                val open = body.visibility == View.VISIBLE
                body.visibility = if (open) View.GONE else View.VISIBLE
                text = if (open) "🛠 查看解决方案 ▾" else "🛠 收起解决方案 ▴"
            }
        }
        card.addView(toggle)
        card.addView(body, matchWrap())
    }

    private fun copyReport() {
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
        val sb = StringBuilder("VPN 泄露检测报告  $time\n结论：$verdictText\n")
        for (r in results) {
            sb.append("\n[${r.level}] ${r.title}\n${r.detail}\n")
            Solutions.forResult(r)?.let { sb.append("解决方案：\n${it.steps}\n") }
        }
        val cb = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cb.setPrimaryClip(ClipData.newPlainText("vpn-leak-report", sb.toString()))
        Toast.makeText(this, "报告已复制", Toast.LENGTH_SHORT).show()
    }
}
