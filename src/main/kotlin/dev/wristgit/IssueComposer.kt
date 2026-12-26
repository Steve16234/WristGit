package dev.wristgit

import android.app.Activity
import android.app.AlertDialog
import android.text.InputType
import android.view.Gravity
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import java.util.concurrent.Executor

/** A separate, explicitly confirmed editor. Never retry a POST automatically. */
internal class IssueComposer(
    private val activity: Activity,
    private val executor: Executor,
    private val repo: String,
    private val login: String,
    private val token: String,
    private val secure: Boolean,
    private val onCreated: () -> Unit
) {
    private fun show(dialog: AlertDialog) {
        if (secure) dialog.window?.addFlags(FLAG_SECURE)
        dialog.show()
    }

    fun open() {
        val title = EditText(activity).apply {
            hint = "标题（必填）"
            setSingleLine()
            isSaveEnabled = false
        }
        val body = EditText(activity).apply {
            hint = "正文（Markdown，可选）"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 3
            gravity = Gravity.TOP
            isSaveEnabled = false
        }
        val fields = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val inset = (10 * resources.displayMetrics.density).toInt()
            setPadding(inset, 0, inset, 0)
            addView(title)
            addView(body)
        }
        val editor = AlertDialog.Builder(activity)
            .setTitle("新建 Issue")
            .setMessage(repo)
            .setView(ScrollView(activity).apply { addView(fields) })
            .setNegativeButton("取消", null)
            .setPositiveButton("检查并发布", null).create()
        show(editor)
        val submit = editor.getButton(AlertDialog.BUTTON_POSITIVE)
        val cancel = editor.getButton(AlertDialog.BUTTON_NEGATIVE)
        var sending = false
        submit.setOnClickListener {
            if (sending) return@setOnClickListener
            val draft = IssueDraft(title.text.toString(), body.text.toString())
            try {
                draft.payload()
            } catch (e: IllegalArgumentException) {
                Toast.makeText(activity, e.message, Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            val confirm = AlertDialog.Builder(activity)
                .setTitle("确认公开发布？")
                .setMessage("@$login → $repo\n\n${draft.title.trim()}")
                .setNegativeButton("返回修改", null)
                .setPositiveButton("确认发布") { _, _ ->
                    if (sending) return@setPositiveButton
                    sending = true
                    submit.isEnabled = false
                    cancel.isEnabled = false
                    title.isEnabled = false
                    body.isEnabled = false
                    editor.setCancelable(false)
                    editor.setMessage("正在通过 GitHub API 发布…")
                    executor.execute {
                        val result = runCatching { GitHub.createIssue(repo, token, draft) }
                        activity.runOnUiThread {
                            if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                            result.onSuccess { number ->
                                editor.dismiss()
                                Toast.makeText(activity, "已发布 Issue #$number", Toast.LENGTH_LONG).show()
                                onCreated()
                            }.onFailure { error ->
                                cancel.isEnabled = true
                                editor.setCancelable(true)
                                if (error is IssueRejected || error is GitHub.Unauthorized ||
                                    error is GitHub.NotFound) {
                                    editor.setMessage(error.message ?: "GitHub 拒绝发布")
                                    sending = false
                                    submit.isEnabled = true
                                    title.isEnabled = true
                                    body.isEnabled = true
                                } else {
                                    // A timeout or interrupted response may have created the Issue.
                                    // Do not allow a retry until the user closes and checks the list.
                                    editor.setMessage("未确认发布结果，请关闭窗口并检查 Issue 列表，避免重复发布。")
                                    cancel.setOnClickListener {
                                        editor.dismiss()
                                        onCreated()
                                    }
                                }
                            }
                        }
                    }
                }.create()
            show(confirm)
        }
    }
}
