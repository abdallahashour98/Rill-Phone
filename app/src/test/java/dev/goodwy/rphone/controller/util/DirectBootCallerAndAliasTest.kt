package dev.goodwy.rphone.controller.util

import dev.goodwy.rphone.controller.util.alias.CallerAlias
import dev.goodwy.rphone.controller.util.alias.CallerAliasManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectBootCallerAndAliasTest {

    @Test
    fun `DirectBootCallerCache matches exact, international prefix, and Arabic-Indic digits`() {
        val entries = listOf(
            DirectBootCallerCache.IndexEntry(
                digits = DirectBootCallerCache.cleanDigits("01012345678"),
                last9 = DirectBootCallerCache.tailDigits(DirectBootCallerCache.cleanDigits("01012345678"), 9),
                last7 = DirectBootCallerCache.tailDigits(DirectBootCallerCache.cleanDigits("01012345678"), 7),
                contactId = "42",
                displayName = "Ahmed",
                isPrivate = false
            )
        )
        val (exact, l9, l7) = DirectBootCallerCache.buildIndexes(entries)

        val byLocal = DirectBootCallerCache.matchCaller("01012345678", exact, l9, l7)
        val byIntl = DirectBootCallerCache.matchCaller("+20 101 234 5678", exact, l9, l7)
        val byArabicDigits = DirectBootCallerCache.matchCaller("٠١٠١٢٣٤٥٦٧٨", exact, l9, l7)

        assertEquals("Ahmed", byLocal?.displayName)
        assertEquals("Ahmed", byIntl?.displayName)
        assertEquals("Ahmed", byArabicDigits?.displayName)
        assertNull(DirectBootCallerCache.matchCaller("12345", exact, l9, l7))
    }

    @Test
    fun `DirectBootCallerCache prefers private contact entry on collision`() {
        val entries = listOf(
            DirectBootCallerCache.IndexEntry(
                digits = "01099887766",
                last9 = "099887766",
                last7 = "9887766",
                contactId = "10",
                displayName = "Public Name",
                isPrivate = false
            ),
            DirectBootCallerCache.IndexEntry(
                digits = "01099887766",
                last9 = "099887766",
                last7 = "9887766",
                contactId = "p5",
                displayName = "Private Name",
                isPrivate = true
            )
        )
        val (exact, l9, l7) = DirectBootCallerCache.buildIndexes(entries)

        val matched = DirectBootCallerCache.matchCaller("+201099887766", exact, l9, l7)
        assertNotNull(matched)
        assertEquals("Private Name", matched?.displayName)
        assertEquals("p5", matched?.contactId)
        assertTrue(matched?.isPrivate == true)
    }

    @Test
    fun `CallerAlias matches incoming ASCII number when saved with Arabic-Indic digits`() {
        val alias = CallerAlias(
            rawNumber = "٠١٠١٢٣٤٥٦٧٨",
            cleanNumber = "٠١٠١٢٣٤٥٦٧٨",
            last7Digits = "٢٣٤٥٦٧٨",
            aliasName = "رقم خاص",
            hideNumber = true,
            isEnabled = true
        )

        val matched = CallerAliasManager.matchAlias("+201012345678", listOf(alias), featureEnabled = true)
        assertNotNull(matched)
        assertEquals("رقم خاص", matched?.aliasName)
        assertTrue(matched?.hideNumber == true)

        assertNull(CallerAliasManager.matchAlias("+201012345678", listOf(alias), featureEnabled = false))
    }

    @Test
    fun `CallerAlias cleanPhoneNumber normalizes Arabic-Indic and Persian digits`() {
        assertEquals("0123456789", CallerAlias.cleanPhoneNumber("٠١٢٣٤٥٦٧٨٩"))
        assertEquals("0123456789", CallerAlias.cleanPhoneNumber("+۰۱۲-۳۴۵ ۶۷۸۹"))
    }
}
