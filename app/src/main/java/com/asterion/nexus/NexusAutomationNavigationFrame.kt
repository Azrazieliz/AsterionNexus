package com.asterion.nexus

import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.max

@Composable
internal fun NexusAutomationNavigationFrame(
    section:String,
    contextual:Boolean,
    onRoute:(String)->Unit,
    onOpen:(Uri,String,String,Int)->Unit,
    modifier:Modifier=Modifier
){
    val route by rememberUpdatedState(onRoute)
    val context by rememberUpdatedState(contextual)
    val swipe=if(contextual)Modifier else Modifier.pointerInput(section){
        awaitEachGesture {
            val down=awaitFirstDown(requireUnconsumed=false,pass=PointerEventPass.Initial)
            val recognition=NexusAutomationNavigation.Swipe(max(52.dp.toPx(),size.width*.15f),viewConfiguration.longPressTimeoutMillis)
            do{
                val e=awaitPointerEvent(PointerEventPass.Final)
                val point=e.changes.singleOrNull()
                if(point==null||point.id!=down.id||context)recognition.cancel()
                else{
                    val delta=point.position-down.position
                    // A clickable may consume DOWN/UP without owning motion.
                    // Actual consumed movement belongs to child viewers/sliders.
                    val consumedMove=point.isConsumed&&point.position!=point.previousPosition
                    val released=!point.pressed&&e.type==PointerEventType.Release
                    val dir=recognition.observe(delta.x,delta.y,point.uptimeMillis-down.uptimeMillis,
                        consumedMove,false,released)
                    if(dir!=0)NexusAutomationNavigation.adjacent(section,dir)?.let(route)
                }
            }while(e.changes.any{it.pressed})
        }
    }
    Column(modifier.fillMaxSize().background(NexusVisual.canvas).then(swipe)){
        if(!contextual){
            Row(Modifier.fillMaxWidth().height(52.dp).selectableGroup().padding(horizontal=14.dp),
                horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
                NexusAutomationNavigation.sections.forEach{item->
                    val active=item==section
                    Column(Modifier.weight(1f).fillMaxHeight().selectable(selected=active,role=Role.Tab,onClick={if(!active)route(item)}),
                        horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
                        Text(item,color=if(active)NexusVisual.text else NexusVisual.muted,fontSize=13.sp,
                            fontWeight=if(active)FontWeight.SemiBold else FontWeight.Normal)
                        Spacer(Modifier.height(6.dp))
                        Canvas(Modifier.size(4.dp)){drawCircle(if(active)NexusVisual.accent else Color.Transparent)}
                    }
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()){
            when(section){
                "Activity"->NexusAutomationActivityPane(onRoute,onOpen)
                "Review"->NexusAutomationReviewPane(onRoute)
                "Tiers"->NexusAutomationTiersPane(Modifier.fillMaxSize())
                "Laboratory"->NexusAutomationLabPane(Modifier.fillMaxSize())
            }
        }
    }
}
