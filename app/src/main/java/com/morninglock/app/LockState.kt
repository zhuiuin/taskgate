package com.morninglock.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime

/**
 * Persisted settings plus the rules for when the phone is locked.
 *
 * A "session" starts the first time the phone is used on or after [startHour] each day.
 * It gives [graceMinutes] of free time, then the phone is locked until every task is done.
 * Once the tasks are done (or skipped), the phone stays unlocked until the next day's session.
 *
 * Two ways to mark a task as done:
 *  - manual: the user ticks a checkbox ([setTaskDone]);
 *  - AI verified ([aiActive]): the user submits text/image evidence and the AI verdict is stored
 *    per task ([setTaskVerdict]). The phone unlocks only when every task has a passing verdict.
 */
class LockState(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("morning_lock", Context.MODE_PRIVATE)

    init {
        // On the day the app is installed, don't lock straight away: the first session is tomorrow.
        if (!prefs.contains(KEY_SESSION_DATE)) {
            prefs.edit().putString(KEY_SESSION_DATE, today()).putString(KEY_COMPLETED_DATE, today()).apply()
        }
    }

    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_ENABLED, value).apply()

    var startHour: Int
        get() = prefs.getInt(KEY_START_HOUR, 5)
        set(value) = prefs.edit().putInt(KEY_START_HOUR, value).apply()

    var graceMinutes: Int
        get() = prefs.getInt(KEY_GRACE_MINUTES, 20)
        set(value) = prefs.edit().putInt(KEY_GRACE_MINUTES, value).apply()

    var tasks: List<String>
        get() = (prefs.getString(KEY_TASKS, null) ?: DEFAULT_TASKS)
            .lines().map { it.trim() }.filter { it.isNotEmpty() }
        set(value) = prefs.edit()
            .putString(KEY_TASKS, value.joinToString("\n"))
            .putStringSet(KEY_DONE, emptySet())
            .remove(KEY_VERDICTS)
            .apply()

    /** Package names that may be opened while locked. */
    var allowedApps: Set<String>
        get() = prefs.getStringSet(KEY_ALLOWED, emptySet())!!.toSet()
        set(value) = prefs.edit().putStringSet(KEY_ALLOWED, value).apply()

    var batterySaverWhileLocked: Boolean
        get() = prefs.getBoolean(KEY_BATTERY_SAVER, false)
        set(value) = prefs.edit().putBoolean(KEY_BATTERY_SAVER, value).apply()

    var grayscaleWhileLocked: Boolean
        get() = prefs.getBoolean(KEY_GRAYSCALE, false)
        set(value) = prefs.edit().putBoolean(KEY_GRAYSCALE, value).apply()

    /** Whether we turned these on, so that unlocking only undoes our own changes. */
    var appliedBatterySaver: Boolean
        get() = prefs.getBoolean(KEY_APPLIED_SAVER, false)
        set(value) = prefs.edit().putBoolean(KEY_APPLIED_SAVER, value).apply()

    var appliedGrayscale: Boolean
        get() = prefs.getBoolean(KEY_APPLIED_GRAYSCALE, false)
        set(value) = prefs.edit().putBoolean(KEY_APPLIED_GRAYSCALE, value).apply()

    // ---- AI verification settings (OpenAI-compatible chat completions endpoint) ----

    var aiEnabled: Boolean
        get() = prefs.getBoolean(KEY_AI_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_AI_ENABLED, value).apply()

    var aiBaseUrl: String
        get() = prefs.getString(KEY_AI_BASE_URL, DEFAULT_AI_BASE_URL) ?: DEFAULT_AI_BASE_URL
        set(value) = prefs.edit().putString(KEY_AI_BASE_URL, value).apply()

    var aiApiKey: String
        get() = prefs.getString(KEY_AI_API_KEY, "") ?: ""
        set(value) = prefs.edit().putString(KEY_AI_API_KEY, value).apply()

    var aiModel: String
        get() = prefs.getString(KEY_AI_MODEL, DEFAULT_AI_MODEL) ?: DEFAULT_AI_MODEL
        set(value) = prefs.edit().putString(KEY_AI_MODEL, value).apply()

    /** AI verification is used when it is switched on, and either an API key is set or the endpoint is on the local network. */
    fun aiActive(): Boolean = aiEnabled && (aiApiKey.isNotBlank() || isLocalEndpoint(aiBaseUrl))

    /** When today's free time ends (epoch millis). */
    val graceEnd: Long
        get() = prefs.getLong(KEY_GRACE_END, 0)

    val hasSessionToday: Boolean
        get() = enabled && prefs.getString(KEY_SESSION_DATE, null) == today()

    // ---- Manual mode ----

    fun doneTasks(): Set<Int> =
        prefs.getStringSet(KEY_DONE, emptySet())!!.mapNotNull { it.toIntOrNull() }.toSet()

    fun setTaskDone(index: Int, done: Boolean) {
        val set = doneTasks().toMutableSet().apply { if (done) add(index) else remove(index) }
        val edit = prefs.edit().putStringSet(KEY_DONE, set.map { it.toString() }.toSet())
        if (tasks.indices.all { it in set }) edit.putString(KEY_COMPLETED_DATE, today())
        edit.apply()
    }

    // ---- AI verdicts ----

    private fun verdicts(): JSONObject =
        runCatching { JSONObject(prefs.getString(KEY_VERDICTS, "{}") ?: "{}") }.getOrElse { JSONObject() }

    fun isTaskPassed(index: Int): Boolean =
        verdicts().optJSONObject(index.toString())?.optBoolean("pass", false) == true

    fun taskReason(index: Int): String =
        verdicts().optJSONObject(index.toString())?.optString("reason", "") ?: ""

    /**
     * Stores the AI verdict for one task. When every task has a passing verdict, today's session is
     * marked complete, which lifts the lock.
     */
    fun setTaskVerdict(index: Int, pass: Boolean, reason: String) {
        val v = verdicts()
        v.put(index.toString(), JSONObject().put("pass", pass).put("reason", reason))
        val edit = prefs.edit().putString(KEY_VERDICTS, v.toString())
        val allPassed = tasks.isNotEmpty() && tasks.indices.all { idx ->
            if (idx == index) pass else isTaskPassed(idx)
        }
        if (allPassed) edit.putString(KEY_COMPLETED_DATE, today())
        edit.apply()
    }

    /** Emergency escape hatch: treat today's tasks as done. */
    fun skipToday() = prefs.edit().putString(KEY_COMPLETED_DATE, today()).apply()

    /** Call whenever the phone is in active use. Starts today's session on the first use after [startHour]. */
    fun onUserActive() {
        if (!enabled || prefs.getString(KEY_SESSION_DATE, null) == today()) return
        if (LocalTime.now().hour < startHour) return
        startSession(System.currentTimeMillis() + graceMinutes * 60_000L)
    }

    fun startSession(graceEndMillis: Long) {
        prefs.edit()
            .putString(KEY_SESSION_DATE, today())
            .putLong(KEY_GRACE_END, graceEndMillis)
            .putStringSet(KEY_DONE, emptySet())
            .remove(KEY_VERDICTS)
            .remove(KEY_COMPLETED_DATE)
            .apply()
    }

    /** Today's session has started and the tasks aren't done yet (free time or locked). Settings are frozen meanwhile. */
    fun isSessionActive(): Boolean =
        hasSessionToday && prefs.getString(KEY_COMPLETED_DATE, null) != today() && tasks.isNotEmpty()

    fun isLocked(now: Long = System.currentTimeMillis()): Boolean = isSessionActive() && now >= graceEnd

    fun graceRemaining(now: Long = System.currentTimeMillis()): Long =
        if (isSessionActive() && now < graceEnd) graceEnd - now else 0L

    private fun today() = LocalDate.now().toString()

    private companion object {
        const val KEY_ENABLED = "enabled"
        const val KEY_START_HOUR = "start_hour"
        const val KEY_GRACE_MINUTES = "grace_minutes"
        const val KEY_TASKS = "tasks"
        const val KEY_DONE = "done"
        const val KEY_VERDICTS = "task_verdicts"
        const val KEY_ALLOWED = "allowed_apps"
        const val KEY_BATTERY_SAVER = "battery_saver"
        const val KEY_GRAYSCALE = "grayscale"
        const val KEY_APPLIED_SAVER = "applied_battery_saver"
        const val KEY_APPLIED_GRAYSCALE = "applied_grayscale"
        const val KEY_SESSION_DATE = "session_date"
        const val KEY_GRACE_END = "grace_end"
        const val KEY_COMPLETED_DATE = "completed_date"

        const val KEY_AI_ENABLED = "ai_enabled"
        const val KEY_AI_BASE_URL = "ai_base_url"
        const val KEY_AI_API_KEY = "ai_api_key"
        const val KEY_AI_MODEL = "ai_model"

        const val DEFAULT_AI_BASE_URL = "https://api.deepseek.com"
        const val DEFAULT_AI_MODEL = "deepseek-flash"

        const val DEFAULT_TASKS = "背 30 个单词（提交打卡截图）\n完成 1 节英语听力（提交笔记照片）\n复习昨天的错题（提交草稿照片）"
    }
}

fun Context.canWriteSecureSettings(): Boolean =
    checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

/**
 * True when [url] points at localhost or a private LAN address, e.g. a local Ollama server such as
 * http://192.168.1.20:11434/v1. Local servers usually need no API key, so the key may stay empty.
 */
fun isLocalEndpoint(url: String): Boolean {
    val host = runCatching { java.net.URI(url.trim()).host }.getOrNull()?.lowercase() ?: return false
    if (host == "localhost" || host == "127.0.0.1" || host == "::1" || host.endsWith(".local")) return true
    val parts = host.split('.').map { it.toIntOrNull() ?: return false }
    if (parts.size != 4) return false
    return parts[0] == 10 ||
        (parts[0] == 192 && parts[1] == 168) ||
        (parts[0] == 172 && parts[1] in 16..31)
}
