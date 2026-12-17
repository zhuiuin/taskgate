package com.morninglock.app

import android.graphics.Bitmap
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

/**
 * Asks an OpenAI-compatible chat completions endpoint whether a task has been completed.
 *
 * The request contains the task text, the user's note and (optionally) a JPEG image encoded as a
 * data URL. The model is instructed to answer with a single JSON object: {"pass": true/false, "reason": "..."}.
 * No third-party libraries: HttpURLConnection + org.json are part of the Android platform.
 */
object AiJudge {
    data class Verdict(val pass: Boolean, val reason: String, val error: String? = null)

    private const val SYSTEM_PROMPT =
        "你是一个严格但公正的任务验收员。用户每天给自己列了几个任务（例如背单词、做题、听力练习），" +
            "每完成一个任务，用户会提交一段文字说明和/或一张图片作为证据。" +
            "请根据证据判断用户是否真的完成了这个任务。\n" +
            "规则：\n" +
            "1. 证据必须与任务直接相关，能看出任务确实做了才判通过；只有空话、无关图片、明显复制任务原文的，判不通过。\n" +
            "2. 图片可能是打卡截图、默写照片、作业或草稿，请仔细看图中的文字和数量是否满足任务要求。\n" +
            "3. 有疑问时偏向不通过，并说明还缺什么。\n" +
            "4. 只输出一个 JSON 对象，不要输出任何其他内容，格式：{\"pass\": true 或 false, \"reason\": \"不超过60字的中文理由\"}"

    /** Scales the bitmap down so the longest side is at most [maxSide], then returns JPEG base64 (no data: prefix). */
    fun encodeJpeg(bitmap: Bitmap, maxSide: Int = 1280, quality: Int = 80): String {
        val w = bitmap.width
        val h = bitmap.height
        val longest = maxOf(w, h)
        val scaled = if (longest > maxSide) {
            val scale = maxSide.toFloat() / longest
            val nw = (w * scale).toInt().coerceAtLeast(1)
            val nh = (h * scale).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(bitmap, nw, nh, true)
        } else {
            bitmap
        }
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    /**
     * Blocking network call — run it on a background thread. Never throws: failures come back as
     * [Verdict.error] with [Verdict.pass] = false.
     */
    fun judge(state: LockState, task: String, note: String, imageJpegBase64: String?): Verdict {
        val base = state.aiBaseUrl.trim().trimEnd('/')
        if (base.isEmpty()) return Verdict(false, "", "AI 接口地址为空，请到设置里填写")
        val key = state.aiApiKey.trim()
        if (key.isEmpty() && !isLocalEndpoint(base)) return Verdict(false, "", "API Key 为空，请到设置里填写")
        val model = state.aiModel.trim()
        if (model.isEmpty()) return Verdict(false, "", "模型名为空，请到设置里填写")
        val url = URL(if (base.endsWith("/chat/completions")) base else "$base/chat/completions")

        val content = JSONArray()
        val text = buildString {
            append("今日任务：").append(task)
            if (note.isNotBlank()) append("\n用户提交的说明：").append(note.trim())
            if (imageJpegBase64 == null) append("\n（用户没有提交图片）")
            append("\n请判断这个任务是否真的完成了，只输出 JSON。")
        }
        content.put(JSONObject().apply {
            put("type", "text")
            put("text", text)
        })
        if (imageJpegBase64 != null) {
            // Zhipu (bigmodel.cn) wants the raw base64 string; most other OpenAI-compatible endpoints want a data URL.
            val imageUrl = if (base.contains("bigmodel.cn")) imageJpegBase64 else "data:image/jpeg;base64,$imageJpegBase64"
            content.put(JSONObject().apply {
                put("type", "image_url")
                put("image_url", JSONObject().put("url", imageUrl))
            })
        }
        val messages = JSONArray()
        messages.put(JSONObject().apply {
            put("role", "system")
            put("content", SYSTEM_PROMPT)
        })
        messages.put(JSONObject().apply {
            put("role", "user")
            put("content", content)
        })
        val body = JSONObject().apply {
            put("model", model)
            put("temperature", 0)
            put("messages", messages)
            // DeepSeek has thinking mode on by default (effort high). A verdict does not need it,
            // and other providers reject unknown fields, so only send this to DeepSeek.
            if (base.contains("deepseek.com")) {
                put("thinking", JSONObject().put("type", "disabled"))
            }
        }

        var conn: HttpURLConnection? = null
        try {
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 20_000
                readTimeout = 120_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                // Local servers such as Ollama ignore the key, so only send the header when one is set.
                if (key.isNotEmpty()) setRequestProperty("Authorization", "Bearer $key")
            }
            OutputStreamWriter(conn.outputStream, "UTF-8").use { it.write(body.toString()) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val raw = stream?.let {
                BufferedReader(InputStreamReader(it, "UTF-8")).use { reader -> reader.readText() }
            } ?: ""
            if (code !in 200..299) {
                return Verdict(false, "", "接口返回 $code：${raw.take(180)}")
            }
            val reply = JSONObject(raw)
                .optJSONArray("choices")?.optJSONObject(0)
                ?.optJSONObject("message")?.optString("content") ?: ""
            if (reply.isBlank()) return Verdict(false, "", "模型没有返回内容")
            return parseVerdict(reply)
        } catch (e: Exception) {
            val detail = e.message?.take(120) ?: ""
            return Verdict(false, "", "调用失败（${e.javaClass.simpleName}）$detail".trim())
        } finally {
            conn?.disconnect()
        }
    }

    /** Extracts {"pass": .., "reason": ..} from the model reply, tolerating code fences and extra prose. */
    private fun parseVerdict(reply: String): Verdict {
        val start = reply.indexOf('{')
        val end = reply.lastIndexOf('}')
        if (start in 0 until end) {
            val json = reply.substring(start, end + 1)
            val parsed = runCatching { JSONObject(json) }.getOrNull()
            if (parsed != null) {
                val pass = parsed.optBoolean("pass", false)
                val reason = parsed.optString("reason", "").ifBlank { reply.take(160) }
                return Verdict(pass, reason.take(300))
            }
        }
        // The model ignored the JSON instruction: fall back to a keyword check.
        val lower = reply.lowercase()
        val pass = lower.contains("\"pass\": true") || lower.contains("\"pass\":true")
        return Verdict(pass, reply.take(300))
    }
}
