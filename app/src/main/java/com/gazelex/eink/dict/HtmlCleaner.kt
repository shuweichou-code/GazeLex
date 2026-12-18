package com.gazelex.eink.dict

/**
 * Converts HTML / StarDict / MDX / Anki markup into clean, crisp plain text for E-Ink displays.
 */
object HtmlCleaner {

    private val styleScriptRegex = Regex("<(style|script)[^>]*>[\\s\\S]*?</\\1>", RegexOption.IGNORE_CASE)
    private val breakRegex = Regex("<\\s*(br|hr)\\s*/?>", RegexOption.IGNORE_CASE)
    private val blockEndRegex = Regex("</\\s*(p|div|li|tr|h[1-6]|dd|dt|blockquote)\\s*>", RegexOption.IGNORE_CASE)
    private val liStartRegex = Regex("<\\s*li[^>]*>", RegexOption.IGNORE_CASE)
    private val tagRegex = Regex("<[^>]+>")
    private val ankiSoundRegex = Regex("\\[sound:[^\\]]+\\]")
    private val clozeRegex = Regex("\\{\\{c\\d+::(.*?)(?:::(.*?))?\\}\\}")
    private val multiBlankLinesRegex = Regex("\\n{3,}")
    private val numericEntityRegex = Regex("&#(\\d+);")
    private val hexEntityRegex = Regex("&#x([0-9a-fA-F]+);")

    fun clean(raw: String): String {
        if (raw.isBlank()) return ""
        var text = raw
        text = styleScriptRegex.replace(text, "")
        text = ankiSoundRegex.replace(text, "")
        text = clozeRegex.replace(text) { m -> m.groupValues[1] }
        text = breakRegex.replace(text, "\n")
        text = liStartRegex.replace(text, "• ")
        text = blockEndRegex.replace(text, "\n")
        text = tagRegex.replace(text, "")
        text = decodeEntities(text)
        text = text.replace("\r\n", "\n").replace("\r", "\n")
        text = text.lines().joinToString("\n") { it.trimEnd() }
        text = multiBlankLinesRegex.replace(text, "\n\n")
        return text.trim()
    }

    private fun decodeEntities(input: String): String {
        var s = input
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
            .replace("&mdash;", "—")
            .replace("&ndash;", "–")
            .replace("&hellip;", "…")
        s = numericEntityRegex.replace(s) { m ->
            val code = m.groupValues[1].toIntOrNull()
            if (code != null && code in 1..0x10FFFF) String(Character.toChars(code)) else m.value
        }
        s = hexEntityRegex.replace(s) { m ->
            val code = m.groupValues[1].toIntOrNull(16)
            if (code != null && code in 1..0x10FFFF) String(Character.toChars(code)) else m.value
        }
        return s
    }
}
