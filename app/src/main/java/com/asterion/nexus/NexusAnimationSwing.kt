package com.asterion.nexus

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.roundToInt

/** Relative to the original artwork, like the hinge pivot. The visible
 * mesh is not treated as a measured mass distribution. */
internal data class E04Swing(
    val mass:E04Point,val periodMs:Int=650,val damping:Int=380,val limit:Int=50
){
    init{require(periodMs>0&&damping in 0..1000&&limit in 1..180)}
    fun json()=JSONObject().put("schema",SCHEMA).put("mass",mass.json()).put("periodMs",periodMs)
        .put("damping",damping).put("limit",limit)

    /** No private continuation state is necessary to edit or replay. */
    fun verified(stage:JSONObject,fps:Int,frames:Int):JSONObject{
        val p=NexusCorpusProtocol
        val row=stage.getJSONObject("swing")
        require(row.get("schema")==SCHEMA&&row.get("fps")==fps&&row.get("frames")==frames)
        val input=row.getString("origin");val digest=row.getString("motionSha256")
        val peak=row.getDouble("peakDegrees");val hits=row.getInt("limitFrames")
        require(p.sha.matches(input)&&p.sha.matches(digest)&&input!=digest&&hits in 0..frames&&
            peak in 0.0..(limit+1e-9)&&p.same(json(),row.getJSONObject("settings")))
        return summary(fps,frames,input,digest,peak,hits)
    }
    fun summary(fps:Int,frames:Int,origin:String,digest:String,peak:Double,hits:Int)=JSONObject()
        .put("schema",SCHEMA).put("fps",fps).put("frames",frames).put("settings",json())
        .put("origin",origin).put("motionSha256",digest).put("peakDegrees",peak).put("limitFrames",hits)
    companion object{
        const val SCHEMA="e04.swing/1"
        fun read(row:JSONObject):E04Swing{
            val pair=row.getJSONArray("mass")
            val value=E04Swing(E04Point(pair.getDouble(0),pair.getDouble(1)),row.get("periodMs") as Int,
                row.get("damping") as Int,row.get("limit") as Int)
            require(NexusCorpusProtocol.same(value.json(),row))
            return value
        }
    }
}

/** One carry per independently posed layer. The immutable authored
 * request and the fitted native hinge have separate identities. Each
 * learned window and each E03 depth page starts with the same carry;
 * only the final composite advances it, exactly once. */
internal class E04SwingWindow(
    private val settings:E04Swing,private val fps:Int,private val origin:String
){
    private val p=NexusCorpusProtocol
    private var digest=origin
    private var cursor=0
    private var state:String?=null
    private var seal:String?=null
    private var peak=0.0
    private var hits=0
    init{require(fps in 1..65535&&p.sha.matches(origin))}
    fun attach(layer:JSONObject,offset:Int){
        require(cursor==offset&&((offset==0)==(state==null)))
        layer.getJSONObject("joint").getJSONObject("swing")
            .put("fps",fps).put("origin",origin).put("start",digest).put("offset",offset)
            .put("state",state).put("seal",seal)
    }
    fun observe(row:JSONObject,count:Int){
        require(count>0&&row.get("schema")==E04Swing.SCHEMA&&row.get("offset")==cursor&&
            row.get("frames")==count&&row.get("origin")==origin&&row.get("start")==digest)
        val end=row.getString("end");val values=row.getString("state")
        val reached=row.getInt("limitFrames")
        val excursion=row.getDouble("peakDegrees")
        require(p.sha.matches(end)&&digest!=end&&reached in 0..count&&excursion in 0.0..(settings.limit+1e-9))
        val next=Math.addExact(cursor,count)
        val bytes=NexusAnimationSequence.unpack(values,48)
        val packed=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        repeat(6){require(packed.double.isFinite())}
        val hash=MessageDigest.getInstance("SHA-256")
        hash.update(NexusAnimationSequence.unpack(origin,32))
        hash.update(NexusAnimationSequence.unpack(end,32))
        hash.update(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(next).array())
        val proof=p.hex(hash.digest(bytes))
        require(proof==row.get("seal")){"The returning hinge pose no longer belongs to this shot window"}
        peak=maxOf(peak,excursion);hits=Math.addExact(hits,reached)
        cursor=next;state=values;seal=proof;digest=end
    }
    fun finish(frames:Int):JSONObject{
        require(frames>0&&cursor==frames&&state!=null)
        return settings.summary(fps,cursor,origin,digest,peak,hits)
    }
}

@Composable internal fun AnimationSwingEditor(
    layer:E04Layer,link:E04Joint,enabled:Boolean,edit:(E04Layer)->Unit
){
    val swing=link.swing
    fun set(next:E04Swing?)=edit(layer.copy(joint=link.copy(swing=next)))
    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
        Switch(checked=swing!=null,enabled=enabled,onCheckedChange={on->
            val mass=E04Point(0.5,if(link.pivot.v<0.5)0.9 else 0.1)
            set(if(on)E04Swing(mass)else null)
        })
        Text("Swing after movement")
    }
    if(swing==null)return
    Text("Tap the point that should feel heaviest. Moving the parent tugs it in the opposite direction. The roll keys and linked sound give it a moving rest angle. Each shot starts at rest.")
    AnimationArtPoints(layer,enabled,edit,swing.mass){set(swing.copy(mass=it))}
    if(swing.mass==link.pivot)Text("Separate the weight from the pivot.",color=MaterialTheme.colorScheme.error)
    var period by remember(layer.id,swing.periodMs){mutableStateOf(swing.periodMs.toString())}
    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
        val ms=period.toIntOrNull()?.takeIf{it>0}
        OutlinedTextField(period,{period=it},androidx.compose.ui.Modifier.weight(1f),singleLine=true,
            enabled=enabled,label={Text("Natural period · ms")})
        TextButton(enabled=enabled&&ms!=null&&ms!=swing.periodMs,onClick={if(ms!=null)set(swing.copy(periodMs=ms))}){Text("Apply")}
    }
    Slider(swing.periodMs.toFloat(),{set(swing.copy(periodMs=it.roundToInt()))},
        valueRange=1f..maxOf(3000f,swing.periodMs.toFloat()),enabled=enabled)
    Text("Damping · "+swing.damping+"‰ of critical")
    Slider(swing.damping.toFloat(),{set(swing.copy(damping=it.roundToInt()))},valueRange=0f..1000f,enabled=enabled)
    Text("Travel from keyed angle · ±"+swing.limit+"°")
    Slider(swing.limit.toFloat(),{set(swing.copy(limit=it.roundToInt()))},valueRange=1f..180f,enabled=enabled)
    Text("A planar spring, not cloth or collision simulation. A period shorter than a few displayed frames can hide the swing.",
        style=MaterialTheme.typography.bodySmall)
}
