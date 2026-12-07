package dev.goodwy.rphone.controller.util

import dev.goodwy.rphone.device_only
import dev.goodwy.rphone.private_only
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactAccountHelperTest {

    @Test
    fun `rejects read-only messaging and synthetic SIM account types`() {
        val syncTypes = setOf("com.google", "com.whatsapp", "org.telegram.messenger")

        assertFalse(ContactAccountHelper.isWritableContactAccountType("com.whatsapp", syncTypes))
        assertFalse(ContactAccountHelper.isWritableContactAccountType("com.whatsapp.w4b", syncTypes))
        assertFalse(ContactAccountHelper.isWritableContactAccountType("org.telegram.messenger", syncTypes))
        assertFalse(ContactAccountHelper.isWritableContactAccountType("com.viber.voip", syncTypes))
        assertFalse(ContactAccountHelper.isWritableContactAccountType("SIM", syncTypes))
        assertFalse(ContactAccountHelper.isWritableContactAccountType("SIM_1", syncTypes))
        assertFalse(ContactAccountHelper.isWritableContactAccountType(device_only, syncTypes))
        assertFalse(ContactAccountHelper.isWritableContactAccountType(private_only, syncTypes))
        assertFalse(ContactAccountHelper.isWritableContactAccountType(null, syncTypes))
    }

    @Test
    fun `allows Google and OEM writable contact account types`() {
        val syncTypes = setOf("com.google", "com.custom.sync")

        assertTrue(ContactAccountHelper.isWritableContactAccountType("com.google", syncTypes))
        assertTrue(ContactAccountHelper.isWritableContactAccountType("com.custom.sync", syncTypes))
        assertTrue(ContactAccountHelper.isWritableContactAccountType("com.xiaomi", syncTypes))
    }

    @Test
    fun `normalizes local, private, and invalid accounts to null local storage`() {
        val syncTypes = setOf("com.google")

        val (localName, localType) = ContactAccountHelper.normalizeStorageAccount(device_only, device_only, syncTypes)
        assertNull(localName)
        assertNull(localType)

        val (privName, privType) = ContactAccountHelper.normalizeStorageAccount(private_only, private_only, syncTypes)
        assertNull(privName)
        assertNull(privType)

        val (waName, waType) = ContactAccountHelper.normalizeStorageAccount("WhatsApp", "com.whatsapp", syncTypes)
        assertNull(waName)
        assertNull(waType)

        val (simName, simType) = ContactAccountHelper.normalizeStorageAccount("SIM 1", "SIM_1", syncTypes)
        assertNull(simName)
        assertNull(simType)

        val (gName, gType) = ContactAccountHelper.normalizeStorageAccount("user@gmail.com", "com.google", syncTypes)
        assertEquals("user@gmail.com", gName)
        assertEquals("com.google", gType)
    }
}
