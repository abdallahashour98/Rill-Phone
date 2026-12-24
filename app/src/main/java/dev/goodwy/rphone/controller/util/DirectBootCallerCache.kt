package dev.goodwy.rphone.controller.util

import android.content.Context
import android.os.UserManager
import dev.goodwy.rphone.modal.data.Contact
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Lightweight caller-ID lookup index stored in Device-Protected (DE) storage
 * so incoming/outgoing calls can still display contact names and private-contact
 * flags before the user unlocks the phone for the first time after a reboot
 * (Android Direct Boot / BFU), when ContactsContract and Credential-Encrypted
 * Room databases are inaccessible.
 *
 * Only minimal caller-ID metadata is stored (normalized digits, display name,
 * contact ID, and isPrivate flag) — never notes, emails, or addresses.
 */
object DirectBootCallerCache {
    private const val CACHE_FILE_NAME = "direct_boot_callers.json"

    data class CachedCaller(
        val contactId: String,
        val displayName: String,
        val isPrivate: Boolean
    )

    internal data class IndexEntry(
        val digits: String,
        val last9: String,
        val last7: String,
        val contactId: String,
        val displayName: String,
        val isPrivate: Boolean
    )

    private val ioScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val lock = Any()

    @Volatile
    private var loaded = false

    @Volatile
    private var exactIndex: Map<String, CachedCaller> = emptyMap()

    @Volatile
    private var last9Index: Map<String, CachedCaller> = emptyMap()

    @Volatile
    private var last7Index: Map<String, CachedCaller> = emptyMap()

    @Volatile
    private var persistedEntries: MutableMap<String, IndexEntry> = LinkedHashMap()

    fun isUserUnlocked(context: Context): Boolean {
        return try {
            context.getSystemService(UserManager::class.java)?.isUserUnlocked ?: true
        } catch (_: Exception) {
            true
        }
    }

    internal fun cleanDigits(raw: String): String =
        raw.normalizeDigits().filter { it.isDigit() }

    internal fun tailDigits(digits: String, maxLen: Int): String =
        if (digits.length >= maxLen) digits.takeLast(maxLen) else ""

    internal fun buildIndexes(
        entries: Collection<IndexEntry>
    ): Triple<Map<String, CachedCaller>, Map<String, CachedCaller>, Map<String, CachedCaller>> {
        val exact = HashMap<String, CachedCaller>(entries.size * 2)
        val l9 = HashMap<String, CachedCaller>(entries.size)
        val l7 = HashMap<String, CachedCaller>(entries.size)

        for (entry in entries) {
            if (entry.digits.isBlank() || entry.displayName.isBlank()) continue
            val caller = CachedCaller(
                contactId = entry.contactId,
                displayName = entry.displayName,
                isPrivate = entry.isPrivate
            )
            // Keep private contacts ahead of non-private collisions on the same number
            val existingExact = exact[entry.digits]
            if (existingExact == null || (entry.isPrivate && !existingExact.isPrivate)) {
                exact[entry.digits] = caller
            }
            if (entry.last9.length == 9) {
                val existing9 = l9[entry.last9]
                if (existing9 == null || (entry.isPrivate && !existing9.isPrivate)) {
                    l9[entry.last9] = caller
                }
            }
            if (entry.last7.length == 7) {
                val existing7 = l7[entry.last7]
                if (existing7 == null || (entry.isPrivate && !existing7.isPrivate)) {
                    l7[entry.last7] = caller
                }
            }
        }
        return Triple(exact, l9, l7)
    }

    internal fun matchCaller(
        rawNumber: String,
        exact: Map<String, CachedCaller>,
        last9: Map<String, CachedCaller>,
        last7: Map<String, CachedCaller>
    ): CachedCaller? {
        val digits = cleanDigits(rawNumber)
        if (digits.isBlank()) return null
        exact[digits]?.let { return it }
        if (digits.length >= 9) {
            last9[digits.takeLast(9)]?.let { return it }
        }
        if (digits.length >= 7) {
            last7[digits.takeLast(7)]?.let { return it }
        }
        return null
    }

    private fun resolveCacheFile(context: Context): File? {
        return try {
            val appContext = context.applicationContext ?: context
            val deviceContext = appContext.createDeviceProtectedStorageContext() ?: return null
            File(deviceContext.filesDir, CACHE_FILE_NAME)
        } catch (_: Exception) {
            null
        }
    }

    private fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(lock) {
            if (loaded) return
            loaded = true
            val file = resolveCacheFile(context) ?: return
            if (!file.exists()) return
            try {
                val content = file.readText(Charsets.UTF_8)
                val parsed = parseJson(content)
                persistedEntries = LinkedHashMap<String, IndexEntry>().apply {
                    for (entry in parsed) {
                        put(entry.digits, entry)
                    }
                }
                val (exact, l9, l7) = buildIndexes(persistedEntries.values)
                exactIndex = exact
                last9Index = l9
                last7Index = l7
            } catch (_: Exception) {
                // Leave indexes empty rather than crashing during Direct Boot
            }
        }
    }

    fun lookup(context: Context, rawNumber: String): CachedCaller? {
        if (rawNumber.isBlank()) return null
        ensureLoaded(context)
        return matchCaller(rawNumber, exactIndex, last9Index, last7Index)
    }

    fun lookupAsContact(context: Context, rawNumber: String): Contact? {
        val cached = lookup(context, rawNumber) ?: return null
        return Contact(
            id = cached.contactId,
            givenName = cached.displayName,
            phoneNumbers = listOf(rawNumber),
            isPrivate = cached.isPrivate
        )
    }

    /**
     * Replaces the DE-storage cache with the provided full contact snapshot.
     * Should only be called while the user is unlocked and the list is non-empty.
     */
    fun syncFromContacts(
        context: Context,
        contacts: List<Contact>,
        extraPrivateContacts: List<Contact> = emptyList()
    ) {
        if (contacts.isEmpty() && extraPrivateContacts.isEmpty()) return
        val appContext = context.applicationContext ?: context
        if (!isUserUnlocked(appContext)) return

        ioScope.launch {
            try {
                val nextEntries = LinkedHashMap<String, IndexEntry>()
                // Add system/regular contacts first, then private contacts so private flags win
                for (contact in contacts) {
                    if (!contact.isPrivate) addContactToMap(nextEntries, contact)
                }
                for (contact in contacts) {
                    if (contact.isPrivate) addContactToMap(nextEntries, contact)
                }
                for (contact in extraPrivateContacts) {
                    addContactToMap(nextEntries, contact)
                }

                synchronized(lock) {
                    persistedEntries = nextEntries
                    val (exact, l9, l7) = buildIndexes(nextEntries.values)
                    exactIndex = exact
                    last9Index = l9
                    last7Index = l7
                    loaded = true
                }
                writeToDisk(appContext, nextEntries.values)
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Updates or inserts a single contact into the DE-storage cache so newly saved
     * or looked-up contacts are immediately available across reboots.
     */
    fun upsertContact(context: Context, contact: Contact) {
        val appContext = context.applicationContext ?: context
        if (!isUserUnlocked(appContext)) return
        val name = contact.displayName.trim()
        if (name.isBlank() || contact.phoneNumbers.isEmpty()) return

        ioScope.launch {
            try {
                ensureLoaded(appContext)
                val changed: Boolean
                val snapshot: List<IndexEntry>
                synchronized(lock) {
                    val temp = LinkedHashMap(persistedEntries)
                    val before = temp.toMap()
                    addContactToMap(temp, contact)
                    changed = temp != before
                    if (changed) {
                        persistedEntries = temp
                        val (exact, l9, l7) = buildIndexes(temp.values)
                        exactIndex = exact
                        last9Index = l9
                        last7Index = l7
                    }
                    snapshot = temp.values.toList()
                }
                if (changed) {
                    writeToDisk(appContext, snapshot)
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun addContactToMap(map: MutableMap<String, IndexEntry>, contact: Contact) {
        val hasRealName = contact.givenName.isNotBlank() ||
            contact.familyName.isNotBlank() ||
            contact.nickname.isNotBlank() ||
            contact.company.isNotBlank()
        if (!hasRealName) return
        val name = contact.displayName.trim()
        if (name.isBlank()) return

        for (rawNum in contact.phoneNumbers) {
            val digits = cleanDigits(rawNum)
            if (digits.isBlank()) continue
            val existing = map[digits]
            if (existing != null && existing.isPrivate && !contact.isPrivate) continue
            map[digits] = IndexEntry(
                digits = digits,
                last9 = tailDigits(digits, 9),
                last7 = tailDigits(digits, 7),
                contactId = contact.id,
                displayName = name,
                isPrivate = contact.isPrivate
            )
        }
    }

    private fun parseJson(content: String): List<IndexEntry> {
        val arr = JSONArray(content)
        val result = ArrayList<IndexEntry>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val digits = obj.optString("d", "")
            val name = obj.optString("n", "")
            if (digits.isBlank() || name.isBlank()) continue
            result.add(
                IndexEntry(
                    digits = digits,
                    last9 = tailDigits(digits, 9),
                    last7 = tailDigits(digits, 7),
                    contactId = obj.optString("id", ""),
                    displayName = name,
                    isPrivate = obj.optBoolean("p", false)
                )
            )
        }
        return result
    }

    private fun writeToDisk(context: Context, entries: Collection<IndexEntry>) {
        val target = resolveCacheFile(context) ?: return
        val parent = target.parentFile ?: return
        if (!parent.exists()) parent.mkdirs()

        val arr = JSONArray()
        for (entry in entries) {
            val obj = JSONObject()
            obj.put("d", entry.digits)
            obj.put("n", entry.displayName)
            obj.put("id", entry.contactId)
            if (entry.isPrivate) obj.put("p", true)
            arr.put(obj)
        }

        val tmpFile = File(parent, "$CACHE_FILE_NAME.tmp")
        tmpFile.writeText(arr.toString(), Charsets.UTF_8)
        if (!tmpFile.renameTo(target)) {
            target.writeText(arr.toString(), Charsets.UTF_8)
            tmpFile.delete()
        }
    }
}
