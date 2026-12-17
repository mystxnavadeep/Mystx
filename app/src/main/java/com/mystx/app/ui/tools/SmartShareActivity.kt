package com.mystx.app.ui.tools

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.mystx.app.MainActivity
import com.mystx.app.manager.AccessGateManager
import com.mystx.app.model.MystxToolsStore
import com.mystx.app.service.MystxLensOcrEngine
import com.mystx.app.service.OcrScript
import com.mystx.app.service.SmartLinkCleaner
import com.mystx.app.ui.processtext.ProcessTextActivity
import com.mystx.app.ui.processtext.SmartTextActionsActivity
import com.mystx.app.ui.theme.MystxTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** Shares are previews only. No save, upload or execution occurs until the user taps an action. */
class SmartShareActivity : ComponentActivity() {
    private var busy by mutableStateOf(false)
    private var status by mutableStateOf("")
    private var recognized by mutableStateOf("")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val incoming = intent
        if (incoming.action != Intent.ACTION_SEND) { finish(); return }
        val mime = incoming.type.orEmpty()
        val raw = incoming.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()
        val text = raw.takeIf { it.isNotBlank() && it.length <= MystxToolsStore.MAX_TEXT }.orEmpty()
        val stream = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
                incoming.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else {
                @Suppress("DEPRECATION")
                incoming.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri
            }
        }.getOrNull()
        val uri = stream?.takeIf {
            it.scheme == "content" && it.authority != packageName + ".fileprovider" &&
                incoming.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0 &&
                checkUriPermission(it, android.os.Process.myPid(), android.os.Process.myUid(),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION) == android.content.pm.PackageManager.PERMISSION_GRANTED
        }
        val isImage = uri != null && mime.startsWith("image/")
        val isPdf = uri != null && mime == "application/pdf"
        val clean = SmartLinkCleaner.clean(text)
        setContent {
            MystxTheme {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Mystx Smart Share", style = MaterialTheme.typography.headlineSmall)
                        Text("Choose an action. Nothing is saved or sent automatically.")
                        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                        if (text.isNotBlank()) {
                            Text(text.take(1000))
                            Button(enabled = !busy, onClick = { saveText(text) }) { Text("Save to Drop") }
                            OutlinedButton(enabled = !busy, onClick = { copy(text) }) { Text("Copy text") }
                            if (clean != null && clean != text.trim())
                                OutlinedButton(enabled = !busy, onClick = { copy(clean) }) { Text("Copy clean link") }
                            OutlinedButton(enabled = !busy, onClick = { open(SmartTextActionsActivity.createIntent(this@SmartShareActivity, text)) }) {
                                Text("Smart Text Actions")
                            }
                            OutlinedButton(enabled = !busy, onClick = { ai(text) }) { Text("AI commands · fix, translate, summarize") }
                        }
                        if (uri != null) {
                            Text(if (isImage) "Shared image" else if (isPdf) "Shared PDF" else "Shared file")
                            Button(enabled = !busy, onClick = {
                                work("Saved file to Drop") { MystxToolsStore.addFile(applicationContext, uri, mime) }
                            }) { Text("Save file to Drop") }
                            if (isImage) {
                                OutlinedButton(enabled = !busy, onClick = { ocr(uri, OcrScript.LATIN) }) { Text("Extract image text") }
                                OutlinedButton(enabled = !busy, onClick = { ocr(uri, OcrScript.DEVANAGARI) }) { Text("Extract Hindi text") }
                            }
                            if (isPdf) OutlinedButton(enabled = !busy, onClick = {
                                open(Intent(this@SmartShareActivity, MainActivity::class.java)
                                    .setAction(Intent.ACTION_VIEW).setDataAndType(uri, "application/pdf")
                                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                            }) { Text("Open in Mystx PDF Reader") }
                        }
                        if (recognized.isNotBlank()) {
                            Text("Extracted text", style = MaterialTheme.typography.titleMedium)
                            Text(recognized.take(2000))
                            OutlinedButton(enabled = !busy, onClick = { copy(recognized) }) { Text("Copy all OCR text") }
                            if (recognized.length <= MystxToolsStore.MAX_TEXT) {
                                OutlinedButton(enabled = !busy, onClick = { saveText(recognized) }) { Text("Save extracted text to Drop") }
                                OutlinedButton(enabled = !busy, onClick = { open(SmartTextActionsActivity.createIntent(this@SmartShareActivity, recognized)) }) {
                                    Text("Actions for extracted text")
                                }
                            }
                        }
                        if (text.isBlank() && uri == null) Text("No supported shared content, text exceeds 16,000 characters, or file permission was not granted.")
                        if (status.isNotBlank()) Text(status, color = MaterialTheme.colorScheme.primary)
                        TextButton(enabled = !busy, onClick = { open(MystxToolsActivity.createIntent(this@SmartShareActivity)) }) { Text("Open Mystx Drop") }
                        TextButton(onClick = { finish() }) { Text("Close") }
                    }
                }
            }
        }
    }

    private fun saveText(value: String) = work("Saved to Drop") { MystxToolsStore.addText(applicationContext, value) }
    private fun work(success: String, operation: () -> Unit) {
        if (busy) return
        busy = true
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { operation() }
                status = success
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { status = "Could not save. Check file access, storage and Drop limits." }
            finally { busy = false }
        }
    }
    private fun copy(value: String) {
        try {
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Mystx", value))
            status = "Copied"
        } catch (_: Exception) { status = "Clipboard unavailable" }
    }
    private fun ai(value: String) {
        open(Intent(this, ProcessTextActivity::class.java).setAction(Intent.ACTION_PROCESS_TEXT)
            .putExtra(Intent.EXTRA_PROCESS_TEXT, value).putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true))
    }
    private fun open(intent: Intent) {
        try { startActivity(intent) } catch (_: Exception) { status = "Action could not open." }
    }
    private fun ocr(uri: Uri, script: OcrScript) {
        if (busy) return
        if (!AccessGateManager.hasAiAccess(applicationContext)) {
            status = AccessGateManager.accessRequiredMessage(applicationContext)
            AccessGateManager.launchUnlockPrompt(applicationContext)
            return
        }
        busy = true
        recognized = ""
        lifecycleScope.launch {
            var bitmap: Bitmap? = null
            try {
                bitmap = withContext(Dispatchers.IO) {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                    check(bounds.outWidth > 0 && bounds.outHeight > 0)
                    var sample = 1
                    while (bounds.outWidth.toLong() / sample > 2200L || bounds.outHeight.toLong() / sample > 2200L ||
                        (bounds.outWidth.toLong() / sample) * (bounds.outHeight.toLong() / sample) > 3_000_000L) sample *= 2
                    val opts = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
                    contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                        ?: error("Could not decode image")
                }
                val image = requireNotNull(bitmap)
                val blocks = withTimeout(30_000L) {
                    MystxLensOcrEngine.recognizeTextInCrop(image, Rect(0, 0, image.width, image.height), script)
                }
                recognized = blocks.joinToString("\n") { it.text }
                status = if (recognized.isBlank()) "No text recognized. Try another reading script." else "Local OCR complete"
            } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
                status = "OCR timed out."
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { status = "Image could not be read." }
            catch (_: OutOfMemoryError) { status = "Image is too large for this device." }
            finally { bitmap?.recycle(); busy = false }
        }
    }
}
