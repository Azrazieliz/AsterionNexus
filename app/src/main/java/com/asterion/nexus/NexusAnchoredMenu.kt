package com.asterion.nexus

import android.graphics.Rect
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowInsets
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.window.SecureFlagPolicy

/** The anchor and the visible rectangle are both in the host window's
 * coordinates. The visual width of the floating button is not a menu bound. */
internal data class NexusMenuFrame(val visible: IntRect, val margin: Int) : PopupPositionProvider {
    private val horizontal = margin.coerceIn(0, visible.width / 4)
    private val vertical = margin.coerceIn(0, visible.height / 4)
    val availableWidth = visible.width - horizontal * 2
    val availableHeight = visible.height - vertical * 2

    override fun calculatePosition(
        anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection,
        popupContentSize: IntSize
    ): IntOffset {
        // Intersect coordinate bounds, not lengths. Adding windowSize to a
        // nonzero left/top extended a small popup window behind its right or
        // bottom edge after IME, split-window or inset changes.
        val left = (visible.left + horizontal).coerceIn(0, windowSize.width.coerceAtLeast(0))
        val top = (visible.top + vertical).coerceIn(0, windowSize.height.coerceAtLeast(0))
        val right = (visible.right - horizontal).coerceIn(left, windowSize.width.coerceAtLeast(left))
        val bottom = (visible.bottom - vertical).coerceIn(top, windowSize.height.coerceAtLeast(top))
        val w = popupContentSize.width
        val h = popupContentSize.height
        val start = if (layoutDirection == LayoutDirection.Ltr) anchorBounds.left else anchorBounds.right - w
        val end = if (layoutDirection == LayoutDirection.Ltr) anchorBounds.right - w else anchorBounds.left
        val x = when {
            start >= left && start + w <= right -> start
            end >= left && end + w <= right -> end
            else -> start.coerceIn(left, (right - w).coerceAtLeast(left))
        }
        val below = anchorBounds.bottom + vertical
        val above = anchorBounds.top - vertical - h
        val y = when {
            below + h <= bottom -> below
            above >= top -> above
            // A long list may overlap its trigger, never a system bar. Keep
            // both ends reachable through one independent scrolling surface.
            bottom - anchorBounds.bottom >= anchorBounds.top - top -> top
            else -> bottom - h
        }
        return IntOffset(x, y.coerceIn(top, (bottom - h).coerceAtLeast(top)))
    }
}

private fun visibleMenuWindow(host: View): IntRect? {
    val root = host.rootView
    if (!root.isLaidOut || root.width <= 0 || root.height <= 0) return null
    val origin = IntArray(2)
    root.getLocationOnScreen(origin)
    val frame = Rect()
    root.getWindowVisibleDisplayFrame(frame)
    frame.offset(-origin[0], -origin[1])
    val insets = root.rootWindowInsets?.getInsets(
        WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime()
    )
    if (!frame.intersect(insets?.left ?: 0, insets?.top ?: 0,
            root.width - (insets?.right ?: 0), root.height - (insets?.bottom ?: 0))) return null
    return IntRect(frame.left, frame.top, frame.right, frame.bottom)
}

/** A focusable, anchored overflow menu for edge-to-edge activity surfaces.
 * No scale-in from the corner of a 48dp button, second scroll parent,
 * half-expanded sheet state or screen-wide command dialog. */
@Composable
internal fun NexusAnchoredMenu(
    expanded: Boolean, onDismissRequest: () -> Unit, title: String, page: String = title,
    content: @Composable ColumnScope.() -> Unit
) {
    if (!expanded) return
    val host = LocalView.current
    val density = LocalDensity.current
    var bounds by remember(host) { mutableStateOf(visibleMenuWindow(host)) }
    DisposableEffect(host) {
        val observer = host.viewTreeObserver
        val listener = ViewTreeObserver.OnGlobalLayoutListener {
            bounds = visibleMenuWindow(host)
        }
        observer.addOnGlobalLayoutListener(listener)
        onDispose {
            if (observer.isAlive) observer.removeOnGlobalLayoutListener(listener)
        }
    }
    // Keep this submenu's offset during window recreation and while an
    // intermediate inset/layout update briefly has no visible menu frame.
    // Another submenu still starts with its own offset.
    val scroll = key(page) { rememberScrollState() }
    val visible = bounds ?: return
    val frame = NexusMenuFrame(visible, with(density) { 8.dp.roundToPx() })
    val width = with(density) { minOf(280.dp, frame.availableWidth.toDp()) }
    val height = with(density) { frame.availableHeight.toDp() }
    Popup(
        popupPositionProvider = frame,
        onDismissRequest = onDismissRequest,
        properties = PopupProperties(
            focusable = true, dismissOnBackPress = true, dismissOnClickOutside = true,
            securePolicy = SecureFlagPolicy.Inherit, excludeFromSystemGesture = false
        )
    ) {
        Surface(
            modifier = Modifier.width(width).heightIn(max = height).semantics { paneTitle = title },
            shape = RoundedCornerShape(18.dp), color = NexusVisual.raisedPanel,
            contentColor = NexusVisual.text, border = BorderStroke(1.dp, NexusVisual.border)
        ) {
            Column(
                Modifier.fillMaxWidth().drawWithContent {
                    drawContent()
                    val range = scroll.maxValue
                    if (range > 0 && range != Int.MAX_VALUE && size.height > 0f) {
                        val track = (size.height - 24.dp.toPx()).coerceAtLeast(0f)
                        val length = (track * size.height / (size.height + range))
                            .coerceAtLeast(20.dp.toPx()).coerceAtMost(track)
                        val x = if (layoutDirection == LayoutDirection.Ltr) size.width - 6.dp.toPx() else 3.dp.toPx()
                        val y = 12.dp.toPx() + (track - length) * scroll.value.toFloat() / range
                        drawRoundRect(NexusVisual.silver.copy(alpha = 0.72f),
                            Offset(x, y), Size(3.dp.toPx(), length), CornerRadius(2.dp.toPx()))
                    }
                }.verticalScroll(scroll).padding(vertical = 8.dp),
                content = content
            )
        }
    }
}
