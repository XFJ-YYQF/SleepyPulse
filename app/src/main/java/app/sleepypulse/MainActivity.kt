package app.sleepypulse

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.widget.EditText
import androidx.appcompat.app.AppCompatActivity
import app.sleepypulse.databinding.ActivityMainBinding
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private lateinit var b: ActivityMainBinding
    private var catalog = emptyList<PageStatus>()
    private var sleepId = -1
    private var awakeId = -1
    private var watching = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        catalog = StatusCatalog.load(this)
        fill(ConfigStore.load(this))
        b.refreshStatusButton.setOnClickListener { refreshStatuses() }
        b.sleepPickButton.setOnClickListener { pick(getString(R.string.pick_sleep), sleepId) { sleepId = it.id; showPicks(); snack(getString(R.string.status_chosen, it.name)) } }
        b.awakePickButton.setOnClickListener { pick(getString(R.string.pick_awake), awakeId) { awakeId = it.id; showPicks(); snack(getString(R.string.status_chosen, it.name)) } }
        b.saveButton.setOnClickListener { save() }
        b.testButton.setOnClickListener {
            runNet { SleepyClient(read()).upload(Sample(shownBpm(), "manual-test", "test", System.currentTimeMillis()), true).also(::remember) }
        }
        b.queryButton.setOnClickListener { runNet { SleepyClient(read()).query() } }
        b.removeButton.setOnClickListener { confirmRemove() }
        b.openButton.setOnClickListener {
            snack(packageManager.getLaunchIntentForPackage(Bridge.TARGET)?.let {
                startActivity(it); getString(R.string.opened)
            } ?: getString(R.string.missing_health))
        }
        b.stopButton.setOnClickListener {
            io.execute {
                snack(runCatching {
                    val p = ProcessBuilder("su", "-c", "am force-stop ${Bridge.TARGET}").redirectErrorStream(true).start()
                    if (p.waitFor() == 0) getString(R.string.stopped) else getString(R.string.su_fail)
                }.getOrElse { getString(R.string.su_fail) })
            }
        }
        b.batteryButton.setOnClickListener {
            snack(runCatching {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).setData(Uri.parse("package:$packageName")))
                getString(R.string.battery_opened)
            }.getOrElse { getString(R.string.battery_fail) })
        }
        b.exportButton.setOnClickListener { clip(read().json()); snack(getString(R.string.exported)) }
        b.importButton.setOnClickListener {
            val text = getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString()
            runCatching { fill(parseConfig(text, b.secretInput.text?.toString().orEmpty())) }
                .onSuccess { snack(getString(R.string.imported)) }
                .onFailure { snack(getString(R.string.import_fail)) }
        }
        b.diagButton.setOnClickListener { clip(diagnostic()); snack(getString(R.string.diag_copied)) }
    }

    private val tick = object : Runnable {
        override fun run() { paint(); main.postDelayed(this, 1000) }
    }

    override fun onStart() {
        super.onStart()
        watching = true
        ConfigStore.setWatching(this, true)
        paint()
        main.postDelayed(tick, 1000)
    }

    override fun onStop() {
        main.removeCallbacks(tick)
        watching = false
        ConfigStore.setWatching(this, false)
        super.onStop()
    }

    private fun save() {
        val next = read()
        val bad = next.problems()
        if (bad.isNotEmpty()) return snack(bad.joinToString("\n"))
        val saved = next.norm()
        ConfigStore.save(this, saved)
        Bridge.changed(this)
        snack(getString(if (saved.enabled) R.string.saved_on else R.string.saved_off))
    }

    private fun confirmRemove() {
        val cfg = read()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.remove_title)
            .setMessage(getString(R.string.remove_body, cfg.showName.ifBlank { "—" }, cfg.deviceId.ifBlank { "—" }))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.remove) { _, _ -> runNet { SleepyClient(cfg).remove() } }
            .show()
    }

    private fun paint() {
        val live = LiveStore.load(this)
        val fresh = live.fresh(num(b.staleInput, 90))
        val accent = MaterialColors.getColor(b.bpmValue, com.google.android.material.R.attr.colorOnPrimaryContainer)
        val muted = MaterialColors.getColor(b.bpmValue, com.google.android.material.R.attr.colorOnSurfaceVariant)
        b.bpmValue.text = if (live.bpm in 20..260) live.bpm.toString() else "--"
        b.bpmValue.setTextColor(if (fresh) accent else muted)
        b.bpmMeta.text = when {
            live.at <= 0L -> getString(R.string.waiting)
            fresh -> "${StatusText.label(live.kind)} · ${ago(live.age())} · ${live.source.substringAfterLast('.')}"
            else -> "${getString(R.string.stale)} · ${ago(live.age())}"
        }
        val injected = live.hooksAt > 0 && System.currentTimeMillis() - live.hooksAt < 600_000
        b.hookMeta.text = when {
            injected && live.hooks > 0 -> getString(R.string.hook_ok, live.hooks)
            injected -> getString(R.string.hook_none)
            else -> getString(R.string.hook_off)
        }
        b.uploadMeta.text = live.uploadMsg.ifBlank { getString(R.string.upload_none) }
        b.sleepMeta.text = when (live.sleep) {
            1 -> getString(R.string.sleep_yes, ago(if (live.sleepAt <= 0) null else (System.currentTimeMillis() - live.sleepAt).coerceAtLeast(0))) +
                live.sleepSource.substringAfterLast('.').let { if (it.isBlank()) "" else " · $it" }
            0 -> getString(R.string.sleep_no, live.sleepSource.ifBlank { "已同步" })
            else -> getString(R.string.sleep_unknown)
        }
        val bpm = live.bpm.takeIf { it in 20..260 } ?: 72
        b.preview.text = getString(R.string.preview, StatusText.render(b.tplInput.text?.toString().orEmpty(), bpm, "sport", "运动", 0))
    }

    private fun fill(c: PulseConfig) {
        b.serverInput.setText(c.serverUrl)
        b.secretInput.setText(c.secret)
        b.idInput.setText(c.deviceId)
        b.nameInput.setText(c.showName)
        b.tplInput.setText(c.statusTemplate)
        b.staleTplInput.setText(c.staleTemplate)
        b.intervalInput.setText(c.minIntervalSec.toString())
        b.keepaliveInput.setText(c.keepaliveSec.toString())
        b.staleInput.setText(c.staleSec.toString())
        b.minInput.setText(c.minBpm.toString())
        b.maxInput.setText(c.maxBpm.toString())
        b.extraInput.setText(c.extraHooks)
        b.enabledSwitch.isChecked = c.enabled
        b.sportSwitch.isChecked = c.uploadSport
        b.dailySwitch.isChecked = c.uploadDaily
        b.fieldsSwitch.isChecked = c.includeFields
        b.overlaySwitch.isChecked = c.sportOverlay
        b.probeSwitch.isChecked = c.classProbe
        b.trustSwitch.isChecked = c.trustAllCerts
        b.bindPageSwitch.isChecked = c.bindPage
        b.holdInput.setText(c.sleepHoldHours.toString())
        sleepId = c.sleepStatusId
        awakeId = c.awakeStatusId
        showPicks()
        b.apiGroup.check(if (c.apiStyle == "v4") R.id.apiV4 else R.id.apiV5)
        b.usingGroup.check(when (c.usingMode) {
            "always" -> R.id.usingAlways
            "sport" -> R.id.usingSport
            else -> R.id.usingFresh
        })
    }

    private fun read() = PulseConfig(
        serverUrl = b.serverInput.text?.toString().orEmpty(),
        secret = b.secretInput.text?.toString().orEmpty(),
        deviceId = b.idInput.text?.toString().orEmpty(),
        showName = b.nameInput.text?.toString().orEmpty(),
        enabled = b.enabledSwitch.isChecked,
        apiStyle = if (b.apiV4.isChecked) "v4" else "v5",
        statusTemplate = b.tplInput.text?.toString().orEmpty(),
        staleTemplate = b.staleTplInput.text?.toString().orEmpty(),
        minIntervalSec = num(b.intervalInput, 5),
        keepaliveSec = num(b.keepaliveInput, 30),
        staleSec = num(b.staleInput, 90),
        usingMode = when {
            b.usingAlways.isChecked -> "always"
            b.usingSport.isChecked -> "sport"
            else -> "fresh"
        },
        uploadSport = b.sportSwitch.isChecked,
        uploadDaily = b.dailySwitch.isChecked,
        includeFields = b.fieldsSwitch.isChecked,
        sportOverlay = b.overlaySwitch.isChecked,
        classProbe = b.probeSwitch.isChecked,
        trustAllCerts = b.trustSwitch.isChecked,
        minBpm = num(b.minInput, 25),
        maxBpm = num(b.maxInput, 250),
        extraHooks = b.extraInput.text?.toString().orEmpty(),
        watching = watching,
        bindPage = b.bindPageSwitch.isChecked,
        sleepStatusId = sleepId,
        awakeStatusId = awakeId,
        sleepHoldHours = num(b.holdInput, 12),
    )

    private fun runNet(block: () -> NetResult) {
        io.execute {
            val result = runCatching(block).getOrElse { NetResult(false, 0, it.message ?: "失败") }
            snack(getString(if (result.ok) R.string.ok_prefix else R.string.fail_prefix, result.message))
        }
    }

    private fun remember(result: NetResult) {
        LiveStore.update(this) { it.copy(uploadAt = System.currentTimeMillis(), uploadOk = result.ok, uploadMsg = result.message) }
    }

    private fun shownBpm() = LiveStore.load(this).bpm.takeIf { it in 20..260 } ?: 72
    private fun num(field: EditText, def: Int) = field.text?.toString()?.toIntOrNull() ?: def
    private fun snack(text: String) { main.post { Snackbar.make(b.root, text, Snackbar.LENGTH_LONG).show() } }
    private fun clip(text: String) {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("SleepyPulse", text))
    }

    private fun diagnostic(): String {
        val live = LiveStore.load(this)
        val mi = runCatching { packageManager.getPackageInfo(Bridge.TARGET, 0).versionName }.getOrNull()
        val battery = runCatching { getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName) }.getOrDefault(false)
        return "SleepyPulse 1.4.1\n"${Urls.host(b.serverInput.text?.toString().orEmpty())} api=${if (b.apiV4.isChecked) "v4" else "v5"} enabled=${b.enabledSwitch.isChecked} battery=$battery\n页面状态 睡=$sleepId 醒=$awakeId\n小米运动健康 ${mi ?: "未安装"}\n${live.detail}\nBPM ${live.bpm} sleep=${live.sleep} ${live.uploadMsg}\n${live.log}"
    }

    private fun refreshStatuses() {
        if (b.serverInput.text.isNullOrBlank()) return snack(getString(R.string.status_empty))
        io.execute {
            val (result, list) = SleepyClient(read()).listStatuses()
            if (result.ok && list.isNotEmpty()) StatusCatalog.save(this, list)
            snack(result.message)
            main.post {
                if (result.ok && list.isNotEmpty()) catalog = list
                showPicks()
            }
        }
    }

    private fun pick(title: String, current: Int, onPick: (PageStatus) -> Unit) {
        if (catalog.isEmpty()) return snack(getString(R.string.status_need_list))
        val labels = catalog.map { item ->
            val desc = item.desc.take(42)
            if (desc.isBlank()) "${item.id}  ${item.name}" else "${item.id}  ${item.name} · $desc"
        }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setSingleChoiceItems(labels, catalog.indexOfFirst { it.id == current }) { dialog, which ->
                onPick(catalog[which])
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showPicks() {
        val sleep = catalog.find { it.id == sleepId }
        val awake = catalog.find { it.id == awakeId }
        b.sleepPickButton.text = when {
            sleep != null -> getString(R.string.sleep_picked, sleep.name)
            sleepId >= 0 -> getString(R.string.sleep_picked, "状态 $sleepId")
            else -> getString(R.string.sleep_unset)
        }
        b.awakePickButton.text = when {
            awake != null -> getString(R.string.awake_picked, awake.name)
            awakeId >= 0 -> getString(R.string.awake_picked, "状态 $awakeId")
            else -> getString(R.string.awake_unset)
        }
        b.sleepPickDesc.text = sleep?.desc.orEmpty()
        b.awakePickDesc.text = awake?.desc?.ifBlank { getString(R.string.sleep_detect_help) } ?: getString(R.string.sleep_detect_help)
    }

    private fun ago(ms: Long?) = when {
        ms == null -> "尚未收到"
        ms < 1_500 -> "刚刚"
        ms < 60_000 -> "${ms / 1000} 秒前"
        ms < 3_600_000 -> "${ms / 60_000} 分钟前"
        else -> "${ms / 3_600_000} 小时前"
    }
}
