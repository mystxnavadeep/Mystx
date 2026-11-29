package com.mystx.app.model

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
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
    val tag: String,       // Always lowercase with leading "@", e.g. "@mail", "@resume", "@upiqr", "@pan"
    val label: String,     // e.g. "Personal Email", "1-Page Tech Resume", "FamPay QR"
    val value: String,     // Text value OR internal relative filename inside filesDir/vault_files/
    val type: VaultItemType = VaultItemType.TEXT,
    val mimeType: String = "text/plain"
)

/**
 * Local persistent multi-slot Vault for Mystx `@` dynamic variables, resumes, and UPI QR codes.
 * Supports multiple items per tag (e.g. multiple @mail, @addr, @upi, @upiqr, @resume, @pan,
 * and unlimited user-created custom @tags).
 */
class MystxVaultStore(private val context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val vaultDir = File(context.filesDir, "vault_files").apply { mkdirs() }

    fun getAllItems(): List<VaultItem> {
        val raw = prefs.getString(KEY_ITEMS, null) ?: return emptyList()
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
                    list.add(VaultItem(id, tag, label.ifBlank { tag }, value, type, mime))
                }
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun getItemsForTag(rawTag: String): List<VaultItem> {
        val normalized = normalizeTag(rawTag)
        return getAllItems().filter { it.tag.equals(normalized, ignoreCase = true) }
    }

    fun getMatchingTags(partialPrefix: String): List<String> {
        val norm = normalizeTag(partialPrefix)
        val savedTags = getAllItems().map { it.tag }.distinct()
        return savedTags.filter { it.startsWith(norm, ignoreCase = true) }
    }

    fun getDefaultUpiId(): String? =
        getItemsForTag("@upi").firstOrNull { it.type == VaultItemType.TEXT }?.value

    fun addTextItem(rawTag: String, label: String, value: String): VaultItem {
        val item = VaultItem(
            id = UUID.randomUUID().toString(),
            tag = normalizeTag(rawTag),
            label = label.trim().ifBlank { normalizeTag(rawTag) },
            value = value.trim(),
            type = VaultItemType.TEXT,
            mimeType = "text/plain"
        )
        val list = getAllItems().toMutableList()
        list.add(0, item)
        saveItems(list)
        return item
    }

    fun addFileItem(rawTag: String, label: String, sourceUri: Uri, itemType: VaultItemType): VaultItem? {
        return try {
            val resolver = context.contentResolver
            val mime = resolver.getType(sourceUri)
                ?: if (itemType == VaultItemType.FILE_PDF) "application/pdf" else "image/png"
            val originalName = queryDisplayName(sourceUri) ?: if (itemType == VaultItemType.FILE_PDF) "resume.pdf" else "upi_qr.png"
            val ext = originalName.substringAfterLast('.', if (itemType == VaultItemType.FILE_PDF) "pdf" else "png")
            val safeFileName = "${UUID.randomUUID()}.$ext"
            val destFile = File(vaultDir, safeFileName)

            resolver.openInputStream(sourceUri)?.use { input ->
                destFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            } ?: return null

            val item = VaultItem(
                id = UUID.randomUUID().toString(),
                tag = normalizeTag(rawTag),
                label = label.trim().ifBlank { originalName.substringBeforeLast('.') },
                value = safeFileName,
                type = itemType,
                mimeType = mime
            )
            val list = getAllItems().toMutableList()
            list.add(0, item)
            saveItems(list)
            item
        } catch (_: Exception) {
            null
        }
    }

    fun deleteItem(id: String) {
        val current = getAllItems()
        val target = current.firstOrNull { it.id == id }
        if (target != null && target.type != VaultItemType.TEXT) {
            try {
                File(vaultDir, target.value).delete()
            } catch (_: Exception) {
            }
        }
        saveItems(current.filterNot { it.id == id })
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

    private fun queryDisplayName(uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun saveItems(items: List<VaultItem>) {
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
        prefs.edit().putString(KEY_ITEMS, arr.toString()).apply()
    }

    companion object {
        private const val PREFS_NAME = "mystx_vault_store"
        private const val KEY_ITEMS = "vault_items_json"

        val PRESET_TAGS = listOf("@mail", "@upi", "@upiqr", "@resume", "@addr", "@pan", "@phone")

        fun normalizeTag(raw: String): String {
            val clean = raw.trim().lowercase(Locale.ROOT).replace(Regex("[^a-z0-9_@]"), "")
            return if (clean.startsWith("@")) clean else "@$clean"
        }
    }
}
