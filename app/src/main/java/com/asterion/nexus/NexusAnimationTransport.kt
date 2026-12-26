package com.asterion.nexus

import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import kotlin.math.roundToInt

/** A shot-local alternative for drawing guidance, never an update to an
 * existing reviewed two-endpoint contract. The native E04 artwork head
 * is the sole source of descriptors; they never enter the editable file. */
internal data class E04Transport(val strength:Int){
    init{require(strength in 1..100)}
    fun json()=JSONObject().put("schema",SCHEMA).put("strength",strength)
    fun verified(row:JSONObject,frames:Int):JSONObject{
        val report=row.getJSONObject("transport")
        val n=report.getInt("windows")
        require(n in 1..frames)
        val shape=grid(report)
        val capacity=Math.multiplyExact(shape[0].toLong(),shape[1].toLong())
        val pairs=report.getLong("paired")
        val moved=report.getLong("moving")
        val changed=report.getLong("changed")
        val all=Math.multiplyExact(capacity,n.toLong())
        require(pairs in 0..all&&moved in 0..pairs&&changed in 0..volume(all,shape)&&(changed==0L||moved>0L))
        val digest=report.getString("windowDigest")
        require(p.sha.matches(digest))
        return summary(shape,n,pairs,moved,changed,digest).also{require(p.same(it,report))}
    }
    private fun summary(shape:List<Int>,windows:Int,pairs:Long,moved:Long,changed:Long,digest:String)=json()
        .put("grid",JSONArray(shape)).put("windows",windows).put("paired",pairs).put("moving",moved)
        .put("changed",changed).put("windowDigest",digest).put("qualityAccepted",false)
    /** Rejoin the exact fitted interval, request, evidence and plate on
     * cache hits as on misses. Count candidate feature changes, not pixels
     * or confirmed identities. The digest includes order and repetitions. */
    class Witness(private val config:E04Transport){
        private var windows=0
        private var pairs=0L
        private var moved=0L
        private var changed=0L
        private var shape:List<Int>?=null
        private val digest=MessageDigest.getInstance("SHA-256")
        fun observe(key:String,blob:String,request:JSONObject,row:JSONObject){
            require(p.sha.matches(key)&&p.sha.matches(blob)&&p.same(request.getJSONObject("transport"),config.json()))
            val keys=request.getJSONObject("keys")
            val offset=keys.getInt("offset")
            val duration=keys.getInt("duration")
            require(keys.has("to")&&duration>=2&&offset in 0 until duration)
            require(row.get("schema")==SCHEMA&&row.get("strength")==config.strength&&
                row.get("offset")==offset&&row.get("duration")==duration)
            val layout=grid(row)
            require(shape==null||shape==layout)
            val n=Math.multiplyExact(layout[0].toLong(),layout[1].toLong())
            val paired=p.integer(row,"paired",0L,n)
            val moving=p.integer(row,"moving",0L,paired)
            val adjusted=p.integer(row,"changed",0L,volume(n,layout))
            require(adjusted==0L||moving>0L)
            if(duration==2||duration-offset<=1)require(paired==0L)
            val clean=config.json().put("grid",JSONArray(layout)).put("offset",offset).put("duration",duration)
                .put("paired",paired).put("moving",moving).put("changed",adjusted)
            require(p.same(clean,row))
            digest.update(p.utf8(key+blob+p.digest(clean)))
            shape=layout;windows=Math.addExact(windows,1)
            pairs=Math.addExact(pairs,paired);moved=Math.addExact(moved,moving);changed=Math.addExact(changed,adjusted)
        }
        fun finish()=config.summary(checkNotNull(shape),windows,pairs,moved,changed,p.hex(digest.digest()))
    }
    companion object{
        const val SCHEMA="e04.reciprocal-latent/1"
        private val p=NexusCorpusProtocol
        private fun grid(row:JSONObject):List<Int>{
            val values=row.getJSONArray("grid")
            require(values.length()==4)
            return List(4){(values.get(it) as Int).also{size->require(size>0)}}
        }
        private fun volume(spatial:Long,grid:List<Int>)=
            Math.multiplyExact(Math.multiplyExact(spatial,grid[2].toLong()),grid[3].toLong())
        fun read(row:JSONObject)=E04Transport(row.get("strength") as Int).also{require(p.same(row,it.json()))}
    }
}

@Composable internal fun AnimationTransportEditor(shot:E04Shot,enabled:Boolean,update:(E04Shot)->Unit){
    val current=shot.transport
    val original=shot.originalKeys.size>=2&&shot.originalKeys.last().frame==shot.frames-1&&shot.frames>shot.originalKeys.size
    if(shot.keyOut==null&&current==null&&!original)return
    val space=original||shot.keyIn!=null&&shot.keyOut!=null&&shot.frames>shot.drawings.size+2
    Row(verticalAlignment=Alignment.CenterVertically){
        Checkbox(checked=current!=null,enabled=enabled&&(space||current!=null),
            onCheckedChange={on->update(shot.copy(transport=if(on)E04Transport(70)else null))})
        Text("Follow features between drawings")
    }
    if(!space)Text("Leave at least one free frame between drawings.",color=MaterialTheme.colorScheme.onSurfaceVariant)
    if(current!=null){
        Text("Motion guidance · "+current.strength+"%")
        Slider(current.strength.toFloat(),{update(shot.copy(transport=E04Transport(it.roundToInt())))},
            enabled=enabled,valueRange=1f..100f)
        Text("Animation compares the last scene plate with the next drawing in both directions. Unclear matches keep ordinary guidance. This uses more memory and time, and cannot guarantee identity or pose.")
    }
}
