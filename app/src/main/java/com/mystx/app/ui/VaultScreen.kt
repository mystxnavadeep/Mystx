package com.mystx.app.ui

import android.Manifest
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mystx.app.model.AppShortcutItem
import com.mystx.app.model.InstalledAppEntry
import com.mystx.app.model.MystxVaultStore
import com.mystx.app.model.VaultItem
import com.mystx.app.model.VaultItemType
import com.mystx.app.service.MystxPowerEngine
import com.mystx.app.ui.components.*
import com.mystx.app.ui.components.MystCard
import com.mystx.app.ui.components.MystGradientButton
import com.mystx.app.ui.components.MystPill
import com.mystx.app.ui.components.MystTonalButton
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun VaultScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember { MystxVaultStore(context) }

    var activeTab by remember { mutableIntStateOf(0) } // 0 = Vault (@), 1 = Apps (!), 2 = Tools (=)
    var selectedFilterTag by remember { mutableStateOf("ALL") }
    var manualItems by remember { mutableStateOf(store.getAllItems()) }
    var deviceEmails by remember { mutableStateOf(store.getDeviceEmails()) }
    var contactsGranted by remember { mutableStateOf(store.hasContactsPermission()) }

    var shortcuts by remember { mutableStateOf(store.getAppShortcuts()) }
    var installedApps by remember { mutableStateOf<List<InstalledAppEntry>>(emptyList()) }
    var appSearch by remember { mutableStateOf("") }
    var editingApp by remember { mutableStateOf<InstalledAppEntry?>(null) }
    var shortcutDraft by remember { mutableStateOf("") }

    var showAddDialog by remember { mutableStateOf(false) }
    var addTag by remember { mutableStateOf("@mail") }
    var addCustomTag by remember { mutableStateOf("") }
    var addLabel by remember { mutableStateOf("") }
    var addValue by remember { mutableStateOf("") }

    LaunchedEffect(activeTab) {
        if (activeTab == 1 && installedApps.isEmpty()) {
            installedApps = withContext(Dispatchers.IO) { store.getInstalledLaunchableApps() }
        }
    }

    val contactsPermLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestMultiplePermissions()
        ) { result ->
            val readOk =
                result[Manifest.permission.READ_CONTACTS] == true || store.hasContactsPermission()
            contactsGranted = readOk
            deviceEmails = store.getDeviceEmails()
            if (readOk) {
                Toast.makeText(context, "Contact suggestions enabled", Toast.LENGTH_SHORT).show()
            }
        }

    val effectiveAddTag =
        if (addCustomTag.isNotBlank()) {
            MystxVaultStore.normalizeTag(addCustomTag)
        } else addTag

    val pdfPicker =
        rememberLauncherForActivityResult(contract = ActivityResultContracts.OpenDocument()) { uri
            ->
            if (uri != null) {
                val saved =
                    store.addFileItem(effectiveAddTag, addLabel, uri, VaultItemType.FILE_PDF)
                if (saved != null) {
                    manualItems = store.getAllItems()
                    addLabel = ""
                    showAddDialog = false
                    Toast.makeText(context, "Saved PDF under ${saved.tag}", Toast.LENGTH_SHORT)
                        .show()
                } else {
                    Toast.makeText(
                            context,
                            "Could not save this file securely. Check the file and device storage.",
                            Toast.LENGTH_LONG,
                        )
                        .show()
                }
            }
        }

    val imagePicker =
        rememberLauncherForActivityResult(contract = ActivityResultContracts.OpenDocument()) { uri
            ->
            if (uri != null) {
                val saved =
                    store.addFileItem(effectiveAddTag, addLabel, uri, VaultItemType.IMAGE_QR)
                if (saved != null) {
                    manualItems = store.getAllItems()
                    addLabel = ""
                    showAddDialog = false
                    Toast.makeText(context, "Saved QR under ${saved.tag}", Toast.LENGTH_SHORT)
                        .show()
                } else {
                    Toast.makeText(
                            context,
                            "Could not save this file securely. Check the file and device storage.",
                            Toast.LENGTH_LONG,
                        )
                        .show()
                }
            }
        }

    Scaffold(
        modifier = Modifier.fillMaxSize().navigationBarsPadding(),
        containerColor = MaterialTheme.colorScheme.background,
        floatingActionButton = {
            if (activeTab == 0) {
                FloatingActionButton(
                    onClick = {
                        if (selectedFilterTag != "ALL") addTag = selectedFilterTag
                        showAddDialog = true
                    },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ) {
                    Icon(Icons.Default.Add, contentDescription = "Add to Vault")
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier =
                Modifier.fillMaxSize()
                    .padding(innerPadding)
                    .padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
            // Clean Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                        tint = MaterialTheme.colorScheme.onBackground,
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Vault",
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Text(
                        text = "@ Vault Popups  ·  ! App Launcher  ·  = Calculator",
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Segments(listOf("Vault", "Apps", "Tools"), activeTab) { activeTab = it }
            Spacer(modifier = Modifier.height(12.dp))

            when (activeTab) {
                0 -> {
                    // TAB 1: VAULT (@)
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val filterChips = listOf("ALL") + MystxVaultStore.PRESET_TAGS
                        filterChips.forEach { tag ->
                            val active = selectedFilterTag == tag
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color =
                                    if (active)
                                        MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                                    else MaterialTheme.colorScheme.surface,
                                border =
                                    BorderStroke(
                                        1.dp,
                                        if (active) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.outline,
                                    ),
                                modifier = Modifier.clickable { selectedFilterTag = tag },
                            ) {
                                Text(
                                    text = tag,
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.SemiBold,
                                    color =
                                        if (active) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    val filteredItems =
                        if (selectedFilterTag == "ALL") {
                            manualItems + deviceEmails
                        } else if (selectedFilterTag == "@mail") {
                            manualItems.filter { it.tag == "@mail" } + deviceEmails
                        } else {
                            manualItems.filter { it.tag == selectedFilterTag }
                        }

                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        if (!contactsGranted) {
                            item {
                                MystCard {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(
                                            modifier = Modifier.weight(1f).padding(end = 10.dp)
                                        ) {
                                            Text(
                                                text = "Local contact suggestions",
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = MaterialTheme.colorScheme.onSurface,
                                            )
                                            Text(
                                                text =
                                                    "Allow reading contacts for @phone and @mail suggestions and writing contacts for !numsave. Account email suggestions are controlled separately in Privacy. Inserting a suggestion into an AI request shares it with that provider. You can decline and use manual entries.",
                                                fontSize = 11.5.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        MystTonalButton(
                                            text = "Sync",
                                            onClick = {
                                                contactsPermLauncher.launch(
                                                    arrayOf(
                                                        Manifest.permission.READ_CONTACTS,
                                                        Manifest.permission.WRITE_CONTACTS,
                                                    )
                                                )
                                            },
                                        )
                                    }
                                }
                            }
                        }

                        if (filteredItems.isEmpty()) {
                            item {
                                MystCard {
                                    Text(
                                        text =
                                            "No items saved under $selectedFilterTag yet. Tap + below to add @mail, @upi, @upiqr, @resume PDFs, @addr, @pan, or custom @tags.",
                                        fontSize = 13.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        } else {
                            items(filteredItems, key = { it.id }) { item ->
                                CleanVaultItemCard(
                                    item = item,
                                    onDelete =
                                        if (item.isAutoDetected) null
                                        else {
                                            {
                                                if (!store.deleteItem(item.id)) {
                                                    Toast.makeText(
                                                            context,
                                                            "Could not finish removing this item.",
                                                            Toast.LENGTH_LONG,
                                                        )
                                                        .show()
                                                }
                                                manualItems = store.getAllItems()
                                            }
                                        },
                                )
                            }
                        }
                        item { Spacer(modifier = Modifier.height(72.dp)) }
                    }
                }

                1 -> {
                    // TAB 2: APPS (!) — Full Installed Apps Shortcut Picker
                    OutlinedTextField(
                        value = appSearch,
                        onValueChange = { appSearch = it },
                        label = {
                            Text("Search installed apps (e.g. Free Fire, Instagram, YouTube)")
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(modifier = Modifier.height(10.dp))

                    val shortcutByPkg = shortcuts.associateBy { it.packageName }
                    val q = appSearch.trim().lowercase(Locale.ROOT)
                    val filteredApps =
                        installedApps.filter {
                            q.isEmpty() || it.appLabel.lowercase(Locale.ROOT).contains(q)
                        }

                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        if (MystxPowerEngine.isXiaomiOrMiuiDevice()) {
                            item {
                                MystCard {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(
                                            modifier = Modifier.weight(1f).padding(end = 10.dp)
                                        ) {
                                            Text(
                                                text = "Mi / Redmi / Poco Background Launch",
                                                fontSize = 13.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = MaterialTheme.colorScheme.onSurface,
                                            )
                                            Text(
                                                text =
                                                    "Enable 'Display pop-up windows while running in the background' so !app launches work on MIUI/HyperOS.",
                                                fontSize = 11.5.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        MystTonalButton(
                                            text = "Allow",
                                            onClick = {
                                                MystxPowerEngine.openMiuiBackgroundLaunchSettings(
                                                    context
                                                )
                                            },
                                        )
                                    }
                                }
                            }
                        }

                        if (shortcuts.isNotEmpty() && q.isEmpty()) {
                            item {
                                Text(
                                    text = "Active ! App Shortcuts (${shortcuts.size})",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            items(shortcuts, key = { "sc_${it.trigger}" }) { sc ->
                                ShortcutRow(
                                    item = sc,
                                    onDelete = {
                                        store.deleteAppShortcut(sc.trigger)
                                        shortcuts = store.getAppShortcuts()
                                    },
                                )
                            }
                        }

                        item {
                            Text(
                                text =
                                    "All Installed Apps (${filteredApps.size}) — Tap to assign !shortcut",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onBackground,
                            )
                        }

                        items(filteredApps, key = { it.packageName }) { app ->
                            val existing = shortcutByPkg[app.packageName]
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surface,
                                border =
                                    BorderStroke(
                                        1.dp,
                                        if (existing != null)
                                            MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                                        else MaterialTheme.colorScheme.outline,
                                    ),
                                modifier =
                                    Modifier.fillMaxWidth().clickable {
                                        editingApp = app
                                        shortcutDraft =
                                            existing?.trigger?.removePrefix("!")
                                                ?: app.appLabel
                                                    .lowercase(Locale.ROOT)
                                                    .replace(Regex("[^a-z0-9]"), "")
                                                    .take(10)
                                    },
                            ) {
                                Row(
                                    modifier =
                                        Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = app.appLabel,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                        Text(
                                            text = existing?.trigger ?: "Tap to set !shortcut",
                                            fontSize = 12.sp,
                                            fontFamily = FontFamily.Monospace,
                                            color =
                                                if (existing != null)
                                                    MaterialTheme.colorScheme.primary
                                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    MystPill(text = if (existing != null) "SET" else "+ SET")
                                }
                            }
                        }
                    }
                }

                2 -> {
                    // TAB 3: TOOLS (=, !, @)
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        val cards =
                            listOf(
                                Triple(
                                    "Mystx Super Lens (~ or ~~)",
                                    "Type ~  →  Translate · Solve · Summary · Reply",
                                    "Auto-hides keyboard, crops any region with Google ML Kit OCR, translates IN-PLACE in 13 languages (Tenglish, Hinglish, Tanglish, Telugu, etc.), solves MCQs/math, summarizes, or writes 3 smart replies!",
                                ),
                                Triple(
                                    "On-Screen QR & Link Scanner (⊞)",
                                    "Type ~  →  Tap '⊞ Scan QR'",
                                    "Crop any UPI QR, Wi-Fi QR, or web link on screen (Instagram, gallery, Chrome) to open or copy in 1 tap — no gallery saving needed.",
                                ),
                                Triple(
                                    "0ms Currency & Unit Converter (=)",
                                    "50usd=   ·   10km=   ·   5.8ft=   ·   70kg=   ·   100c=   ·   2gb=",
                                    "Instant offline conversion for USD/EUR/GBP/AED/INR, km/mi, ft/cm, kg/lb, °C/°F, and GB/MB.",
                                ),
                                Triple(
                                    "0ms Inline Math Calculator (=)",
                                    "450*12=   ·   2400÷4=   ·   18% of 1499=",
                                    "Evaluates arithmetic & percentages immediately when you type = anywhere.",
                                ),
                                Triple(
                                    "Instant Glass Popups (@ & !)",
                                    "Type @  or  !",
                                    "Frosted glass pill bar right above your keyboard for @mail, @phone Contacts, @resume PDFs, @upiqr & custom !app shortcuts.",
                                ),
                                Triple(
                                    "Quick Save Contact (!numsave)",
                                    "!numsave 9876543210 Nava ",
                                    "Saves directly to Contacts (when Synced) or opens pre-filled Save Contact screen.",
                                ),
                                Triple(
                                    "Direct WhatsApp / Timer / Torch",
                                    "!wa 9876543210   ·   !timer 10m   ·   !flash ",
                                    "Works from any chat followed by Space.",
                                ),
                                Triple(
                                    "Live Date, Time & Split Bill",
                                    "@date   ·   @time   ·   @split 2400/4 ",
                                    "Auto-expands live date/time or bill split with your saved @upi ID.",
                                ),
                            )
                        items(cards, key = { it.first }) { (title, syntax, desc) ->
                            MystCard {
                                Text(
                                    title,
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    syntax,
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    desc,
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Add Vault Item Dialog (Clean, Non-Cluttered)
    if (showAddDialog) {
        DetailSheet("Add to Vault", { showAddDialog = false }, actionLabel = "Cancel") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    MystxVaultStore.PRESET_TAGS.forEach { tag ->
                        val active = addCustomTag.isBlank() && addTag == tag
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color =
                                if (active) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.surfaceVariant,
                            modifier =
                                Modifier.clickable {
                                    addTag = tag
                                    addCustomTag = ""
                                },
                        ) {
                            Text(
                                text = tag,
                                fontSize = 11.5.sp,
                                fontFamily = FontFamily.Monospace,
                                color =
                                    if (active) MaterialTheme.colorScheme.onPrimary
                                    else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = addCustomTag,
                    onValueChange = { addCustomTag = it },
                    label = { Text("Or custom @tag (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = addLabel,
                    onValueChange = { addLabel = it },
                    label = { Text("Label (e.g. 1-Page Resume, FamPay QR)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (effectiveAddTag == "@resume") {
                    MystGradientButton(
                        text = "Pick Resume PDF",
                        onClick = { pdfPicker.launch(arrayOf("application/pdf")) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else if (effectiveAddTag == "@upiqr") {
                    MystGradientButton(
                        text = "Pick UPI QR Image",
                        onClick = { imagePicker.launch(arrayOf("image/*")) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    OutlinedTextField(
                        value = addValue,
                        onValueChange = { addValue = it },
                        label = { Text("Value") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            if (effectiveAddTag != "@resume" && effectiveAddTag != "@upiqr") {
                TextButton(
                    onClick = {
                        if (addValue.isNotBlank()) {
                            if (store.addTextItem(effectiveAddTag, addLabel, addValue) == null) {
                                Toast.makeText(
                                        context,
                                        "Secure storage unavailable. Item was not saved.",
                                        Toast.LENGTH_LONG,
                                    )
                                    .show()
                                return@TextButton
                            }
                            manualItems = store.getAllItems()
                            addLabel = ""
                            addValue = ""
                            showAddDialog = false
                        }
                    }
                ) {
                    Text("Save")
                }
            }
        }
    }

    // Assign `!shortcut` Dialog for Installed App
    val targetApp = editingApp
    if (targetApp != null) {
        AlertDialog(
            onDismissRequest = { editingApp = null },
            title = { Text("Shortcut for ${targetApp.appLabel}") },
            text = {
                OutlinedTextField(
                    value = shortcutDraft,
                    onValueChange = { shortcutDraft = it },
                    prefix = { Text("!") },
                    label = { Text("Command name (e.g. ff, bgmi, insta)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (shortcutDraft.isNotBlank()) {
                            store.saveAppShortcut(
                                shortcutDraft,
                                targetApp.packageName,
                                targetApp.appLabel,
                            )
                            shortcuts = store.getAppShortcuts()
                            editingApp = null
                        }
                    }
                ) {
                    Text("Save")
                }
            },
            dismissButton = { TextButton(onClick = { editingApp = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun CleanVaultItemCard(item: VaultItem, onDelete: (() -> Unit)?) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MystPill(text = item.tag)
                    Text(
                        text = item.label,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (item.isAutoDetected) {
                        MystPill(text = "AUTO")
                    }
                }
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text =
                        when (item.type) {
                            VaultItemType.FILE_PDF -> "PDF · Send via ${item.tag}"
                            VaultItemType.IMAGE_QR -> "QR Image · Send via ${item.tag}"
                            VaultItemType.TEXT -> item.value
                        },
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (onDelete != null) {
                IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = "Delete",
                        tint = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}

@Composable
private fun ShortcutRow(item: AppShortcutItem, onDelete: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MystPill(text = item.trigger)
            Spacer(modifier = Modifier.size(10.dp))
            Text(
                text = item.appLabel,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onDelete, modifier = Modifier.size(30.dp)) {
                Icon(
                    Icons.Default.Delete,
                    contentDescription = "Remove",
                    tint = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}
