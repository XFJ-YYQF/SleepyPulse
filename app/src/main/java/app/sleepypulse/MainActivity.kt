package app.sleepypulse

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val ink = Color.parseColor("#0E1116")
    private val paper = Color.parseColor("#F4F1EA")
    private val mute = Color.parseColor("#9AA3B2")
    private val rose = Color.parseColor("#FF5A7A")
    private lateinit var bpmView: TextView
    private lateinit var info: TextView
    private lateinit var note: TextView
    private lateinit var cfg: PulseConfig
    private val box = LinkedHashMap<String, CheckBox>()
    private val edit = LinkedHashMap<String, EditText>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cfg = ConfigStore.load(this)
        window.statusBarColor = ink
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(28)); setBackgroundColor(ink) }
        col.addView(label("SLEEPY PULSE", rose, 11))
        bpmView = label("--", rose, 56).also { col.addView(it) }
        info = label("", mute, 13).also { col.addView(it) }
        note = label("", paper, 13).also { col.addView(it) }
        section(col, "服务器")
        input(col, "server", "服务器地址", cfg.serverUrl)
        input(col, "secret", "密钥", cfg.secret, password = true)
        input(col, "id", "设备 ID", cfg.deviceId)
        input(col, "name", "显示名称", cfg.showName)
        input(col, "tpl", "状态模板", cfg.statusTemplate)
        input(col, "staleTpl", "离线文案", cfg.staleTemplate)
        input(col, "api", "接口 v5 或 v4", cfg.apiStyle)
        input(col, "using", "使用中 fresh/always/sport", cfg.usingMode)
        input(col, "interval", "最小间隔秒", cfg.minIntervalSec.toString(), number = true)
        input(col, "keepalive", "保活秒", cfg.keepaliveSec.toString(), number = true)
        input(col, "stale", "离线秒", cfg.staleSec.toString(), number = true)
        input(col, "minBpm", "最低 BPM", cfg.minBpm.toString(), number = true)
        input(col, "maxBpm", "最高 BPM", cfg.maxBpm.toString(), number = true)
        input(col, "extra", "额外 Hook，每行 类名#方法#sport", cfg.extraHooks, multi = true)
        check(col, "enabled", "自动上报", cfg.enabled)
        check(col, "sport", "运动心率", cfg.uploadSport)
        check(col, "daily", "日常心率", cfg.uploadDaily)
        check(col, "fields", "写入 fields", cfg.includeFields)
        check(col, "overlay", "运动页气泡", cfg.sportOverlay)
        check(col, "probe", "类探针", cfg.classProbe)
        check(col, "trust", "信任自签证书", cfg.trustAllCerts)
        val row = row()
        row.addView(btn("保存") { save() })
        row.addView(btn("测试") { runNet { SleepyClient(read()).upload(Sample(shownBpm(), "manual-test", "test", System.currentTimeMillis()), true).also { remember(it) } } })
        row.addView(btn("查询") { runNet { SleepyClient(read()).query() } })
        col.addView(row)
        val row2 = row()
        row2.addView(btn("打开") { say(packageManager.getLaunchIntentForPackage(Bridge.TARGET)?.let { startActivity(it); "已打开" } ?: "未安装 com.mi.health") })
        row2.addView(btn("停掉") { io.execute { say(runCatching { val p = ProcessBuilder("su", "-c", "am force-stop ${Bridge.TARGET}").redirectErrorStream(true).start(); if (p.waitFor() == 0) "已强制停止" else "su 失败" }.getOrElse { "没有 su" }) } })
        row2.addView(btn("电池") { say(runCatching { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).setData(Uri.parse("package:$packageName"))); "请允许忽略电池优化" }.getOrElse { "打不开" }) })
        col.addView(row2)
        val row3 = row()
        row3.addView(btn("导出") { clip(read().json()); say("已复制，含密钥") })
        row3.addView(btn("导入") {
            val text = getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString()
            runCatching { fill(parseConfig(text, cfg.secret)); say("已导入，请保存") }.onFailure { say("导入失败") }
        })
        row3.addView(btn("诊断") { clip(diagnostic()); say("已复制，不含密钥") })
        row3.addView(btn("移除") { runNet { SleepyClient(read()).remove() } })
        col.addView(row3)
        setContentView(ScrollView(this).apply { addView(col); setBackgroundColor(ink) })
        main.post(object : Runnable { override fun run() { paint(); main.postDelayed(this, 1000) } })
    }

    private fun paint() {
        val live = LiveStore.load(this)
        val fresh = live.fresh(readNum("stale", 90))
        bpmView.text = if (live.bpm in 20..260) live.bpm.toString() else "--"
        bpmView.setTextColor(if (fresh) rose else mute)
        val injected = live.hooksAt > 0 && System.currentTimeMillis() - live.hooksAt < 600_000
        info.text = buildString {
            append(if (fresh) "${StatusText.label(live.kind)} ${live.source.substringAfterLast('.')}" else if (live.at > 0) "已过期" else "等待心率")
            append("\n"); append(if (injected && live.hooks > 0) "已挂钩 ${live.hooks}" else "未注入：LSPosed 只勾选小米运动健康后强制停止再打开")
            append("\n"); append(live.uploadMsg.ifBlank { "还没有上报" })
            if (live.log.isNotBlank()) append("\n").append(live.log.lines().takeLast(4).joinToString("\n"))
        }
    }

    private fun save() {
        val next = read()
        val bad = next.problems()
        if (bad.isNotEmpty()) return say(bad.joinToString("\n"))
        cfg = next.norm(); ConfigStore.save(this, cfg); Bridge.changed(this); say(if (cfg.enabled) "已保存" else "已保存，上报仍关闭")
    }

    private fun read() = PulseConfig(
        serverUrl = text("server"), secret = text("secret"), deviceId = text("id"), showName = text("name"),
        enabled = on("enabled"), apiStyle = text("api"), statusTemplate = text("tpl"), staleTemplate = text("staleTpl"),
        minIntervalSec = readNum("interval", 5), keepaliveSec = readNum("keepalive", 30), staleSec = readNum("stale", 90),
        usingMode = text("using"), uploadSport = on("sport"), uploadDaily = on("daily"), includeFields = on("fields"),
        sportOverlay = on("overlay"), classProbe = on("probe"), trustAllCerts = on("trust"),
        minBpm = readNum("minBpm", 25), maxBpm = readNum("maxBpm", 250), extraHooks = text("extra"),
    )

    private fun fill(c: PulseConfig) {
        cfg = c
        edit["server"]?.setText(c.serverUrl); edit["secret"]?.setText(c.secret); edit["id"]?.setText(c.deviceId)
        edit["name"]?.setText(c.showName); edit["tpl"]?.setText(c.statusTemplate); edit["staleTpl"]?.setText(c.staleTemplate)
        edit["api"]?.setText(c.apiStyle); edit["using"]?.setText(c.usingMode); edit["extra"]?.setText(c.extraHooks)
        edit["interval"]?.setText(c.minIntervalSec.toString()); edit["keepalive"]?.setText(c.keepaliveSec.toString())
        edit["stale"]?.setText(c.staleSec.toString()); edit["minBpm"]?.setText(c.minBpm.toString()); edit["maxBpm"]?.setText(c.maxBpm.toString())
        box["enabled"]?.isChecked = c.enabled; box["sport"]?.isChecked = c.uploadSport; box["daily"]?.isChecked = c.uploadDaily
        box["fields"]?.isChecked = c.includeFields; box["overlay"]?.isChecked = c.sportOverlay
        box["probe"]?.isChecked = c.classProbe; box["trust"]?.isChecked = c.trustAllCerts
    }

    private fun runNet(block: () -> NetResult) { io.execute { val r = runCatching(block).getOrElse { NetResult(false, 0, it.message ?: "失败") }; say((if (r.ok) "成功：" else "失败：") + r.message) } }
    private fun remember(r: NetResult) { LiveStore.update(this) { it.copy(uploadAt = System.currentTimeMillis(), uploadOk = r.ok, uploadMsg = r.message) } }
    private fun shownBpm() = LiveStore.load(this).bpm.takeIf { it in 20..260 } ?: 72
    private fun say(s: String) { main.post { note.text = s } }
    private fun text(k: String) = edit[k]?.text?.toString().orEmpty()
    private fun on(k: String) = box[k]?.isChecked == true
    private fun readNum(k: String, def: Int) = text(k).toIntOrNull() ?: def
    private fun dp(v: Int) = (resources.displayMetrics.density * v).toInt()
    private fun clip(s: String) { getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("SleepyPulse", s)) }
    private fun diagnostic(): String {
        val live = LiveStore.load(this)
        val mi = runCatching { packageManager.getPackageInfo(Bridge.TARGET, 0).versionName }.getOrNull()
        val battery = runCatching { getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName) }.getOrDefault(false)
        return "SleepyPulse 1.1.0\n${Urls.host(text("server"))} ${text("api")} enabled=${on("enabled")} battery=$battery\n小米运动健康 ${mi ?: "未安装"}\n${live.detail}\nBPM ${live.bpm} ${live.uploadMsg}\n${live.log}"
    }

    private fun label(s: String, color: Int, sp: Int) = TextView(this).apply { text = s; setTextColor(color); textSize = sp.toFloat(); setPadding(0, dp(4), 0, dp(4)) }
    private fun section(col: LinearLayout, title: String) { col.addView(label(title, paper, 16).apply { typeface = Typeface.DEFAULT_BOLD }) }
    private fun input(col: LinearLayout, key: String, hint: String, value: String, password: Boolean = false, number: Boolean = false, multi: Boolean = false) {
        col.addView(EditText(this).apply {
            this.hint = hint; setText(value); setTextColor(paper); setHintTextColor(mute); setBackgroundColor(Color.parseColor("#171C24"))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
            setPadding(dp(12), dp(10), dp(12), dp(10)); if (password) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            if (number) inputType = InputType.TYPE_CLASS_NUMBER
            if (multi) { minLines = 2; gravity = Gravity.TOP }
            edit[key] = this
        })
    }
    private fun check(col: LinearLayout, key: String, title: String, value: Boolean) {
        col.addView(CheckBox(this).apply { text = title; isChecked = value; setTextColor(paper); box[key] = this })
    }
    private fun row() = LinearLayout(this).apply {
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
    }
    private fun btn(title: String, click: () -> Unit) = Button(this).apply {
        text = title; setOnClickListener { click() }; layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        isAllCaps = false; setTextColor(ink); setBackgroundColor(rose)
    }
}
