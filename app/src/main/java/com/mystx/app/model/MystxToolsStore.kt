package com.mystx.app.model

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import com.mystx.app.manager.AndroidKeystoreCipher
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID

/** Explicit local saves only. Text, names, profile and command metadata never fall back to plaintext. */
internal object MystxToolsStore {
    private const val PREFS = "mystx_tools_v1"
    private const val TTL = 24L * 60 * 60 * 1000
    private const val MAX_FILE = 10L * 1024 * 1024
    private const val MAX_ITEMS = 12
    const val MAX_TEXT = 16_000
    private val cipher by lazy { AndroidKeystoreCipher() }
    val profileLabels = listOf("Name", "Email", "Phone", "Address")
    data class Drop(val id: String, val name: String, val text: String, val mime: String, val time: Long) {
        val isFile: Boolean get() = mime != "text/plain" || text.isEmpty()
    }
    data class Step(val kind: String, val value: String, val label: String)
    data class Recipe(val name: String, val steps: List<Step>)

    private fun read(context: Context, key: String): JSONArray {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(key, null)
            ?: return JSONArray()
        return JSONArray(cipher.decrypt(raw) ?: error("Local encrypted storage unavailable"))
    }

    private fun write(context: Context, key: String, array: JSONArray) {
        check(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(key, cipher.encrypt(array.toString())).commit()) { "Local save failed" }
    }
    private fun directory(context: Context) = File(context.filesDir, "drop_files").apply { mkdirs() }
    private fun file(context: Context, id: String): File {
        require(runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false))
        return File(directory(context), id)
    }
    private fun serialize(items: List<Drop>) = JSONArray().apply {
        items.forEach { put(JSONObject().put("id", it.id).put("name", it.name)
            .put("text", it.text).put("mime", it.mime).put("time", it.time)) }
    }

    @Synchronized
    fun drops(context: Context): List<Drop> {
        val a = read(context, "drop")
        val all = (0 until a.length()).map {
            val o = a.getJSONObject(it)
            Drop(o.getString("id"), o.getString("name"), o.getString("text"), o.getString("mime"), o.getLong("time"))
        }
        val cutoff = System.currentTimeMillis() - TTL
        val expired = all.filter { it.time < cutoff }
        val live = all.filter { it.time >= cutoff }
        if (expired.isNotEmpty()) {
            write(context, "drop", serialize(live))
            expired.filter { it.isFile }.forEach { file(context, it.id).delete() }
        }
        return live
    }

    @Synchronized
    fun addText(context: Context, text: String) {
        require(text.isNotBlank() && text.length <= MAX_TEXT) { "Select 1–16,000 characters." }
        val list = drops(context)
        check(list.size < MAX_ITEMS) { "Drop is full. Remove an item first." }
        val item = Drop(UUID.randomUUID().toString(), "Text", text, "text/plain", System.currentTimeMillis())
        write(context, "drop", serialize(listOf(item) + list))
    }

    @Synchronized
    fun addFile(context: Context, uri: Uri, mime: String) {
        require(uri.scheme == "content") { "Only shared content files are supported." }
        val list = drops(context)
        check(list.size < MAX_ITEMS) { "Drop is full. Remove an item first." }
        val name = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull().orEmpty().take(120).ifBlank { "Shared file" }
        val item = Drop(UUID.randomUUID().toString(), name, "", mime.take(100).ifBlank { "application/octet-stream" }, System.currentTimeMillis())
        val dest = file(context, item.id)
        try {
            val input = context.contentResolver.openInputStream(uri) ?: error("File cannot be read")
            input.use {
                dest.outputStream().use { out ->
                    val buffer = ByteArray(32 * 1024)
                    var total = 0L
                    while (true) {
                        val n = it.read(buffer)
                        if (n < 0) break
                        total += n
                        require(total <= MAX_FILE) { "Drop supports files up to 10 MB." }
                        out.write(buffer, 0, n)
                    }
                    check(total > 0) { "Empty file" }
                }
            }
            write(context, "drop", serialize(listOf(item) + list))
        } catch (e: Exception) {
            dest.delete()
            throw e
        }
    }

    @Synchronized
    fun remove(context: Context, id: String) {
        val list = drops(context)
        val item = list.firstOrNull { it.id == id } ?: return
        write(context, "drop", serialize(list.filterNot { it.id == id }))
        if (item.isFile) file(context, id).delete()
    }

    @Synchronized
    fun uri(context: Context, item: Drop): Uri? {
        if (!item.isFile || drops(context).none { it == item }) return null
        val local = file(context, item.id)
        if (!local.isFile) return null
        return FileProvider.getUriForFile(context, context.packageName + ".fileprovider", local)
    }

    @Synchronized
    fun profile(context: Context): Map<String, String> {
        val a = read(context, "profile")
        return profileLabels.associateWith { label ->
            (0 until a.length()).map { a.getJSONObject(it) }
                .firstOrNull { it.optString("label") == label }?.optString("value").orEmpty()
        }
    }

    @Synchronized
    fun saveProfile(context: Context, values: Map<String, String>) {
        write(context, "profile", JSONArray().apply {
            profileLabels.forEach { label ->
                val value = values[label].orEmpty().trim()
                require(value.length <= 500)
                if (value.isNotBlank()) put(JSONObject().put("label", label).put("value", value))
            }
        })
    }

    fun profileItems(context: Context): List<VaultItem> = runCatching {
        profile(context).filterValues { it.isNotBlank() }.map { (label, value) ->
            VaultItem("profile_" + label.lowercase(Locale.ROOT), "@profile", label, value)
        }
    }.getOrDefault(emptyList())

    fun validName(name: String): Boolean = name.matches(Regex("[a-z0-9_]{2,24}"))
    fun validStep(step: Step): Boolean = when (step.kind) {
        "app" -> step.value.matches(Regex("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+")) && step.value.length <= 200
        "timer" -> (step.value.toIntOrNull() ?: 0) in 1..180
        "drop" -> step.value.isEmpty()
        else -> false
    }

    @Synchronized
    fun recipes(context: Context): List<Recipe> {
        val a = read(context, "recipes")
        return (0 until a.length()).mapNotNull { i ->
            val o = a.getJSONObject(i)
            val name = o.getString("name")
            val steps = o.getJSONArray("steps")
            val parsed = (0 until steps.length()).map { index ->
                val s = steps.getJSONObject(index)
                Step(s.getString("kind"), s.getString("value"), s.getString("label"))
            }
            if (validName(name) && parsed.size in 1..5 && parsed.all(::validStep)) Recipe(name, parsed) else null
        }
    }

    @Synchronized
    fun saveRecipe(context: Context, recipe: Recipe) {
        require(validName(recipe.name) && recipe.steps.size in 1..5 && recipe.steps.all(::validStep))
        val all = recipes(context).filterNot { it.name == recipe.name }
        check(all.size < 20) { "Remove an old command first." }
        writeRecipes(context, listOf(recipe) + all)
    }

    @Synchronized
    fun removeRecipe(context: Context, name: String) = writeRecipes(context, recipes(context).filterNot { it.name == name })

    private fun writeRecipes(context: Context, all: List<Recipe>) {
        write(context, "recipes", JSONArray().apply {
            all.forEach { recipe ->
                put(JSONObject().put("name", recipe.name).put("steps", JSONArray().apply {
                    recipe.steps.forEach { put(JSONObject().put("kind", it.kind).put("value", it.value).put("label", it.label)) }
                }))
            }
        })
    }
}
