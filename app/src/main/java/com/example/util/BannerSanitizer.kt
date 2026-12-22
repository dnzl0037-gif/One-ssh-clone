package com.example.util

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import java.util.regex.Pattern

/**
 * Sanitizes SSH server banners so only basic HTML formatting is rendered.
 * Strips script, style, iframe, object, embed elements (including their contents)
 * and strips all on* event attributes.
 */
object BannerSanitizer {
    private val DANGEROUS_BLOCK_REGEX = Pattern.compile(
        "<(script|style|iframe|object|embed)\\b[^>]*>[\\s\\S]*?</\\1>",
        Pattern.CASE_INSENSITIVE
    )
    private val DANGEROUS_VOID_REGEX = Pattern.compile(
        "<(script|style|iframe|object|embed)\\b[^>]*/?>",
        Pattern.CASE_INSENSITIVE
    )
    private val EVENT_ATTR_REGEX = Pattern.compile(
        "\\s+on[a-zA-Z0-9_-]*\\s*=\\s*(\"[^\"]*\"|'[^']*'|[^\\s>]+)",
        Pattern.CASE_INSENSITIVE
    )
    private val TAG_REGEX = Pattern.compile("<(/?)([a-zA-Z][a-zA-Z0-9]*)([^>]*)>")
    private val COLOR_ATTR_REGEX = Pattern.compile(
        "color\\s*[:=]\\s*['\"]?(#[0-9a-fA-F]{6}|#[0-9a-fA-F]{3}|[a-zA-Z]+)['\"]?",
        Pattern.CASE_INSENSITIVE
    )

    fun sanitizeHtml(raw: String): String {
        var clean = raw
        clean = DANGEROUS_BLOCK_REGEX.matcher(clean).replaceAll("")
        clean = DANGEROUS_VOID_REGEX.matcher(clean).replaceAll("")
        clean = EVENT_ATTR_REGEX.matcher(clean).replaceAll("")
        return clean.trim()
    }

    fun toAnnotatedString(raw: String): AnnotatedString {
        val sanitized = sanitizeHtml(raw)
        if (sanitized.isEmpty()) return AnnotatedString("")

        return buildAnnotatedString {
            val boldStack = mutableListOf<Int>()
            val italicStack = mutableListOf<Int>()
            val underlineStack = mutableListOf<Int>()
            val colorStack = mutableListOf<Pair<Int, Color>>()

            val matcher = TAG_REGEX.matcher(sanitized)
            var lastEnd = 0
            while (matcher.find()) {
                if (matcher.start() > lastEnd) {
                    append(decodeEntities(sanitized.substring(lastEnd, matcher.start())))
                }
                val isClosing = matcher.group(1) == "/"
                val tag = matcher.group(2)?.lowercase().orEmpty()
                val attrs = matcher.group(3).orEmpty()

                when (tag) {
                    "br" -> if (!isClosing) append("\n")
                    "p", "div", "tr", "li" -> {
                        if (isClosing && length > 0 && toAnnotatedString().text.lastOrNull() != '\n') append("\n")
                    }
                    "b", "strong" -> {
                        if (!isClosing) boldStack.add(length)
                        else if (boldStack.isNotEmpty()) {
                            val start = boldStack.removeAt(boldStack.lastIndex)
                            addStyle(SpanStyle(fontWeight = FontWeight.Bold), start, length)
                        }
                    }
                    "i", "em" -> {
                        if (!isClosing) italicStack.add(length)
                        else if (italicStack.isNotEmpty()) {
                            val start = italicStack.removeAt(italicStack.lastIndex)
                            addStyle(SpanStyle(fontStyle = FontStyle.Italic), start, length)
                        }
                    }
                    "u" -> {
                        if (!isClosing) underlineStack.add(length)
                        else if (underlineStack.isNotEmpty()) {
                            val start = underlineStack.removeAt(underlineStack.lastIndex)
                            addStyle(SpanStyle(textDecoration = TextDecoration.Underline), start, length)
                        }
                    }
                    "font", "span" -> {
                        if (!isClosing) {
                            val cm = COLOR_ATTR_REGEX.matcher(attrs)
                            if (cm.find()) {
                                parseSafeColor(cm.group(1).orEmpty())?.let { col ->
                                    colorStack.add(length to col)
                                }
                            }
                        } else if (colorStack.isNotEmpty()) {
                            val (start, col) = colorStack.removeAt(colorStack.lastIndex)
                            addStyle(SpanStyle(color = col), start, length)
                        }
                    }
                    // All other tags are stripped while preserving inner safe text
                }
                lastEnd = matcher.end()
            }
            if (lastEnd < sanitized.length) {
                append(decodeEntities(sanitized.substring(lastEnd)))
            }
            while (boldStack.isNotEmpty()) {
                val start = boldStack.removeAt(boldStack.lastIndex)
                addStyle(SpanStyle(fontWeight = FontWeight.Bold), start, length)
            }
            while (italicStack.isNotEmpty()) {
                val start = italicStack.removeAt(italicStack.lastIndex)
                addStyle(SpanStyle(fontStyle = FontStyle.Italic), start, length)
            }
            while (underlineStack.isNotEmpty()) {
                val start = underlineStack.removeAt(underlineStack.lastIndex)
                addStyle(SpanStyle(textDecoration = TextDecoration.Underline), start, length)
            }
            while (colorStack.isNotEmpty()) {
                val (start, col) = colorStack.removeAt(colorStack.lastIndex)
                addStyle(SpanStyle(color = col), start, length)
            }
        }
    }

    private fun decodeEntities(text: String): String =
        text.replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&nbsp;", " ")

    private fun parseSafeColor(raw: String): Color? {
        val c = raw.trim().lowercase()
        return try {
            when (c) {
                "red" -> Color(0xFFFF5F56)
                "green" -> Color(0xFF19D3A2)
                "blue" -> Color(0xFF58A6FF)
                "yellow" -> Color(0xFFF2CC60)
                "orange" -> Color(0xFFFB923C)
                "cyan", "aqua" -> Color(0xFF39C5CF)
                "white" -> Color(0xFFE6EDF3)
                "gray", "grey" -> Color(0xFF8B949E)
                else -> if (c.startsWith("#")) {
                    val hex = if (c.length == 4) {
                        "#${c[1]}${c[1]}${c[2]}${c[2]}${c[3]}${c[3]}"
                    } else c
                    if (hex.length == 7) Color(android.graphics.Color.parseColor(hex)) else null
                } else null
            }
        } catch (_: Exception) {
            null
        }
    }
}
