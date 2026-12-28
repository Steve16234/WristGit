package dev.wristgit

import org.json.JSONObject

/** One slice of a repository language breakdown. An empty name marks the merged remainder. */
internal data class LanguageShare(val name: String, val color: Int, val percent: Float)

internal const val OTHER_LANGUAGE = ""

private val languageColors = mapOf(
    "Kotlin" to 0xFFA97BFF.toInt(),
    "Java" to 0xFFB07219.toInt(),
    "JavaScript" to 0xFFF1E05A.toInt(),
    "TypeScript" to 0xFF3178C6.toInt(),
    "Python" to 0xFF3572A5.toInt(),
    "Shell" to 0xFF89E051.toInt(),
    "HTML" to 0xFFE34C26.toInt(),
    "CSS" to 0xFF663399.toInt(),
    "SCSS" to 0xFFC6538C.toInt(),
    "Vue" to 0xFF41B883.toInt(),
    "Svelte" to 0xFFFF3E00.toInt(),
    "Astro" to 0xFFFF5A03.toInt(),
    "C" to 0xFF555555.toInt(),
    "C++" to 0xFFF34B7D.toInt(),
    "C#" to 0xFF178600.toInt(),
    "Go" to 0xFF00ADD8.toInt(),
    "Rust" to 0xFFDEA584.toInt(),
    "Swift" to 0xFFF05138.toInt(),
    "Objective-C" to 0xFF438EFF.toInt(),
    "Dart" to 0xFF00B4AB.toInt(),
    "Ruby" to 0xFF701516.toInt(),
    "PHP" to 0xFF4F5D95.toInt(),
    "Lua" to 0xFF000080.toInt(),
    "Perl" to 0xFF0298C3.toInt(),
    "R" to 0xFF198CE7.toInt(),
    "MATLAB" to 0xFFE16737.toInt(),
    "PowerShell" to 0xFF012456.toInt(),
    "Dockerfile" to 0xFF384D54.toInt(),
    "Makefile" to 0xFF427819.toInt(),
    "CMake" to 0xFFDA3434.toInt(),
    "Groovy" to 0xFF4298B8.toInt(),
    "Scala" to 0xFFC22D40.toInt(),
    "Haskell" to 0xFF5E5086.toInt(),
    "Clojure" to 0xFFDB5855.toInt(),
    "Elixir" to 0xFF6E4A7E.toInt(),
    "Erlang" to 0xFFB83998.toInt(),
    "Julia" to 0xFFA270BA.toInt(),
    "Zig" to 0xFFEC915C.toInt(),
    "Vim Script" to 0xFF199F4B.toInt(),
    "Assembly" to 0xFF6E4C13.toInt(),
    "TeX" to 0xFF3D6117.toInt(),
    "Batchfile" to 0xFFC1F12E.toInt(),
    "Jupyter Notebook" to 0xFFDA5B0B.toInt(),
    "Nix" to 0xFF7E7EFF.toInt(),
    "F#" to 0xFFB845FC.toInt(),
    "GDScript" to 0xFF355570.toInt(),
    "Visual Basic .NET" to 0xFF945DB7.toInt()
)

/** GitHub linguist colors for common languages; unknown names fall back to neutral gray. */
internal fun languageColor(name: String): Int = languageColors[name] ?: 0xFF8B949E.toInt()

/**
 * Language byte shares from the GitHub languages response, sorted by size.
 * Languages beyond [max] merge into a single unnamed gray slice that the UI labels.
 */
internal fun languageShares(json: JSONObject, max: Int = 6): List<LanguageShare> {
    require(max > 0) { "max must be positive" }
    val sizes = mutableListOf<Pair<String, Long>>()
    val keys = json.keys()
    while (keys.hasNext()) {
        val name = keys.next()
        val bytes = json.optLong(name, 0)
        if (bytes > 0) sizes.add(name to bytes)
    }
    sizes.sortWith(compareByDescending<Pair<String, Long>> { it.second }.thenBy { it.first })
    val total = sizes.sumOf { it.second }
    if (total <= 0) return emptyList()
    val top = sizes.take(max)
    val rest = sizes.drop(max).sumOf { it.second }
    val shares = top.map { LanguageShare(it.first, languageColor(it.first), it.second * 100f / total) }
    return if (rest > 0) {
        shares + LanguageShare(OTHER_LANGUAGE, languageColor(OTHER_LANGUAGE), rest * 100f / total)
    } else shares
}
