package com.mystx.app.ui.processtext

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.mystx.app.service.MystxPowerEngine
import com.mystx.app.service.SmartContactStore
import com.mystx.app.service.SmartTextClassifier
import com.mystx.app.ui.theme.MystxTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Android text-selection menu and Lens share this explicit, local action picker. */
class SmartTextActionsActivity : ComponentActivity() {
    private var pendingContact: Pair<String, String>? = null
    private var message by mutableStateOf("")
    private var saving by mutableStateOf(false)
    private val permissionRequest = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val contact = pendingContact
        pendingContact = null
        if (contact != null && SmartContactStore.hasPermission(this)) {
            save(contact.first, contact.second)
        } else {
            saving = false
            message = "Contacts access is required. No contact was saved."
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Incoming shared text can contain personal information. Never display it in recents.
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val raw = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString().orEmpty()
        val selected = raw.takeIf { it.isNotBlank() && it.length <= 16_000 }.orEmpty()
        val suggestions = SmartTextClassifier.classify(selected)
        val prefilledPhone = intent.getStringExtra(EXTRA_PHONE)?.let(SmartTextClassifier::normalizePhone)
        val initialPhone = prefilledPhone ?: suggestions.phones.firstOrNull().orEmpty()
        val initialName = intent.getStringExtra(EXTRA_NAME)?.take(120)
            ?: SmartTextClassifier.proposedName(selected, initialPhone)
        setContent {
            MystxTheme(forceLight = true) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()
                        .verticalScroll(rememberScrollState()).padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Smart Text Actions", style = MaterialTheme.typography.headlineSmall)
                        if (selected.isBlank()) {
                            Text("Select up to 16,000 characters in an app or Lens to use smart actions.")
                        } else {
                            Text(selected.take(600) + if (selected.length > 600) "…" else "",
                                style = MaterialTheme.typography.bodyMedium)
                            var phone by rememberSaveable { mutableStateOf(initialPhone) }
                            var name by rememberSaveable { mutableStateOf(initialName) }
                            if (suggestions.phones.isNotEmpty() || prefilledPhone != null) {
                                Text("Contact", style = MaterialTheme.typography.titleMedium)
                                if (suggestions.phones.size > 1) {
                                    Text("Choose the correct number before saving.")
                                    for (number in suggestions.phones) {
                                        OutlinedButton(onClick = {
                                            phone = number
                                            name = SmartTextClassifier.proposedName(selected, number)
                                        }, enabled = !saving) { Text(number) }
                                    }
                                }
                                OutlinedTextField(value = name, onValueChange = { name = it.take(120) },
                                    label = { Text("Contact name") }, singleLine = true,
                                    enabled = !saving, modifier = Modifier.fillMaxWidth())
                                OutlinedTextField(value = phone, onValueChange = { phone = it.take(40) },
                                    label = { Text("Phone number (include country code for WhatsApp)") },
                                    singleLine = true, enabled = !saving, modifier = Modifier.fillMaxWidth())
                                val normalized = SmartTextClassifier.normalizePhone(phone)
                                Button(onClick = { confirmContact(name, phone) },
                                    enabled = !saving && name.isNotBlank() && normalized != null,
                                    modifier = Modifier.fillMaxWidth()) {
                                    Text(if (saving) "Saving…" else "Save directly to phone contacts")
                                }
                                OutlinedButton(onClick = {
                                    normalized?.let { open(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", it, null))) }
                                }, enabled = normalized != null && !saving) { Text("Open dialer") }
                                OutlinedButton(onClick = {
                                    normalized?.takeIf { it.startsWith("+") }?.let {
                                        open(Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/" + it.drop(1))))
                                    }
                                }, enabled = normalized?.startsWith("+") == true && !saving) { Text("Open WhatsApp chat") }
                            }
                            for (address in suggestions.emails) {
                                OutlinedButton(onClick = {
                                    open(Intent(Intent.ACTION_SENDTO, Uri.fromParts("mailto", address, null)))
                                }) { Text("Email $address") }
                            }
                            for (link in suggestions.links) {
                                OutlinedButton(onClick = {
                                    val uri = Uri.parse(link)
                                    if (uri.scheme?.lowercase() in listOf("http", "https") &&
                                        !uri.host.isNullOrBlank() && uri.userInfo == null) {
                                        open(Intent(Intent.ACTION_VIEW, uri))
                                    } else message = "This link is not a valid web address."
                                }) { Text("Open $link", maxLines = 2) }
                            }
                            if (suggestions.calculate) {
                                val expression = selected.trim().removeSuffix("=").trim() + "="
                                val result = MystxPowerEngine.tryEvaluateInlineMath(expression)
                                    ?.takeIf { it.matchStart == 0 }?.replacement
                                if (result != null) OutlinedButton(onClick = { copy(result) }) { Text("Copy result: $result") }
                            }
                            OutlinedButton(onClick = { copy(selected) }, modifier = Modifier.fillMaxWidth()) { Text("Copy text") }
                            OutlinedButton(enabled = !saving, onClick = {
                                saving = true
                                lifecycleScope.launch {
                                    try {
                                        withContext(Dispatchers.IO) {
                                            com.mystx.app.model.MystxToolsStore.addText(applicationContext, selected)
                                        }
                                        message = "Saved to Drop"
                                    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                                    catch (_: Exception) { message = "Could not save. Check Drop limits and local storage." }
                                    finally { saving = false }
                                }
                            }, modifier = Modifier.fillMaxWidth()) { Text("Save to Drop") }
                            OutlinedButton(onClick = {
                                open(Intent(this@SmartTextActionsActivity, ProcessTextActivity::class.java)
                                    .setAction(Intent.ACTION_PROCESS_TEXT)
                                    .putExtra(Intent.EXTRA_PROCESS_TEXT, selected)
                                    .putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true))
                            }, modifier = Modifier.fillMaxWidth()) { Text("AI commands · translate, fix, summarize") }
                        }
                        if (message.isNotBlank()) Text(message, color = MaterialTheme.colorScheme.primary)
                        TextButton(onClick = { finish() }, enabled = !saving) { Text("Close") }
                    }
                }
            }
        }
    }

    private fun confirmContact(name: String, phone: String) {
        if (saving) return
        saving = true
        if (!SmartContactStore.hasPermission(this)) {
            pendingContact = name to phone
            permissionRequest.launch(SmartContactStore.permissions)
        } else save(name, phone)
    }

    private fun save(name: String, phone: String) {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { SmartContactStore.save(applicationContext, name, phone) }
            saving = false
            message = when (result) {
                SmartContactStore.Result.SAVED -> "Saved to phone contacts ✓"
                SmartContactStore.Result.EXISTS -> "This number is already in your contacts."
                SmartContactStore.Result.PERMISSION_REQUIRED -> "Contacts permission is required. No contact was saved."
                SmartContactStore.Result.INVALID -> "Check the name and phone number."
                SmartContactStore.Result.FAILED -> "Your contacts provider could not save this contact."
            }
        }
    }

    private fun open(intent: Intent) {
        try { startActivity(intent) } catch (_: Exception) { message = "No compatible app could open this action." }
    }

    private fun copy(value: String) {
        try {
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                .setPrimaryClip(ClipData.newPlainText("Mystx", value))
            message = "Copied ✓"
        } catch (_: Exception) { message = "Clipboard unavailable." }
    }

    companion object {
        const val EXTRA_PHONE = "com.mystx.app.smart.PHONE"
        const val EXTRA_NAME = "com.mystx.app.smart.NAME"

        fun createIntent(context: Context, text: String): Intent =
            Intent(context, SmartTextActionsActivity::class.java)
                .setAction(Intent.ACTION_PROCESS_TEXT)
                .putExtra(Intent.EXTRA_PROCESS_TEXT, text)
                .putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true)
    }
}
