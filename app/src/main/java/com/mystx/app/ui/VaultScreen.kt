package com.mystx.app.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mystx.app.model.MystxVaultStore
import com.mystx.app.model.VaultItem
import com.mystx.app.model.VaultItemType
import com.mystx.app.ui.components.MystCard
import com.mystx.app.ui.components.MystGradientButton
import com.mystx.app.ui.components.MystPill
import com.mystx.app.ui.components.MystTonalButton

@Composable
fun VaultScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember { MystxVaultStore(context) }

    var items by remember { mutableStateOf(store.getAllItems()) }
    var selectedTag by remember { mutableStateOf("@mail") }
    var customTagInput by remember { mutableStateOf("") }
    var labelInput by remember { mutableStateOf("") }
    var valueInput by remember { mutableStateOf("") }

    val effectiveTag = if (customTagInput.isNotBlank()) {
        MystxVaultStore.normalizeTag(customTagInput)
    } else {
        selectedTag
    }

    val pdfPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val saved = store.addFileItem(effectiveTag, labelInput, uri, VaultItemType.FILE_PDF)
            if (saved != null) {
                items = store.getAllItems()
                labelInput = ""
                Toast.makeText(context, "Saved ${saved.label} under ${saved.tag}", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, "Could not save PDF", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val saved = store.addFileItem(effectiveTag, labelInput, uri, VaultItemType.IMAGE_QR)
            if (saved != null) {
                items = store.getAllItems()
                labelInput = ""
                Toast.makeText(context, "Saved ${saved.label} under ${saved.tag}", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, "Could not save QR image", Toast.LENGTH_SHORT).show()
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = MaterialTheme.colorScheme.onBackground
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Mystx Vault & Power OS",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = "Type @tag anywhere for instant popup · !app to launch · = to calculate",
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            // Add New Vault Item Card
            item {
                MystCard {
                    Text(
                        text = "Add to Vault ($effectiveTag)",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(8.dp))

                    // Tag chips
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        MystxVaultStore.PRESET_TAGS.forEach { tag ->
                            val active = customTagInput.isBlank() && selectedTag == tag
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                                border = BorderStroke(
                                    1.dp,
                                    if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                                ),
                                modifier = Modifier.clickable {
                                    selectedTag = tag
                                    customTagInput = ""
                                }
                            ) {
                                Text(
                                    text = tag,
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    OutlinedTextField(
                        value = customTagInput,
                        onValueChange = { customTagInput = it },
                        label = { Text("Or custom @tag (e.g. @rollno, @links)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    OutlinedTextField(
                        value = labelInput,
                        onValueChange = { labelInput = it },
                        label = { Text("Label (e.g. Personal Email, 1-Page Tech Resume, FamPay QR)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    if (effectiveTag == "@resume") {
                        MystGradientButton(
                            text = "Pick Resume PDF File",
                            onClick = { pdfPicker.launch(arrayOf("application/pdf")) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else if (effectiveTag == "@upiqr") {
                        MystGradientButton(
                            text = "Pick UPI QR Image from Gallery",
                            onClick = { imagePicker.launch(arrayOf("image/*")) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        OutlinedTextField(
                            value = valueInput,
                            onValueChange = { valueInput = it },
                            label = { Text("Value (email, address, UPI ID, PAN, etc.)") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            MystGradientButton(
                                text = "Save $effectiveTag",
                                onClick = {
                                    if (valueInput.isNotBlank()) {
                                        store.addTextItem(effectiveTag, labelInput, valueInput)
                                        items = store.getAllItems()
                                        labelInput = ""
                                        valueInput = ""
                                        Toast.makeText(context, "Saved under $effectiveTag", Toast.LENGTH_SHORT).show()
                                    }
                                },
                                modifier = Modifier.weight(1f)
                            )
                            MystTonalButton(
                                text = "PDF",
                                onClick = { pdfPicker.launch(arrayOf("application/pdf")) }
                            )
                            MystTonalButton(
                                text = "IMG",
                                onClick = { imagePicker.launch(arrayOf("image/*")) }
                            )
                        }
                    }
                }
            }

            // Saved Vault Items
            if (items.isNotEmpty()) {
                item {
                    Text(
                        text = "Saved Vault Items (${items.size})",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                }
                items(items, key = { it.id }) { item ->
                    VaultItemRow(
                        item = item,
                        onDelete = {
                            store.deleteItem(item.id)
                            items = store.getAllItems()
                        }
                    )
                }
            }

            // Built-in Power Commands Cheat Sheet
            item {
                MystCard {
                    Text(
                        text = "Zero-AI Instant Power Triggers (Works Everywhere)",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    val tips = listOf(
                        "450*12=  or  18% of 1499=" to "0ms Inline Math Calculator",
                        "@mail / @upi / @resume / @upiqr / @pan" to "Instant multi-item popup picker",
                        "@date  ·  @time  ·  @split 2400/4" to "Live date, time & bill split with UPI",
                        "!freefire  ·  !bgmi  ·  !insta  ·  !yt" to "Launch any app from any chat (+ Space)",
                        "!numsave1234567890 nava" to "Pre-filled Save Contact screen (+ Space)",
                        "!wa 9876543210  ·  !timer 10m  ·  !flash" to "Direct WhatsApp, Timer & Flashlight (+ Space)"
                    )
                    tips.forEach { (cmd, desc) ->
                        Column(modifier = Modifier.padding(vertical = 4.dp)) {
                            Text(
                                text = cmd,
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = desc,
                                fontSize = 11.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun VaultItemRow(item: VaultItem, onDelete: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    MystPill(text = item.tag)
                    Text(
                        text = item.label,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = when (item.type) {
                        VaultItemType.FILE_PDF -> "PDF File · tap @tag in WhatsApp/Insta to send"
                        VaultItemType.IMAGE_QR -> "QR Image · tap @tag in WhatsApp/Insta to send"
                        VaultItemType.TEXT -> item.value
                    },
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(34.dp)) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = "Delete",
                    tint = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}
