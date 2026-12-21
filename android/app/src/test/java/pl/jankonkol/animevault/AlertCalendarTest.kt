package pl.jankonkol.animevault

import java.time.*
import org.junit.Assert.*
import org.junit.Test
import pl.jankonkol.animevault.data.*
import pl.jankonkol.animevault.ui.calendarDays

class AlertCalendarTest {
    @Test fun clockChangesAndLocalMidnight() {
        fun local(utc: String, zone: String, day: String): String {
            val date = LocalDate.parse(day)
            val item = AiringEntry("a","A",1,Instant.parse(utc).epochSecond)
            val bundle = HubBundlePayload(airingSchedule = listOf(item))
            return calendarDays(bundle,date,ZoneId.of(zone)).getValue(date).single().time
        }
        assertEquals("03:00",local("2026-03-29T01:00:00Z","Europe/Warsaw","2026-03-29"))
        assertEquals("02:00",local("2026-10-25T01:00:00Z","Europe/Warsaw","2026-10-25"))
        assertEquals("20:00",local("2026-03-29T00:00:00Z","America/New_York","2026-03-28"))
    }

    @Test fun duplicateSeasonsAndRescheduledEpisodes() {
        val season = RelatedSeason("B", malId=42)
        val row = LibraryEntry("a","A",relatedSeasons=listOf(season,season))
        val event = AiringEntry("a","A",2,1234)
        val bundle = HubBundlePayload(libraryEntries=listOf(row), airingSchedule=listOf(event,event))
        for (type in Alert.entries) {
            assertEquals(1,type.count(HubBundlePayload(),bundle))
            assertEquals(0,type.count(bundle,bundle))
            assertEquals(0,type.count(bundle,HubBundlePayload()))
        }
        assertEquals(1,Alert.SCHEDULE.count(bundle,bundle.copy(airingSchedule=listOf(event.copy(airsAt=2345)))))
    }
}
