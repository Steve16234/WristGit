package dev.wristgit

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.widget.Toast
import io.noties.markwon.AbstractMarkwonPlugin
import io.noties.markwon.Markwon
import io.noties.markwon.MarkwonConfiguration
import io.noties.markwon.core.MarkwonTheme
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin
import io.noties.markwon.ext.tables.TablePlugin
import io.noties.markwon.ext.tasklist.TaskListPlugin
import io.noties.markwon.image.ImagesPlugin
import io.noties.markwon.image.destination.ImageDestinationProcessor
import java.net.URI

internal data class SourceChunk(val startLine: Int, val value: String)

// Bound layout work even for minified files with a single very long line.
internal fun sourceChunks(text: String): List<SourceChunk> {
    val chunks = mutableListOf<SourceChunk>()
    var start = 0
    var line = 1
    while (start < text.length) {
        val firstLine = line
        var end = start
        while (end < text.length && end - start < 6000 && line - firstLine < 80) {
            if (text[end++] == '\n') line++
        }
        if (text[end - 1].isHighSurrogate() && end < text.length) end++
        chunks.add(SourceChunk(firstLine, text.substring(start, end)))
        start = end
    }
    return chunks
}

internal fun sourceText(chunk: SourceChunk, numbered: Boolean, accent: Int): CharSequence {
    if (!numbered) return chunk.value
    val result = SpannableStringBuilder()
    chunk.value.removeSuffix("\n").split('\n').forEachIndexed { i, line ->
        if (i != 0) result.append('\n')
        val start = result.length
        result.append((chunk.startLine + i).toString()).append("  ")
        result.setSpan(ForegroundColorSpan(accent), start, result.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        result.append(line)
    }
    return result
}

internal fun webLink(base: String?, value: String): String? = try {
    val uri = if (base == null) URI(value) else URI(base).resolve(value)
    uri.takeIf { it.scheme == "https" && it.host != null && it.userInfo == null }?.toASCIIString()
} catch (_: IllegalArgumentException) {
    null
} catch (_: java.net.URISyntaxException) {
    null
}

internal fun markdownRenderer(activity: Activity, base: String?, accent: Int): Markwon {
    val imageWidth = (activity.resources.displayMetrics.widthPixels * 0.88f).toInt().coerceIn(96, 720)
    val images = ImagesPlugin.create()
        .removeSchemeHandler("http")
        .removeSchemeHandler("https")
        .addSchemeHandler(MarkdownImageHandler(activity.resources, imageWidth))
        .executorService(markdownImagePool)
        .errorHandler(ImagesPlugin.ErrorHandler { _, _ -> null })
    return Markwon.builder(activity)
        .usePlugin(StrikethroughPlugin.create())
        .usePlugin(TaskListPlugin.create(activity))
        .usePlugin(TablePlugin.create(activity))
        .usePlugin(images)
        .usePlugin(object : AbstractMarkwonPlugin() {
            override fun configureTheme(builder: MarkwonTheme.Builder) {
                val day = accent == Palette.GITHUB_LIGHT.light
                builder.linkColor(accent).blockQuoteColor(accent)
                    .codeTextColor(if (day) 0xff1f2328.toInt() else accent)
                    .codeBlockTextColor(if (day) 0xff1f2328.toInt() else 0xffe6edf3.toInt())
                    .codeBackgroundColor(if (day) 0xffeff1f3.toInt() else 0xff21262d.toInt())
                    .codeBlockBackgroundColor(if (day) 0xfff6f8fa.toInt() else 0xff161b22.toInt())
                    .headingTextSizeMultipliers(floatArrayOf(1.36f, 1.24f, 1.15f, 1.1f, 1f, 1f))
            }

            override fun configureConfiguration(builder: MarkwonConfiguration.Builder) {
                builder.imageDestinationProcessor(object : ImageDestinationProcessor() {
                    override fun process(destination: String): String =
                        markdownImageUrl(base, destination) ?: destination
                })
                builder.linkResolver { _, value ->
                    val url = webLink(base, value)
                    if (url == null) {
                        Toast.makeText(activity, str(R.string.s_0250), Toast.LENGTH_SHORT).show()
                    } else try {
                        activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
                    } catch (_: ActivityNotFoundException) {
                        Toast.makeText(activity, str(R.string.s_0251), Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }).build()
}
