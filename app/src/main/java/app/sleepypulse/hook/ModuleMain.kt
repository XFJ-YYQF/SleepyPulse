package app.sleepypulse.hook

import android.app.Activity
import android.app.Application
import android.app.Instrumentation
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import app.sleepypulse.Bridge
import app.sleepypulse.PulseConfig
import app.sleepypulse.Sample
import app.sleepypulse.SleepyClient
import app.sleepypulse.parseConfig
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.lang.reflect.Method
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

class ModuleMain : IXposedHookLoadPackage {
    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName != Bridge.TARGET || !seen.add(lpparam.processName ?: Bridge.TARGET)) return
        process = lpparam.processName ?: Bridge.TARGET
        runCatching { bootHooks() }.onFailure { log("启动钩子失败 ${it.message}") }
    }

    private fun bootHooks() {
        hook(Instrumentation::class.java, "callApplicationOnCreate", Application::class.java) {
            (it.args.firstOrNull() as? Application)?.let(::boot)
        }
        hook(Application::class.java, "onCreate") {
            (it.thisObject as? Application)?.takeIf { app -> app.packageName == Bridge.TARGET }?.let(::boot)
        }
        hook(Instrumentation::class.java, "callActivityOnResume", Activity::class.java, after = true) {
            (it.args.firstOrNull() as? Activity)?.takeIf(Bubble::sport)?.let(Bubble::sync)
        }
        hook(Instrumentation::class.java, "callActivityOnPause", Activity::class.java) {
            (it.args.firstOrNull() as? Activity)?.takeIf(Bubble::sport)?.let(Bubble::detach)
        }
    }

    private fun boot(app: Application) {
        if (!booted.add(process + System.identityHashCode(app))) return
        Reporter.start(app)
        Hooks.install(app)
    }

    companion object {
        private val seen = ConcurrentHashMap.newKeySet<String>()
        private val booted = ConcurrentHashMap.newKeySet<String>()
        @Volatile var process = Bridge.TARGET
    }
}

private fun hook(cls: Class<*>, name: String, vararg args: Any, after: Boolean = false, block: (XC_MethodHook.MethodHookParam) -> Unit) {
    val hook = object : XC_MethodHook() {
        override fun beforeHookedMethod(param: MethodHookParam) { if (!after) runCatching { block(param) } }
        override fun afterHookedMethod(param: MethodHookParam) { if (after) runCatching { block(param) } }
    }
    XposedHelpers.findAndHookMethod(cls, name, *args, hook)
}

private fun log(msg: String) {
    Log.i("SleepyPulse", msg)
    runCatching { XposedBridge.log("[SleepyPulse] $msg") }
}

private object Remote {
    @Volatile var cfg = PulseConfig()
    @Volatile private var at = 0L
    fun get(ctx: Context, force: Boolean = false): PulseConfig {
        val now = android.os.SystemClock.elapsedRealtime()
        if (!force && at != 0L && now - at < 60_000) return cfg
        val xsp = xspBlob()
        val raw = xsp?.takeIf { it.contains("\"secret\":\"") && !it.contains("\"secret\":\"\"") } ?: runCatching {
            ctx.contentResolver.query(Bridge.URI, null, null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull() ?: xsp
        cfg = runCatching { parseConfig(raw) }.getOrDefault(PulseConfig())
        at = now
        return cfg
    }
    fun invalidate() { at = 0 }
    private var pref: Any? = null
    private var reload: java.lang.reflect.Method? = null
    private var getString: java.lang.reflect.Method? = null
    private fun xspBlob(): String? = runCatching {
        if (pref == null) {
            val c = Class.forName("de.robv.android.xposed.XSharedPreferences")
            pref = c.getConstructor(String::class.java, String::class.java).newInstance(Bridge.MODULE, "sleepypulse_config")
            runCatching { c.getMethod("makeWorldReadable").invoke(pref) }
            reload = c.getMethod("reload")
            getString = c.getMethod("getString", String::class.java, String::class.java)
        }
        reload?.invoke(pref)
        getString?.invoke(pref, "blob", null) as? String
    }.getOrNull()
}

private object Bus {
    fun call(ctx: Context, fill: Bundle.() -> Unit) {
        runCatching { ctx.contentResolver.call(Bridge.URI, "report", null, Bundle().apply(fill)) }
    }
}

private object Hooks {
    private val builtin = listOf(
        "com.xiaomi.fitness.sport_manager.server.SportDataServer" to "onPhoneDataChanged",
        "com.xiaomi.fitness.sport.model.CommonSportModel" to "onPhoneDataChanged",
        "com.xiaomi.fitness.sport_eco_manager.server.EcoSportDataServer" to "onPhoneDataChanged",
        "com.xiaomi.fitness.sport_eco.model.CommonSportModel" to "onPhoneDataChanged",
        "com.xiaomi.fitness.sport.viewmodel.BaseSportVM" to "onSuccess",
        "com.xiaomi.fit.fitness.export.data.aggregation.DailyHrReport" to "setLatestHrRecord",
    )

    fun install(app: Application) {
        val lines = mutableListOf<String>()
        var n = 0
        val cfg = Remote.get(app, true)
        (builtin.map { (c, m) -> Triple(c, m, "") } + parseExtra(cfg.extraHooks)).forEach { (cls, method, kindHint) ->
            val type = runCatching { Class.forName(cls, false, app.classLoader) }.getOrNull()
            if (type == null) { lines += "- ${cls.substringAfterLast('.')} 不存在"; return@forEach }
            val names = listOf(method) + if (method == "setLatestHrRecord") listOf("setHr") else listOf("onDataChanged", "onPhoneDataChanged")
            val found = names.firstNotNullOfOrNull { name -> methods(type, name).takeIf { it.isNotEmpty() }?.let { name to it } }
            if (found == null) { lines += "- ${type.simpleName}#$method 不存在"; return@forEach }
            found.second.forEach { m ->
                val ok = if (kindHint.equals("sleep", true)) SleepWatch.hook(m, type.simpleName) else attach(m, cls, found.first, kindHint)
                if (ok) { n++; lines += "+ ${type.simpleName}#${found.first}" }
            }
        }
        n += SleepWatch.install(app, lines)
        n += rawHr(app, lines)
        if (ModuleMain.process == Bridge.TARGET) autoSync(app)
        if (cfg.classProbe) probe(app)
        val ver = runCatching { app.packageManager.getPackageInfo(Bridge.TARGET, 0).versionName ?: "?" }.getOrDefault("?")
        val detail = "小米运动健康 $ver\n进程 ${ModuleMain.process}\n已挂钩 $n 个方法\n${lines.joinToString("\n")}"
        log(detail)
        Bus.call(app) { putString("type", "hooks"); putInt("n", n); putString("detail", detail); putString("ver", ver); putString("proc", ModuleMain.process) }
        if (n == 0) log("没有心率 Hook。打开类探针，或在额外 Hook 里填写 类名#方法名。")
    }

    /** 手环数据同步入库时直接取心率，不依赖任何界面。 */
    private fun rawHr(app: Application, lines: MutableList<String>): Int {
        val name = "com.xiaomi.fit.fitness.device.mi.parse.utils.MiParsedDataRecorder"
        val type = runCatching { Class.forName(name, false, app.classLoader) }.getOrNull()
        val found = type?.let { methods(it, "recordDailyRecord") }.orEmpty()
        var n = 0
        found.forEach { m ->
            runCatching {
                m.isAccessible = true
                XposedBridge.hookMethod(m, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        runCatching {
                            val records = param.args.getOrNull(2) as? List<*> ?: return
                            val (time, bpm) = records.mapNotNull { r ->
                                if (r == null) return@mapNotNull null
                                val hr = num(field(r, "hr"))?.takeIf { it in 20..260 } ?: return@mapNotNull null
                                (timeOf(r) ?: return@mapNotNull null) to hr
                            }.maxByOrNull { it.first } ?: return
                            val age = (System.currentTimeMillis() - time) / 1000
                            log("同步到心率 $bpm，记录于 ${age}s 前")
                            if (age <= 300) Reporter.offer(bpm, "recordDailyRecord", "daily", time)
                        }.onFailure { log("解析心率失败 $it") }
                    }
                })
                n++
                lines += "+ MiParsedDataRecorder#recordDailyRecord"
            }
        }
        if (n == 0) lines += "- MiParsedDataRecorder#recordDailyRecord 不存在"
        return n
    }

    /** 定时让小米运动健康在后台和手环同步（按 3.59.1 的类名）。 */
    private fun autoSync(app: Application) {
        val handler = Handler(Looper.getMainLooper())
        handler.postDelayed(object : Runnable {
            override fun run() {
                runCatching {
                    if (Remote.get(app).enabled) {
                        val pkg = "com.xiaomi.fit.fitness.manager"
                        val manager = Class.forName("$pkg.FitnessDataSyncManager", false, app.classLoader)
                        val ext = Class.forName("$pkg.FitnessSyncerExtKt", false, app.classLoader)
                        val syncer = XposedHelpers.callStaticMethod(ext, "getInstance", XposedHelpers.getStaticObjectField(manager, "Companion"))
                        XposedHelpers.callMethod(syncer, "testDeviceSync", true)
                        log("已请求后台同步")
                    }
                }.onFailure { log("后台同步失败 $it") }
                handler.postDelayed(this, Remote.get(app).syncIntervalSec * 1000L)
            }
        }, 15_000)
    }

    private fun attach(method: Method, className: String, methodName: String, kindHint: String) = runCatching {
        method.isAccessible = true
        val kind = when {
            kindHint.equals("daily", true) || kindHint.equals("sport", true) -> kindHint.lowercase()
            className.contains("Hr") || className.contains("Heart") || methodName.contains("Hr") -> "daily"
            else -> "sport"
        }
        val source = "${className.substringAfterLast('.')}#$methodName"
        XposedBridge.hookMethod(method, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                runCatching {
                    val bpm = param.args.firstNotNullOfOrNull { bpmOf(it) } ?: return
                    val time = param.args.firstOrNull()?.let { timeOf(it) }
                    if (kind == "daily") {
                        if (time != null && System.currentTimeMillis() - time > 180_000) return
                    }
                    Reporter.offer(bpm, source, kind, time)
                }
            }
        })
        true
    }.getOrDefault(false)

    private fun methods(type: Class<*>, name: String): List<Method> {
        val out = mutableListOf<Method>()
        var c: Class<*>? = type
        while (c != null && c != Any::class.java) { out += c.declaredMethods.filter { it.name == name }; c = c.superclass }
        return out
    }

    private fun parseExtra(raw: String) = raw.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
        .mapNotNull { line ->
            val p = line.split("#").map { it.trim() }
            val cls = p.getOrNull(0)?.takeIf { it.contains('.') } ?: return@mapNotNull null
            Triple(cls, p.getOrNull(1).orEmpty().ifBlank { "onPhoneDataChanged" }, p.getOrNull(2).orEmpty())
        }.take(12).toList()

    private val fields = listOf("heart_rate", "heartRate", "mHeartRate", "gym_hr", "hr", "bpm", "latestHr", "latest_hr")

    private fun bpmOf(obj: Any?, depth: Int = 0): Int? {
        val direct = num(obj)
        if (direct in 20..260) return direct
        if (obj == null || obj is String || obj is Number || depth > 3) return null
        fields.firstNotNullOfOrNull { num(field(obj, it))?.takeIf { n -> n in 20..260 } }?.let { return it }
        bpmOf(field(obj, "phoneSportData"), depth + 1)?.let { return it }
        (field(obj, "list") as? Iterable<*>)?.forEach { item ->
            if (item == null) return@forEach
            val desc = field(item, "dataDes")?.toString().orEmpty()
            if (!desc.contains("心率") && !desc.contains("heart", true)) return@forEach
            num(field(item, "data"))?.takeIf { it in 20..260 }?.let { return it }
        }
        return null
    }

    private fun timeOf(obj: Any): Long? = listOf("time", "timestamp", "ts", "updateTime").firstNotNullOfOrNull { name ->
        (field(obj, name) as? Number)?.toLong()?.takeIf { it > 0 }?.let { if (it > 10_000_000_000L) it else it * 1000 }
    }

    private fun num(v: Any?) = when (v) {
        is Number -> v.toInt()
        is String -> v.trim().toIntOrNull() ?: v.trim().toDoubleOrNull()?.toInt()
        else -> null
    }

    private val fieldCache = HashMap<String, java.lang.reflect.Field?>()
    private fun field(obj: Any, name: String): Any? {
        val key = obj.javaClass.name + '\u0000' + name
        val cached = synchronized(fieldCache) { if (fieldCache.containsKey(key)) fieldCache[key] else Unit }
        val f = if (cached !== Unit) cached as java.lang.reflect.Field? else synchronized(fieldCache) {
            var c: Class<*>? = obj.javaClass
            var found: java.lang.reflect.Field? = null
            while (c != null && found == null) {
                found = runCatching { c!!.getDeclaredField(name) }.getOrNull()
                c = c?.superclass
            }
            found?.isAccessible = true
            fieldCache[key] = found
            found
        }
        return runCatching { f?.get(obj) }.getOrNull()
    }

    private fun probe(app: Application) {
        val seen = HashSet<String>()
        val hooks = arrayOfNulls<Set<XC_MethodHook.Unhook>>(1)
        hooks[0] = XposedBridge.hookAllMethods(ClassLoader::class.java, "loadClass", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (seen.size >= 60) {
                    hooks[0]?.forEach { it.unhook() }
                    return
                }
                if (param.thisObject !== app.classLoader) return
                val name = param.args.firstOrNull() as? String ?: return
                val hit = (name.startsWith("com.xiaomi.") || name.startsWith("com.mi.")) &&
                    (name.contains("Heart", true) || name.contains("Hr") || name.contains("SportData") || name.contains("Sleep", true))
                if (!hit || !seen.add(name)) return
                log("probe $name")
                if (seen.size % 12 == 1 && Remote.cfg.watching) {
                    Bus.call(app) { putString("type", "log"); putString("msg", "探针 " + seen.joinToString(" | ")) }
                }
                if (seen.size >= 60) hooks[0]?.forEach { it.unhook() }
            }
        })
    }
}

private object SleepWatch {
    @Volatile var sleeping: Boolean? = null
    @Volatile var at = 0L
    @Volatile var source = ""
    private val cache = HashMap<String, java.lang.reflect.Field?>()
    private val hooked = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val recordNames = setOf("recordSleepSegment", "recordNightSleep", "recordDaytimeSleep", "updateSleepSegment", "recordDayNightSleep")
    private val setterNames = setOf("setBedTime", "setWakeupTime", "setWakeUpTime", "setSleepItems", "setSleepStates", "setSleepSegments", "setGoBedTime", "setLeaveBedTime", "build", "addSleepState")
    private val beds = listOf("bedTime", "goBedTime", "deviceBedTime", "sleepTime", "startTime", "start_time")
    private val wakes = listOf("wakeupTime", "wakeUpTime", "deviceWakeupTime", "leaveBedTime", "endTime", "end_time", "wakeTime")

    fun install(app: Application, lines: MutableList<String>): Int {
        var n = 0
        listOf(
            "com.xiaomi.fit.fitness.impl.FitnessDataRecorderImpl",
            "com.xiaomi.fit.fitness.export.data.item.SleepSegmentReport",
            "com.xiaomi.fit.fitness.export.data.item.SleepSegmentReport\$Builder",
            "com.xiaomi.fit.fitness.parser.data.NightSleepReport",
            "com.xiaomi.fit.fitness.export.data.aggregation.AllDaySleepReport",
            "com.xiaomi.fit.fitness.export.data.item.DayNightSleepReport",
            "com.xiaomi.fit.data.common.data.daily.SleepStateItem",
        ).forEach { name ->
            val type = runCatching { Class.forName(name, false, app.classLoader) }.getOrNull()
            if (type == null) lines += "- ${name.substringAfterLast('.')} 不存在"
            else n += attach(type, lines)
        }
        XposedBridge.hookAllMethods(ClassLoader::class.java, "loadClass", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val name = param.args.firstOrNull() as? String ?: return
                if (!name.startsWith("com.xiaomi.") && !name.startsWith("com.mi.")) return
                if (!name.contains("Sleep") && !name.contains("FitnessDataRecorder")) return
                (param.result as? Class<*>)?.let { attach(it, null) }
            }
        })
        if (n == 0) lines += "- 还没挂上睡眠上报。打开一次小米运动健康的睡眠页，或等手环同步。"
        return n
    }

    private fun attach(type: Class<*>, lines: MutableList<String>?): Int {
        if (!hooked.add(type.name)) return 0
        val names = if (type.name.contains("Recorder")) recordNames else setterNames + recordNames
        var n = 0
        var c: Class<*>? = type
        val seen = HashSet<String>()
        while (c != null && c != Any::class.java) {
            c.declaredMethods.filter { it.name in names && seen.add(it.name + it.parameterCount) }.forEach { m ->
                if (hook(m, type.simpleName)) { n++; lines?.add("+ ${type.simpleName}#${m.name}") }
            }
            c = c.superclass
        }
        return n
    }

    fun hook(method: Method, simple: String) = runCatching {
        method.isAccessible = true
        val source = "$simple#${method.name}"
        val allowText = true
        XposedBridge.hookMethod(method, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                runCatching {
                    consider(param.thisObject, source, allowText)
                    param.args.forEach { consider(it, source, allowText) }
                    consider(param.result, source, allowText)
                }
            }
        })
        true
    }.getOrDefault(false)

    fun expire(hours: Int): Boolean {
        val old = sleeping
        if (old == true && System.currentTimeMillis() - at > hours.coerceIn(1, 24) * 3_600_000L) {
            sleeping = false; at = System.currentTimeMillis(); source = "超时"; return true
        }
        return false
    }

    private val barren = HashSet<String>()

    fun consider(obj: Any?, source: String, allowText: Boolean = false) {
        val hit = eval(obj, 0, allowText) ?: return
        val changed = hit.sleeping != sleeping
        if (!changed && System.currentTimeMillis() - at < 60_000) return
        sleeping = hit.sleeping
        at = System.currentTimeMillis()
        this.source = source
        if (changed) Reporter.onSleep()
    }

    private fun eval(obj: Any?, depth: Int, allowText: Boolean): Hit? {
        if (obj == null || obj is Number || obj is Boolean || depth > 2) return null
        if (obj is String) {
            if (!allowText) return null
            return when {
                obj.contains("睡眠中") || obj.contains("已入睡") || obj.equals("sleeping", true) -> Hit(true, Long.MAX_VALUE)
                obj.contains("清醒") || obj.contains("已醒来") || obj.equals("awake", true) -> Hit(false, Long.MAX_VALUE)
                else -> null
            }
        }
        if (obj is Iterable<*>) {
            var best: Hit? = null
            var n = 0
            for (item in obj) {
                if (n++ == 12) break
                val hit = eval(item, depth + 1, allowText) ?: continue
                val current = best
                if (current == null || hit.start >= current.start) best = hit
            }
            return best
        }
        if (obj.javaClass.isArray) {
            val len = java.lang.reflect.Array.getLength(obj).coerceAtMost(8)
            var best: Hit? = null
            for (i in 0 until len) {
                val hit = eval(java.lang.reflect.Array.get(obj, i), depth + 1, true) ?: continue
                val current = best
                if (current == null || hit.start >= current.start) best = hit
            }
            return best
        }
        val cn = obj.javaClass.name
        if (cn.startsWith("android.") || cn.startsWith("androidx.") || cn.startsWith("java.")) return null
        if (cn in barren) return null
        val now = System.currentTimeMillis()
        val bed = beds.firstNotNullOfOrNull { timeOf(field(obj, it)) }
        val wake = wakes.firstNotNullOfOrNull { timeOf(field(obj, it)) }
        val state = listOf("sleepState", "state", "stage").firstNotNullOfOrNull { (field(obj, it) as? Number)?.toInt() }
        val items = listOf("sleepItems", "sleepStates", "sleepSegments").firstNotNullOfOrNull { field(obj, it) as? Iterable<*> }
        items?.let { list ->
            var cover: Hit? = null
            for (item in list) {
                val hit = eval(item, depth + 1, true) ?: continue
                val prev = cover?.start ?: Long.MIN_VALUE
                if (hit.start <= now && hit.start >= prev) cover = hit
            }
            val chosen = cover
            if (chosen != null && chosen.start > now - 16 * 3_600_000L) return chosen
        }
        if (state != null && bed != null && bed <= now && bed > now - 16 * 3_600_000L) {
            val sleeping = stage(state) == true && (wake == null || wake > now - 120_000)
            return Hit(sleeping, bed)
        }
        if (bed != null && bed in now - 16 * 3_600_000L..now + 60_000) {
            val open = wake == null || wake > now - 120_000
            return Hit(open, bed)
        }
        if (wake != null && wake in now - 16 * 3_600_000L until now - 120_000) return Hit(false, wake)
        val start = bed
        var nested: Hit? = null
        if (depth == 0) {
            for (name in listOf("record", "data", "sleep", "sleepRecord", "latest", "latestSleep")) {
                nested = eval(field(obj, name), 1, allowText)
                if (nested != null) break
            }
        }
        if (nested == null && depth == 0 && start == null && !cn.contains("Sleep")) barren.add(cn)
        return nested
    }

    private fun stage(state: Int) = when (state) {
        0, 5 -> false
        2, 3, 4, 6 -> true
        else -> null
    }

    private fun timeOf(v: Any?): Long? {
        val n = millis(v) ?: return null
        return n.takeIf { it >= 1_000_000_000_000L }
    }

    private fun millis(v: Any?): Long? {
        val n = when (v) {
            is Number -> v.toLong()
            is String -> v.trim().toLongOrNull()
            else -> null
        } ?: return null
        if (n <= 0L) return 0L
        return if (n > 10_000_000_000L) n else n * 1000
    }

    private fun field(obj: Any, name: String): Any? {
        val key = obj.javaClass.name + '\u0000' + name
        val cached = synchronized(cache) { if (cache.containsKey(key)) cache[key] else Unit }
        val f = if (cached !== Unit) cached as java.lang.reflect.Field? else synchronized(cache) {
            var c: Class<*>? = obj.javaClass
            var found: java.lang.reflect.Field? = null
            while (c != null && found == null) {
                found = runCatching { c!!.getDeclaredField(name) }.getOrNull()
                c = c?.superclass
            }
            found?.isAccessible = true
            cache[key] = found
            found
        }
        return runCatching { f?.get(obj) }.getOrNull()
    }

    private fun methods(type: Class<*>): List<Method> {
        val out = mutableListOf<Method>()
        var c: Class<*>? = type
        while (c != null && c != Any::class.java) {
            out += c.declaredMethods.filter { m ->
                val name = m.name
                name.contains("sleep", true) || name.contains("bed", true) || name.contains("wake", true) ||
                    name == "setData" || name == "update" || name == "onSuccess" || name == "onChanged"
            }
            c = c.superclass
        }
        return out.distinctBy { it.name + it.parameterTypes.joinToString { p -> p.name } }
    }

    private data class Hit(val sleeping: Boolean, val start: Long)
}

private object Reporter {
    private val io = Executors.newSingleThreadExecutor { Thread(it, "SleepyPulse").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())
    private val pending = AtomicReference<Sample?>(null)
    private lateinit var app: Application
    private var last: Sample? = null
    private var lastKind = ""
    private var sentAt = 0L
    private var uiAt = 0L
    private var staleSent = false
    @Volatile private var sentPageId = Int.MIN_VALUE
    private var reportedSleep = Int.MIN_VALUE
    @Volatile private var lastUpload: Triple<Boolean, String, Long>? = null

    private fun pushPage() {
        if (!::app.isInitialized) return
        val c = Remote.get(app)
        if (SleepWatch.expire(c.sleepHoldHours)) sentPageId = Int.MIN_VALUE
        val sleeping = SleepWatch.sleeping
        val code = if (sleeping == true) 1 else if (sleeping == false) 0 else -1
        if (c.watching && code != reportedSleep) {
            reportedSleep = code
            Bus.call(app) { putString("type", "sleep"); putInt("sleep", code); putLong("at", SleepWatch.at); putString("source", SleepWatch.source) }
        }
        if (!c.bindPage || sleeping == null || c.serverUrl.isBlank() || c.secret.isBlank()) return
        val id = if (sleeping) c.sleepStatusId else c.awakeStatusId
        if (id < 0 || id == sentPageId) return
        val result = SleepyClient(c).setPageStatus(id)
        if (result.ok) sentPageId = id else log("页面状态失败 ${result.message}")
        if (c.watching) Bus.call(app) { putString("type", "upload"); putBoolean("ok", result.ok); putString("msg", result.message); putLong("at", System.currentTimeMillis()) }
    }

    fun start(application: Application) {
        if (::app.isInitialized) return
        app = application
        Remote.get(application, true)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) {
                Remote.invalidate()
                io.execute {
                    val cfg = Remote.get(app, true)
                    if (cfg.watching) snapshot()
                    pushPage()
                    flush(false)
                }
            }
        }
        val filter = IntentFilter(Bridge.ACTION)
        if (Build.VERSION.SDK_INT >= 33) application.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        else @Suppress("UnspecifiedRegisterReceiverFlag") application.registerReceiver(receiver, filter)
        main.postDelayed(object : Runnable {
            override fun run() { io.execute { pushPage(); flush(true) }; main.postDelayed(this, 10_000) }
        }, 5_000)
    }

    fun offer(bpm: Int, source: String, kind: String, measured: Long? = null) {
        if (!::app.isInitialized || bpm !in 20..260) return
        val now = System.currentTimeMillis()
        if (kind == "daily" && lastKind == "sport" && last != null && now - last!!.at < 20_000) return
        if (last?.bpm == bpm && now - (last?.at ?: 0) < 800) return
        val sample = Sample(bpm, source, kind, now, measured ?: now)
        last = sample; lastKind = kind; staleSent = false
        if (Bubble.showing) { Bubble.bpm = bpm; Bubble.refresh() }
        val c = Remote.get(app)
        if (c.watching && now - uiAt >= 1000) {
            uiAt = now
            Bus.call(app) { putString("type", "sample"); putInt("bpm", bpm); putString("source", source); putString("kind", kind); putLong("at", now) }
        }
        pending.set(sample)
        io.execute { flush(false) }
    }

    fun onSleep() {
        sentPageId = Int.MIN_VALUE
        if (::app.isInitialized) io.execute { pushPage() }
    }

    private fun flush(keepalive: Boolean) {
        val c = Remote.get(app)
        val now = System.currentTimeMillis()
        val queued = pending.getAndSet(null)
        val sample = queued ?: last?.takeIf { keepalive } ?: return
        if (!c.enabled || !c.ready() || sample.bpm !in c.minBpm..c.maxBpm) return
        if ((sample.kind == "daily" && !c.uploadDaily) || (sample.kind == "sport" && !c.uploadSport)) return
        val fresh = now - sample.at <= maxOf(c.staleSec, c.syncIntervalSec + 30) * 1000L
        if (!fresh && staleSent) return
        val wait = ((if (queued != null) c.minIntervalSec else c.keepaliveSec) * 1000L) - (now - sentAt)
        if (sentAt != 0L && wait > 0) {
            if (queued != null) pending.compareAndSet(null, queued)
            return
        }
        val result = SleepyClient(c).upload(sample, fresh)
        sentAt = now
        lastUpload = Triple(result.ok, result.message, now)
        if (result.ok) { if (!fresh) staleSent = true }
        else if (queued != null) pending.compareAndSet(null, queued)
        if (!result.ok) log("上报失败 ${result.message}")
        if (c.watching) Bus.call(app) { putString("type", "upload"); putBoolean("ok", result.ok); putString("msg", result.message); putLong("at", now) }
    }

    private fun snapshot() {
        lastUpload?.let { (ok, msg, at) -> Bus.call(app) { putString("type", "upload"); putBoolean("ok", ok); putString("msg", msg); putLong("at", at) } }
        last?.let { Bus.call(app) { putString("type", "sample"); putInt("bpm", it.bpm); putString("source", it.source); putString("kind", it.kind); putLong("at", it.at) } }
        val code = if (SleepWatch.sleeping == true) 1 else if (SleepWatch.sleeping == false) 0 else -1
        reportedSleep = code
        Bus.call(app) { putString("type", "sleep"); putInt("sleep", code); putLong("at", SleepWatch.at); putString("source", SleepWatch.source) }
    }
}

private object Bubble {
    private val views = WeakHashMap<Activity, TextView>()
    private val handler = Handler(Looper.getMainLooper())
    @Volatile var bpm = 0
    @Volatile var showing = false
    fun sport(a: Activity) = a.javaClass.name.let { it.contains(".sport.view.sporting.") || it.contains(".sport_eco.view.sporting.") || it.endsWith("SportLockScreenActivity") }
    fun sync(a: Activity) { if (Remote.cfg.sportOverlay) attach(a) else detach(a) }
    fun refresh() {
        val next = if (bpm in 20..260) "♥\n$bpm" else "♥\n--"
        handler.post { views.values.toList().forEach { if (it.text != next) it.text = next } }
    }
    fun detach(a: Activity) { a.runOnUiThread { views.remove(a)?.let { (it.parent as? ViewGroup)?.removeView(it) }; showing = views.isNotEmpty() } }

    private fun attach(a: Activity) = a.runOnUiThread {
        if (a.isFinishing || views[a]?.parent != null) return@runOnUiThread
        val decor = a.window?.decorView as? ViewGroup ?: return@runOnUiThread
        val d = { v: Int -> (a.resources.displayMetrics.density * v).toInt() }
        val bubble = TextView(a).apply {
            gravity = Gravity.CENTER; textSize = 13f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE); setLines(2)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.rgb(190, 48, 74)); setStroke(d(2), Color.WHITE) }
            text = if (bpm in 20..260) "♥\n$bpm" else "♥\n--"
        }
        decor.addView(bubble, FrameLayout.LayoutParams(d(58), d(58), Gravity.TOP or Gravity.END).apply { topMargin = d(108); marginEnd = d(14) })
        views[a] = bubble
        showing = true
        var downX = 0f; var downY = 0f; var sx = 0f; var sy = 0f; var dragged = false
        bubble.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; sx = v.x; sy = v.y; dragged = false; true }
                MotionEvent.ACTION_MOVE -> {
                    if (abs(e.rawX - downX) > d(8) || abs(e.rawY - downY) > d(8)) dragged = true
                    v.x = (sx + e.rawX - downX).coerceIn(0f, (decor.width - v.width).toFloat())
                    v.y = (sy + e.rawY - downY).coerceIn(0f, (decor.height - v.height).toFloat()); true
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragged) runCatching {
                        a.startActivity((a.packageManager.getLaunchIntentForPackage(Bridge.MODULE) ?: Intent().setClassName(Bridge.MODULE, "app.sleepypulse.MainActivity")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                    true
                }
                else -> false
            }
        }
    }
}
