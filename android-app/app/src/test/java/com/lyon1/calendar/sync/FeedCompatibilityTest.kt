package com.lyon1.calendar.sync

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
}
