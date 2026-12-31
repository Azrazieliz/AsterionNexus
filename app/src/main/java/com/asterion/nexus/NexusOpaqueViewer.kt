package com.asterion.nexus

import android.graphics.drawable.ColorDrawable
import android.view.Window
import android.view.WindowManager
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/** Viewer windows own their entire opaque surface; parent gallery and its
 * asynchronous progress cannot appear through either system-bar region. */
internal fun configureNexusViewerWindow(window:Window){
    val charcoal=android.graphics.Color.rgb(14,16,19)
    window.setBackgroundDrawable(ColorDrawable(charcoal))
    window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
    // A dialog can be visible a frame before its Compose surface is drawn.
    // Black out the owner window as well as the dialog's own background.
    window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
    window.setDimAmount(1f)
    window.decorView.setBackgroundColor(charcoal)
    WindowCompat.setDecorFitsSystemWindows(window,false)
    window.statusBarColor=android.graphics.Color.TRANSPARENT
    window.navigationBarColor=android.graphics.Color.TRANSPARENT
    if(android.os.Build.VERSION.SDK_INT>=29){
        window.isStatusBarContrastEnforced=false
        window.isNavigationBarContrastEnforced=false
    }
    window.setLayout(WindowManager.LayoutParams.MATCH_PARENT,WindowManager.LayoutParams.MATCH_PARENT)
    WindowInsetsControllerCompat(window,window.decorView).apply{
        systemBarsBehavior=WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        isAppearanceLightStatusBars=false
        isAppearanceLightNavigationBars=false
        hide(WindowInsetsCompat.Type.systemBars())
    }
}
