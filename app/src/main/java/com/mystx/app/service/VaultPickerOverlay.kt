package com.mystx.app.service

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.mystx.app.model.MystxVaultStore
import com.mystx.app.model.VaultItem
import com.mystx.app.model.VaultItemType

/**
 * Floating Obsidian Emerald overlays for:
 * 1. Multi-slot `@vault` Picker (`@mail`, `@addr`, `@upi`, `@upiqr`, `@resume`, `@pan`, custom `@tags`)
 * 2. 3-Second Post-AI `↩ Undo` Floating Pill right after any `/` AI command replaces text.
 *
 * Uses TYPE_ACCESSIBILITY_OVERLAY so zero extra Display-over-other-apps permission is required.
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
                background = roundedBg("#F212161E", 16, "#34D399")
                setPadding(dp(12), dp(10), dp(12), dp(10))
                elevation = dp(10).toFloat()
            }

            // Header row
            val header = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(2), 0, dp(2), dp(8))
            }
            header.addView(
                TextView(context).apply {
                    text = "Mystx Vault · $tag (${items.size})"
                    setTextColor(Color.parseColor("#34D399"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    typeface = Typeface.DEFAULT_BOLD
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
            )
            header.addView(
                TextView(context).apply {
                    text = "✕"
                    setTextColor(Color.parseColor("#94A3B8"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    setPadding(dp(8), dp(2), dp(4), dp(2))
                    setOnClickListener { dismissPicker() }
                }
            )
            card.addView(header)

            val scroll = ScrollView(context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            val listCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

            items.take(8).forEach { item ->
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    background = roundedBg("#1E2430", 10, "#2E3748")
                    setPadding(dp(10), dp(8), dp(10), dp(8))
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
                val icon = when (item.type) {
                    VaultItemType.FILE_PDF -> "📄 "
                    VaultItemType.IMAGE_QR -> "📱 "
                    VaultItemType.TEXT -> "⚡ "
                }
                row.addView(
                    TextView(context).apply {
                        text = "$icon${item.label}"
                        setTextColor(Color.parseColor("#F8FAFC"))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                        typeface = Typeface.DEFAULT_BOLD
                    }
                )
                row.addView(
                    TextView(context).apply {
                        text = if (item.type == VaultItemType.TEXT) item.value else "Tap to send into chat"
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        setTextColor(Color.parseColor("#94A3B8"))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                    }
                )
                listCol.addView(row)
            }

            scroll.addView(listCol)
            card.addView(scroll)

            val params = WindowManager.LayoutParams(
                dp(290),
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = dp(92)
            }

            try {
                manager.addView(card, params)
                pickerView = card
                mainHandler.removeCallbacks(autoDismissPicker)
                mainHandler.postDelayed(autoDismissPicker, 15_000L)
            } catch (_: Exception) {
                pickerView = null
            }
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
                background = roundedBg("#F011161F", 22, "#10B981")
                setPadding(dp(14), dp(8), dp(14), dp(8))
                elevation = dp(8).toFloat()
            }

            bar.addView(
                TextView(context).apply {
                    text = "Mystx Done ✓"
                    setTextColor(Color.parseColor("#A7F3D0"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(0, 0, dp(10), 0)
                }
            )

            bar.addView(
                TextView(context).apply {
                    text = "↩ Undo"
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    typeface = Typeface.DEFAULT_BOLD
                    background = roundedBg("#10B981", 14, null)
                    setPadding(dp(11), dp(4), dp(11), dp(4))
                    setOnClickListener {
                        dismissUndoPill()
                        onUndo()
                    }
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
                y = dp(68)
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

    private fun launchFileShare(item: VaultItem, targetPackage: String?) {
        val uri = vaultStore.getShareableUri(item) ?: return
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = item.mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            if (!targetPackage.isNullOrBlank() && targetPackage in DIRECT_SHARE_APPS) {
                setPackage(targetPackage)
            }
        }
        try {
            context.startActivity(shareIntent)
        } catch (_: Exception) {
            try {
                shareIntent.setPackage(null)
                val chooser = Intent.createChooser(shareIntent, "Send ${item.label}").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(chooser)
            } catch (_: Exception) {
            }
        }
    }

    fun dismissPicker() {
        mainHandler.removeCallbacks(autoDismissPicker)
        val v = pickerView ?: return
        pickerView = null
        try {
            wm?.removeViewImmediate(v)
        } catch (_: Exception) {
            try { wm?.removeView(v) } catch (_: Exception) {}
        }
    }

    fun dismissUndoPill() {
        mainHandler.removeCallbacks(autoDismissUndo)
        val v = undoView ?: return
        undoView = null
        try {
            wm?.removeViewImmediate(v)
        } catch (_: Exception) {
            try { wm?.removeView(v) } catch (_: Exception) {}
        }
    }

    fun dismissAll() {
        dismissPicker()
        dismissUndoPill()
    }

    private fun roundedBg(bgHex: String, radiusDp: Int, borderHex: String?): GradientDrawable =
        GradientDrawable().apply {
            setColor(Color.parseColor(bgHex))
            cornerRadius = dp(radiusDp).toFloat()
            if (borderHex != null) {
                setStroke(dp(1), Color.parseColor(borderHex))
            }
        }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).toInt()

    companion object {
        private val DIRECT_SHARE_APPS = setOf(
            "com.whatsapp",
            "com.whatsapp.w4b",
            "com.instagram.android",
            "org.telegram.messenger",
            "com.google.android.gm"
        )
    }
}
