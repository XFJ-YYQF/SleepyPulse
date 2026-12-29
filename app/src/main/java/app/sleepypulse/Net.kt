package app.sleepypulse

import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import org.json.JSONObject

data class NetResult(val ok: Boolean, val code: Int, val message: String)

class SleepyClient(config: PulseConfig) {
    private val c = config.norm()

    fun upload(sample: Sample, fresh: Boolean): NetResult {
        val missing = c.problems()
        if (missing.isNotEmpty()) return NetResult(false, 0, missing.joinToString("；"))
        val age = ((System.currentTimeMillis() - sample.at) / 1000).coerceAtLeast(0)
        val status = StatusText.render(if (fresh) c.statusTemplate else c.staleTemplate, sample.bpm, sample.kind, sample.source, age)
        val using = when (c.usingMode) {
            "always" -> true
            "sport" -> fresh && sample.kind == "sport"
            else -> fresh
        }
        val body = JSONObject().apply {
            put("secret", c.secret); put("id", c.deviceId); put("show_name", c.showName)
            put("using", using); put("status", status); put("app_name", status)
            if (c.includeFields && c.apiStyle != "v4") put("fields", JSONObject().apply {
                put("heart_rate", sample.bpm.toString()); put("source", sample.source)
                put("kind", sample.kind); put("fresh", fresh.toString()); put("test", (sample.kind == "test").toString())
            })
        }
        return call(Urls.path(c.apiStyle, "set"), "POST", body.toString())
    }

    fun query(): NetResult = call(Urls.path(c.apiStyle, "query"), "GET", null) { text ->
        val item = JSONObject(text).optJSONObject("device")?.optJSONObject(c.deviceId)
            ?: return@call "查询成功，服务器上还没有 ${c.deviceId}"
        "已在服务器上：${item.optString("show_name")} / ${item.optString("status").ifBlank { item.optString("app_name") }} / using=${item.opt("using")}"
    }

    fun remove(): NetResult {
        if (!c.ready()) return NetResult(false, 0, c.problems().joinToString("；"))
        val path = Urls.path(c.apiStyle, "remove") + "?id=${java.net.URLEncoder.encode(c.deviceId, "UTF-8")}&name=${java.net.URLEncoder.encode(c.deviceId, "UTF-8")}"
        return call(path, "GET", null)
    }

    private fun call(path: String, method: String, body: String?, okText: (String) -> String = { explain(0, it) }): NetResult = try {
        val conn = (URL(Urls.join(c, path)).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 12_000; readTimeout = 12_000
            setRequestProperty("User-Agent", "SleepyPulse/1.1")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Sleepy-Secret", c.secret)
            if (c.secret.isNotBlank()) setRequestProperty("Authorization", "Bearer ${c.secret}")
            if (c.trustAllCerts && this is HttpsURLConnection) {
                sslSocketFactory = trustAll.socketFactory
                hostnameVerifier = HostnameVerifier { _, _ -> true }
            }
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                outputStream.use { it.write(body.toByteArray()) }
            }
        }
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
        val success = code in 200..299 && runCatching { JSONObject(text).optBoolean("success", true) }.getOrDefault(true)
        NetResult(success, code, if (success && method == "GET" && path.contains("query")) okText(text) else explain(code, text))
    } catch (e: Exception) {
        NetResult(false, 0, explain(0, e.message ?: e.javaClass.simpleName))
    }

    companion object {
        private val trustAll by lazy {
            val tm = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<X509Certificate>, auth: String) = Unit
                override fun checkServerTrusted(chain: Array<X509Certificate>, auth: String) = Unit
                override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
            }
            SSLContext.getInstance("TLS").apply { init(null, arrayOf<TrustManager>(tm), SecureRandom()) }
        }

        fun explain(code: Int, body: String): String {
            val msg = runCatching { JSONObject(body).optString("message") }.getOrDefault("")
            val low = body.lowercase()
            return when {
                "cleartext" in low -> "系统拦截了明文 HTTP，请改用 https。"
                "timeout" in low || "timed out" in low -> "连接超时。"
                "cert" in low || "ssl" in low || "handshake" in low -> "证书校验失败。可打开信任自签证书。"
                "unable to resolve" in low -> "域名无法解析。"
                "failed to connect" in low || "connection refused" in low -> "连不上服务器。"
                code == 401 || msg.contains("secret", true) -> "密钥错误。"
                code == 404 -> "接口不存在。确认 v5/v4 和服务器地址。"
                code == 400 -> "请求被拒绝${msg.takeIf { it.isNotBlank() }?.let { "：$it" } ?: ""}"
                msg.isNotBlank() && code !in 200..299 -> msg
                code in 200..299 -> "成功"
                code == 0 -> "网络错误：$body"
                else -> "HTTP $code ${body.take(140)}"
            }
        }
    }
}
