package com.lyon1.calendar.sync

import com.lyon1.calendar.mail.ImapMailClient
import com.lyon1.calendar.net.AdeGwtExtractor
import com.lyon1.calendar.net.Lyon1HttpClient
import com.lyon1.calendar.security.DomainPolicy
import java.net.InetAddress
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedCompatibilityTest {
    @Test
    fun generatedAdeUrlKeepsLiteralResourceSeparators() {
        assertTrue(AdeGwtExtractor.buildAdeIcsUrl("47168,12102").contains("resources=47168,12102&"))
    }

    @Test
    fun completeCalendarMayBeEmptyButMustHaveItsClosingMarker() {
        assertTrue(SyncEngine.isCalendar("\uFEFFBEGIN:VCALENDAR\r\nVERSION:2.0\r\nEND:VCALENDAR\r\n"))
        assertFalse(SyncEngine.isCalendar("BEGIN:VCALENDAR\nVERSION:2.0"))
        assertFalse(SyncEngine.isCalendar("<html>Connexion CAS</html>"))
    }

    @Test
    fun courseMetadataSurvivesNativeCalendarParsing() {
        val ics = """
            BEGIN:VCALENDAR
            VERSION:2.0
            BEGIN:VEVENT
            UID:course-fixture
            DTSTART:20261130T100000Z
            DTEND:20261130T120000Z
            SUMMARY:Mathématiques
            LOCATION:Salle B
            END:VEVENT
            END:VCALENDAR
        """.trimIndent()
        val course = SyncEngine.parseIcsEvents(ics).single()
        assertEquals("course-fixture", course.uid)
        assertEquals("Mathématiques", course.summary)
        assertEquals("Salle B", course.location)
    }

    @Test
    fun nativeDnsPolicyRejectsPrivateAddresses() {
        assertFalse(DomainPolicy.isSafeResolvedAddress(InetAddress.getByName("192.168.1.2")))
        assertFalse(DomainPolicy.isSafeResolvedAddress(InetAddress.getByName("fd00::1")))
        assertTrue(DomainPolicy.isSafeResolvedAddress(InetAddress.getByName("1.1.1.1")))
    }

    @Test
    fun oversizedHttpResponseTriggersManagedBoundException() {
        val textPlain = "text/plain; charset=utf-8".toMediaType()
        val okBody = "BEGIN:VCALENDAR\r\nEND:VCALENDAR".toResponseBody(textPlain)
        assertEquals(
            "BEGIN:VCALENDAR\r\nEND:VCALENDAR",
            with(Lyon1HttpClient) { okBody.readBounded(1024L) }
        )

        val oversizedBody = ByteArray(2048) { 'A'.code.toByte() }.toResponseBody(textPlain)
        assertThrows(Lyon1HttpClient.ResponseTooLargeException::class.java) {
            with(Lyon1HttpClient) { oversizedBody.readBounded(1024L) }
        }
    }

    @Test
    fun externalBrowserPolicyAllowsPublicHttpsAndBlocksPhishingOrLocalTargets() {
        assertTrue(DomainPolicy.isSafeExternalBrowserUrl("https://tomuss.univ-lyon1.fr/"))
        assertTrue(DomainPolicy.isSafeExternalBrowserUrl("https://moodle.example.org/course?id=42"))

        assertFalse(DomainPolicy.isSafeExternalBrowserUrl("http://moodle.example.org/"))
        assertFalse(DomainPolicy.isSafeExternalBrowserUrl("javascript:alert(1)"))
        assertFalse(DomainPolicy.isSafeExternalBrowserUrl("intent://evil#Intent;scheme=https;end"))
        assertFalse(DomainPolicy.isSafeExternalBrowserUrl("file:///android_asset/index.html"))
        assertFalse(DomainPolicy.isSafeExternalBrowserUrl("https://cas.univ-lyon1.fr@evil.example.org/cas"))
        assertFalse(DomainPolicy.isSafeExternalBrowserUrl("https://moodle.example.org:8443/"))
        assertFalse(DomainPolicy.isSafeExternalBrowserUrl("https://localhost/"))
        assertFalse(DomainPolicy.isSafeExternalBrowserUrl("https://192.168.1.1/"))
        assertFalse(DomainPolicy.isSafeExternalBrowserUrl("https://93.184.216.34/"))
        assertFalse(DomainPolicy.isSafeExternalBrowserUrl("https://printer.local/"))
    }

    @Test
    fun mailHtmlStripperRemovesOutlookXmlMetadataAndDecodesFrenchEntities() {
        val outlookHtml = """
            <html><head>
            <!--[if gte mso 9]><xml>
            <o:PixelsPerInch>90</o:PixelsPerInch><w:View>Clean</w:View><w:HyphenationZone>21</w:HyphenationZone>
            <w:SaveIfXMLInvalid>false</w:SaveIfXMLInvalid><w:IgnoreMixedContent>false</w:IgnoreMixedContent>
            <w:AlwaysShowPlaceholderText>false</w:AlwaysShowPlaceholderText>
            <w:LidThemeOther>FR</w:LidThemeOther><w:LidThemeAsian>X-NONE</w:LidThemeAsian>
            <w:LidThemeComplexScript>X-NONE</w:LidThemeComplexScript>
            </xml><![endif]-->
            <style>p { margin: 0; }</style>
            </head><body><p>Bonjour &agrave; tous,</p><p>L&rsquo;examen d&#8217;&eacute;t&eacute; est pr&ecirc;t.</p></body></html>
        """.trimIndent()
        val text = ImapMailClient.stripHtml(outlookHtml)
        assertFalse(text.contains("X-NONE"))
        assertFalse(text.contains("Clean"))
        assertEquals("Bonjour à tous,\nL’examen d’été est prêt.", text)

        val wrappedSig = "<table><tr><td><span>Jean\nDupont</span></td><td>IUT\r\nLyon 1</td></tr></table>"
        assertEquals("Jean Dupont · IUT Lyon 1", ImapMailClient.stripHtml(wrappedSig))
    }
}
