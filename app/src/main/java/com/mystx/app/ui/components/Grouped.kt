package com.mystx.app.ui.components

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlinx.coroutines.launch

internal val Blue = Color(0xFF0A84FF)
internal val Mint = Color(0xFF199D61)
internal val Violet = Color(0xFF8053DF)
internal val Orange = Color(0xFFE88212)
internal val Rose = Color(0xFFE24079)
internal val DepthCurve = CubicBezierEasing(.32f, .72f, 0f, 1f)
internal val LocalTabTap = compositionLocalOf { 0 }

@Composable
internal fun tabScroll(): ScrollState {
    val state = rememberScrollState()
    val tap = LocalTabTap.current
    var prior by remember { mutableIntStateOf(tap) }
    LaunchedEffect(tap) {
        if (tap != prior) {
            prior = tap
            state.animateScrollTo(0, tween(300))
        }
    }
    return state
}

@Composable
internal fun Modifier.pressScale(source: MutableInteractionSource): Modifier {
    val down by source.collectIsPressedAsState()
    val zoom by animateFloatAsState(if (down) .97f else 1f, tween(150), label = "Press")
    return graphicsLayer {
        scaleX = zoom
        scaleY = zoom
    }
}

@Composable
internal fun SectionLabel(title: String) {
    Text(
        title.uppercase(),
        Modifier.padding(start = 10.dp, top = 16.dp, bottom = 8.dp),
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = .8.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun Group(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column(content = content)
    }
}

@Composable
internal fun Tile(icon: ImageVector, tint: Color, size: Dp = 34.dp) {
    Box(
        Modifier.size(size)
            .clip(RoundedCornerShape(size * .28f))
            .background(
                Brush.linearGradient(
                    listOf(lerp(tint, Color.White, .2f), tint, lerp(tint, Color.Black, .15f))
                )
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, Modifier.size(size * .61f), tint = Color.White)
    }
}

@Composable
internal fun Option(
    icon: ImageVector,
    tint: Color,
    title: String,
    detail: String = "",
    last: Boolean = false,
    value: String = "",
    locked: Boolean = false,
    onClick: () -> Unit,
) {
    val touch = remember { MutableInteractionSource() }
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 56.dp)
            .pressScale(touch)
            .clickable(touch, LocalIndication.current, role = Role.Button, onClick = onClick)
            .padding(horizontal = 15.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Tile(icon, tint)
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Medium, fontSize = 16.sp, lineHeight = 20.sp)
            if (detail.isNotBlank())
                Text(
                    detail,
                    fontSize = 13.sp,
                    lineHeight = 17.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
        }
        if (value.isNotBlank())
            Text(
                value,
                Modifier.widthIn(max = 108.dp),
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.primary,
            )
        if (locked)
            Icon(
                Icons.Default.Lock,
                "Saved",
                Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        Icon(
            Icons.Default.ChevronRight,
            null,
            Modifier.size(19.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (!last)
        HorizontalDivider(
            Modifier.padding(start = 61.dp),
            Dp.Hairline,
            MaterialTheme.colorScheme.outlineVariant,
        )
}

@Composable
internal fun Segments(labels: List<String>, selected: Int, choose: (Int) -> Unit) {
    BoxWithConstraints(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(13.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(3.dp)
    ) {
        val w = maxWidth / labels.size
        val x by animateDpAsState(w * selected, tween(200), label = "Selected tab")
        Box(
            Modifier.matchParentSize()
                .offset { IntOffset(x.roundToPx(), 0) }
                .wrapContentWidth(Alignment.Start)
                .width(w)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = .17f))
        )
        Row {
            labels.forEachIndexed { index, label ->
                val color by
                    animateColorAsState(
                        if (index == selected) MaterialTheme.colorScheme.onSurface
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        tween(150),
                        label = "Tab text",
                    )
                Box(
                    Modifier.weight(1f).heightIn(min = 39.dp).selectable(
                        index == selected,
                        role = Role.Tab,
                    ) {
                        choose(index)
                    },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = color)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DetailSheet(
    title: String,
    close: () -> Unit,
    canDismiss: Boolean = true,
    actionLabel: String = "Done",
    content: @Composable ColumnScope.() -> Unit,
) {
    val scope = rememberCoroutineScope()
    val allowed = rememberUpdatedState(canDismiss)
    val state =
        rememberModalBottomSheetState(
            skipPartiallyExpanded = true,
            confirmValueChange = { it != SheetValue.Hidden || allowed.value },
        )
    ModalBottomSheet(
        onDismissRequest = close,
        sheetState = state,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            Modifier.fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (title.isNotEmpty())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f), fontSize = 23.sp, fontWeight = FontWeight.Bold)
                    TextButton(
                        enabled = canDismiss,
                        onClick = {
                            scope.launch {
                                state.hide()
                                if (!state.isVisible) close()
                            }
                        },
                    ) {
                        Text(actionLabel)
                    }
                }
            content()
        }
    }
}

/** Keep whole labels visible on narrow screens and at larger font scales. */
@Composable
internal fun ChipRows(content: @Composable FlowRowScope.() -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        content = content,
    )
}

@Composable
internal fun SearchBox(value: String, hint: String, update: (String) -> Unit) {
    val fill = MaterialTheme.colorScheme.surface
    TextField(
        value,
        update,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        shape = RoundedCornerShape(14.dp),
        placeholder = { Text(hint) },
        leadingIcon = { Icon(Icons.Default.Search, null) },
        trailingIcon =
            if (value.isEmpty()) null
            else {
                { IconButton(onClick = { update("") }) { Icon(Icons.Default.Close, "Clear") } }
            },
        colors =
            TextFieldDefaults.colors(
                focusedContainerColor = fill,
                unfocusedContainerColor = fill,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
            ),
    )
}

@Composable
internal fun AuroraIcon(gift: Boolean) {
    Box(
        Modifier.size(if (gift) 76.dp else 96.dp)
            .clip(RoundedCornerShape(26))
            .background(
                Brush.linearGradient(
                    listOf(Color(0xFF16E7E7), Blue, Color(0xFF493CF1), Color(0xFFD851EA))
                )
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (gift) Icon(Icons.Default.CardGiftcard, null, Modifier.size(46.dp), Color.White)
        else
            androidx.compose.foundation.Canvas(Modifier.size(62.dp)) {
                val mark =
                    androidx.compose.ui.graphics.Path().apply {
                        moveTo(size.width * .08f, size.height * .8f)
                        lineTo(size.width * .35f, size.height * .2f)
                        lineTo(size.width * .5f, size.height * .78f)
                        lineTo(size.width * .88f, size.height * .2f)
                        lineTo(size.width * .88f, size.height * .8f)
                    }
                drawPath(
                    mark,
                    Color.White.copy(alpha = .9f),
                    style =
                        androidx.compose.ui.graphics.drawscope.Stroke(
                            width = 9.dp.toPx(),
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round,
                        ),
                )
            }
    }
}
