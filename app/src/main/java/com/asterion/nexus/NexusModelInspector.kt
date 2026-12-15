package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** One material and its actual embedded base texture at a time. Preview
 * illumination is a view setting, never an edit to the retained material. */
internal object NexusModelInspector {
    fun show(activity:Activity,survey:NexusGltfSurvey,digest:String,selected:Int,
             select:(Int)->Unit,lighting:(Int)->Unit) {
        val content=LinearLayout(activity).apply{orientation=LinearLayout.VERTICAL}
        val gap=NexusViewRoles.dp(content,16)
        content.setPadding(gap,gap/2,gap,gap)
        fun label(value:String="",heading:Boolean=false)=TextView(activity).apply{
            text=value
            setTextColor(if(heading)NexusViewRoles.TEXT else NexusViewRoles.MUTED)
            textSize=if(heading)17f else 14f
            setPadding(0,if(heading)gap else gap/2,0,gap/2)
            if(heading)isAccessibilityHeading=true
            content.addView(this,LinearLayout.LayoutParams(-1,-2))
        }
        fun actions()=LinearLayout(activity).also{row->
            row.gravity=Gravity.CENTER_VERTICAL
            content.addView(HorizontalScrollView(activity).apply{addView(row)})
        }
        fun button(row:LinearLayout,title:String,click:()->Unit)=Button(activity).apply{
            text=title;NexusViewRoles.action(this)
            setOnClickListener{click()}
            row.addView(this)
        }
        label(survey.summary)
        if(survey.lighting){
            label("Preview light",true)
            val row=actions()
            listOf("Front","Side","Rim").forEachIndexed{i,value->button(row,value){lighting(i)}}
            label("Changes only the viewer, not the material or export.")
        }
        if(survey.materialCount>0){
            var index=selected.coerceIn(0,survey.materialCount-1)
            val name=label(heading=true)
            val facts=label()
            val picture=ImageView(activity).apply{
                adjustViewBounds=true
                maxHeight=NexusViewRoles.dp(this,224)
                scaleType=ImageView.ScaleType.FIT_CENTER
                contentDescription="Embedded base color texture, before tint or lighting"
                content.addView(this,LinearLayout.LayoutParams(-1,-2))
            }
            val caption=label("Base color texture · reduced preview before tint")
            val row=actions()
            fun display(){
                val material=survey.material(index)
                name.text=material.title
                val chip=material.swatch?.let{
                    GradientDrawable().apply{
                        shape=GradientDrawable.RECTANGLE
                        setColor(it)
                        setStroke(1,NexusViewRoles.MUTED)
                        cornerRadius=gap/3f
                        setSize(gap*2,gap*2)
                    }
                }
                name.compoundDrawablePadding=gap/2
                name.setCompoundDrawablesRelativeWithIntrinsicBounds(chip,null,null,null)
                facts.text=material.text
                picture.setImageBitmap(material.picture)
                picture.visibility=if(material.picture!=null)View.VISIBLE else View.GONE
                caption.visibility=picture.visibility
                select(index)
            }
            if(survey.materialCount>1){
                button(row,"Previous material"){index=if(index==0)survey.materialCount-1 else index-1;display()}
                button(row,"Next material"){index=(index+1)%survey.materialCount;display()}
            }
            display()
        }
        label("Admitted preview · SHA-256",true)
        label(digest).setTextIsSelectable(true)
        label("This identifies the normalized GLB being inspected, including any selected motion. It is not a quality or origin certificate.")
        AlertDialog.Builder(activity).setTitle("Model inspector")
            .setView(ScrollView(activity).apply{addView(content)})
            .setPositiveButton("Close",null).show()
    }
}
