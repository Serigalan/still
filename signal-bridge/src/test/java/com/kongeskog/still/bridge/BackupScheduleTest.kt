package com.kongeskog.still.bridge

import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupScheduleTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private fun at(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()
    private fun next(every: BackupEvery, last: String, failed: String? = null) =
        nextBackup(every, at(last), failed?.let(::at), zone)?.let { LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(it), zone).toString() }

    @Test
    fun aBackupIsWrittenTheNightItIsDue() {
        // Written at night, the next one comes at the same time of night.
        assertEquals("2026-12-23T02:30", next(BackupEvery.Daily, "2026-12-22T03:30"))
        assertEquals("2026-12-29T02:30", next(BackupEvery.Weekly, "2026-12-22T03:30"))
        // In the evening, the night after the day has passed.
        assertEquals("2026-12-24T02:00", next(BackupEvery.Daily, "2026-12-22T22:00"))
        // By hand at noon the night would be too late: six hours over the day at most.
        assertEquals("2026-12-23T18:00", next(BackupEvery.Daily, "2026-12-22T12:00"))
        assertEquals("2026-12-23T02:00", next(BackupEvery.Daily, "2026-12-22T01:30"))
    }

    @Test
    fun afterAFailureItIsTriedAgainSixHoursLater() {
        assertEquals("2026-12-23T09:00", next(BackupEvery.Daily, "2026-12-22T03:30", failed = "2026-12-23T03:00"))
        // A failure long ago does not hold the next one back.
        assertEquals("2026-12-29T02:30", next(BackupEvery.Weekly, "2026-12-22T03:30", failed = "2026-12-22T01:00"))
    }

    @Test
    fun theFirstOneIsDueAtOnceAndNoneWithoutASchedule() {
        assertTrue(nextBackup(BackupEvery.Daily, 0, null, zone)!! < at("2026-12-22T12:00"))
        assertNull(nextBackup(BackupEvery.Off, 0, null, zone))
    }
}
