package com.mystx.app.service

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Handler
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.mystx.app.model.MystxVaultStore
import com.mystx.app.model.VaultItem
import com.mystx.app.model.VaultItemType

/**
 * Pro Frosted Glassmorphism Overlays matching Mystx's `/` CommandAutocompleteOverlay:
 * 1. `@` Tag Pill Bar (shows all available @mail, @phone, @upi, @upiqr, @resume, @addr, @pan, @date, @time)
 * 2. `@tag` Frosted Glass Item Picker (auto-detected Device Emails, Contacts, Resumes, UPI QRs)
 * 3. `!` Action & App Launcher Glass Pill Bar (user app shortcuts + !numsave, !wa, !timer, !flash)
 * 4. 3-second Post-AI `↩ Undo` Glass Pill
 */
class VaultPickerOverlay(
    private val context: Context,
    private val mainHandler: Handler,
    private val vaultStore: MystxVaultStore
) {
    private val wm: WindowManager? =
        context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager

    private var pickerView: View? = null
    private var undoView: View? = null

    private val autoDismissUndo = Runnable { dismissUndoPill() }
    private val autoDismissPicker = Runnable { dismissPicker() }

    /**
     * Sleek horizontal frosted glass pill bar for `@` categories (e.g. when user types `@` or `@m`).
     */
    fun showAtTagBar(
        tags: List<String>,
        onSelectTag: (String) -> Unit
    ) {
        if (tags.isEmpty()) {
            dismissPicker()
            return
        }
        showGlassPillBar(
            badge = "@",
            pills = tags.map { it to it },
            onSelect = { tag -> onSelectTag(tag) }
        )
    }

    /**
     * Sleek horizontal frosted glass pill bar for `!` apps & actions (e.g. when user types `!` or `!fr`).
     */
    fun showBangBar(
        suggestions: List<MystxPowerEngine.BangSuggestion>,
        onSelect: (MystxPowerEngine.BangSuggestion) -> Unit
    ) {
        if (suggestions.isEmpty()) {
            dismissPicker()
            return
        }
        mainHandler.post {
            dismissPicker()
            val manager = wm ?: return@post
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP_MR1) return@post

            val outer = createGlassBarContainer("!")
            val pillRow = outer.findViewWithTag<LinearLayout>("pill_row") ?: return@post

            suggestions.forEach { item ->
                val textLabel = if (item.packageName != null) "${item.trigger} · ${item.label}" else item.trigger
                val pill = createGlassPill(textLabel, accent = item.packageName != null) {
                    dismissPicker()
                    onSelect(item)
                }
                pillRow.addView(pill)
            }

            attachOverlay(manager, outer, WindowManager.LayoutParams.WRAP_CONTENT, dp(88), 12_000L)
        }
    }

    /**
     * Frosted glass item list for a chosen `@tag` (e.g. `@mail` showing device + custom emails,
     * `@phone` showing contacts, `@resume` showing PDFs, `@upiqr` showing QR images).
     */
    fun showVaultPicker(
        tag: String,
        items: List<VaultItem>,
        targetPackage: String?,
        onSelectText: (VaultItem) -> Unit,
        onShareFile: (VaultItem) -> Unit
    ) {
        if (items.isEmpty()) {
            dismissPicker()
            return
        }
        mainHandler.post {
            dismissPicker()
            val manager = wm ?: return@post
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP_MR1) return@post

            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = glassDrawable(GLASS_BG, 20, GLASS_BORDER)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                elevation = dp(12).toFloat()
            }

            val header = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(4), 0, dp(2), dp(8))
            }
            header.addView(
                TextView(context).apply {
                    text = "$tag  ·  ${items.size}"
                    setTextColor(Color.parseColor("#6EE7B7"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    typeface = Typeface.DEFAULT_BOLD
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
            )
            header.addView(
                TextView(context).apply {
                    text = "✕"
                    setTextColor(Color.parseColor("#CBD5E1"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    setPadding(dp(10), dp(2), dp(4), dp(2))
                    setOnClickListener { dismissPicker() }
                }
            )
            card.addView(header)

            val scroll = ScrollView(context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    minOf(dp(230), dp(items.size.coerceAtMost(5) * 56))
                )
            }
            val listCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

            items.take(200).forEach { item ->
                val shape = GradientDrawable().apply {
                    setColor(Color.parseColor("#161D2B"))
                    cornerRadius = dp(14).toFloat()
                    setStroke(dp(1), Color.parseColor("#243044"))
                }
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = RippleDrawable(ColorStateList.valueOf(0x3334D399), shape, null)
                    setPadding(dp(10), dp(9), dp(12), dp(9))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(6) }
                    setOnClickListener {
                        dismissPicker()
                        if (item.type == VaultItemType.TEXT) {
                            onSelectText(item)
                        } else {
                            onShareFile(item)
                            launchFileShare(item, targetPackage)
                        }
                    }
                }
                val subtitleText = when (item.type) {
                    VaultItemType.FILE_PDF -> "PDF · Tap to send"
                    VaultItemType.IMAGE_QR -> "QR Image · Tap to send (also copied to clipboard)"
                    VaultItemType.TEXT -> item.value
                }
                val avatar = TextView(context).apply {
                    text = item.label.firstOrNull()?.uppercaseChar()?.toString() ?: "M"
                    gravity = Gravity.CENTER
                    setTextColor(Color.parseColor("#34D399"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    typeface = Typeface.DEFAULT_BOLD
                    background = GradientDrawable().apply {
                        setShape(GradientDrawable.OVAL)
                        setColor(Color.parseColor("#1F34D399"))
                        setStroke(dp(1), Color.parseColor("#4D34D399"))
                    }
                    layoutParams = LinearLayout.LayoutParams(dp(32), dp(32)).apply {
                        marginEnd = dp(10)
                    }
                }
                row.addView(avatar)
                val textCol = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                textCol.addView(
                    TextView(context).apply {
                        text = item.label
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setTextColor(Color.parseColor("#F8FAFC"))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                        typeface = Typeface.DEFAULT_BOLD
                    }
                )
                textCol.addView(
                    TextView(context).apply {
                        text = subtitleText
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setTextColor(Color.parseColor("#94A3B8"))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                    }
                )
                row.addView(textCol)
                listCol.addView(row)
            }

            scroll.addView(listCol)
            card.addView(scroll)

            attachOverlay(manager, card, dp(304), dp(88), 16_000L)
        }
    }

    fun showUndoPill(onUndo: () -> Unit) {
        mainHandler.post {
            dismissUndoPill()
            val manager = wm ?: return@post
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP_MR1) return@post

            val bar = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = glassDrawable(GLASS_BG, 22, GLASS_BORDER)
                setPadding(dp(14), dp(7), dp(12), dp(7))
                elevation = dp(8).toFloat()
            }
            bar.addView(
                TextView(context).apply {
                    text = "Mystx ✓"
                    setTextColor(Color.parseColor("#6EE7B7"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(0, 0, dp(10), 0)
                }
            )
            bar.addView(
                createGlassPill("↩ Undo", accent = true) {
                    dismissUndoPill()
                    onUndo()
                }
            )

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = dp(64)
            }

            try {
                manager.addView(bar, params)
                undoView = bar
                mainHandler.removeCallbacks(autoDismissUndo)
                mainHandler.postDelayed(autoDismissUndo, 3800L)
            } catch (_: Exception) {
                undoView = null
            }
        }
    }

    private fun showGlassPillBar(
        badge: String,
        pills: List<Pair<String, String>>,
        onSelect: (String) -> Unit
    ) {
        mainHandler.post {
            dismissPicker()
            val manager = wm ?: return@post
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP_MR1) return@post

            val outer = createGlassBarContainer(badge)
            val pillRow = outer.findViewWithTag<LinearLayout>("pill_row") ?: return@post
            pills.forEach { (key, label) ->
                pillRow.addView(
                    createGlassPill(label, accent = false) {
                        dismissPicker()
                        onSelect(key)
                    }
                )
            }
            attachOverlay(manager, outer, WindowManager.LayoutParams.WRAP_CONTENT, dp(88), 12_000L)
        }
    }

    private fun createGlassBarContainer(badge: String): LinearLayout {
        val outer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = glassDrawable(GLASS_BG, 24, GLASS_BORDER)
            setPadding(dp(10), dp(6), dp(8), dp(6))
            elevation = dp(10).toFloat()
        }
        outer.addView(
            TextView(context).apply {
                text = badge
                setTextColor(Color.parseColor("#6EE7B7"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(4), 0, dp(8), 0)
            }
        )
        val scroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                val maxW = (context.resources.displayMetrics.widthPixels * 0.72f).toInt()
                width = maxW
            }
        }
        val pillRow = LinearLayout(context).apply {
            tag = "pill_row"
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        scroll.addView(pillRow)
        outer.addView(scroll)
        outer.addView(
            TextView(context).apply {
                text = "✕"
                setTextColor(Color.parseColor("#CBD5E1"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding(dp(8), dp(4), dp(4), dp(4))
                setOnClickListener { dismissPicker() }
            }
        )
        return outer
    }

    private fun createGlassPill(label: String, accent: Boolean, onClick: () -> Unit): TextView {
        val shape = GradientDrawable().apply {
            setColor(Color.parseColor(if (accent) "#3310B981" else "#26FFFFFF"))
            cornerRadius = dp(16).toFloat()
            setStroke(dp(1), Color.parseColor(if (accent) "#6634D399" else "#38FFFFFF"))
        }
        return TextView(context).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.DEFAULT_BOLD
            background = RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), shape, null)
            setPadding(dp(11), dp(6), dp(11), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(6) }
            setOnClickListener { onClick() }
        }
    }

    private fun attachOverlay(manager: WindowManager, view: View, widthPx: Int, yPx: Int, timeoutMs: Long) {
        val params = WindowManager.LayoutParams(
            widthPx,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(312) // Sits right above the keyboard in easy thumb reach, just like `/`!
        }
        try {
            manager.addView(view, params)
            pickerView = view
            mainHandler.removeCallbacks(autoDismissPicker)
            mainHandler.postDelayed(autoDismissPicker, timeoutMs)
        } catch (_: Exception) {
            pickerView = null
        }
    }

    private fun launchFileShare(item: VaultItem, targetPackage: String?) {
        val uri = vaultStore.getShareableUri(item)
        if (uri == null) {
            Toast.makeText(context, "File not found in Vault", Toast.LENGTH_SHORT).show()
            return
        }

        // For QR images: ALSO copy content URI to Clipboard so Instagram DM / WhatsApp Gboard paste works in 1 tap!
        if (item.type == VaultItemType.IMAGE_QR) {
            try {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                val clip = ClipData.newUri(context.contentResolver, item.label, uri)
                cm?.setPrimaryClip(clip)
            } catch (_: Exception) {
            }
        }

        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = item.mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newUri(context.contentResolver, item.label, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        // WhatsApp / Telegram / Gmail support direct package targeting cleanly;
        // Instagram rejects direct ACTION_SEND for DMs/PDFs, so use Android Chooser + Clipboard paste!
        if (!targetPackage.isNullOrBlank() && targetPackage in DIRECT_SHARE_APPS) {
            try {
                shareIntent.setPackage(targetPackage)
                context.startActivity(shareIntent)
                return
            } catch (_: Exception) {
                shareIntent.setPackage(null)
            }
        }

        try {
            val chooser = Intent.createChooser(shareIntent, "Send ${item.label}").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(chooser)
        } catch (_: Exception) {
            Toast.makeText(context, "Copied to clipboard — paste in chat", Toast.LENGTH_SHORT).show()
        }
    }

    fun dismissPicker() {
        mainHandler.removeCallbacks(autoDismissPicker)
        val v = pickerView ?: return
        pickerView = null
        try {
            if (v.isAttachedToWindow) wm?.removeViewImmediate(v)
        } catch (_: Exception) {
            try { wm?.removeView(v) } catch (_: Exception) {}
        }
    }

    fun dismissUndoPill() {
        mainHandler.removeCallbacks(autoDismissUndo)
        val v = undoView ?: return
        undoView = null
        try {
            if (v.isAttachedToWindow) wm?.removeViewImmediate(v)
        } catch (_: Exception) {
            try { wm?.removeView(v) } catch (_: Exception) {}
        }
    }

    fun dismissAll() {
        dismissPicker()
        dismissUndoPill()
    }

    private fun glassDrawable(bgHex: String, radiusDp: Int, borderHex: String): GradientDrawable =
        GradientDrawable().apply {
            setColor(Color.parseColor(bgHex))
            cornerRadius = dp(radiusDp).toFloat()
            setStroke(dp(1), Color.parseColor(borderHex))
        }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).toInt()

    companion object {
        private const val GLASS_BG = "#F70B101B"
        private const val GLASS_BORDER = "#3D34D399"

        private val DIRECT_SHARE_APPS = setOf(
            "com.whatsapp",
            "com.whatsapp.w4b",
            "org.telegram.messenger",
            "com.google.android.gm"
        )
    }
}
