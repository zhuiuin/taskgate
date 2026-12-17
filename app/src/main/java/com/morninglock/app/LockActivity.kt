package com.morninglock.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.ceil

/**
 * The lock screen: today's tasks, the allowed apps, and a way to call for help.
 *
 * In AI mode each task needs evidence (see [SubmitActivity]) and only a passing verdict counts as
 * done. Without an API key the screen falls back to the original manual checkboxes.
 */
class LockActivity : Activity() {
    private lateinit var state: LockState
    private var headline: TextView? = null
    private var detail: TextView? = null
    private var shownLocked = false
    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            updateHeader()
            handler.postDelayed(this, 15_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        state = LockState(this)
    }

    override fun onResume() {
        super.onResume()
        render()
        handler.postDelayed(ticker, 15_000)
    }

    override fun onPause() {
        handler.removeCallbacks(ticker)
        super.onPause()
    }

    @Deprecated("Still called when predictive back is off, which is the default for this app.")
    override fun onBackPressed() {
        if (!state.isLocked()) {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    private fun render(): Unit = showColumn {
        shownLocked = state.isLocked()
        headline = text("", 30f, bold = true, topDp = 24)
        detail = text("", 17f, topDp = 8)
        updateHeader()
        if (!state.hasSessionToday) return@showColumn

        val active = state.isSessionActive()
        val ai = state.aiActive()
        val done = state.doneTasks()
        heading("今日任务")
        if (ai) text("完成下面的任务并提交证据，AI 验收通过后才会解锁。", 14f, topDp = 2)
        state.tasks.forEachIndexed { index, task ->
            if (ai) {
                val passed = !active || state.isTaskPassed(index)
                val reason = state.taskReason(index)
                val status = when {
                    passed && reason.isNotBlank() -> "✅ 已通过：$reason"
                    passed -> "✅ 已通过"
                    reason.isNotBlank() -> "❌ 未通过：$reason"
                    else -> "⏳ 待完成"
                }
                text(task, 18f, bold = true, topDp = 14)
                text(status, 14f, topDp = 2)
                if (active && !passed) {
                    button("提交证据") {
                        startActivity(
                            Intent(this@LockActivity, SubmitActivity::class.java)
                                .putExtra(SubmitActivity.EXTRA_INDEX, index)
                                .putExtra(SubmitActivity.EXTRA_TASK, task)
                        )
                    }
                }
            } else {
                add(CheckBox(context).apply {
                    text = task
                    textSize = 19f
                    isChecked = !active || index in done
                    isEnabled = active
                    setOnCheckedChangeListener { _, checked ->
                        state.setTaskDone(index, checked)
                        if (!state.isSessionActive()) render()
                    }
                })
            }
        }

        if (!active) {
            button("继续") { goHome() }
            return@showColumn
        }
        if (!shownLocked) return@showColumn

        val apps = allowedApps()
        if (apps.isNotEmpty()) {
            heading("锁定时允许打开的 App")
            apps.forEach { (label, launch) -> button(label) { startActivity(launch) } }
        }
        heading("紧急出口")
        button("拨号") { startActivity(Intent(Intent.ACTION_DIAL)) }
        button("紧急解锁…") { confirmEmergencyUnlock() }
    }

    private fun updateHeader() {
        val now = System.currentTimeMillis()
        if (state.isLocked(now) != shownLocked) {
            render()
            return
        }
        val how = if (state.aiActive()) "通过 AI 验收" else "全部勾选完成"
        val (title, body) = when {
            !state.hasSessionToday ->
                "今日尚未开始" to "今天第一次使用手机（%02d:00 之后）时开始计时。".format(state.startHour)
            !state.isSessionActive() ->
                "全部完成 ☀️" to "手机今天已解锁，明天再来。"
            state.isLocked(now) ->
                "手机已锁定 🔒" to "完成今天的任务并$how 后才会解锁。"
            else -> {
                val minutes = ceil(state.graceRemaining(now) / 60_000.0).toInt()
                "$minutes 分钟自由时间" to "时间到后会锁定，直到完成今天的任务并$how。"
            }
        }
        headline?.text = title
        detail?.text = body
    }

    private fun allowedApps(): List<Pair<String, Intent>> = state.allowedApps.mapNotNull { pkg ->
        val launch = packageManager.getLaunchIntentForPackage(pkg) ?: return@mapNotNull null
        val label = try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
        } catch (e: PackageManager.NameNotFoundException) {
            return@mapNotNull null
        }
        label to launch
    }.sortedBy { it.first.lowercase() }

    private fun confirmEmergencyUnlock() {
        val input = EditText(this)
        val frame = FrameLayout(this).apply {
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle("紧急解锁")
            .setMessage("这会跳过今天的任务。确认请输入：\n\n$EMERGENCY_PHRASE")
            .setView(frame)
            .setPositiveButton("解锁") { _, _ ->
                if (input.text.toString().trim().trimEnd('.').equals(EMERGENCY_PHRASE, ignoreCase = true)) {
                    state.skipToday()
                    render()
                } else {
                    Toast.makeText(this, "输入不一致，手机保持锁定。", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun goHome() {
        startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    private companion object {
        const val EMERGENCY_PHRASE = "我选择跳过今天的任务"
    }
}
