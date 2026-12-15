package com.mystx.app.ui.omni

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.mystx.app.MystxApp
import com.mystx.app.api.ApiClientUtils
import com.mystx.app.api.GeminiClient
import com.mystx.app.api.OpenAICompatibleClient
import com.mystx.app.manager.CommandManager
import com.mystx.app.manager.CommandStudioStore
import com.mystx.app.model.CommandType
import com.mystx.app.model.MystxVaultStore
import com.mystx.app.model.PromptPlaceholders
import com.mystx.app.model.RichCommand
import com.mystx.app.service.CommandOutcome
import com.mystx.app.service.SmartRouter
import com.mystx.app.service.runTextCommand
import com.mystx.app.ui.theme.MystxTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.TimeoutCancellationException
import org.json.JSONArray

class OmniActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val sharedText = when (intent.action) {
            Intent.ACTION_PROCESS_TEXT -> intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)
            Intent.ACTION_SEND -> intent.getCharSequenceExtra(Intent.EXTRA_TEXT)
            else -> null
        }?.toString()?.take(30_000).orEmpty()
        setContent { MystxTheme { Surface(modifier = Modifier.fillMaxSize()) { OmniScreen(sharedText) } } }
    }

    @Composable
    private fun OmniScreen(initialText: String) {
        val prefs = remember { getSharedPreferences("settings", Context.MODE_PRIVATE) }
        val flows = remember { getSharedPreferences("mystx_flows", Context.MODE_PRIVATE) }
        val commands = remember {
            CommandStudioStore(this, CommandManager(this)).getRichCommands().filter {
                it.enabled && it.type == CommandType.AI &&
                    it.trigger.substring(1).lowercase() !in setOf("copy","cut","paste","replace","undo") &&
                    !it.promptTemplate.contains("{screen_text}")
            }
        }
        val vault = remember { MystxVaultStore(this) }
        var text by remember { mutableStateOf(initialText) }
        var query by remember { mutableStateOf("") }
        var flowMode by remember { mutableStateOf(false) }
        var steps by remember { mutableStateOf(emptyList<String>()) }
        var flowName by remember { mutableStateOf("") }
        var savedNames by remember { mutableStateOf(flows.all.keys.sorted()) }
        var router by remember { mutableStateOf(prefs.getBoolean(SmartRouter.PREF_ENABLED, false)) }
        var output by remember { mutableStateOf("") }
        var status by remember { mutableStateOf("") }
        var running by remember { mutableStateOf(false) }
        var job by remember { mutableStateOf<Job?>(null) }
        var showVault by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()

        fun execute(plan: List<RichCommand>) {
            if (running || text.isBlank() || plan.isEmpty()) return
            val initial = text
            output = ""
            running = true
            job = scope.launch {
                try {
                    val keyManager = (applicationContext as MystxApp).keyManager
                    val gemini = GeminiClient()
                    val openai = OpenAICompatibleClient()
                    var value = initial
                    for ((index, command) in plan.withIndex()) {
                        status = "Step ${index + 1}/${plan.size}: ${command.name}"
                        val prompt = PromptPlaceholders.render(
                            command.promptTemplate.replace("{text}", "the supplied user text"),
                            PromptPlaceholders.Context(text = "", language = PromptPlaceholders.languageFromTrigger(command.trigger))
                        )
                        val result = withContext(Dispatchers.IO) {
                            withTimeout(90_000L) {
                                runTextCommand(this@OmniActivity, keyManager, gemini, openai,
                                    prompt, value, command.modelOverride, command.temperature)
                            }
                        }
                        when (result) {
                            is CommandOutcome.Success -> value = result.text
                            is CommandOutcome.Failure -> { status = ApiClientUtils.redactSecrets(result.message); return@launch }
                            is CommandOutcome.Unavailable -> { status = ApiClientUtils.redactSecrets(result.message); return@launch }
                            is CommandOutcome.Refusal -> { status = "Step declined by provider."; return@launch }
                        }
                    }
                    output = value
                    status = "Complete"
                } catch (_: TimeoutCancellationException) {
                    status = "Request timed out."
                } catch (e: CancellationException) {
                    status = "Cancelled"
                    throw e
                } catch (e: Exception) {
                    status = ApiClientUtils.redactSecrets(e.message ?: "Command failed.")
                } finally {
                    running = false
                }
            }
        }

        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Mystx Omni", style = MaterialTheme.typography.headlineSmall)
                TextButton(onClick = { finish() }) { Text("Close") }
            }
            Text("Commands, Vault and reusable AI workflows", style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !flowMode, onClick = { flowMode = false }, label = { Text("Omni") })
                FilterChip(selected = flowMode, onClick = { flowMode = true }, label = { Text("Flow") })
            }
            OutlinedTextField(text, { text = it.take(30_000) }, modifier = Modifier.fillMaxWidth(),
                label = { Text("Input text") }, minLines = 3, enabled = !running)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(enabled = !running, onClick = {
                    val clip = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    text = clip.primaryClip?.getItemAt(0)?.coerceToText(this@OmniActivity)?.toString()?.take(30_000).orEmpty()
                }) { Text("Paste") }
                OutlinedButton(enabled = !running, onClick = { showVault = !showVault }) { Text("Vault") }
            }
            if (showVault) {
                val items = remember { vault.getAllItems().filter { it.type == com.mystx.app.model.VaultItemType.TEXT } }
                Text("Select a local item to add to input. It is not sent until you run a command.")
                items.forEach { item ->
                    TextButton(enabled = !running, onClick = {
                        text = (text + if (text.isBlank()) item.value else "\n" + item.value).take(30_000)
                    }) { Text(item.label) }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f)) {
                    Text("Smart Router")
                    Text("Prefer task-matched models among configured failover providers.",
                        style = MaterialTheme.typography.bodySmall)
                }
                Switch(checked = router, enabled = !running, onCheckedChange = {
                    router = it
                    prefs.edit().putBoolean(SmartRouter.PREF_ENABLED, it).apply()
                })
            }
            if (flowMode) {
                Text("Build a flow", style = MaterialTheme.typography.titleLarge)
                Text("Choose up to 8 steps below. Each sends the previous step's output to the configured AI service.")
                steps.forEachIndexed { index, trigger ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("${index + 1}. ${commands.firstOrNull { it.trigger == trigger }?.name ?: trigger}", Modifier.weight(1f))
                        TextButton(enabled = !running && index > 0, onClick = {
                            steps = steps.toMutableList().apply { add(index - 1, removeAt(index)) }
                        }) { Text("Up") }
                        TextButton(enabled = !running, onClick = { steps = steps.filterIndexed { i, _ -> i != index } }) { Text("Remove") }
                    }
                }
                OutlinedTextField(flowName, { flowName = it.take(60) }, label = { Text("Flow name") }, enabled = !running)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !running && steps.isNotEmpty() && text.isNotBlank(), onClick = {
                        val plan = steps.mapNotNull { step -> commands.firstOrNull { it.trigger == step } }
                        if (plan.size != steps.size) status = "A saved command no longer exists." else execute(plan)
                    }) { Text("Run flow") }
                    OutlinedButton(enabled = !running && flowName.isNotBlank() && steps.isNotEmpty(), onClick = {
                        val name = flowName.trim()
                        flows.edit().putString(name, JSONArray(steps).toString()).apply()
                        savedNames = flows.all.keys.sorted()
                        status = "Flow saved"
                    }) { Text("Save") }
                }
                savedNames.forEach { name ->
                    Row {
                        TextButton(enabled = !running, onClick = {
                            val loaded = runCatching {
                                val arr = JSONArray(flows.getString(name, "[]"))
                                List(arr.length().coerceAtMost(8)) { arr.getString(it) }
                            }.getOrDefault(emptyList())
                            steps = loaded
                            flowName = name
                        }) { Text(name) }
                        TextButton(enabled = !running, onClick = {
                            flows.edit().remove(name).apply()
                            savedNames = flows.all.keys.sorted()
                        }) { Text("Delete") }
                    }
                }
            }
            OutlinedTextField(query, { query = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Search commands") }, singleLine = true)
            Text(if (flowMode) "Add steps" else "Run a command")
            Text("Running a command sends your input to your configured AI provider(s).", style = MaterialTheme.typography.bodySmall)
            commands.filter { it.name.contains(query, true) || it.trigger.contains(query, true) }.forEach { command ->
                OutlinedButton(modifier = Modifier.fillMaxWidth(), enabled = !running && (if (flowMode) steps.size < 8 else text.isNotBlank()),
                    onClick = { if (flowMode) steps = steps + command.trigger else execute(listOf(command)) }) {
                    Text((if (flowMode) "+ " else "") + command.name + " · " + command.trigger)
                }
            }
            if (running) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                OutlinedButton(onClick = { job?.cancel() }) { Text("Cancel") }
            }
            if (status.isNotBlank()) Text(status)
            if (output.isNotBlank()) {
                Text("Result", style = MaterialTheme.typography.titleLarge)
                OutlinedTextField(output, { output = it }, modifier = Modifier.fillMaxWidth(), minLines = 3)
                Button(onClick = {
                    val clip = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clip.setPrimaryClip(ClipData.newPlainText("Mystx output", output))
                    status = "Copied"
                }) { Text("Copy result") }
            }
        }
    }
}
