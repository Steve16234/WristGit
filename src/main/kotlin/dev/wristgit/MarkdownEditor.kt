package dev.wristgit

import android.content.Context
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView

/** Markdown snippets offered at the bottom of the editor page. */
internal enum class MarkdownAction(val symbol: String, val title: String) {
    Bold("**", str(R.string.s_0418)),
    Italic("*", str(R.string.s_0419)),
    Strike("~~", str(R.string.s_0420)),
    Code("`", str(R.string.s_0421)),
    CodeBlock("```", str(R.string.s_0422)),
    Heading("#", str(R.string.s_0207)),
    Quote(">", str(R.string.s_0423)),
    Bullet("-", str(R.string.s_0424)),
    Ordered("1.", str(R.string.s_0425)),
    Task("- [ ]", str(R.string.s_0426)),
    Link("[]()", str(R.string.s_0427)),
    Image("![]()", str(R.string.s_0428)),
    Divider("---", str(R.string.s_0429))
}

internal data class MarkdownEdit(val text: String, val selectionStart: Int, val selectionEnd: Int)

internal data class MarkdownPreview(val text: String, val truncated: Boolean)

/** Limit the editor preview to the same size the other Markdown views render. */
internal fun markdownPreviewContent(text: String): MarkdownPreview {
    val truncated = text.length > MD_LIMIT
    return MarkdownPreview(if (truncated) text.take(MD_LIMIT) else text, truncated)
}

/**
 * Insert one Markdown snippet at the cursor, or wrap the selected text.
 * Pure text transformation so it can be unit tested without Android views.
 */
internal fun applyMarkdown(text: String, start: Int, end: Int, action: MarkdownAction): MarkdownEdit {
    val from = minOf(start, end).coerceIn(0, text.length)
    val to = maxOf(start, end).coerceIn(0, text.length)
    return when (action) {
        MarkdownAction.Bold -> wrap(text, from, to, "**")
        MarkdownAction.Italic -> wrap(text, from, to, "*")
        MarkdownAction.Strike -> wrap(text, from, to, "~~")
        MarkdownAction.Code -> wrap(text, from, to, "`")
        MarkdownAction.CodeBlock -> codeBlock(text, from, to)
        MarkdownAction.Link -> link(text, from, to, image = false)
        MarkdownAction.Image -> link(text, from, to, image = true)
        MarkdownAction.Heading, MarkdownAction.Quote, MarkdownAction.Bullet,
        MarkdownAction.Ordered, MarkdownAction.Task -> prefixLines(text, from, to, action)
        MarkdownAction.Divider -> divider(text, from)
    }
}

private fun wrap(text: String, from: Int, to: Int, marker: String): MarkdownEdit {
    val selected = text.substring(from, to)
    val newText = text.substring(0, from) + marker + selected + marker + text.substring(to)
    val cursor = if (selected.isEmpty()) from + marker.length else from + marker.length * 2 + selected.length
    return MarkdownEdit(newText, cursor, cursor)
}

private fun codeBlock(text: String, from: Int, to: Int): MarkdownEdit {
    val selected = text.substring(from, to)
    val inserted = "```\n" + selected + "\n```"
    val cursor = if (selected.isEmpty()) from + 4 else from + inserted.length
    return MarkdownEdit(text.substring(0, from) + inserted + text.substring(to), cursor, cursor)
}

private fun link(text: String, from: Int, to: Int, image: Boolean): MarkdownEdit {
    val open = if (image) "![" else "["
    val selected = text.substring(from, to)
    val newText = text.substring(0, from) + open + selected + "]()" + text.substring(to)
    val cursor = if (selected.isEmpty()) from + open.length
    else from + open.length + selected.length + 2
    return MarkdownEdit(newText, cursor, cursor)
}

private fun divider(text: String, from: Int): MarkdownEdit {
    val lead = if (from > 0 && text[from - 1] != '\n') "\n" else ""
    val trail = if (from < text.length && text[from] != '\n') "\n" else ""
    val inserted = lead + "---" + trail
    val cursor = from + inserted.length
    return MarkdownEdit(text.substring(0, from) + inserted + text.substring(from), cursor, cursor)
}

private val headingPattern = Regex("^(#{1,6}) ")

private fun headingPrefix(line: String): String {
    val found = headingPattern.find(line)
    return when {
        found == null -> "# "
        found.groupValues[1].length < 6 -> "#"
        else -> ""
    }
}

/** Start/end offsets (end exclusive, before the newline) of every line touched by the selection. */
private fun lineBounds(text: String, from: Int, to: Int): List<Pair<Int, Int>> {
    val firstStart = if (from == 0) 0 else text.lastIndexOf('\n', from - 1) + 1
    val lastPos = if (to > from) to - 1 else from
    val lastEnd = text.indexOf('\n', lastPos).let { if (it < 0) text.length else it }
    val lines = ArrayList<Pair<Int, Int>>()
    var start = firstStart
    while (start <= lastEnd) {
        val newline = text.indexOf('\n', start)
        val end = if (newline < 0 || newline > lastEnd) lastEnd else newline
        lines.add(start to end)
        if (end >= lastEnd) break
        start = end + 1
    }
    return lines
}

private val orderedPattern = Regex("^\\d+\\. ")
private val taskPattern = Regex("^[-*+] \\[[ xX]\\] ")

private fun prefixLines(text: String, from: Int, to: Int, action: MarkdownAction): MarkdownEdit {
    val lines = lineBounds(text, from, to)
    val prefixes = ArrayList<String>(lines.size)
    var ordered = 0
    for ((start, end) in lines) {
        val line = text.substring(start, end)
        val trimmed = line.trimStart()
        val prefix = when (action) {
            MarkdownAction.Heading -> headingPrefix(line)
            MarkdownAction.Quote -> if (trimmed.startsWith(">")) "" else "> "
            MarkdownAction.Bullet -> if (trimmed.startsWith("- ") || trimmed.startsWith("* ") ||
                trimmed.startsWith("+ ")) "" else "- "
            MarkdownAction.Ordered -> if (orderedPattern.containsMatchIn(trimmed)) "" else "${++ordered}. "
            MarkdownAction.Task -> if (taskPattern.containsMatchIn(trimmed)) "" else "- [ ] "
            else -> ""
        }
        prefixes.add(prefix)
    }
    val built = StringBuilder(text.length + prefixes.sumOf { it.length })
    var cursorFrom = from
    var added = 0
    var pos = 0
    for (i in lines.indices) {
        val (start, end) = lines[i]
        built.append(text, pos, start)
        built.append(prefixes[i])
        if (i == 0) cursorFrom = from + prefixes[i].length
        added += prefixes[i].length
        built.append(text, start, end)
        pos = end
    }
    built.append(text, pos, text.length)
    return if (to > from) {
        MarkdownEdit(built.toString(), lines.first().first, to + added)
    } else {
        MarkdownEdit(built.toString(), cursorFrom, cursorFrom)
    }
}

/**
 * Open a dedicated Markdown editor page with a pinned symbol toolbar.
 * The result is returned to the caller's input field via [onDone];
 * only draft-enabled fields also mirror in-progress changes.
 */
internal fun RepositoryBrowser.openMarkdownEditor(
    title: String,
    initial: String,
    mirror: ((String) -> Unit)? = null,
    onDone: (String) -> Unit
) {
    open(title) { page ->
        val editor = EditText(page.context).apply {
            hint = str(R.string.s_0430)
            setText(initial)
            setSelection(initial.length)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            gravity = Gravity.TOP
            minLines = 4
            maxLines = 10
            isSaveEnabled = false
            isVerticalScrollBarEnabled = true
        }
        if (mirror != null) editor.onDraftChanged { mirror(editor.text.toString()) }
        page.input(editor)
        val preview = page.document(false).apply { visibility = View.GONE }
        val previewNote = page.message(str(R.string.s_0431), 12).apply {
            visibility = View.GONE
        }
        val gap = (3 * page.resources.displayMetrics.density).toInt().coerceAtLeast(1)
        val strip = LinearLayout(page.context).apply { orientation = LinearLayout.HORIZONTAL }
        for (action in MarkdownAction.values()) {
            val chip = page.chip(action.symbol, str(R.string.s_0432, (action.title))) {
                val value = editor.text.toString()
                val start = editor.selectionStart.takeIf { it >= 0 } ?: value.length
                val end = editor.selectionEnd.takeIf { it >= 0 } ?: start
                val edit = applyMarkdown(value, start, end, action)
                editor.error = null
                editor.setText(edit.text)
                editor.setSelection(edit.selectionStart.coerceIn(0, edit.text.length),
                    edit.selectionEnd.coerceIn(0, edit.text.length))
            }
            strip.addView(chip, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = gap
            })
        }
        val toolbar = HorizontalScrollView(page.context).apply {
            isHorizontalScrollBarEnabled = false
            addView(strip)
        }
        var previewing = false
        var renderId = 0
        var previewButton: TextView? = null
        fun showEditor() {
            previewing = false
            renderId++
            preview.visibility = View.GONE
            previewNote.visibility = View.GONE
            editor.visibility = View.VISIBLE
            toolbar.visibility = View.VISIBLE
            previewButton?.text = str(R.string.s_0433)
            previewButton?.contentDescription = str(R.string.s_0434)
        }
        fun showPreview() {
            val imm = page.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(editor.windowToken, 0)
            previewing = true
            val id = ++renderId
            editor.visibility = View.GONE
            preview.visibility = View.VISIBLE
            previewNote.visibility = View.GONE
            toolbar.visibility = View.GONE
            previewButton?.text = str(R.string.s_0435)
            previewButton?.contentDescription = str(R.string.s_0435)
            val content = markdownPreviewContent(editor.text.toString())
            if (content.text.isBlank()) {
                preview.text = str(R.string.s_0124)
                return
            }
            preview.text = str(R.string.s_0436)
            val renderer = markdownRenderer(activity, null, Preferences(page.context)[Options.palette].light)
            pool.execute {
                val parsed = try {
                    renderer.toMarkdown(markdownHtmlImages(content.text))
                } catch (_: Exception) {
                    null
                } catch (_: StackOverflowError) {
                    null
                }
                activity.runOnUiThread {
                    if (id != renderId || !previewing) return@runOnUiThread
                    if (activity.isFinishing || activity.isDestroyed || !preview.isAttachedToWindow) return@runOnUiThread
                    if (parsed == null) preview.text = content.text else renderer.setParsedMarkdown(preview, parsed)
                    previewNote.visibility = if (content.truncated) View.VISIBLE else View.GONE
                }
            }
        }
        previewButton = page.button(str(R.string.s_0433)) { if (previewing) showEditor() else showPreview() }
        previewButton?.contentDescription = str(R.string.s_0434)
        var finished = false
        page.button(str(R.string.s_0437), primary = true) {
            if (finished) return@button
            finished = true
            val imm = page.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(editor.windowToken, 0)
            onDone(editor.text.toString())
            back()
        }
        page.footer(toolbar)
    }
}

/**
 * A read-only field that opens the Markdown editor page and receives its result.
 */
internal fun TerminalPage.markdownField(
    browser: RepositoryBrowser,
    hint: String,
    initial: String = "",
    title: String = str(R.string.s_0438),
    autoSave: Boolean = false
): EditText {
    val field = EditText(context).apply {
        this.hint = hint
        setText(initial)
        setSelection(text.length)
        keyListener = null
        isFocusable = false
        isFocusableInTouchMode = false
        isCursorVisible = false
        isLongClickable = false
        gravity = Gravity.TOP
        minLines = if (initial.isEmpty()) 2 else 3
        maxLines = 6
        isSaveEnabled = false
        setOnClickListener {
            val mirror: ((String) -> Unit)? = if (autoSave) { value -> setText(value) } else null
            browser.openMarkdownEditor(title, text.toString(), mirror) { value ->
                error = null
                setText(value)
                setSelection(text.length)
            }
        }
    }
    input(field)
    val edit = chip(str(R.string.s_0439), str(R.string.s_0440)) { field.performClick() }
    append(edit, 4)
    return field
}
