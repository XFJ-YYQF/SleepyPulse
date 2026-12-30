package app.sleepypulse

import android.content.ClipData
import android.content.ClipboardManager
import android.content.SharedPreferences
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.activity.compose.BackHandler
import androidx.compose.ui.unit.sp
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.extra.SuperDropdown
import top.yukonga.miuix.kmp.extra.SuperSwitch
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme
import kotlin.concurrent.thread

class MainActivity : ComponentActivity() {
    private var cfg by mutableStateOf(PulseConfig())
    private var openLogs: () -> Unit = {}
    private var catalog by mutableStateOf(emptyList<PageStatus>())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        catalog = StatusCatalog.load(this)
        setContent {
            MiuixTheme(colors = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) { App() }
        }
    }

    override fun onStart() {
        super.onStart()
        cfg = ConfigStore.load(this).copy(watching = true)
        save()
    }

    override fun onStop() {
        cfg = cfg.copy(watching = false)
        save()
        super.onStop()
    }

    private fun save() {
        cfg = cfg.copy(classProbe = false)
        ConfigStore.save(this, cfg)
        Bridge.changed(this)
    }

    @Composable
    private fun App() {
        var page by remember { mutableIntStateOf(0) }
        val items = listOf(
            NavigationItem("状态", Icons.Filled.Favorite), NavigationItem("服务器", Icons.Filled.Share),
            NavigationItem("同步", Icons.Filled.Refresh), NavigationItem("高级", Icons.Filled.Build),
        )
        var logs by remember { mutableStateOf(false) }
        LaunchedEffect(cfg) { delay(800); save() }
        BackHandler(logs) { logs = false }
        openLogs = { logs = true }
        if (logs) { Logs { logs = false }; return }
        Scaffold(
            topBar = { SmallTopAppBar(title = items[page].label) },
            bottomBar = { NavigationBar(items = items, selected = page, onClick = { save(); page = it }) },
        ) { padding ->
            key(page) {
                Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    when (page) { 0 -> Status(); 1 -> Server(); 2 -> { Sync(); Sleep() }; else -> Advanced() }
                }
            }
        }
    }

    @Composable
    private fun live(): Live {
        var live by remember { mutableStateOf(LiveStore.load(this)) }
        DisposableEffect(Unit) {
            val prefs = getSharedPreferences("sleepypulse_runtime", 0)
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> live = LiveStore.load(this@MainActivity) }
            prefs.registerOnSharedPreferenceChangeListener(listener)
            onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
        }
        return live
    }

    private fun clock(t: Long) = if (t <= 0) "" else SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(t))

    @Composable
    private fun Status() {
        val live = live()
        Card {
            BasicComponent(title = if (live.bpm in 20..260) "${live.bpm} BPM" else "-- BPM",
                summary = if (live.at > 0) "获取于 ${clock(live.at)}" else "等待数据")
            BasicComponent(title = "睡眠状态", summary = when (live.sleep) { 1 -> "睡眠中"; 0 -> "清醒"; else -> "未知（暂无睡眠记录）" })
            BasicComponent(title = "上报", summary = if (live.uploadAt <= 0) "暂无"
                else "${if (live.uploadOk) "成功" else "失败"} ${clock(live.uploadAt)} ${live.uploadMsg}")
            BasicComponent(title = "模块", summary = if (live.hooks > 0) "已挂钩 ${live.hooks} 个方法" else "未生效")
        }
        Card { SuperSwitch(cfg.enabled, { cfg = cfg.copy(enabled = it) }, "启用上报与后台同步") }
        Action("发送测试") {
            save()
            val c = cfg.norm()
            val bpm = live.bpm.takeIf { it in 20..260 } ?: 72
            thread { toast(SleepyClient(c).upload(Sample(bpm, "manual-test", "test", System.currentTimeMillis()), true).message) }
        }
        Action("查看日志") { openLogs() }
    }

    @Composable
    private fun Logs(back: () -> Unit) {
        val live = live()
        var system by remember { mutableStateOf("") }
        val text = "SleepyPulse 1.6.0\n${live.detail}\n\n${live.log}" + if (system.isBlank()) "" else "\n\n--- logcat ---\n$system"
        Scaffold(topBar = { SmallTopAppBar(title = "日志") }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Action("返回", back)
                Action("读取系统日志（root）") { thread { val out = Guard.su("logcat -d -t 200 -s SleepyPulse").second; runOnUiThread { system = out.ifBlank { "无输出" } } } }
                Action("复制") { copy(text) }
                Text(text, fontSize = 12.sp)
            }
        }
    }

    private fun copy(text: String) {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("SleepyPulse", text))
        toast("已复制")
    }

    @Composable
    private fun Advanced() {
        Card {
            SuperSwitch(cfg.guard, { on ->
                thread {
                    val ok = if (on) Guard.enable() else Guard.disable()
                    runOnUiThread { if (ok) { cfg = cfg.copy(guard = on); save() } }
                    toast(if (!ok) "操作失败，请检查 root 授权" else if (on) "守护已启动" else "守护已停止")
                }
            }, "root 守护", summary = "开机启动，小米运动健康掉后台时拉起")
        }
        Number("最小上报间隔（秒）", cfg.minIntervalSec) { cfg = cfg.copy(minIntervalSec = it) }
        Number("保活上报间隔（秒，越大越省电）", cfg.keepaliveSec) { cfg = cfg.copy(keepaliveSec = it) }
        Number("心率过期时间（秒）", cfg.staleSec) { cfg = cfg.copy(staleSec = it) }
        Card {
            SuperSwitch(cfg.uploadDaily, { cfg = cfg.copy(uploadDaily = it) }, "上报日常心率")
            SuperSwitch(cfg.uploadSport, { cfg = cfg.copy(uploadSport = it) }, "上报运动心率")
            SuperSwitch(cfg.sportOverlay, { cfg = cfg.copy(sportOverlay = it) }, "运动界面悬浮球")
            SuperSwitch(cfg.trustAllCerts, { cfg = cfg.copy(trustAllCerts = it) }, "信任自签证书", summary = "有中间人风险")
        }
        Field("额外 Hook（类名#方法）", cfg.extraHooks) { cfg = cfg.copy(extraHooks = it) }
        Action("重启小米运动健康") {
            thread { toast(if (Guard.su("am force-stop ${Bridge.TARGET}; sleep 1; ${Guard.WAKE}").first) "已重启" else "需要 root 授权") }
        }
        Action("导出配置到剪贴板（含密钥）") { copy(cfg.norm().json()) }
        Action("从剪贴板导入配置") {
            val raw = getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString()
            val next = runCatching { parseConfig(raw?.takeIf { it.contains("sleepypulse-config") }!!) }.getOrNull()
            if (next == null) toast("剪贴板里没有有效配置") else { cfg = next.copy(watching = true, guard = cfg.guard); save(); toast("已导入") }
        }
    }

    @Composable
    private fun Server() {
        Field("服务器地址", cfg.serverUrl) { cfg = cfg.copy(serverUrl = it) }
        Field("密钥", cfg.secret, secret = true) { cfg = cfg.copy(secret = it) }
        Field("设备 ID", cfg.deviceId) { cfg = cfg.copy(deviceId = it) }
        Field("显示名称", cfg.showName) { cfg = cfg.copy(showName = it) }
        Card {
            SuperDropdown(items = listOf("v5", "v4"), selectedIndex = if (cfg.apiStyle == "v4") 1 else 0, title = "接口版本",
                onSelectedIndexChange = { cfg = cfg.copy(apiStyle = if (it == 1) "v4" else "v5") })
        }
    }

    @Composable
    private fun Sync() {
        Number("请求手环数据间隔（秒，≥15）", cfg.syncIntervalSec) { cfg = cfg.copy(syncIntervalSec = it) }
        Card { SuperSwitch(cfg.showTime, { cfg = cfg.copy(showTime = it) }, "上报时显示心率获取时间") }
        Field("状态文字（{bpm} 为心率）", cfg.statusTemplate) { cfg = cfg.copy(statusTemplate = it) }
        Field("离线文字", cfg.staleTemplate) { cfg = cfg.copy(staleTemplate = it) }
    }

    @Composable
    private fun Sleep() {
        val names = listOf("不设置") + catalog.map { it.name }
        fun index(id: Int) = catalog.indexOfFirst { it.id == id } + 1
        fun id(i: Int) = catalog.getOrNull(i - 1)?.id ?: -1
        Card {
            SuperSwitch(cfg.bindPage, { cfg = cfg.copy(bindPage = it) }, "随睡眠切换页面状态")
            SuperDropdown(items = names, selectedIndex = index(cfg.sleepStatusId), title = "睡眠时",
                onSelectedIndexChange = { cfg = cfg.copy(sleepStatusId = id(it)) })
            SuperDropdown(items = names, selectedIndex = index(cfg.awakeStatusId), title = "醒来后",
                onSelectedIndexChange = { cfg = cfg.copy(awakeStatusId = id(it)) })
        }
        Action("刷新状态列表") {
            save()
            val c = cfg.norm()
            thread {
                val (r, list) = SleepyClient(c).listStatuses()
                if (r.ok && list.isNotEmpty()) { StatusCatalog.save(this, list); runOnUiThread { catalog = list } }
                toast(r.message)
            }
        }
    }

    @Composable
    private fun Action(text: String, onClick: () -> Unit) = TextButton(text, onClick, Modifier.fillMaxWidth())

    @Composable
    private fun Field(label: String, value: String, secret: Boolean = false, number: Boolean = false, onChange: (String) -> Unit) =
        TextField(
            value = value, onValueChange = onChange, label = label, singleLine = true, modifier = Modifier.fillMaxWidth(),
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(keyboardType = if (number) KeyboardType.Number else KeyboardType.Text),
        )

    @Composable
    private fun Number(label: String, value: Int, onChange: (Int) -> Unit) {
        var text by remember { mutableStateOf(value.toString()) }
        Field(label, text, number = true) { text = it; it.toIntOrNull()?.let(onChange) }
    }

    private fun toast(text: String) = runOnUiThread { Toast.makeText(this, text, Toast.LENGTH_SHORT).show() }
}
