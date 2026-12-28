package dev.wristgit

import org.w3c.dom.Element
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

/** Loads the real values from strings.xml so JVM tests can assert user-facing text. */
internal object TestTexts {
    private var installed = false

    @Synchronized
    fun install() {
        if (installed) return
        val file = listOf(File("src/main/res/values/strings.xml"),
            File("../src/main/res/values/strings.xml")).firstOrNull { it.exists() }
            ?: error("strings.xml not found")
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        val byName = mutableMapOf<String, String>()
        for (i in 0 until nodes.length) {
            val element = nodes.item(i) as Element
            byName[element.getAttribute("name")] = decode(element.textContent)
        }
        val byId = mutableMapOf<Int, String>()
        val fields = Class.forName("dev.wristgit.R\$string").declaredFields
        for (field in fields) {
            val name = field.name
            val value = byName[name] ?: continue
            byId[field.getInt(null)] = value
        }
        Texts.installTestResolver { id, args ->
            val template = byId[id] ?: error("missing string resource $id")
            if (args.isEmpty()) template else String.format(Locale.getDefault(), template, *args)
        }
        installed = true
    }

    private fun decode(raw: String): String {
        var text = raw
        if (text.length >= 2 && text.startsWith("\"") && text.endsWith("\"")) {
            text = text.substring(1, text.length - 1)
        }
        val out = StringBuilder()
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (ch != '\\' || i + 1 >= text.length) {
                out.append(ch)
                i++
                continue
            }
            val next = text[i + 1]
            when (next) {
                'n' -> { out.append('\n'); i += 2 }
                'r' -> { out.append('\r'); i += 2 }
                't' -> { out.append('\t'); i += 2 }
                'b' -> { out.append('\b'); i += 2 }
                '"' -> { out.append('"'); i += 2 }
                '\'' -> { out.append('\''); i += 2 }
                '\\' -> { out.append('\\'); i += 2 }
                'u' -> {
                    if (i + 6 <= text.length) {
                        out.append(text.substring(i + 2, i + 6).toInt(16).toChar())
                        i += 6
                    } else {
                        out.append(ch); i++
                    }
                }
                else -> { out.append(next); i += 2 }
            }
        }
        return out.toString()
    }
}
