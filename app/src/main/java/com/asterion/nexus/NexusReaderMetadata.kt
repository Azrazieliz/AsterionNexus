package com.asterion.nexus

import android.app.Activity
import android.net.Uri
import android.view.View
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy

/** Reuse the real Nexus metadata, rating and file-action surface. No
 * independent reader metadata or rating authority is introduced. */
internal object NexusReaderMetadata {
    @JvmStatic fun create(activity:Activity,uri:Uri,mime:String,title:String,
                           horizontal:Boolean,close:Runnable):View =
        ComposeView(activity).apply{
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent{
                NexusSkin{
                    // Details, rating and actions are one connected reader overlay.
                    // Keep the opened URI fixed; closing the overlay discards pane state.
                    var pane by remember(uri){mutableStateOf(NexusViewerPane.Details)}
                    NexusViewerMetadata(activity,NexusGalleryItem(uri.toString(),uri,mime,title),
                        Modifier.fillMaxSize(),horizontal,pane=pane,onPane={pane=it},onClose=close::run)
                }
            }
        }
}
