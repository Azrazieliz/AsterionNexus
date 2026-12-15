package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import java.util.Locale

/** One reversible, object-space joint study. A palette can contain many
 * pivots: only inflate names for rows the spinner actually shows. */
internal object NexusPivotDialog {
    fun show(activity:Activity,rig:NexusPivotStudy.Rig,apply:(NexusPivotStudy.Turn)->Unit){
        val pad=NexusViewRoles.dp(android.view.View(activity),14)
        val layout=LinearLayout(activity).apply{
            orientation=LinearLayout.VERTICAL
            setPadding(pad,pad/2,pad,pad)
        }
        fun paragraph(title:String)=TextView(activity).apply{
            text=title;textSize=14f;setTextColor(NexusViewRoles.MUTED)
            setPadding(0,pad/2,0,pad/2)
            layout.addView(this)
        }
        val current=rig.turn()
        var joint=current.joint()
        val angles=intArrayOf(current.x(),current.y(),current.z())
        paragraph("Turn one pivot and its descendants from rest. The viewer reads all ${rig.sets()} skin-weight sets. This is not an animation, saved edit or rig qualification.")
        val spin=Spinner(activity)
        val options=rig.parents().size
        spin.contentDescription="Pivot in the model’s skin palette"
        spin.adapter=object:BaseAdapter(){
            override fun getCount()=options
            override fun getItem(position:Int)="pivot-$position"
            override fun getItemId(position:Int)=position.toLong()
            override fun getView(position:Int,old:View?,parent:ViewGroup):View=
                (old as? TextView ?:TextView(activity).apply{
                    minimumHeight=NexusViewRoles.dp(this,48)
                    gravity=Gravity.CENTER_VERTICAL
                    setPadding(pad,0,pad,0)
                    setTextColor(NexusViewRoles.TEXT);textSize=16f
                }).apply{text=getItem(position)}
        }
        spin.setSelection(joint)
        layout.addView(spin,LinearLayout.LayoutParams(-1,-2))
        val report=paragraph("")
        fun update(){
            val parent=rig.parents()[joint]
            val p=rig.pivots()
            val origin=String.format(Locale.getDefault(),"%.4g, %.4g, %.4g",p[3*joint],p[3*joint+1],p[3*joint+2])
            val weight=String.format(Locale.getDefault(),"%.2f%%",100.0*rig.strength()[joint]/rig.vertices())
            report.text=buildString{
                append(if(parent<0)"Root pivot" else "Parent · pivot-$parent")
                append("\nRest center · $origin")
                append("\nDirect influence · ${rig.affected()[joint]} / ${rig.vertices()} vertices")
                append("\nMean direct weight · $weight")
            }
        }
        update()
        spin.onItemSelectedListener=object:AdapterView.OnItemSelectedListener{
            override fun onNothingSelected(parent:AdapterView<*>?){}
            override fun onItemSelected(parent:AdapterView<*>?,view:View?,position:Int,id:Long){
                if(position in 0 until options){joint=position;update()}
            }
        }
        listOf("X","Y","Z").forEachIndexed{i,axis->
            val row=LinearLayout(activity).apply{gravity=Gravity.CENTER_VERTICAL}
            val angle=TextView(activity).apply{
                setTextColor(NexusViewRoles.TEXT);minEms=5;gravity=Gravity.END
                text="$axis · ${angles[i]}°"
            }
            val bar=SeekBar(activity).apply{
                max=360;progress=angles[i]+180
                minimumHeight=NexusViewRoles.dp(this,48)
                contentDescription="Turn about $axis, in degrees"
                stateDescription="${angles[i]}°"
                setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
                    override fun onStartTrackingTouch(bar:SeekBar){}
                    override fun onStopTrackingTouch(bar:SeekBar){}
                    override fun onProgressChanged(bar:SeekBar,value:Int,fromUser:Boolean){
                        angles[i]=value-180
                        angle.text="$axis · ${angles[i]}°"
                        bar.stateDescription="${angles[i]}°"
                    }
                })
            }
            row.addView(bar,LinearLayout.LayoutParams(0,-2,1f))
            row.addView(angle)
            layout.addView(row)
        }
        paragraph("Object axes · X, then Y, then Z. Preview reopens the exact source. The original stays untouched.")
        AlertDialog.Builder(activity).setTitle("Pose study")
            .setView(ScrollView(activity).apply{addView(layout)})
            .setNeutralButton("Rest"){_,_->apply(NexusPivotStudy.Turn(joint,0,0,0))}
            .setNegativeButton("Cancel",null)
            .setPositiveButton("Preview"){_,_->apply(NexusPivotStudy.Turn(joint,angles[0],angles[1],angles[2]))}
            .show()
    }
}
