package com.yuval.podcasts.ui.utils

import android.text.Html
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class HtmlUtilsTest {

    @Test
    fun toAnnotatedString_validatesUrlSchemes() {
        val html = """
            <a href="https://example.com">Safe Link</a>
            <a href="HTTPS://UPPER.EXAMPLE.COM">Uppercase Safe Link</a>
            <a href="http://example.com">Insecure but allowed</a>
            <a href="mailto:test@example.com">Mailto allowed</a>
            <a href="javascript:alert('evil')">Javascript BLOCKED</a>
            <a href="content://malicious">Content BLOCKED</a>
        """.trimIndent()
        
        val spanned = Html.fromHtml(html, Html.FROM_HTML_MODE_COMPACT)
        val annotated = spanned.toAnnotatedString()
        
        val linkAnnotations = annotated.getLinkAnnotations(0, annotated.length)
            .mapNotNull { it.item as? LinkAnnotation.Url }
        
        // Should only have 4 annotations (https, HTTPS, http, mailto)
        assertEquals(4, linkAnnotations.size)
        
        assertTrue(linkAnnotations.any { it.url == "https://example.com" })
        assertTrue(linkAnnotations.any { it.url == "HTTPS://UPPER.EXAMPLE.COM" })
        assertTrue(linkAnnotations.any { it.url == "http://example.com" })
        assertTrue(linkAnnotations.any { it.url == "mailto:test@example.com" })
        
        // Javascript and Content should not be present
        assertTrue(linkAnnotations.none { it.url.startsWith("javascript") })
        assertTrue(linkAnnotations.none { it.url.startsWith("content") })
        // Links must not hardcode Color.Blue so dynamic theme colors apply cleanly
        assertTrue(annotated.spanStyles.none { it.item.color == Color.Blue })
    }

    @Test
    fun withLinkColor_appliesThemeColorAndPreservesSpanStyles() {
        val html = """<b>Bold</b> and <i>italic</i> <a href="https://example.com">Example</a> now"""
        val annotated = Html.fromHtml(html, Html.FROM_HTML_MODE_COMPACT).toAnnotatedString()
        val themedColor = Color(0xFF6750A4)

        val styled = annotated.withLinkColor(themedColor)
        val link = styled.getLinkAnnotations(0, styled.length).single().item as LinkAnnotation.Url

        assertEquals("https://example.com", link.url)
        assertEquals(themedColor, link.styles?.style?.color)
        assertTrue(styled.spanStyles.any { it.item.fontWeight == FontWeight.Bold })
        assertTrue(styled.spanStyles.any { it.item.fontStyle == FontStyle.Italic })
    }

    @Test
    fun stripHtml_handlesNullAndEmpty() {
        assertEquals("", HtmlUtils.stripHtml(null))
        assertEquals("", HtmlUtils.stripHtml(""))
        assertEquals("", HtmlUtils.stripHtml("   "))
    }

    @Test
    fun stripHtml_returnsPlainTextUnmodified() {
        val plain = "This is a simple plain text description."
        assertEquals(plain, HtmlUtils.stripHtml(plain))
    }

    @Test
    fun stripHtml_stripsHtmlTagsAndDecodesEntities() {
        val html = """<p dir="rtl">מגזין סוף השבוע של The-Marker<br>גיא רולניק עם מבט מעמיק</p>
<p dir="rtl">&nbsp;</p>"""
        val result = HtmlUtils.stripHtml(html)
        assertTrue(!result.contains("<p"))
        assertTrue(!result.contains("<br"))
        assertTrue(!result.contains("&nbsp;"))
        assertTrue(result.contains("מגזין סוף השבוע של The-Marker"))
        assertTrue(result.contains("גיא רולניק עם מבט מעמיק"))
    }

    @Test
    fun stripHtml_stripsNestedTagsAndAttributes() {
        val html = """<p dir="rtl" data-pm-slice="0 0 []"><strong>"הולכים לבחירות" פודאסט חדש</strong></p>"""
        val result = HtmlUtils.stripHtml(html)
        assertEquals("\"הולכים לבחירות\" פודאסט חדש", result)
    }

    @Test
    fun stripHtml_decodesStandardEntities() {
        val html = "Rock &amp; Roll &gt; Pop &lt; Jazz &quot;Music&quot;"
        val result = HtmlUtils.stripHtml(html)
        assertEquals("Rock & Roll > Pop < Jazz \"Music\"", result)
    }

    @Test
    fun stripHtml_handlesHorizontalRuleAndAnchors() {
        val html = "יוסי מרשק מארח בכל פרק אנשים שמעוררים בו תקווה.<hr /><p> Hosted on Acast. See <a target=\"_blank\" href=\"https://acast.com/privacy\">acast.com/privacy</a> for more information.</p>"
        val result = HtmlUtils.stripHtml(html)
        assertTrue(!result.contains("<hr"))
        assertTrue(!result.contains("<a"))
        assertTrue(!result.contains("</a>"))
        assertTrue(!result.contains("<p>"))
        assertTrue(result.contains("יוסי מרשק מארח בכל פרק אנשים שמעוררים בו תקווה."))
        assertTrue(result.contains("Hosted on Acast. See acast.com/privacy for more information."))
    }

    @Test
    fun stripHtml_handlesUnicodeNonBreakingSpacesAndLineBreaks() {
        val html = "<p dir=\"rtl\">״אבא תרחם״, מבקשת דניאלה לונדון דקל מאביה. \u00A0<br>״בתי״, עונה לה ירון לונדון.\u00A0</p>\n<p dir=\"rtl\">בכל פרק שאלה.</p>"
        val result = HtmlUtils.stripHtml(html)
        assertTrue(!result.contains("<p"))
        assertTrue(!result.contains("<br"))
        assertTrue(!result.contains("\u00A0"))
        assertTrue(result.contains("״אבא תרחם״, מבקשת דניאלה לונדון דקל מאביה."))
        assertTrue(result.contains("״בתי״, עונה לה ירון לונדון."))
        assertTrue(result.contains("בכל פרק שאלה."))
    }

    @Test
    fun stripHtml_handlesConsecutiveNonBreakingSpacesAndTrailingParagraphs() {
        val html = "<p dir=\"rtl\">סיפור אחד ביום. ראשון עד חמישי, אצלכם על הבוקר.&nbsp;</p>\n<p>&nbsp;&nbsp;</p>"
        val result = HtmlUtils.stripHtml(html)
        assertTrue(!result.contains("<p"))
        assertTrue(!result.contains("&nbsp;"))
        assertEquals("סיפור אחד ביום. ראשון עד חמישי, אצלכם על הבוקר.", result)
    }

    @Test
    fun stripHtml_handlesStandardParagraphsWithoutAttributes() {
        val html = "<p>\"השבוע\" - הפודקאסט השבועי של \"הארץ\". מדי יום שלישי וחמישי יארח ליאור קודנר את מיטב המומחים.</p>"
        val result = HtmlUtils.stripHtml(html)
        assertEquals("\"השבוע\" - הפודקאסט השבועי של \"הארץ\". מדי יום שלישי וחמישי יארח ליאור קודנר את מיטב המומחים.", result)
    }

    @Test
    fun stripHtml_decodesNumericAndHexEntities() {
        val html = "It&#39;s a test &#8217;with quotes&#8217; and hex &#x2F; slash"
        val result = HtmlUtils.stripHtml(html)
        assertEquals("It's a test ’with quotes’ and hex / slash", result)
    }

    @Test
    fun stripHtml_separatesAdjacentBlockTagsWithSpaceAndCollapsesWhitespace() {
        val html = "<p>First paragraph.</p><p>Second paragraph.</p>\n<div>Third block.</div>"
        val result = HtmlUtils.stripHtml(html)
        assertEquals("First paragraph. Second paragraph. Third block.", result)
    }
}
