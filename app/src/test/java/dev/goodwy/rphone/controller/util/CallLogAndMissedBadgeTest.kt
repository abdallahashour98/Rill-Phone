package dev.goodwy.rphone.controller.util

import android.provider.CallLog
import dev.goodwy.rphone.modal.data.CallLogEntry
import dev.goodwy.rphone.modal.data.CallLogFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallLogAndMissedBadgeTest {

    @Test
    fun `missed filter includes entries whose primary or grouped types contain MISSED_TYPE`() {
        val pureMissed = CallLogEntry(
            id = 1L,
            number = "+201001112233",
            name = "Alice",
            type = CallLog.Calls.MISSED_TYPE,
            date = 1000L,
            duration = 0L,
            photoUri = null,
            contactId = "1",
            types = listOf(CallLog.Calls.MISSED_TYPE),
            ids = listOf(1L)
        )
        val groupedWithMissed = CallLogEntry(
            id = 2L,
            number = "+201004445566",
            name = "Bob",
            type = CallLog.Calls.OUTGOING_TYPE,
            date = 2000L,
            duration = 30L,
            photoUri = null,
            contactId = "2",
            types = listOf(CallLog.Calls.OUTGOING_TYPE, CallLog.Calls.MISSED_TYPE),
            ids = listOf(2L, 3L)
        )
        val pureOutgoing = CallLogEntry(
            id = 4L,
            number = "+201007778899",
            name = "Charlie",
            type = CallLog.Calls.OUTGOING_TYPE,
            date = 3000L,
            duration = 45L,
            photoUri = null,
            contactId = "3",
            types = listOf(CallLog.Calls.OUTGOING_TYPE),
            ids = listOf(4L)
        )

        val filtered = CallLogFilter.filter(
            listOf(pureMissed, groupedWithMissed, pureOutgoing),
            CallLogFilter.Missed
        ).flatten()

        assertEquals(listOf(pureMissed, groupedWithMissed), filtered)
    }

    @Test
    fun `missed notification deduplication tracks recent numbers`() {
        val number = "+201099887766"
        assertFalse(MissedCallBadgeManager.wasRecentlyNotified(number))

        MissedCallBadgeManager.markRecentlyNotified(number)
        assertTrue(MissedCallBadgeManager.wasRecentlyNotified("  $number  "))
    }
}
