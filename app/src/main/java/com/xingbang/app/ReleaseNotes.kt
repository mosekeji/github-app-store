package com.xingbang.app

data class NoteLine(
    val text: String,
    val bullet: Boolean
)

data class NoteSection(
    val heading: String?,
    val lines: List<NoteLine>
)

data class ReleaseNotes(
    val sections: List<NoteSection>,
    val lineCount: Int
) {
    val hasContent: Boolean get() = lineCount > 0
}

/**
 * Release 更新说明（GitHub Release 的 `body`，Markdown）的轻量解析：
 * 只保留标题、列表项与段落文字，去掉 HTML 注释 / 标签、图片与链接地址，供下载面板紧凑展示。
 */
object ReleaseNotesParser {
    private val commentRegex = Regex("<!--[\\s\\S]*?-->")
    private val brRegex = Regex("(?i)<br\\s*/?>")
    private val htmlTagRegex = Regex("</?[a-zA-Z][^>]*>")
    private val imageRegex = Regex("!\\[[^\\]]*\\]\\([^)]*\\)")
    private val linkRegex = Regex("\\[([^\\]]*)\\]\\(([^)]*)\\)")
    private val headingRegex = Regex("^#{1,6}\\s+(.+?)\\s*#*\\s*$")
    private val bulletRegex = Regex("^\\s*(?:[-*+]|\\d+[.)])\\s+(.+)$")
    private val hrRegex = Regex("^\\s*([-*_])(?:\\s*\\1){2,}\\s*$")
    private val codeSpanRegex = Regex("`([^`]*)`")
    private val boldStarRegex = Regex("\\*\\*([^*]+)\\*\\*")
    private val boldUnderscoreRegex = Regex("__([^_]+)__")
    private val italicStarRegex = Regex("(?<!\\*)\\*([^*\\s](?:[^*]*[^*\\s])?)\\*(?!\\*)")
    private val checkboxRegex = Regex("^\\[[ xX]\\]\\s*")
    private val multiSpaceRegex = Regex("[ \\t]+")

    fun parse(markdown: String): ReleaseNotes {
        if (markdown.isBlank()) return ReleaseNotes(emptyList(), 0)
        val text = markdown
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .replace(commentRegex, "")
            .replace(brRegex, "\n")
            .replace(imageRegex, "")
            .replace(linkRegex, "\$1")
            .replace(htmlTagRegex, "")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")

        val sections = ArrayList<NoteSection>()
        var heading: String? = null
        val lines = ArrayList<NoteLine>()

        fun flush() {
            if (heading != null || lines.isNotEmpty()) {
                sections.add(NoteSection(heading, lines.toList()))
            }
            heading = null
            lines.clear()
        }

        text.split('\n').forEach { raw ->
            val line = raw.trim()
            if (line.isEmpty() || hrRegex.matches(line)) return@forEach
            val h = headingRegex.find(line)
            if (h != null) {
                flush()
                heading = cleanInline(h.groupValues[1])
                return@forEach
            }
            val b = bulletRegex.find(line)
            if (b != null) {
                val t = cleanInline(b.groupValues[1])
                if (t.isNotEmpty()) lines.add(NoteLine(t, true))
                return@forEach
            }
            val plain = cleanInline(line.removePrefix(">").trim())
            if (plain.isNotEmpty()) lines.add(NoteLine(plain, false))
        }
        flush()

        val kept = sections.filter { it.heading != null || it.lines.isNotEmpty() }
        return ReleaseNotes(kept, kept.sumOf { it.lines.size })
    }

    private fun cleanInline(value: String): String {
        var s = value
        s = s.replace(codeSpanRegex, "\$1")
        s = s.replace(checkboxRegex, "")
        s = s.replace(boldStarRegex, "\$1")
        s = s.replace(boldUnderscoreRegex, "\$1")
        s = s.replace(italicStarRegex, "\$1")
        s = multiSpaceRegex.replace(s, " ")
        return s.trim()
    }
}
