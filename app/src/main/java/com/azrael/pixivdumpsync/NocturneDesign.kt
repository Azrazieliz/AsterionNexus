package com.azrael.pixivdumpsync

import android.content.Context
import androidx.compose.ui.graphics.toArgb
import com.asterion.nexus.NexusVisual
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView

/** Shared visual language for Asterion Downloader's source hub, galleries and transfers. */
object NocturneDesign {
    // Legacy panels consume the very same roles as the shell, not a second
    // near-match palette. Keep artwork, source logos and media unfiltered.
    val background = NexusVisual.canvas.toArgb()
    val surface = NexusVisual.panel.toArgb()
    val raised = NexusVisual.raisedPanel.toArgb()
    val soft = NexusVisual.selected.toArgb()
    val border = NexusVisual.border.toArgb()
    val primary = NexusVisual.accent.toArgb()
    val violet = primary
    val white = NexusVisual.text.toArgb()
    val secondary = NexusVisual.silver.toArgb()
    val subdued = NexusVisual.muted.toArgb()
    val danger = NexusVisual.error.toArgb()
    val pixivBlue = primary
    val xCyan = primary
    val cosplayRose = primary
    val gamesTeal = primary
    val booksGold = primary
    val assetsLilac = primary
    fun compact(context: Context): Boolean = context
        .getSharedPreferences("asterion_display",0).getBoolean("compact",true)
    fun largeCovers(context: Context): Boolean = context
        .getSharedPreferences("asterion_display",0).getBoolean("large_covers",false)
    fun showPreviews(context: Context): Boolean = context
        .getSharedPreferences("asterion_display",0).getBoolean("previews",true)


    fun px(context: Context, dp: Int): Int =
        (dp * context.resources.displayMetrics.density).toInt()

    fun shape(context: Context, color: Int = surface, corner: Int = 22,
              outline: Int = border): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = px(context, corner).toFloat()
            setStroke(px(context, 1), outline)
        }

    fun touch(context: Context, color: Int = surface, corner: Int = 22,
              outline: Int = border): RippleDrawable =
        RippleDrawable(ColorStateList.valueOf(Color.argb(48, 223, 224, 227)),
            shape(context, color, corner, outline), null)

    fun text(context: Context, label: String, sp: Float, color: Int = white,
             heavy: Boolean = false): TextView = TextView(context).apply {
        text = label
        textSize = sp.coerceAtLeast(12f)
        setTextColor(color)
        includeFontPadding = true
        typeface = Typeface.create(if (heavy) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
    }

    fun eyebrow(context: Context, label: String): TextView =
        text(context, label.uppercase(), 11f, subdued, true).apply {
            letterSpacing = .13f
        }

    fun card(context: Context, padding: Int = 18): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val inset=if(padding==18 && compact(context))14 else padding
            setPadding(px(context,inset),px(context,inset),
                px(context,inset),px(context,inset))
            background = shape(context,surface,if(compact(context))8 else 12,surface)
        }

    fun space(context: Context, dp: Int) = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(1, px(context, dp))
    }

    fun action(context: Context, label: String, primaryAction: Boolean = false,
               onTap: () -> Unit): TextView = text(context, label, 14f,
        if (primaryAction) background else white, true).apply {
        gravity = Gravity.CENTER
        minHeight = px(context, 48)
        setPadding(px(context, 14), px(context, 10), px(context, 14), px(context, 10))
        minWidth = px(context, 48)
        background = touch(context, if (primaryAction) primary else Color.TRANSPARENT, 10,
            if (primaryAction) primary else Color.TRANSPARENT)
        setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(subdued,if(primaryAction) NocturneDesign.background else white)))
        setAccessibilityDelegate(object:View.AccessibilityDelegate(){
            override fun onInitializeAccessibilityNodeInfo(host:View,info:android.view.accessibility.AccessibilityNodeInfo){
                super.onInitializeAccessibilityNodeInfo(host,info)
                info.className=android.widget.Button::class.java.name
            }
        })
        isClickable = true
        isFocusable = true
        setOnClickListener { onTap() }
    }

    fun chip(context: Context, label: String, selected: Boolean = false,
             onTap: () -> Unit): TextView = text(context, label, 13f,
        if (selected) background else secondary, selected).apply {
        gravity = Gravity.CENTER
        minHeight = px(context, 48)
        setPadding(px(context, 14), px(context, 10), px(context, 14), px(context, 10))
        background = touch(context, if (selected) primary else raised, 18,
            if (selected) primary else border)
        isClickable = true
        isFocusable = true
        setOnClickListener { onTap() }
    }

    fun row(context: Context): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    fun lp(context: Context, top: Int = 0, bottom: Int = 0):
            LinearLayout.LayoutParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = px(context, top)
        bottomMargin = px(context, bottom)
    }

    fun weighted(context: Context, left: View, right: View, gap: Int = 10):
            LinearLayout = row(context).apply {
        addView(left, LinearLayout.LayoutParams(0, -2, 1f))
        addView(right, LinearLayout.LayoutParams(0, -2, 1f).apply {
            leftMargin = px(context, gap)
        })
    }

    /** Two equal-width specialist cards, with a reserved second column on odd rows. */
    fun appendTwoColumn(parent: LinearLayout, card: View, gap: Int = 8) {
        val context=parent.context
        val config=context.resources.configuration
        if(config.screenWidthDp<355||config.fontScale>=1.35f||largeCovers(context)){
            parent.addView(card,lp(context,gap))
            return
        }
        val last=parent.getChildAt(parent.childCount-1) as? LinearLayout
        val row=if(last?.tag=="nexus-two-column-row" && last.getChildAt(1)?.tag=="nexus-column-space"){
            last.removeViewAt(1);last
        }else row(context).apply {
            tag="nexus-two-column-row"
            gravity=Gravity.TOP
            parent.addView(this,lp(context,gap))
        }
        row.addView(card,LinearLayout.LayoutParams(0,-2,1f).apply{
            if(row.childCount==1)leftMargin=px(context,gap)
        })
        if(row.childCount==1)row.addView(View(context).apply{tag="nexus-column-space"},
            LinearLayout.LayoutParams(0,1,1f).apply{leftMargin=px(context,gap)})
    }

    fun brandMark(context: Context, dp: Int = 44): android.widget.ImageView =
        android.widget.ImageView(context).apply {
            setImageResource(R.drawable.ic_asterion_nexus)
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(px(context, dp), px(context, dp))
            contentDescription = "Asterion Nexus logo"
        }
}
