package com.abhinavxt.novelforge.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderTextTest {

    @Test
    fun `pure p tags extract paragraphs separated by blank lines`() {
        val html = "<p>First paragraph.</p><p>Second paragraph.</p>"
        assertEquals("First paragraph.\n\nSecond paragraph.", ReaderText.fromHtml(html))
    }

    @Test
    fun `br separated Chinese body with stray footer p tag keeps full chapter body`() {
        val html = """
            <div>
                &nbsp;&nbsp;&nbsp;&nbsp;第一章 初入江湖<br/><br/>
                &nbsp;&nbsp;&nbsp;&nbsp;韩立站在山门外，望着云雾缭绕的青峰。<br/>
                　　他深吸了一口气，迈步向前。
                <p>请记住本书首发域名</p>
            </div>
        """.trimIndent()

        val result = ReaderText.fromHtml(html)
        assertTrue(result.contains("第一章 初入江湖"))
        assertTrue(result.contains("韩立站在山门外，望着云雾缭绕的青峰。"))
        assertTrue(result.contains("他深吸了一口气，迈步向前。"))
        assertTrue(!result.contains('\u00A0'))
        assertTrue(!result.contains('\u3000'))
    }

    @Test
    fun `strips nbsp and fullwidth ideographic spaces inside p tags`() {
        val html = "<p>&nbsp;&nbsp;第一段内容&nbsp;</p><p>\u3000\u3000第二段内容</p>"
        assertEquals("第一段内容\n\n第二段内容", ReaderText.fromHtml(html))
    }

    @Test
    fun `handles br inside p tags as paragraph breaks`() {
        val html = "<p>Line one<br>Line two</p>"
        assertEquals("Line one\n\nLine two", ReaderText.fromHtml(html))
    }
}
