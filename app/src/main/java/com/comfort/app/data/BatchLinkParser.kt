package com.comfort.app.data

import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * Extracts and deduplicates downloadable URLs from multi-line text or `.txt` files for the
 * Batch link import sheet.
 */
object BatchLinkParser {
    const val DEFAULT_MAX_URLS = 500
    const val DEFAULT_MAX_BYTES = 2L * 1024 * 1024

    private val SCHEME_URL_REGEX = Regex("""https?://[^\s<>"]+""", RegexOption.IGNORE_CASE)
    private val BARE_URL_LINE_REGEX = Regex(
        """^(?:www\.)?[a-z0-9](?:[a-z0-9-]*[a-z0-9])?(?:\.[a-z]{2,})+(?:/[^\s<>"]*)?$""",
        RegexOption.IGNORE_CASE,
    )

    /** Parses [text] into an ordered, deduplicated list of `http(s)://` URLs.
     * Blank lines and lines starting with `#` are skipped as comments. */
    fun extractUrls(text: String, maxUrls: Int = DEFAULT_MAX_URLS): List<String> {
        if (text.isBlank() || maxUrls <= 0) return emptyList()
        val seen = LinkedHashSet<String>()
        for (rawLine in text.lineSequence()) {
            if (seen.size >= maxUrls) break
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue

            val matches = SCHEME_URL_REGEX.findAll(line).toList()
            if (matches.isNotEmpty()) {
                for (m in matches) {
                    if (seen.size >= maxUrls) break
                    val cleaned = stripTrailingPunctuation(m.value)
                    if (cleaned.isNotBlank()) seen += cleaned
                }
            } else if (BARE_URL_LINE_REGEX.matches(line)) {
                val cleaned = stripTrailingPunctuation(line)
                if (cleaned.isNotBlank()) seen += "https://$cleaned"
            }
        }
        return seen.toList()
    }

    /** Safely reads up to [maxBytes] from [input] as UTF-8 and extracts URLs. */
    fun readFromStream(
        input: InputStream,
        maxBytes: Long = DEFAULT_MAX_BYTES,
        maxUrls: Int = DEFAULT_MAX_URLS,
    ): List<String> {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0L
        while (total < maxBytes) {
            val remaining = (maxBytes - total).coerceAtMost(buf.size.toLong()).toInt()
            val n = input.read(buf, 0, remaining)
            if (n <= 0) break
            out.write(buf, 0, n)
            total += n
        }
        return extractUrls(out.toString(Charsets.UTF_8.name()), maxUrls = maxUrls)
    }

    private fun stripTrailingPunctuation(url: String): String {
        var s = url.trim()
        while (s.isNotEmpty()) {
            val last = s.last()
            val drop = when (last) {
                '.', ',', ';', ':', '!', '?', '"', '\'', '>', ']' -> true
                ')' -> s.count { it == ')' } > s.count { it == '(' }
                else -> false
            }
            if (drop) s = s.dropLast(1) else break
        }
        return s
    }
}
