package com.mystx.app.ui.tools

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.AlarmClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.mystx.app.model.HistoryManager
import com.mystx.app.model.InstalledAppEntry
import com.mystx.app.model.MystxToolsStore
import com.mystx.app.model.MystxVaultStore
import com.mystx.app.ui.theme.MystxTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/** Local tools hub. No exported entry point or automatic execution from external intents. */
class MystxToolsActivity : ComponentActivity() {
    private var revision by mutableIntStateOf(0)
    private var busy by mutableStateOf(false)
    private var status by mutableStateOf("")
    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) change("File added to Drop") {
            val mime = contentResolver.getType(uri) ?: "application/octet-stream"
            MystxToolsStore.addFile(applicationContext, uri, mime)
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val requestedTab = intent.getStringExtra("tab").orEmpty()
        val requestedRecipe = intent.getStringExtra("recipe").orEmpty()
        setContent {
            MystxTheme {
                Surface(Modifier.fillMaxSize()) {
                    var tab by rememberSaveable { mutableStateOf(if (requestedTab in listOf("Drop","History","Profile","Commands")) requestedTab else "Drop") }
                    var drops by remember { mutableStateOf<List<MystxToolsStore.Drop>>(emptyList()) }
                    var history by remember { mutableStateOf<List<HistoryManager.HistoryItem>>(emptyList()) }
                    var recipes by remember { mutableStateOf<List<MystxToolsStore.Recipe>>(emptyList()) }
                    var apps by remember { mutableStateOf<List<InstalledAppEntry>>(emptyList()) }
                    var profile by remember { mutableStateOf<Map<String,String>>(emptyMap()) }
                    var profileLoaded by remember { mutableStateOf(false) }
                    var profileDraft by remember { mutableStateOf<Map<String,String>>(emptyMap()) }
                    var note by rememberSaveable { mutableStateOf("") }
                    var name by rememberSaveable { mutableStateOf("") }
                    var minutes by rememberSaveable { mutableStateOf("25") }
                    var steps by remember { mutableStateOf<List<MystxToolsStore.Step>>(emptyList()) }
                    var appQuery by rememberSaveable { mutableStateOf("") }
                    var activeRecipe by remember { mutableStateOf<MystxToolsStore.Recipe?>(null) }
                    var stepIndex by rememberSaveable { mutableIntStateOf(0) }
                    var initialRecipeRead by remember { mutableStateOf(false) }
                    LaunchedEffect(revision, tab) {
                        try {
                            when(tab) {
                                "Drop" -> drops = withContext(Dispatchers.IO) { MystxToolsStore.drops(applicationContext) }
                                "History" -> history = withContext(Dispatchers.IO) { HistoryManager.getHistory(applicationContext) }
                                "Profile" -> {
                                    profile = withContext(Dispatchers.IO) { MystxToolsStore.profile(applicationContext) }
                                    if (!profileLoaded) { profileDraft = profile; profileLoaded = true }
                                }
                                "Commands" -> {
                                    recipes = withContext(Dispatchers.IO) { MystxToolsStore.recipes(applicationContext) }
                                    apps = withContext(Dispatchers.IO) { MystxVaultStore(applicationContext).refreshInstalledAppsCache() }
                                    if (!initialRecipeRead) {
                                        initialRecipeRead = true
                                        if (requestedRecipe.isNotBlank()) {
                                            activeRecipe = recipes.firstOrNull { it.name == requestedRecipe }
                                            if (activeRecipe == null) status = "Command not found. Create it first."
                                        }
                                    }
                                }
                            }
                        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (_: Exception) { status = "Local encrypted data could not be opened." }
                    }
                    Column(Modifier.fillMaxSize().systemBarsPadding().imePadding().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Mystx Tools", style = MaterialTheme.typography.headlineSmall)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            listOf("Drop","History","Profile","Commands").forEach { label ->
                                TextButton(onClick = { tab = label }, enabled = !busy && tab != label,
                                    modifier = Modifier.weight(1f), contentPadding = PaddingValues(0.dp)) {
                                    Text(label, maxLines = 1, style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                        if (status.isNotBlank()) Text(status, color = MaterialTheme.colorScheme.primary)
                        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            when (tab) {
                                "Drop" -> {
                                    item {
                                        Text("Drop · temporary pocket", style = MaterialTheme.typography.titleLarge)
                                        Text("12 items · 10 MB per file · expires after 24 hours (cleaned on next access).")
                                        OutlinedTextField(note, { note = it.take(MystxToolsStore.MAX_TEXT) },
                                            label = { Text("Text or link") }, modifier = Modifier.fillMaxWidth())
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Button(enabled = !busy && note.isNotBlank(), onClick = {
                                                val value = note
                                                change("Saved to Drop", after = { note = "" }) { MystxToolsStore.addText(applicationContext, value) }
                                            }) { Text("Save text") }
                                            OutlinedButton(enabled = !busy, onClick = { picker.launch(arrayOf("*/*")) }) { Text("Add file") }
                                        }
                                    }
                                    if (drops.isEmpty()) item { Text("No items yet. Share to Mystx or add an item.") }
                                    items(drops, key = { it.id }) { drop ->
                                        OutlinedCard(Modifier.fillMaxWidth()) {
                                            Column(Modifier.padding(12.dp)) {
                                                Text(if (drop.isFile) drop.name else drop.text.take(200))
                                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                                    if (!drop.isFile) TextButton(onClick = { copy(drop.text) }) { Text("Copy") }
                                                    TextButton(enabled = !busy, onClick = { share(drop) }) { Text("Share") }
                                                    TextButton(enabled = !busy, onClick = { change("Removed") { MystxToolsStore.remove(applicationContext, drop.id) } }) { Text("Remove") }
                                                }
                                            }
                                        }
                                    }
                                }
                                "History" -> {
                                    item {
                                        Text("Time Machine", style = MaterialTheme.typography.titleLarge)
                                        Text("Recover text from existing Mystx history. Copy the original and paste it where you need it. No background keylogging.")
                                    }
                                    if (history.isEmpty()) item { Text("No Mystx history yet.") }
                                    items(history) { h ->
                                        OutlinedCard(Modifier.fillMaxWidth()) {
                                            Column(Modifier.padding(12.dp)) {
                                                Text(h.commandTrigger.ifBlank { "Mystx" }, style = MaterialTheme.typography.labelMedium)
                                                Text("Original: " + h.originalText.take(300))
                                                Text("Result: " + h.response.take(300))
                                                Row {
                                                    TextButton(onClick = { copy(h.originalText) }) { Text("Copy original") }
                                                    TextButton(onClick = { copy(h.response) }) { Text("Copy result") }
                                                }
                                            }
                                        }
                                    }
                                }
                                "Profile" -> {
                                    item {
                                        Text("Smart Form Fill", style = MaterialTheme.typography.titleLarge)
                                        Text("Save your own details. Type @profile in a supported text field and choose one value. Never submits a form.")
                                    }
                                    items(MystxToolsStore.profileLabels) { label ->
                                        OutlinedTextField(profileDraft[label].orEmpty(),
                                            { profileDraft = profileDraft + (label to it.take(500)) },
                                            label = { Text(label) }, modifier = Modifier.fillMaxWidth(), enabled = profileLoaded && !busy)
                                    }
                                    item {
                                        Button(enabled = profileLoaded && !busy, onClick = {
                                            val values = profileDraft
                                            change("Profile saved") { MystxToolsStore.saveProfile(applicationContext, values) }
                                        }) { Text("Save profile") }
                                    }
                                }
                                "Commands" -> {
                                    item {
                                        Text("Command Builder", style = MaterialTheme.typography.titleLarge)
                                        Text("Build up to five local steps. Run with !run name and tap each step. Return to Mystx after opening another app.")
                                    }
                                    activeRecipe?.let { recipe ->
                                        item {
                                            OutlinedCard(Modifier.fillMaxWidth()) {
                                                Column(Modifier.padding(12.dp)) {
                                                    Text("Running " + recipe.name)
                                                    Text("Step " + (stepIndex + 1).coerceAtMost(recipe.steps.size) + " / " + recipe.steps.size)
                                                    val step = recipe.steps.getOrNull(stepIndex)
                                                    if (step != null) {
                                                        Button(onClick = {
                                                            if (runStep(step)) {
                                                                stepIndex++
                                                                if (step.kind == "drop") tab = "Drop"
                                                            }
                                                        }) { Text("Run: " + step.label) }
                                                    } else Text("All steps opened.")
                                                    TextButton(onClick = { activeRecipe = null; stepIndex = 0 }) { Text("Close runner") }
                                                }
                                            }
                                        }
                                    }
                                    item {
                                        OutlinedTextField(name, { name = it.lowercase(Locale.ROOT).take(24) },
                                            label = { Text("Command name (e.g. study)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                                    }
                                    items(steps.withIndex().toList()) { entry ->
                                        Row {
                                            Text(entry.value.label, Modifier.weight(1f))
                                            TextButton(onClick = { steps = steps.filterIndexed { i, _ -> i != entry.index } }) { Text("Remove") }
                                        }
                                    }
                                    item {
                                        OutlinedTextField(minutes, { minutes = it.filter(Char::isDigit).take(3) },
                                            label = { Text("Timer minutes") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                                        Row {
                                            OutlinedButton(enabled = steps.size < 5 && (minutes.toIntOrNull() ?: 0) in 1..180,
                                                onClick = { steps = steps + MystxToolsStore.Step("timer", minutes, "Timer " + minutes + "m") }) { Text("Add timer") }
                                            OutlinedButton(enabled = steps.size < 5,
                                                onClick = { steps = steps + MystxToolsStore.Step("drop", "", "Open Drop") }) { Text("Add Drop") }
                                        }
                                        OutlinedTextField(appQuery, { appQuery = it.take(60) },
                                            label = { Text("Find an installed app") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                                    }
                                    if (appQuery.isNotBlank()) items(apps.filter { it.packageName != packageName && it.appLabel.contains(appQuery, true) }.take(12),
                                        key = { it.packageName }) { app ->
                                        TextButton(enabled = steps.size < 5, onClick = {
                                            steps = steps + MystxToolsStore.Step("app", app.packageName, "Open " + app.appLabel)
                                        }) { Text("Add " + app.appLabel) }
                                    }
                                    item {
                                        Button(enabled = !busy && MystxToolsStore.validName(name) && steps.isNotEmpty(), onClick = {
                                            val recipe = MystxToolsStore.Recipe(name, steps.toList())
                                            change("Command saved", after = { name = ""; steps = emptyList() }) {
                                                MystxToolsStore.saveRecipe(applicationContext, recipe)
                                            }
                                        }) { Text("Save command") }
                                        Text("Saved commands", style = MaterialTheme.typography.titleMedium)
                                    }
                                    items(recipes, key = { it.name }) { recipe ->
                                        OutlinedCard(Modifier.fillMaxWidth()) {
                                            Column(Modifier.padding(12.dp)) {
                                                Text("!run " + recipe.name)
                                                Text(recipe.steps.joinToString(" → ") { it.label })
                                                Row {
                                                    TextButton(onClick = { activeRecipe = recipe; stepIndex = 0 }) { Text("Run") }
                                                    TextButton(enabled = !busy, onClick = { name = recipe.name; steps = recipe.steps }) { Text("Edit") }
                                                    TextButton(enabled = !busy, onClick = { change("Removed") { MystxToolsStore.removeRecipe(applicationContext, recipe.name) } }) { Text("Delete") }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        TextButton(onClick = { finish() }, enabled = !busy) { Text("Close") }
                    }
                }
            }
        }
    }

    private fun change(success: String, after: () -> Unit = {}, operation: () -> Unit) {
        if (busy) return
        busy = true
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { operation() }
                status = success; revision++; after()
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { status = "Could not complete action. Check storage, item limits and permissions." }
            finally { busy = false }
        }
    }

    private fun copy(value: String) {
        try {
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Mystx", value))
            status = "Copied"
        } catch (_: Exception) { status = "Could not copy" }
    }

    private fun share(drop: MystxToolsStore.Drop) {
        if (busy) return
        lifecycleScope.launch {
            try {
                val send = if (drop.isFile) {
                    val uri = withContext(Dispatchers.IO) { MystxToolsStore.uri(applicationContext, drop) }
                        ?: error("File expired")
                    Intent(Intent.ACTION_SEND).setType(drop.mime).putExtra(Intent.EXTRA_STREAM, uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        .apply { clipData = ClipData.newRawUri(drop.name, uri) }
                } else Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, drop.text)
                startActivity(Intent.createChooser(send, "Share from Drop"))
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { status = "Could not share this item." }
        }
    }

    private fun runStep(step: MystxToolsStore.Step): Boolean {
        if (!MystxToolsStore.validStep(step)) return false
        return try {
            when (step.kind) {
                "app" -> startActivity(packageManager.getLaunchIntentForPackage(step.value) ?: error("App unavailable"))
                "timer" -> startActivity(Intent(AlarmClock.ACTION_SET_TIMER)
                    .putExtra(AlarmClock.EXTRA_LENGTH, step.value.toInt() * 60)
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, false))
                "drop" -> Unit
                else -> return false
            }
            true
        } catch (_: Exception) { status = "This step could not open. Try again."; false }
    }

    companion object {
        fun createIntent(context: Context, tab: String = "Drop", recipe: String = "") =
            Intent(context, MystxToolsActivity::class.java).putExtra("tab", tab).putExtra("recipe", recipe)
    }
}
