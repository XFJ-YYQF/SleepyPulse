package app.sleepypulse

import android.content.ClipData
import android.content.ClipboardManager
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
        cfg = cfg.copy(classProbe = false).norm()
        ConfigStore.save(this, cfg)
        Bridge.changed(this)
    }

    @Composable
    private fun App() {
        var page by remember { mutableIntStateOf(0) }
        val items = listOf(
            NavigationItem("状态", Icons.Filled.Favorite), NavigationItem("服务器", Icons.Filled.Share),
            NavigationItem("同步", Icons.Filled.Refresh), NavigationItem("睡眠", Icons.Filled.Home),
        )
        Scaffold(
            topBar = { SmallTopAppBar(title = items[page].label) },
            bottomBar = { NavigationBar(items = items, selected = page, onClick = { save(); page = it }) },
        ) { padding ->
            key(page) {
                Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    when (page) { 0 -> Status(); 1 -> Server(); 2 -> Sync(); else -> Sleep() }
                }
            }
        }
    }

    @Composable
    private fun Status() {
        var live by remember { mutableStateOf(LiveStore.load(this)) }
        LaunchedEffect(Unit) { while (true) { live = LiveStore.load(this@MainActivity); delay(1000) } }
        Card {
            BasicComponent(
                title = if (live.bpm in 20..260) "${live.bpm} BPM" else "-- BPM",
                summary = live.age()?.let { "${it / 1000} 秒前收到" } ?: "等待数据",
            )
            BasicComponent(title = "模块", summary = if (live.hooks > 0) "已挂钩 ${live.hooks} 个方法" else "未生效")
            BasicComponent(title = "最近上报", summary = live.uploadMsg.ifBlank { "暂无" })
        }
        Card { SuperSwitch(cfg.enabled, { cfg = cfg.copy(enabled = it); save() }, "启用上报与后台同步") }
        Action("发送测试") {
            save()
            val c = cfg
            val bpm = live.bpm.takeIf { it in 20..260 } ?: 72
            thread {
                val r = SleepyClient(c).upload(Sample(bpm, "manual-test", "test", System.currentTimeMillis()), true)
                toast(r.message)
            }
        }
        Action("重启小米运动健康") {
            thread {
                val ok = runCatching { ProcessBuilder("su", "-c", "am force-stop ${Bridge.TARGET}").start().waitFor() == 0 }.getOrDefault(false)
                toast(if (ok) "已停止，等待后台拉起" else "需要 root 授权")
            }
        }
        Action("复制诊断信息") {
            val text = "SleepyPulse 1.5.0\n${live.detail}\nBPM ${live.bpm} sleep=${live.sleep} ${live.uploadMsg}\n${live.log}"
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("SleepyPulse", text))
            toast("已复制")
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
        Card { SuperSwitch(cfg.sportOverlay, { cfg = cfg.copy(sportOverlay = it) }, "运动界面悬浮球") }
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
            val c = cfg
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
