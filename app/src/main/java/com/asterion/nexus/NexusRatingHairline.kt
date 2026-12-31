package com.asterion.nexus

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.SeekBar
import com.ailm.android.runtime.PersonalRating
import kotlin.math.abs
import kotlin.math.roundToInt

/** One ungraduated score rail. An unassessed work has no thumb; the owner's
 * first deliberate gesture can still establish a judgement. */
internal class NexusRatingHairline(context:Context):SeekBar(context){
    private val dp=resources.displayMetrics.density
    private val ink=Paint(Paint.ANTI_ALIAS_FLAG)
    private var hasValue=false
    private var armed=false
    private var dragging=false
    private var downX=0f
    private val slop=ViewConfiguration.get(context).scaledTouchSlop
    var onRatingChange:((Int)->Unit)?=null
    init{
        background=null
        setPadding((12*dp).roundToInt(),0,(12*dp).roundToInt(),0)
        minHeight=(48*dp).roundToInt()
        setOnSeekBarChangeListener(object:OnSeekBarChangeListener{
            override fun onStartTrackingTouch(bar:SeekBar){}
            override fun onStopTrackingTouch(bar:SeekBar){}
            override fun onProgressChanged(bar:SeekBar,value:Int,fromUser:Boolean){
                if(fromUser){hasValue=true;invalidate();onRatingChange?.invoke(value)}
            }
        })
    }
    fun showValue(value:Int){hasValue=true;progress=value.coerceIn(0,max);invalidate()}
    fun clearValue(){hasValue=false;invalidate()}
    private fun start()=paddingLeft.toFloat()
    private fun finish()=(width-paddingRight).toFloat().coerceAtLeast(start()+1f)
    private fun xOf(value:Int)=start()+(finish()-start())*(value.toFloat()/max.coerceAtLeast(1))
    private fun fraction(x:Float)=(x-start())/(finish()-start())
    private fun valueOf(x:Float)=NexusRatingRailPolicy.drag(fraction(x))-PersonalRating.MIN
    private fun choose(value:Int){
        showValue(value)
        onRatingChange?.invoke(progress)
    }
    override fun onInitializeAccessibilityNodeInfo(info:android.view.accessibility.AccessibilityNodeInfo){
        super.onInitializeAccessibilityNodeInfo(info)
        if(!hasValue){
            // Do not announce a non-existent zero as the range's existing
            // value. An explicit accessibility increment can still rate.
            info.rangeInfo=null
            info.text="Rating assessment pending"
        }
    }
    override fun onDraw(canvas:Canvas){
        val y=height*.5f
        ink.color=Color.parseColor("#BDC8D0")
        ink.strokeWidth=dp
        ink.strokeCap=Paint.Cap.ROUND
        canvas.drawLine(start(),y,finish(),y,ink)
        if(hasValue){
            ink.color=Color.parseColor("#C2DFEF")
            canvas.drawCircle(xOf(progress),y,4.5f*dp,ink)
        }
    }
    override fun onTouchEvent(event:MotionEvent):Boolean{
        if(!isEnabled)return false
        when(event.actionMasked){
            MotionEvent.ACTION_DOWN->{
                armed=true;dragging=false;downX=event.x
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE->{
                if(!armed)return false
                if(abs(event.x-downX)>slop)dragging=true
                if(dragging)choose(valueOf(event.x))
                return true
            }
            MotionEvent.ACTION_UP->{
                if(!armed)return false
                val x=event.x
                if(dragging)choose(valueOf(x))
                else{
                    // Signed score policy never seeds a pending assessment
                    // with an invented neutral rating.
                    val signed=progress+PersonalRating.MIN
                    choose(NexusRatingRailPolicy.tap(signed.takeIf{hasValue},fraction(x))-PersonalRating.MIN)
                }
                armed=false;dragging=false
                parent?.requestDisallowInterceptTouchEvent(false)
                performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL->{
                armed=false;dragging=false
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return true
    }
    override fun performClick():Boolean{super.performClick();return true}
}
