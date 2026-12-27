/*
 * Copyright (c) 2026 Filetalino
 */

package me.zhanghai.android.files.viewer.text

/**
 * Lightweight, dependency-free, XSS-safe Markdown-to-HTML converter for built-in `.md` viewing.
 */
object MarkdownRenderer {
    fun toHtmlDocument(markdown: String, darkTheme: Boolean): String {
        val bg = if (darkTheme) "#11151d" else "#f8fafc"
        val fg = if (darkTheme) "#e5e7eb" else "#1e293b"
        val codeBg = if (darkTheme) "#1c222e" else "#e2e8f0"
        val border = if (darkTheme) "#2e3748" else "#cbd5e1"
        val accent = if (darkTheme) "#93c5fd" else "#2563eb"

        val body = renderBlocks(markdown)
        return """
            <!doctype html>
            <html><head><meta charset="utf-8"/><meta name="viewport" content="width=device-width,initial-scale=1"/>
            <style>
              body{font-family:system-ui,sans-serif;background:$bg;color:$fg;padding:16px;margin:0;line-height:1.6;word-wrap:break-word}
              h1,h2,h3,h4{margin:1.1em 0 .45em;line-height:1.25}
              h1{font-size:1.55em;border-bottom:1px solid $border;padding-bottom:.25em}
              h2{font-size:1.3em;border-bottom:1px solid $border;padding-bottom:.2em}
              code{background:$codeBg;padding:2px 6px;border-radius:6px;font-family:monospace;font-size:.9em}
              pre{background:$codeBg;padding:12px;border-radius:10px;overflow-x:auto}
              pre code{background:none;padding:0}
              blockquote{border-left:3px solid $accent;margin:8px 0;padding:4px 12px;opacity:.88}
              a{color:$accent}
              hr{border:none;border-top:1px solid $border;margin:16px 0}
              ul{padding-left:22px}
            </style></head><body>$body</body></html>
        """.trimIndent()
    }

    private fun renderBlocks(md: String): String {
        val sb = StringBuilder()
        val lines = md.replace("\r\n", "\n").split('\n')
        var inCode = false
        var inList = false

        fun closeList() {
            if (inList) {
                sb.append("</ul>")
                inList = false
            }
        }

        for (raw in lines) {
            if (raw.trimStart().startsWith("```")) {
                closeList()
                if (!inCode) {
                    sb.append("<pre><code>")
                    inCode = true
                } else {
                    sb.append("</code></pre>")
                    inCode = false
                }
                continue
            }
            if (inCode) {
                sb.append(escape(raw)).append('\n')
                continue
            }
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) {
                closeList()
                continue
            }
            when {
                trimmed == "---" || trimmed == "***" -> {
                    closeList()
                    sb.append("<hr/>")
                }
                trimmed.startsWith("#### ") -> {
                    closeList()
                    sb.append("<h4>").append(inlineFormat(trimmed.drop(5))).append("</h4>")
                }
                trimmed.startsWith("### ") -> {
                    closeList()
                    sb.append("<h3>").append(inlineFormat(trimmed.drop(4))).append("</h3>")
                }
                trimmed.startsWith("## ") -> {
                    closeList()
                    sb.append("<h2>").append(inlineFormat(trimmed.drop(3))).append("</h2>")
                }
                trimmed.startsWith("# ") -> {
                    closeList()
                    sb.append("<h1>").append(inlineFormat(trimmed.drop(2))).append("</h1>")
                }
                trimmed.startsWith("> ") -> {
                    closeList()
                    sb.append("<blockquote>").append(inlineFormat(trimmed.drop(2))).append("</blockquote>")
                }
                trimmed.startsWith("- ") || trimmed.startsWith("* ") -> {
                    if (!inList) {
                        sb.append("<ul>")
                        inList = true
                    }
                    sb.append("<li>").append(inlineFormat(trimmed.drop(2))).append("</li>")
                }
                else -> {
                    closeList()
                    sb.append("<p>").append(inlineFormat(trimmed)).append("</p>")
                }
            }
        }
        closeList()
        if (inCode) sb.append("</code></pre>")
        return sb.toString()
    }

    private fun inlineFormat(text: String): String {
        var out = escape(text)
        out = Regex("`([^`]+)`").replace(out) { "<code>${it.groupValues[1]}</code>" }
        out = Regex("\\*\\*([^*]+)\\*\\*").replace(out) { "<strong>${it.groupValues[1]}</strong>" }
        out = Regex("\\*([^*]+)\\*").replace(out) { "<em>${it.groupValues[1]}</em>" }
        out = Regex("\\[([^\\]]+)]\\((https?://[^)\\s]+)\\)").replace(out) {
            "<a href=\"${it.groupValues[2]}\">${it.groupValues[1]}</a>"
        }
        return out
    }

    private fun escape(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}
