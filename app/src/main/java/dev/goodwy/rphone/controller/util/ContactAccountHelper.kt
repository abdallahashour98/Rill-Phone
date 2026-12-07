package dev.goodwy.rphone.controller.util

import dev.goodwy.rphone.device_only
import dev.goodwy.rphone.private_only

/**
 * Policy helpers for determining whether a contact account type supports
 * writing RawContacts into Android's ContactsProvider without being dropped
 * by read-only sync adapters (WhatsApp, Telegram, etc.) or synthetic SIM entries.
 */
object ContactAccountHelper {
    private val readOnlyAccountTypePrefixes = listOf(
        "com.whatsapp",
        "org.telegram",
        "org.thunderdog.challegram",
        "com.viber",
        "com.facebook",
        "com.snapchat",
        "com.discord",
        "com.imo",
        "com.skype",
        "com.truecaller",
        "jp.naver.line",
        "com.tencent.mm",
        "org.thoughtcrime.securesms",
        "ch.threema",
        "com.wire",
        "com.kakao.talk",
        "com.google.android.apps.tachyon",
        "com.google.android.apps.meetings",
        "us.zoom",
        "com.microsoft.teams"
    )

    private val knownWritableAccountTypes = setOf(
        "com.google",
        "com.android.localphone",
        "vnd.sec.contact.phone",
        "com.xiaomi",
        "com.miui.account",
        "com.osp.app.signin",
        "com.huawei.hwid",
        "com.oppo.account",
        "com.oneplus.account",
        "com.android.exchange",
        "com.google.android.gm.exchange"
    )

    fun isReadOnlyMessagingAccountType(accountType: String?): Boolean {
        if (accountType.isNullOrBlank()) return false
        val lower = accountType.lowercase()
        return readOnlyAccountTypePrefixes.any { lower == it || lower.startsWith("$it.") }
    }

    fun isSyntheticSimAccountType(accountType: String?): Boolean {
        if (accountType.isNullOrBlank()) return false
        val lower = accountType.lowercase()
        return lower == "sim" || lower.startsWith("sim_")
    }

    fun isWritableContactAccountType(
        accountType: String?,
        writableSyncAdapterTypes: Set<String>? = null
    ): Boolean {
        if (accountType.isNullOrBlank()) return false
        if (accountType == device_only || accountType == private_only) return false
        if (isSyntheticSimAccountType(accountType)) return false
        if (isReadOnlyMessagingAccountType(accountType)) return false

        if (writableSyncAdapterTypes != null) {
            return writableSyncAdapterTypes.contains(accountType) ||
                knownWritableAccountTypes.contains(accountType)
        }
        return true
    }

    fun normalizeStorageAccount(
        accountName: String?,
        accountType: String?,
        writableSyncAdapterTypes: Set<String>? = null
    ): Pair<String?, String?> {
        if (accountName.isNullOrBlank() || accountType.isNullOrBlank()) return null to null
        if (accountName == device_only || accountType == device_only) return null to null
        if (accountName == private_only || accountType == private_only) return null to null
        if (!isWritableContactAccountType(accountType, writableSyncAdapterTypes)) return null to null
        return accountName to accountType
    }
}
