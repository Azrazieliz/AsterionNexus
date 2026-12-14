package com.asterion.nexus

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.ailm.android.ui.theme.AsterionColors
import com.ailm.android.ui.theme.AsterionTheme

internal object NexusVisual {
    val canvas = AsterionColors.Canvas
    val panel = AsterionColors.Panel
    val raisedPanel = AsterionColors.Raised
    val border = AsterionColors.Divider
    val silver = AsterionColors.Silver
    val text = AsterionColors.Text
    val muted = AsterionColors.TextMuted
    val imageBackdrop = AsterionColors.Panel
    val accent = AsterionColors.Accent
    val selected = AsterionColors.Selected
    val error = AsterionColors.Error
}

@Composable
internal fun NexusSkin(content: @Composable () -> Unit) {
    AsterionTheme {
        Surface(Modifier.fillMaxSize(), color = NexusVisual.canvas, contentColor = NexusVisual.text) {
            content()
        }
    }
}
