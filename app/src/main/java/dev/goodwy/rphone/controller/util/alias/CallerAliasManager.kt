package dev.goodwy.rphone.controller.util.alias

import android.content.Context
import android.content.SharedPreferences
import dev.goodwy.rphone.controller.util.PreferenceManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.koin.core.context.GlobalContext

object CallerAliasManager {
    private const val KEY_CALLER_ALIASES = "caller_id_aliases_json"
    private const val KEY_FEATURE_ENABLED = "caller_id_aliases_enabled"
    private const val DE_PREFS_NAME = "rill_caller_aliases_de"

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val initLock = Any()

    private val _aliases = MutableStateFlow<List<CallerAlias>>(emptyList())
    val aliases: StateFlow<List<CallerAlias>> = _aliases.asStateFlow()

    private val _isFeatureEnabled = MutableStateFlow(true)
    val isFeatureEnabled: StateFlow<Boolean> = _isFeatureEnabled.asStateFlow()

    @Volatile
    private var isInitialized = false

    private fun getDePrefs(context: Context): SharedPreferences? {
        return try {
            val appContext = context.applicationContext ?: context
            val deviceContext = appContext.createDeviceProtectedStorageContext() ?: appContext
            deviceContext.getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
        } catch (_: Exception) {
            null
        }
    }

    private fun getPreferenceManager(context: Context): PreferenceManager? {
        return try {
            val appContext = context.applicationContext ?: context
            GlobalContext.getOrNull()?.getOrNull<PreferenceManager>() ?: PreferenceManager(appContext)
        } catch (_: Exception) {
            null
        }
    }

    fun init(context: Context) {
        if (isInitialized) return
        synchronized(initLock) {
            if (isInitialized) return
            val loaded = loadInternal(context)
            if (loaded) {
                isInitialized = true
            }
        }
    }

    fun ensureInitialized(context: Context) {
        if (!isInitialized) {
            init(context)
        }
    }

    fun reload(context: Context) {
        synchronized(initLock) {
            if (loadInternal(context)) {
                isInitialized = true
            }
        }
    }

    private fun loadInternal(context: Context): Boolean {
        val dePrefs = getDePrefs(context)
        val hasDeEnabled = dePrefs?.contains(KEY_FEATURE_ENABLED) == true
        val hasDeAliases = dePrefs?.contains(KEY_CALLER_ALIASES) == true

        var loadedAny = false

        // Prefer DE SharedPreferences (synchronous, always readable in Direct Boot)
        if (hasDeEnabled) {
            _isFeatureEnabled.value = dePrefs!!.getBoolean(KEY_FEATURE_ENABLED, true)
            loadedAny = true
        }
        if (hasDeAliases) {
            val jsonStr = dePrefs!!.getString(KEY_CALLER_ALIASES, "[]") ?: "[]"
            _aliases.value = parseAliasesJson(jsonStr)
            loadedAny = true
        }

        // Fall back to DataStore PreferenceManager when migrating or DE mirror is empty
        if (!hasDeEnabled || !hasDeAliases) {
            val prefs = getPreferenceManager(context)
            if (prefs != null) {
                val editor = dePrefs?.edit()
                if (!hasDeEnabled) {
                    val enabled = prefs.getBoolean(KEY_FEATURE_ENABLED, true)
                    _isFeatureEnabled.value = enabled
                    editor?.putBoolean(KEY_FEATURE_ENABLED, enabled)
                }
                if (!hasDeAliases) {
                    val jsonStr = prefs.getString(KEY_CALLER_ALIASES, "[]") ?: "[]"
                    _aliases.value = parseAliasesJson(jsonStr)
                    editor?.putString(KEY_CALLER_ALIASES, jsonStr)
                }
                editor?.apply()
                loadedAny = true
            }
        }

        return loadedAny
    }

    private fun parseAliasesJson(jsonStr: String): List<CallerAlias> {
        return try {
            val arr = JSONArray(jsonStr)
            val list = mutableListOf<CallerAlias>()
            for (i in 0 until arr.length()) {
                CallerAlias.fromJson(arr.getString(i))?.let { list.add(it) }
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveAliases(context: Context, list: List<CallerAlias>) {
        val appContext = context.applicationContext ?: context
        _aliases.value = list
        isInitialized = true
        val jsonStr = try {
            val arr = JSONArray()
            for (alias in list) {
                arr.put(alias.toJson())
            }
            arr.toString()
        } catch (_: Exception) {
            return
        }
        // Mirror synchronously to DE SharedPreferences for immediate Direct Boot durability
        getDePrefs(appContext)?.edit()?.putString(KEY_CALLER_ALIASES, jsonStr)?.apply()
        scope.launch {
            try {
                getPreferenceManager(appContext)?.setString(KEY_CALLER_ALIASES, jsonStr)
            } catch (_: Exception) {}
        }
    }

    fun setFeatureEnabled(context: Context, enabled: Boolean) {
        val appContext = context.applicationContext ?: context
        _isFeatureEnabled.value = enabled
        isInitialized = true
        getDePrefs(appContext)?.edit()?.putBoolean(KEY_FEATURE_ENABLED, enabled)?.apply()
        scope.launch {
            try {
                getPreferenceManager(appContext)?.setBoolean(KEY_FEATURE_ENABLED, enabled)
            } catch (_: Exception) {}
        }
    }

    fun addOrUpdateAlias(context: Context, alias: CallerAlias) {
        val current = _aliases.value.toMutableList()
        val index = current.indexOfFirst { it.id == alias.id }
        if (index >= 0) {
            current[index] = alias
        } else {
            // Also check if an entry with same clean number exists to avoid duplicates
            val normalizedClean = CallerAlias.cleanPhoneNumber(alias.rawNumber)
            val existingNumIndex = current.indexOfFirst {
                CallerAlias.cleanPhoneNumber(it.rawNumber.ifBlank { it.cleanNumber }) == normalizedClean
            }
            if (existingNumIndex >= 0) {
                current[existingNumIndex] = alias
            } else {
                current.add(0, alias)
            }
        }
        saveAliases(context, current)
    }

    fun deleteAlias(context: Context, id: String) {
        val current = _aliases.value.filterNot { it.id == id }
        saveAliases(context, current)
    }

    fun toggleAliasEnabled(context: Context, id: String, enabled: Boolean) {
        val current = _aliases.value.map {
            if (it.id == id) it.copy(isEnabled = enabled) else it
        }
        saveAliases(context, current)
    }

    internal fun matchAlias(rawNumber: String, aliases: List<CallerAlias>, featureEnabled: Boolean): CallerAlias? {
        if (!featureEnabled) return null
        val clean = CallerAlias.cleanPhoneNumber(rawNumber)
        if (clean.isBlank()) return null
        val last7 = CallerAlias.extractLast7(clean)

        return aliases.firstOrNull { alias ->
            if (!alias.isEnabled) return@firstOrNull false
            val aliasClean = CallerAlias.cleanPhoneNumber(alias.rawNumber.ifBlank { alias.cleanNumber })
            val aliasLast7 = CallerAlias.extractLast7(aliasClean)
            aliasClean == clean || (last7.length >= 7 && aliasLast7 == last7)
        }
    }

    /**
     * Resolves an alias for an incoming or outgoing number.
     * Matches exact clean phone number or last 7 digits for international format resilience.
     */
    fun getAliasForNumber(rawNumber: String): CallerAlias? {
        return matchAlias(rawNumber, _aliases.value, _isFeatureEnabled.value)
    }

    /**
     * Resolves an alias for a Contact by checking all its phone numbers and phone details.
     */
    fun getAliasForContact(contact: dev.goodwy.rphone.modal.data.Contact): CallerAlias? {
        if (!_isFeatureEnabled.value) return null
        for (num in contact.phoneNumbers) {
            val alias = getAliasForNumber(num)
            if (alias != null) return alias
        }
        for (detail in contact.phoneDetails) {
            val alias = getAliasForNumber(detail.number)
            if (alias != null) return alias
        }
        return null
    }
}

