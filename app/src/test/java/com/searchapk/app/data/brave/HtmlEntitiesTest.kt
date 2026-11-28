package com.searchapk.app.data.brave

import org.junit.Assert.assertEquals
import org.junit.Test

class HtmlEntitiesTest {

    @Test
    fun `named and numeric entities in a result title are decoded`() {
        assertEquals(
            "Who Built It, When & Why | 1887–Today",
            decodeHtmlEntities("Who Built It, When &amp; Why | 1887&ndash;Today"),
        )
        assertEquals("It’s “fine” — 5 × 3…", decodeHtmlEntities("It&rsquo;s &ldquo;fine&rdquo; &mdash; 5 &times; 3&hellip;"))
        assertEquals("a'b'c–d é", decodeHtmlEntities("a&#39;b&#x27;c&#8211;d &#xE9;"))
        assertEquals("non breaking", decodeHtmlEntities("non&nbsp;breaking"))
        assertEquals("non breaking", decodeHtmlEntities("non&#160;breaking"))
        assertEquals("😀", decodeHtmlEntities("&#x1F600;"))
    }

    @Test
    fun `an entity is decoded once and an unknown one stays as written`() {
        assertEquals("&lt;b&gt;", decodeHtmlEntities("&amp;lt;b&amp;gt;"))
        assertEquals("AT&T; R&D &unknownname; &#0; &#xD800; &#99999999; &", decodeHtmlEntities("AT&T; R&D &unknownname; &#0; &#xD800; &#99999999; &"))
    }
}
