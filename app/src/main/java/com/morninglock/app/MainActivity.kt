package com.morninglock.app

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.Switch
import android.widget.Toast
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.ceil

/** Setup and settings. Redirects to the lock screen while locked. */
class MainActivity : Activity() {
    private lateinit var state: LockState
    private var pendingAllowed = mutableSetOf<String>()

    private lateinit var enabledSwitch: Switch
    private lateinit var hourField: EditText
    private lateinit var graceField: EditText
    private lateinit var tasksField: EditText
    private lateinit var saverBox: CheckBox
    private lateinit var grayBox: CheckBox
    private lateinit var aiSwitch: Switch
    private lateinit var aiUrlField: EditText
    private lateinit var aiKeyField: EditText
    private lateinit var aiModelField: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        state = LockState(this)
    }

    override fun onResume() {
        super.onResume()
        if (state.isLocked()) {
            startActivity(Intent(this, LockActivity::class.java))
            finish()
            return
        }
        pendingAllowed = state.allowedApps.toMutableSet()
        render()
    }

    @SuppressLint("UseSwitchCompatOrMaterialCode")
    private fun render(): Unit = showColumn {
        text(getString(R.string.app_name), 30f, bold = true, topDp = 24)

        heading("状态")
        val guardOn = isGuardEnabled()
        if (guardOn) {
            text("✅ 拦截守卫已开启。")
        } else {
            text("⚠️ 拦截守卫未开启。请到「无障碍」里打开「${getString(R.string.guard_label)}」，否则锁定无法生效。")
            button("去开启守卫") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            text(
                "如果系统提示「受限设置」：打开应用信息 → 右上角 ⋮ → 允许受限设置，再回来开启。",
                14f,
            )
            button("打开应用信息") {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
        }
        if (!getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)) {
            text("⚠️ 系统可能为省电杀掉守卫，建议允许后台运行。", topDp = 12)
            @SuppressLint("BatteryLife")
            val request = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
            button("允许后台运行") { startActivity(request) }
        }
        text(todayStatus(), topDp = 12)
        button("打开今天的任务") { startActivity(Intent(this@MainActivity, LockActivity::class.java)) }

        heading("设置")
        val frozen = state.isSessionActive()
        if (frozen) text("今天的任务完成前，设置已锁定。", bold = true)

        enabledSwitch = add(Switch(context).apply {
            text = "开启任务闸门"
            textSize = 16f
            isChecked = state.enabled
        })
        text("从当天几点之后的第一次解锁开始计时（0–23）", topDp = 16)
        hourField = add(numberField(state.startHour), topDp = 0)
        text("锁定前的自由时间（分钟，0 = 立即锁定）", topDp = 12)
        graceField = add(numberField(state.graceMinutes), topDp = 0)
        text("每日任务清单（每行一个）", topDp = 12)
        tasksField = add(EditText(context).apply {
            setText(state.tasks.joinToString("\n"))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 3
            gravity = Gravity.TOP or Gravity.START
        }, topDp = 0)

        heading("AI 验收")
        aiSwitch = add(Switch(context).apply {
            text = "用 AI 验收任务（关闭则手动勾选）"
            textSize = 16f
            isChecked = state.aiEnabled
        })
        text("OpenAI 兼容接口地址（Base URL）", topDp = 12)
        aiUrlField = add(EditText(context).apply {
            setText(state.aiBaseUrl)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            singleLine = true
        }, topDp = 0)
        text("API Key（本地 Ollama 可留空）", topDp = 12)
        aiKeyField = add(EditText(context).apply {
            setText(state.aiApiKey)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            singleLine = true
        }, topDp = 0)
        text("模型名（需支持图片输入，如 deepseek-flash / gpt-4o-mini / glm-4v-flash）", topDp = 12)
        aiModelField = add(EditText(context).apply {
            setText(state.aiModel)
            inputType = InputType.TYPE_CLASS_TEXT
            singleLine = true
        }, topDp = 0)
        text(
            "开启后：每个任务都要提交文字或图片证据，AI 判定通过才算完成，全部通过才解锁。图片会上传到上面填的接口。",
            13f,
            topDp = 10,
        )
        val testAiButton = button("测试 AI 连接") { testAiConnection() }

        lateinit var appsButton: Button
        appsButton = button(appsLabel()) { pickApps { appsButton.text = appsLabel() } }

        saverBox = add(CheckBox(context).apply {
            text = "锁定时开启省电模式"
            isChecked = state.batterySaverWhileLocked
        }, topDp = 12)
        grayBox = add(CheckBox(context).apply {
            text = "锁定时屏幕变黑白"
            isChecked = state.grayscaleWhileLocked
        }, topDp = 0)
        if (!canWriteSecureSettings()) {
            text(
                "上面两项需要一次性电脑 adb 授权：\n" +
                    "adb shell pm grant $packageName android.permission.WRITE_SECURE_SETTINGS",
                13f,
            ).setTextIsSelectable(true)
        }

        val save = button("保存") { save() }
        val test = button("立即测试（30 秒自由时间后锁定）") { confirmTest() }
        test.isEnabled = guardOn

        if (frozen) {
            listOf(
                enabledSwitch, hourField, graceField, tasksField, appsButton, saverBox, grayBox, save, test,
                aiSwitch, aiUrlField, aiKeyField, aiModelField, testAiButton,
            ).forEach { it.isEnabled = false }
        }
    }

    private fun numberField(value: Int) = EditText(this).apply {
        setText(value.toString())
        inputType = InputType.TYPE_CLASS_NUMBER
    }

    private fun save(): Boolean {
        val hour = hourField.text.toString().toIntOrNull()
        val grace = graceField.text.toString().toIntOrNull()
        if (hour == null || hour !in 0..23 || grace == null || grace !in 0..240) {
            Toast.makeText(this, "小时必须是 0–23，分钟必须是 0–240。", Toast.LENGTH_LONG).show()
            return false
        }
        state.enabled = enabledSwitch.isChecked
        state.startHour = hour
        state.graceMinutes = grace
        val tasks = tasksField.text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (tasks != state.tasks) state.tasks = tasks
        state.aiEnabled = aiSwitch.isChecked
        state.aiBaseUrl = aiUrlField.text.toString().trim()
        state.aiApiKey = aiKeyField.text.toString().trim()
        state.aiModel = aiModelField.text.toString().trim()
        state.allowedApps = pendingAllowed.toSet()
        state.batterySaverWhileLocked = saverBox.isChecked
        state.grayscaleWhileLocked = grayBox.isChecked
        Toast.makeText(this, "已保存", Toast.LENGTH_SHORT).show()
        render()
        return true
    }

    private fun testAiConnection() {
        if (!save()) return
        Toast.makeText(this, "正在测试 AI 连接…", Toast.LENGTH_SHORT).show()
        val snapshot = LockState(this)
        Thread {
            val verdict = AiJudge.judge(snapshot, "连接测试：请直接返回 {\"pass\": true, \"reason\": \"ok\"}", "", null)
            val message = if (verdict.error != null) {
                "连接失败：${verdict.error}"
            } else {
                "连接成功：${verdict.reason.take(60)}"
            }
            runOnUiThread {
                if (!isFinishing && !isDestroyed) Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    private fun appsLabel() = "锁定时允许打开的 App：已选 ${pendingAllowed.size} 个"

    private fun pickApps(onDone: () -> Unit) {
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        val apps = packageManager.queryIntentActivities(launcherIntent, 0)
            .map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }
            .filter { it.first != packageName }
            .distinctBy { it.first }
            .sortedBy { it.second.lowercase() }
        val checked = BooleanArray(apps.size) { apps[it].first in pendingAllowed }
        AlertDialog.Builder(this)
            .setTitle("锁定时允许打开的 App")
            .setMultiChoiceItems(apps.map { it.second }.toTypedArray(), checked) { _, which, isChecked ->
                if (isChecked) pendingAllowed += apps[which].first else pendingAllowed -= apps[which].first
            }
            .setPositiveButton("完成") { _, _ -> onDone() }
            .setOnCancelListener { onDone() }
            .show()
    }

    private fun confirmTest() {
        AlertDialog.Builder(this)
            .setTitle("测试锁定？")
            .setMessage(
                "会先保存设置，并立刻开始今天的会话，给 30 秒自由时间。" +
                    "之后手机将锁定，直到你完成今天的任务（或使用紧急解锁）。这会替换今天真实的会话。"
            )
            .setPositiveButton("开始测试") { _, _ ->
                if (save()) {
                    state.startSession(System.currentTimeMillis() + 30_000)
                    render()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun todayStatus(): String {
        val now = System.currentTimeMillis()
        return when {
            !state.enabled -> "任务闸门已关闭。"
            !state.hasSessionToday ->
                "今天第一次使用手机（%02d:00 之后）时开始计时。".format(state.startHour)
            !state.isSessionActive() -> "今天的任务已完成，手机已解锁，直到明天。"
            else -> {
                val end = Instant.ofEpochMilli(state.graceEnd).atZone(ZoneId.systemDefault()).toLocalTime()
                val minutes = ceil(state.graceRemaining(now) / 60_000.0).toInt()
                "自由时间到 ${end.format(DateTimeFormatter.ofPattern("HH:mm"))} 结束（还剩 $minutes 分钟）。"
            }
        }
    }

    private fun isGuardEnabled(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?: return false
        val me = ComponentName(this, GuardService::class.java)
        return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
    }
}
