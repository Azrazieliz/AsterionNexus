package com.asterion.nexus

import android.app.Activity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

/** Android views and Java use the shared roles, not a parallel ARGB theme.
 * Never apply the palette to the artwork, rendered pages or model material. */
internal object NexusViewRoles {
    @JvmField val CANVAS=NexusVisual.canvas.toArgb()
    @JvmField val PANEL=NexusVisual.panel.toArgb()
    @JvmField val RAISED=NexusVisual.raisedPanel.toArgb()
    @JvmField val BORDER=NexusVisual.border.toArgb()
    @JvmField val TEXT=NexusVisual.text.toArgb()
    @JvmField val MUTED=NexusVisual.muted.toArgb()
    @JvmField val ACCENT=NexusVisual.accent.toArgb()
    @JvmField val OVERLAY=NexusVisual.canvas.copy(alpha=.93f).toArgb()

    @JvmStatic fun dp(view:View,value:Int)=(view.resources.displayMetrics.density*value+.5f).toInt()

    /** Controls-only roots. Media surfaces that draw to the display edges
     * retain their own inset and gesture contracts. Don't double-pad on IME. */
    @JvmStatic fun install(activity:Activity,root:View){
        val l=root.paddingLeft;val t=root.paddingTop;val r=root.paddingRight;val b=root.paddingBottom
        WindowCompat.setDecorFitsSystemWindows(activity.window,false)
        ViewCompat.setOnApplyWindowInsetsListener(root){view,insets->
            val safe=insets.getInsets(WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            view.setPadding(l+safe.left,t+safe.top,r+safe.right,b+safe.bottom)
            insets
        }
        activity.setContentView(root)
        ViewCompat.requestApplyInsets(root)
    }

    @JvmStatic fun action(view:TextView){
        view.minHeight=maxOf(view.minHeight,dp(view,48))
        view.minWidth=maxOf(view.minWidth,dp(view,48))
        view.isFocusable=true
        view.accessibilityDelegate=object:View.AccessibilityDelegate(){
            override fun onInitializeAccessibilityNodeInfo(host:View,info:AccessibilityNodeInfo){
                super.onInitializeAccessibilityNodeInfo(host,info)
                info.className=Button::class.java.name
            }
        }
    }
}
