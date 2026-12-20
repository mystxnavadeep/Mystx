package com.mystx.app.model

import android.Manifest
import android.accounts.AccountManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.provider.OpenableColumns
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.content.FileProvider
import com.mystx.app.manager.AndroidKeystoreCipher
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID

enum class VaultItemType {
    TEXT,
    FILE_PDF,
    IMAGE_QR
}

data class VaultItem(
    val id: String,
    val tag: String,
    val label: String,
    val value: String,
    val type: VaultItemType = VaultItemType.TEXT,
    val mimeType: String = "text/plain",
    val isAutoDetected: Boolean = false
)

data class AppShortcutItem(
    val trigger: String,      // Always lowercase with leading "!", e.g. "!ff"
    val packageName: String,
    val appLabel: String
)

data class InstalledAppEntry(
    val packageName: String,
    val appLabel: String
)

/**
 * Local persistent multi-slot Vault + Device Auto-Detectors (Emails & Contacts) + Custom `!` App Shortcuts.
 */
class MystxVaultStore(private val context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val vaultDir = File(context.filesDir, "vault_files").apply { mkdirs() }
    private val cipher by lazy { AndroidKeystoreCipher() }
    @Volatile private var cachedEmails: List<VaultItem>? = null
    @Volatile private var cachedSources: Pair<Boolean, Boolean>? = null
    @Volatile private var cachedEmailsAtMs: Long = 0L
    @Volatile private var cachedAllContacts: List<VaultItem>? = null
    @Volatile private var cachedContactsAtMs: Long = 0L

    // =========================================================================
    // 1. Vault `@` Items (Manual + Auto-Detected Device Emails & Contacts)
    // =========================================================================

    fun getAllItems(): List<VaultItem> = readItems().orEmpty()

    // An unreadable vault must never look like an empty writable vault.
    private fun readItems(): List<VaultItem>? {
        val stored = prefs.getString(KEY_ITEMS, null) ?: return emptyList()
        val raw = if (stored.trimStart().startsWith("[")) {
            // One-time transparent migration from legacy plaintext JSON to AES-256-GCM
            if (cipher.available) {
                try {
                    prefs.edit().putString(KEY_ITEMS, cipher.encrypt(stored)).apply()
                } catch (_: Exception) {
                }
            }
            stored
        } else {
            cipher.decrypt(stored) ?: return null
        }
        return try {
            val arr = JSONArray(raw)
            val list = ArrayList<VaultItem>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id")
                val tag = normalizeTag(obj.optString("tag"))
                val label = obj.optString("label")
                val value = obj.optString("value")
                val typeName = obj.optString("type", VaultItemType.TEXT.name)
                val type = runCatching { VaultItemType.valueOf(typeName) }.getOrDefault(VaultItemType.TEXT)
                val mime = obj.optString("mime", "text/plain")
                if (id.isNotBlank() && tag.length > 1 && value.isNotBlank()) {
                    list.add(VaultItem(id, tag, label.ifBlank { tag }, value, type, mime, false))
                }
            }
            list
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Returns items for a `@tag` (including auto-detected device emails for `@mail`
     * and device contacts for `@phone` with optional search filter).
     */
    fun getItemsForTag(rawTag: String, searchFilter: String = ""): List<VaultItem> {
        val normalized = normalizeTag(rawTag)
        val manual = getAllItems().filter { it.tag.equals(normalized, ignoreCase = true) }

        val combined = when (normalized) {
            "@mail" -> {
                val deviceEmails = getDeviceEmails()
                val seen = manual.map { it.value.lowercase(Locale.ROOT) }.toHashSet()
                manual + deviceEmails.filter { seen.add(it.value.lowercase(Locale.ROOT)) }
            }
            "@phone" -> {
                val contacts = getDeviceContacts(searchFilter)
                val seen = manual.map { it.value.filter { c -> c.isDigit() } }.toHashSet()
                manual + contacts.filter { seen.add(it.value.filter { c -> c.isDigit() }) }
            }
            else -> manual
        }

        if (searchFilter.isBlank() || normalized == "@phone") return combined
        val q = searchFilter.trim().lowercase(Locale.ROOT)
        return combined.filter {
            it.label.lowercase(Locale.ROOT).contains(q) || it.value.lowercase(Locale.ROOT).contains(q)
        }
    }

    fun getAvailableAtTags(): List<String> {
        val custom = getAllItems().map { it.tag }
        val builtIn = listOf("@mail", "@phone", "@upi", "@upiqr", "@resume", "@addr", "@pan", "@date", "@time", "@split")
        return (builtIn + custom).distinct()
    }

    @Synchronized
    fun getDeviceEmails(): List<VaultItem> {
        val now = System.currentTimeMillis()
        val accountsAllowed = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
            .getBoolean(PrefKeys.ACCOUNT_SUGGESTIONS, false)
        val contactsAllowed = hasContactsPermission()
        val sources = accountsAllowed to contactsAllowed
        cachedEmails?.let { if (sources == cachedSources && now - cachedEmailsAtMs < 60_000L) return it }
        val found = LinkedHashSet<String>()
        if (accountsAllowed) try {
            val am = AccountManager.get(context)
            am.accounts.forEach { acc ->
                if (acc.name.contains("@") && acc.name.contains(".")) {
                    found.add(acc.name.trim())
                }
            }
        } catch (_: Exception) {
        }
        // 2. Contacts email addresses (if READ_CONTACTS granted)
        if (contactsAllowed) {
            try {
                context.contentResolver.query(
                    ContactsContract.CommonDataKinds.Email.CONTENT_URI,
                    arrayOf(
                        ContactsContract.CommonDataKinds.Email.ADDRESS,
                        ContactsContract.Contacts.DISPLAY_NAME
                    ),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    var count = 0
                    while (cursor.moveToNext() && count < 15) {
                        val addr = cursor.getString(0)?.trim().orEmpty()
                        if (addr.contains("@")) {
                            found.add(addr)
                            count++
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
        val result = found.mapIndexed { idx, email ->
            VaultItem(
                id = "auto_mail_$idx",
                tag = "@mail",
                label = email.substringBefore("@"),
                value = email,
                type = VaultItemType.TEXT,
                isAutoDetected = true
            )
        }
        cachedEmails = result
        cachedSources = sources
        cachedEmailsAtMs = System.currentTimeMillis()
        return result
    }

    fun hasContactsPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    fun getDeviceContacts(query: String = ""): List<VaultItem> {
        if (!hasContactsPermission()) return emptyList()
        val q = query.trim().lowercase(Locale.ROOT)
        val now = System.currentTimeMillis()
        cachedAllContacts?.let { cached ->
            if (now - cachedContactsAtMs < 60_000L) {
                return if (q.isBlank()) cached
                else cached.filter {
                    it.label.lowercase(Locale.ROOT).contains(q) || it.value.contains(q)
                }
            }
        }
        val results = ArrayList<VaultItem>()
        val seenNumbers = HashSet<String>()
        try {
            val selection = if (q.isNotBlank()) {
                "LOWER(${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME}) LIKE ? OR ${ContactsContract.CommonDataKinds.Phone.NUMBER} LIKE ?"
            } else null
            val args = if (q.isNotBlank()) arrayOf("%$q%", "%$q%") else null

            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER
                ),
                selection,
                args,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
            )?.use { cursor ->
                while (cursor.moveToNext() && results.size < 300) {
                    val name = cursor.getString(0)?.trim().orEmpty()
                    val num = cursor.getString(1)?.trim().orEmpty()
                    val digits = num.filter { it.isDigit() || it == '+' }
                    if (name.isNotBlank() && digits.length >= 7 && seenNumbers.add(digits)) {
                        results.add(
                            VaultItem(
                                id = "contact_$digits",
                                tag = "@phone",
                                label = name,
                                value = digits,
                                type = VaultItemType.TEXT,
                                isAutoDetected = true
                            )
                        )
                    }
                }
            }
        } catch (_: Exception) {
        }
        if (q.isBlank()) {
            cachedAllContacts = results
            cachedContactsAtMs = System.currentTimeMillis()
        }
        return results
    }

    fun getDefaultUpiId(): String? =
        getAllItems().firstOrNull { it.tag == "@upi" && it.type == VaultItemType.TEXT }?.value

    fun addTextItem(rawTag: String, label: String, value: String): VaultItem? {
        val item = VaultItem(
            id = UUID.randomUUID().toString(),
            tag = normalizeTag(rawTag),
            label = label.trim().ifBlank { normalizeTag(rawTag) },
            value = value.trim(),
            type = VaultItemType.TEXT,
            mimeType = "text/plain"
        )
        val list = readItems() ?: return null
        return item.takeIf { saveItems(listOf(item) + list) }
    }

    fun addFileItem(rawTag: String, label: String, sourceUri: Uri, itemType: VaultItemType): VaultItem? {
        return try {
            val current = readItems() ?: return null
            if (!cipher.available) return null
            val resolver = context.contentResolver
            val mime = resolver.getType(sourceUri)
                ?: if (itemType == VaultItemType.FILE_PDF) "application/pdf" else "image/png"
            val originalName = queryDisplayName(sourceUri)
                ?: if (itemType == VaultItemType.FILE_PDF) "resume.pdf" else "upi_qr.png"
            val ext = originalName.substringAfterLast('.', if (itemType == VaultItemType.FILE_PDF) "pdf" else "png")
            val safeFileName = "${UUID.randomUUID()}.$ext"
            val destFile = File(vaultDir, safeFileName)

            try {
                resolver.openInputStream(sourceUri)?.use { input ->
                    destFile.outputStream().use { output -> input.copyTo(output) }
                } ?: return null
            } catch (_: Exception) {
                destFile.delete()
                return null
            }

            val item = VaultItem(
                id = UUID.randomUUID().toString(),
                tag = normalizeTag(rawTag),
                label = label.trim().ifBlank { originalName.substringBeforeLast('.') },
                value = safeFileName,
                type = itemType,
                mimeType = mime
            )
            if (!saveItems(listOf(item) + current)) {
                destFile.delete()
                return null
            }
            item
        } catch (_: Exception) {
            null
        }
    }

    fun deleteItem(id: String): Boolean {
        val current = readItems() ?: return false
        val target = current.firstOrNull { it.id == id } ?: return false
        if (!saveItems(current.filterNot { it.id == id })) return false
        if (target.type == VaultItemType.TEXT) return true
        val file = File(vaultDir, target.value)
        return runCatching { !file.exists() || file.delete() }.getOrDefault(false)
    }

    fun getShareableUri(item: VaultItem): Uri? {
        if (item.type == VaultItemType.TEXT) return null
        val file = File(vaultDir, item.value)
        if (!file.exists()) return null
        return try {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        } catch (_: Exception) {
            null
        }
    }

    // =========================================================================
    // 2. Custom `!` App Shortcuts (User picks any installed app -> assigns !tag)
    // =========================================================================

    fun getAppShortcuts(): List<AppShortcutItem> {
        val raw = prefs.getString(KEY_APP_SHORTCUTS, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = ArrayList<AppShortcutItem>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val trigger = normalizeBang(o.optString("trigger"))
                val pkg = o.optString("pkg")
                val label = o.optString("label")
                if (trigger.length > 1 && pkg.isNotBlank()) {
                    list.add(AppShortcutItem(trigger, pkg, label.ifBlank { pkg }))
                }
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveAppShortcut(rawTrigger: String, packageName: String, appLabel: String) {
        val trigger = normalizeBang(rawTrigger)
        if (trigger.length <= 1) return
        val list = getAppShortcuts().filterNot {
            it.trigger.equals(trigger, ignoreCase = true) || it.packageName == packageName
        }.toMutableList()
        list.add(0, AppShortcutItem(trigger, packageName, appLabel))
        saveShortcutsList(list)
    }

    fun deleteAppShortcut(trigger: String) {
        val norm = normalizeBang(trigger)
        saveShortcutsList(getAppShortcuts().filterNot { it.trigger.equals(norm, ignoreCase = true) })
    }

    /**
     * Fast non-blocking getter for AccessibilityService (Android 10 safe — zero main-thread Binder IPC!).
     */
    fun getCachedInstalledApps(): List<InstalledAppEntry> = cachedApps

    /**
     * Call on Dispatchers.IO (onServiceConnected / VaultScreen) to warm/refresh the installed apps list.
     */
    fun refreshInstalledAppsCache(force: Boolean = false): List<InstalledAppEntry> {
        val now = System.currentTimeMillis()
        if (!force && cachedApps.isNotEmpty() && now - lastAppsCacheAt < 5 * 60_000L) {
            return cachedApps
        }
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val fresh = try {
            pm.queryIntentActivities(intent, 0)
                .mapNotNull { ri ->
                    val pkg = ri.activityInfo?.packageName ?: return@mapNotNull null
                    if (pkg == context.packageName) return@mapNotNull null
                    val label = try {
                        ri.loadLabel(pm)?.toString()?.trim().orEmpty().ifBlank { pkg }
                    } catch (_: Exception) {
                        pkg
                    }
                    InstalledAppEntry(pkg, label)
                }
                .distinctBy { it.packageName }
                .sortedBy { it.appLabel.lowercase(Locale.ROOT) }
        } catch (_: Exception) {
            cachedApps
        }
        cachedApps = fresh
        lastAppsCacheAt = now
        return fresh
    }

    fun getInstalledLaunchableApps(): List<InstalledAppEntry> = refreshInstalledAppsCache(force = false)

    private fun saveShortcutsList(items: List<AppShortcutItem>) {
        val arr = JSONArray()
        items.forEach { s ->
            arr.put(
                JSONObject().apply {
                    put("trigger", s.trigger)
                    put("pkg", s.packageName)
                    put("label", s.appLabel)
                }
            )
        }
        prefs.edit().putString(KEY_APP_SHORTCUTS, arr.toString()).apply()
    }

    private fun queryDisplayName(uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun saveItems(items: List<VaultItem>): Boolean {
        val arr = JSONArray()
        items.forEach { item ->
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("tag", item.tag)
                    put("label", item.label)
                    put("value", item.value)
                    put("type", item.type.name)
                    put("mime", item.mimeType)
                }
            )
        }
        val encrypted = runCatching { cipher.encrypt(arr.toString()) }.getOrNull() ?: return false
        prefs.edit { putString(KEY_ITEMS, encrypted) }
        return true
    }

    companion object {
        private const val PREFS_NAME = "mystx_vault_store"
        @Volatile
        private var cachedApps: List<InstalledAppEntry> = emptyList()
        @Volatile
        private var lastAppsCacheAt: Long = 0L
        private const val KEY_ITEMS = "vault_items_json"
        private const val KEY_APP_SHORTCUTS = "app_shortcuts_json"

        val PRESET_TAGS = listOf("@mail", "@phone", "@upi", "@upiqr", "@resume", "@addr", "@pan")

        fun normalizeTag(raw: String): String {
            val clean = raw.trim().lowercase(Locale.ROOT).replace(Regex("[^a-z0-9_@]"), "")
            return if (clean.startsWith("@")) clean else "@$clean"
        }

        fun normalizeBang(raw: String): String {
            val clean = raw.trim().lowercase(Locale.ROOT).replace(Regex("[^a-z0-9_!]"), "")
            return if (clean.startsWith("!")) clean else "!$clean"
        }
    }
}
