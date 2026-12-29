package app.sleepypulse

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Build
import android.os.Process

/** 只允许本应用和 com.mi.health 读取配置、回写心率。 */
class ConfigProvider : ContentProvider() {
    override fun onCreate() = true

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor? {
        allow()
        val ctx = context ?: return null
        val token = Binder.clearCallingIdentity()
        return try { MatrixCursor(arrayOf("blob")).apply { addRow(arrayOf(ConfigStore.load(ctx).json())) } }
        finally { Binder.restoreCallingIdentity(token) }
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != "report") return null
        allow()
        val ctx = context ?: return null
        val b = extras ?: return Bundle.EMPTY
        val token = Binder.clearCallingIdentity()
        try {
            when (b.getString("type")) {
                "sample" -> LiveStore.update(ctx) {
                    it.copy(bpm = b.getInt("bpm"), source = b.getString("source").orEmpty(), kind = b.getString("kind").orEmpty(), at = b.getLong("at"))
                }
                "upload" -> LiveStore.update(ctx) {
                    val ok = b.getBoolean("ok")
                    val msg = b.getString("msg").orEmpty()
                    it.copy(uploadAt = b.getLong("at"), uploadOk = ok, uploadMsg = msg, log = if (ok) it.log else note(it.log, "上报失败 $msg"))
                }
                "hooks" -> LiveStore.update(ctx) {
                    it.copy(
                        hooks = b.getInt("n"), detail = b.getString("detail").orEmpty().take(1800),
                        hooksAt = System.currentTimeMillis(), version = b.getString("ver").orEmpty(),
                        process = b.getString("proc").orEmpty(), log = note(it.log, "Hook ${b.getInt("n")} 个"),
                    )
                }
                "log" -> LiveStore.update(ctx) { it.copy(log = note(it.log, b.getString("msg").orEmpty())) }
                "sleep" -> LiveStore.update(ctx) {
                    it.copy(sleep = b.getInt("sleep"), sleepAt = b.getLong("at"), sleepSource = b.getString("source").orEmpty())
                }
            }
        } finally { Binder.restoreCallingIdentity(token) }
        return Bundle.EMPTY
    }

    override fun getType(uri: Uri) = "vnd.android.cursor.item/vnd.app.sleepypulse.config"
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0

    private var healthUid = Int.MIN_VALUE

    private fun allow() {
        val uid = Binder.getCallingUid()
        if (uid == Process.myUid()) return
        if (healthUid == Int.MIN_VALUE) {
            val ctx = context ?: throw SecurityException("no context")
            healthUid = runCatching {
                if (Build.VERSION.SDK_INT >= 33) ctx.packageManager.getApplicationInfo(Bridge.TARGET, android.content.pm.PackageManager.ApplicationInfoFlags.of(0)).uid
                else @Suppress("DEPRECATION") ctx.packageManager.getApplicationInfo(Bridge.TARGET, 0).uid
            }.getOrDefault(-1)
        }
        if (uid != healthUid) throw SecurityException("SleepyPulse config is only readable by com.mi.health")
    }

    private fun note(old: String, line: String): String {
        val stamp = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date())
        return (old.lines().filter { it.isNotBlank() }.takeLast(24) + "$stamp ${line.take(160)}").joinToString("\n")
    }
}
