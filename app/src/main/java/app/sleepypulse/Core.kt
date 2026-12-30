package app.sleepypulse

import android.content.Context
import android.content.Intent
import android.net.Uri
import java.net.URI
import org.json.JSONObject

data class PulseConfig(
    val serverUrl: String = "",
    val secret: String = "",
    val deviceId: String = "mi-heart",
    val showName: String = "心率",
    val enabled: Boolean = false,
    val apiStyle: String = "v5",
    val statusTemplate: String = "♥ {bpm} BPM",
    val staleTemplate: String = "心率离线",
    val minIntervalSec: Int = 5,
    val keepaliveSec: Int = 30,
    val staleSec: Int = 90,
    val usingMode: String = "fresh",
    val uploadSport: Boolean = true,
    val uploadDaily: Boolean = true,
    val includeFields: Boolean = true,
    val sportOverlay: Boolean = true,
    val classProbe: Boolean = false,
    val trustAllCerts: Boolean = false,
    val minBpm: Int = 25,
    val maxBpm: Int = 250,
    val extraHooks: String = "",
    val bindPage: Boolean = true,
    val sleepStatusId: Int = -1,
    val awakeStatusId: Int = -1,
    val sleepHoldHours: Int = 12,
    val watching: Boolean = false,
    val syncIntervalSec: Int = 60,
    val showTime: Boolean = false,
    val guard: Boolean = false,
) {
    fun ready() = serverUrl.isNotBlank() && secret.isNotBlank() && deviceId.isNotBlank() && showName.isNotBlank()

    fun norm(): PulseConfig {
        val lo = minBpm.coerceIn(20, 259)
        return copy(
            serverUrl = Urls.base(serverUrl),
            secret = secret.trim(),
            deviceId = deviceId.trim().take(64),
            showName = showName.trim().take(64),
            statusTemplate = statusTemplate.trim().ifBlank { "♥ {bpm} BPM" }.take(80),
            staleTemplate = staleTemplate.trim().ifBlank { "心率离线" }.take(80),
            apiStyle = if (apiStyle == "v4") "v4" else "v5",
            usingMode = if (usingMode == "always" || usingMode == "sport") usingMode else "fresh",
            minIntervalSec = minIntervalSec.coerceIn(2, 300),
            keepaliveSec = keepaliveSec.coerceIn(5, 3600),
            staleSec = staleSec.coerceIn(15, 3600),
            minBpm = lo,
            maxBpm = maxBpm.coerceIn(lo + 1, 260),
            extraHooks = extraHooks.take(2000),
            sleepStatusId = sleepStatusId.coerceAtLeast(-1),
            awakeStatusId = awakeStatusId.coerceAtLeast(-1),
            sleepHoldHours = sleepHoldHours.coerceIn(1, 24),
            syncIntervalSec = syncIntervalSec.coerceIn(15, 3600),
        )
    }

    fun problems(): List<String> = buildList {
        if (serverUrl.isBlank()) add("请填写服务器地址")
        else if (runCatching { URI(Urls.base(serverUrl)).toURL() }.isFailure) add("服务器地址无法解析")
        if (secret.isBlank()) add("请填写密钥")
        if (deviceId.isBlank() || deviceId.any { it.isWhitespace() }) add("设备 ID 不能为空或含空格")
        if (showName.isBlank()) add("请填写显示名称")
    }

    fun json(): String = JSONObject().apply {
        put("kind", "sleepypulse-config"); put("version", 1)
        put("server", serverUrl); put("secret", secret); put("id", deviceId); put("name", showName)
        put("enabled", enabled); put("api", apiStyle); put("tpl", statusTemplate); put("staleTpl", staleTemplate)
        put("interval", minIntervalSec); put("keepalive", keepaliveSec); put("stale", staleSec); put("using", usingMode)
        put("sport", uploadSport); put("daily", uploadDaily); put("fields", includeFields)
        put("overlay", sportOverlay); put("probe", classProbe); put("trust", trustAllCerts)
        put("minBpm", minBpm); put("maxBpm", maxBpm); put("extra", extraHooks)
        put("bindPage", bindPage); put("sleepId", sleepStatusId); put("awakeId", awakeStatusId); put("sleepHold", sleepHoldHours)
        put("watching", watching)
        put("syncSec", syncIntervalSec); put("showTime", showTime); put("guard", guard)
    }.toString()
}

fun parseConfig(raw: String?, keepSecret: String = ""): PulseConfig {
    if (raw.isNullOrBlank()) return PulseConfig()
    val o = JSONObject(raw)
    if (o.has("kind") && o.optString("kind") != "sleepypulse-config") error("不是 SleepyPulse 配置")
    return PulseConfig(
        serverUrl = o.optString("server"),
        secret = o.optString("secret").ifBlank { keepSecret },
        deviceId = o.optString("id", "mi-heart"),
        showName = o.optString("name", "心率"),
        enabled = o.optBoolean("enabled"),
        apiStyle = o.optString("api", "v5"),
        statusTemplate = o.optString("tpl", "♥ {bpm} BPM"),
        staleTemplate = o.optString("staleTpl", "心率离线"),
        minIntervalSec = o.optInt("interval", 5),
        keepaliveSec = o.optInt("keepalive", 30),
        staleSec = o.optInt("stale", 90),
        usingMode = o.optString("using", "fresh"),
        uploadSport = o.optBoolean("sport", true),
        uploadDaily = o.optBoolean("daily", true),
        includeFields = o.optBoolean("fields", true),
        sportOverlay = o.optBoolean("overlay", true),
        classProbe = o.optBoolean("probe"),
        trustAllCerts = o.optBoolean("trust"),
        minBpm = o.optInt("minBpm", 25),
        maxBpm = o.optInt("maxBpm", 250),
        extraHooks = o.optString("extra"),
        bindPage = o.optBoolean("bindPage", true),
        sleepStatusId = o.optInt("sleepId", -1),
        awakeStatusId = o.optInt("awakeId", -1),
        sleepHoldHours = o.optInt("sleepHold", 12),
        watching = o.optBoolean("watching"),
        syncIntervalSec = o.optInt("syncSec", 60),
        showTime = o.optBoolean("showTime"),
        guard = o.optBoolean("guard"),
    ).norm()
}

object ConfigStore {
    private const val PREF = "sleepypulse_config"
    fun load(ctx: Context): PulseConfig {
        val prefs = ctx.getSharedPreferences(PREF, 0)
        fun read(key: String) = prefs.getString(key, null)?.let { runCatching { parseConfig(it) }.getOrNull() }
        return read("blob") ?: read("backup") ?: PulseConfig()
    }
    fun save(ctx: Context, config: PulseConfig) = synchronized(this) {
        val c = config.norm()
        val edit = ctx.getSharedPreferences(PREF, 0).edit().putString("blob", c.json())
        if (c.ready()) edit.putString("backup", c.json())
        edit.commit()
        publish(ctx)
    }
    /** 只改“设置页是否在前台”。不把未保存的表单写回去。 */
    fun setWatching(ctx: Context, on: Boolean) = synchronized(this) {
        val prefs = ctx.getSharedPreferences(PREF, 0)
        val o = runCatching { JSONObject(prefs.getString("blob", null) ?: "{}") }.getOrDefault(JSONObject())
        if (o.optBoolean("watching") == on && o.has("watching")) return
        if (!o.has("kind")) o.put("kind", "sleepypulse-config")
        o.put("watching", on)
        prefs.edit().putString("blob", o.toString()).commit()
        publish(ctx)
        Bridge.changed(ctx)
    }
    private fun publish(ctx: Context) {
        runCatching {
            val dir = java.io.File(ctx.applicationInfo.dataDir, "shared_prefs")
            dir.setExecutable(true, false); dir.setReadable(true, false)
            java.io.File(dir, "$PREF.xml").setReadable(true, false)
        }
    }
}

data class Live(
    val bpm: Int = 0,
    val source: String = "",
    val kind: String = "",
    val at: Long = 0,
    val uploadAt: Long = 0,
    val uploadOk: Boolean = false,
    val uploadMsg: String = "",
    val hooks: Int = -1,
    val detail: String = "",
    val hooksAt: Long = 0,
    val version: String = "",
    val process: String = "",
    val log: String = "",
    val sleep: Int = -1,
    val sleepAt: Long = 0,
    val sleepSource: String = "",
) {
    fun age() = if (at <= 0) null else (System.currentTimeMillis() - at).coerceAtLeast(0)
    fun fresh(sec: Int) = bpm in 20..260 && (age() ?: Long.MAX_VALUE) <= sec * 1000L
    fun json() = JSONObject().apply {
        put("bpm", bpm); put("source", source); put("kind", kind); put("at", at)
        put("uploadAt", uploadAt); put("uploadOk", uploadOk); put("uploadMsg", uploadMsg)
        put("hooks", hooks); put("detail", detail); put("hooksAt", hooksAt)
        put("version", version); put("process", process); put("log", log)
        put("sleep", sleep); put("sleepAt", sleepAt); put("sleepSource", sleepSource)
    }.toString()
}

object LiveStore {
    private const val PREF = "sleepypulse_runtime"
    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREF, 0)
    fun load(ctx: Context): Live = runCatching {
        val o = JSONObject(prefs(ctx).getString("blob", null) ?: return Live())
        Live(
            o.optInt("bpm"), o.optString("source"), o.optString("kind"), o.optLong("at"),
            o.optLong("uploadAt"), o.optBoolean("uploadOk"), o.optString("uploadMsg"),
            o.optInt("hooks", -1), o.optString("detail"), o.optLong("hooksAt"),
            o.optString("version"), o.optString("process"), o.optString("log"),
            o.optInt("sleep", -1), o.optLong("sleepAt"), o.optString("sleepSource"),
        )
    }.getOrDefault(Live())

    fun update(ctx: Context, block: (Live) -> Live) = synchronized(this) {
        prefs(ctx).edit().putString("blob", block(load(ctx)).json()).apply()
    }
}

object Urls {
    fun base(raw: String): String {
        var url = raw.trim().trimEnd('/')
        if (url.isEmpty()) return ""
        if (!url.contains("://")) {
            val host = url.substringBefore('/')
            val http = host.startsWith("localhost") || host.startsWith("127.") || host.startsWith("10.") ||
                host.startsWith("192.168.") || host.contains(":")
            url = (if (http) "http://" else "https://") + url
        }
        url = url.substringBefore('?').substringBefore('#')
        listOf("/api/device/set", "/api/device/remove", "/api/status/query", "/device/set", "/device/remove", "/query")
            .forEach { while (url.endsWith(it)) url = url.removeSuffix(it).trimEnd('/') }
        return url
    }

    fun path(style: String, kind: String) = when (kind) {
        "set" -> if (style == "v4") "/device/set" else "/api/device/set"
        "query" -> if (style == "v4") "/query" else "/api/status/query"
        else -> if (style == "v4") "/device/remove" else "/api/device/remove"
    }

    fun join(config: PulseConfig, pathAndQuery: String): String {
        val cut = pathAndQuery.indexOf('?')
        val path = if (cut < 0) pathAndQuery else pathAndQuery.substring(0, cut)
        val query = if (cut < 0) null else pathAndQuery.substring(cut + 1)
        val root = URI(base(config.serverUrl))
        val prefix = root.rawPath.trimEnd('/')
        val full = if (prefix.isEmpty() || prefix == "/") path else prefix + path
        return URI(root.scheme, null, root.host, root.port, full, query, null).toASCIIString()
    }

    fun host(raw: String) = runCatching {
        val u = URI(base(raw))
        val port = if (u.port > 0) ":${u.port}" else ""
        "${u.scheme}://${u.host}$port"
    }.getOrDefault("(无效地址)")
}

object StatusText {
    fun label(kind: String) = when (kind) { "sport" -> "运动"; "daily" -> "日常"; "test" -> "测试"; else -> "心率" }
    fun render(tpl: String, bpm: Int?, kind: String, raw: String, ageSec: Long) = tpl
        .replace("{bpm}", bpm?.toString() ?: "--")
        .replace("{source}", label(kind))
        .replace("{raw}", raw)
        .replace("{ago}", ageSec.coerceAtLeast(0).toString())
        .trim().take(80)
}

data class Sample(val bpm: Int, val source: String, val kind: String, val at: Long, val measured: Long = at)

data class PageStatus(val id: Int, val name: String, val desc: String, val color: String)

object StatusCatalog {
    private const val PREF = "sleepypulse_status_list"
    fun save(ctx: Context, list: List<PageStatus>) {
        val arr = org.json.JSONArray()
        list.forEach { arr.put(JSONObject().put("id", it.id).put("name", it.name).put("desc", it.desc).put("color", it.color)) }
        ctx.getSharedPreferences(PREF, 0).edit().putString("blob", arr.toString()).apply()
    }
    fun load(ctx: Context): List<PageStatus> = runCatching {
        val arr = org.json.JSONArray(ctx.getSharedPreferences(PREF, 0).getString("blob", null) ?: return emptyList())
        List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            PageStatus(o.optInt("id", i), o.optString("name"), o.optString("desc"), o.optString("color"))
        }
    }.getOrDefault(emptyList())
}

object Bridge {
    const val MODULE = "app.sleepypulse"
    const val TARGET = "com.mi.health"
    const val ACTION = "app.sleepypulse.action.CONFIG_CHANGED"
    val URI: Uri = Uri.parse("content://app.sleepypulse.config/config")
    fun changed(ctx: Context) = ctx.sendBroadcast(Intent(ACTION).setPackage(TARGET))
}
