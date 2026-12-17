package com.morninglock.app

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast

/**
 * Evidence submission screen for one task.
 *
 * The user writes a short note and/or picks an image (screenshot or photo). Tapping "submit" sends
 * both to [AiJudge] on a background thread; the verdict is stored in [LockState] and the screen
 * closes. The lock screen re-renders when we return.
 */
class SubmitActivity : Activity() {
    private lateinit var state: LockState
    private var index = -1
    private var task = ""
    private var pickedBitmap: Bitmap? = null
    private var busy = false

    private lateinit var noteField: EditText
    private lateinit var pickLabel: TextView
    private lateinit var imageView: ImageView
    private lateinit var submitButton: Button
    private lateinit var statusLabel: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        state = LockState(this)
        index = intent.getIntExtra(EXTRA_INDEX, -1)
        task = intent.getStringExtra(EXTRA_TASK) ?: ""
        if (index < 0 || task.isBlank()) {
            finish()
            return
        }
        render()
    }

    private fun render(): Unit = showColumn {
        text(getString(R.string.app_name), 22f, bold = true, topDp = 16)
        heading("提交证据")
        text(task, 19f, bold = true, topDp = 8)
        text("写一句说明（可选），和/或选一张图片（截图或照片）：", 14f, topDp = 16)
        noteField = add(EditText(context).apply {
            hint = "例如：默写了 30 个单词，照片是默写纸"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 2
            gravity = Gravity.TOP or Gravity.START
        }, topDp = 4)
        button("选择图片（截图或照片，可选）") { pickImage() }
        pickLabel = text("未选择图片", 13f, topDp = 2)
        imageView = add(ImageView(context).apply {
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = View.GONE
        }, topDp = 8)
        submitButton = button("提交给 AI 审核") { submit() }
        statusLabel = text("", 15f, topDp = 8)
        if (!state.aiActive()) {
            text("当前没有配置 AI 验收（设置里没有填 API Key），可以手动标记完成。", 13f, topDp = 12)
            button("手动标记为完成") { manualDone() }
        }
        button("返回") { finish() }
    }

    private fun pickImage() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQ_PICK)
    }

    @Deprecated("Still called on this plain Activity; there is no ActivityResult registry here.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PICK || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        val bitmap = decodeScaled(uri)
        if (bitmap == null) {
            Toast.makeText(this, "读不到这张图片，换一张试试。", Toast.LENGTH_LONG).show()
            return
        }
        pickedBitmap = bitmap
        imageView.setImageBitmap(bitmap)
        imageView.visibility = View.VISIBLE
        pickLabel.text = "已选择图片 ${bitmap.width}×${bitmap.height}（提交时会压缩到最长边 1280）"
    }

    private fun decodeScaled(uri: Uri): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / sample > 2048 || bounds.outHeight / sample > 2048) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        } catch (e: Exception) {
            null
        }
    }

    private fun submit() {
        if (busy) return
        val note = noteField.text.toString().trim()
        if (pickedBitmap == null && note.isEmpty()) {
            statusLabel.text = "至少写一句说明或选一张图片，否则 AI 没法判断。"
            return
        }
        if (!state.aiActive()) {
            statusLabel.text = "没有配置 AI 验收，请先在设置里填 API Key，或点下面的「手动标记为完成」。"
            return
        }
        busy = true
        submitButton.isEnabled = false
        statusLabel.text = "AI 审核中，请稍候…"
        val b64 = pickedBitmap?.let { AiJudge.encodeJpeg(it) }
        val snapshot = LockState(this)
        Thread {
            val verdict = AiJudge.judge(snapshot, task, note, b64)
            runOnUiThread {
                busy = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                when {
                    verdict.error != null -> {
                        statusLabel.text = "⚠️ ${verdict.error}"
                        submitButton.isEnabled = true
                    }
                    verdict.pass -> {
                        state.setTaskVerdict(index, true, verdict.reason)
                        statusLabel.text = "✅ 通过：${verdict.reason}"
                        Toast.makeText(this, "已通过，返回任务列表。", Toast.LENGTH_SHORT).show()
                        finish()
                    }
                    else -> {
                        state.setTaskVerdict(index, false, verdict.reason)
                        statusLabel.text = "❌ 未通过：${verdict.reason}\n可以补充说明或换一张图再提交。"
                        submitButton.isEnabled = true
                    }
                }
            }
        }.start()
    }

    private fun manualDone() {
        state.setTaskDone(index, true)
        Toast.makeText(this, "已标记完成。", Toast.LENGTH_SHORT).show()
        finish()
    }

    companion object {
        const val EXTRA_INDEX = "task_index"
        const val EXTRA_TASK = "task_text"
        private const val REQ_PICK = 1001
    }
}
