package com.comfort.app.data

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream

class BatchLinkParserTest {

    @Test
    fun extractUrls_skipsCommentsDedupesAndCleansPunctuation() {
        val input = """
            # My weekend queue
            https://www.youtube.com/watch?v=abc123
            Check this out: https://youtu.be/xyz789, and https://instagram.com/p/12345/.
            https://www.youtube.com/watch?v=abc123
            www.reddit.com/r/pics/comments/123/test/
            # another comment
            not a url at all
            https://en.wikipedia.org/wiki/Test_(example)
        """.trimIndent()

        val result = BatchLinkParser.extractUrls(input)
        assertEquals(
            listOf(
                "https://www.youtube.com/watch?v=abc123",
                "https://youtu.be/xyz789",
                "https://instagram.com/p/12345/",
                "https://www.reddit.com/r/pics/comments/123/test/",
                "https://en.wikipedia.org/wiki/Test_(example)",
            ),
            result,
        )
    }

    @Test
    fun readFromStream_respectsMaxBytesAndMaxUrls() {
        val text = (1..20).joinToString("\n") { "https://example.com/item/$it" }
        val urls = BatchLinkParser.readFromStream(
            ByteArrayInputStream(text.toByteArray()),
            maxBytes = 1024,
            maxUrls = 5,
        )
        assertEquals(5, urls.size)
        assertEquals("https://example.com/item/1", urls.first())
        assertEquals("https://example.com/item/5", urls.last())
    }
}
