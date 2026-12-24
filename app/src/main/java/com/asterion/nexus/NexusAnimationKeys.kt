package com.asterion.nexus

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject

/** One authored plate on the local shot clock. The artwork remains an
 * immutable E01/E02 result, not training evidence or a new File. */
internal data class E04Drawing(val frame:Int,val art:E04Artwork){
    fun json(publicView:Boolean=false)=JSONObject().put("frame",frame).put("art",art.json().apply{
        if(publicView){remove("result");remove("file")}
    })
    companion object {
        fun read(row:JSONObject)=E04Drawing(row.getInt("frame"),E04Artwork.read(row.getJSONObject("art")))
    }
}

/** One bracket at a time on the existing E04 source-encode / flow-source
 * path. A shared drawing is emitted exactly once, then becomes the prior
 * boundary for the next interval. Do not recycle the unused decoder tail:
 * it has already crossed the key and is not part of the actual sequence. */
internal class NexusAnimationKeys(
    private val shot:E04Shot,private val stride:Int,
    private val independentlyBracketed:Boolean=false,
    private val sampleOriginal:((E04Original)->ByteArray)?=null,
    private val sample:(E04Artwork)->ByteArray
){
    private var cursor=0
    private var start=0
    private var until=shot.frames
    private var ordinal=0
    private var opening:ByteArray?=null
    private var closing:ByteArray?=null
    private var interval:JSONObject?=null
    private val marks=JSONArray()
    private var first:String?=null
    private var last:String?=null
    private data class Input(val frame:Int,val sha:String,val raster:()->ByteArray)
    private val direct=shot.originalKeys.isNotEmpty()
    private val openingInput=if(direct)shot.originalKeys.first().let{key->Input(0,key.original.sha){checkNotNull(sampleOriginal)(key.original)}}
        else shot.keyIn?.let{Input(0,it.sha){sample(it)}}
    private val interior=if(direct)shot.originalKeys.drop(1).filter{it.frame<shot.frames-1}.map{key->Input(key.frame,key.original.sha){checkNotNull(sampleOriginal)(key.original)}}
        else shot.drawings.map{key->Input(key.frame,key.art.sha){sample(key.art)}}
    private val endingInput=if(direct)shot.originalKeys.drop(1).lastOrNull()?.takeIf{it.frame==shot.frames-1}?.let{key->Input(key.frame,key.original.sha){checkNotNull(sampleOriginal)(key.original)}}
        else shot.keyOut?.let{Input(shot.frames-1,it.sha){sample(it)}}
    private fun read(input:Input)=input.raster().also{require(it.size==stride)}

    fun attach(request:JSONObject,offset:Int){
        require(offset==cursor&&offset in 0 until shot.frames)
        val initial=openingInput?:return
        if(interval==null){
            if(offset==0){
                opening=read(initial)
            }else{
                start=interior[ordinal-1].frame
                require(start+1==offset)
                opening=checkNotNull(closing)
                closing=null
            }
            val next=interior.getOrNull(ordinal)
            until=if(next==null)shot.frames else next.frame+1
            require(until>offset)
            closing=(next?:endingInput)?.let(::read)
            if(independentlyBracketed){
                require(offset==0&&next==null&&stride%4==0)
                val a=checkNotNull(opening);val z=checkNotNull(closing)
                require((0 until stride step 4).any{k->
                    a[k+3]!=z[k+3]||a[k+3].toInt()!=0&&(a[k]!=z[k]||a[k+1]!=z[k+1]||a[k+2]!=z[k+2])
                }){"Use visibly different drawings at the native frame size."}
            }
            interval=JSONObject().put("from",NexusAnimationSequence.hex(checkNotNull(opening)))
                .put("to",closing?.let{NexusAnimationSequence.hex(it)}).put("duration",until-start)
        }
        request.put("keys",checkNotNull(interval).put("offset",offset-start))
    }

    fun emitted(raw:ByteArray):ByteArray{
        require(raw.isNotEmpty()&&raw.size%stride==0)
        val count=minOf(until-cursor,raw.size/stride)
        require(count>0)
        val used=raw.copyOf(count*stride)
        if(cursor==0)opening?.let{plate->
            require(used.copyOfRange(0,stride).contentEquals(plate)){"E04 missed the opening drawing"}
            first=NexusAnimationSequence.sha(plate)
        }
        cursor+=count
        if(cursor==until){
            closing?.let{plate->
                require(used.copyOfRange(used.size-stride,used.size).contentEquals(plate)){"E04 missed the drawing at frame "+(cursor-1)}
                val digest=NexusAnimationSequence.sha(plate)
                if(cursor==shot.frames)last=digest else{
                    val key=interior[ordinal++]
                    require(key.frame==cursor-1)
                    marks.put(JSONObject().put("frame",key.frame).put("source",key.sha).put("plate",digest))
                }
            }
            opening=null
            interval=null
        }
        return used
    }

    /** Carry the last two actual unprojected frames, even when a key was
     * immediately followed by another key on the very next sample. */
    fun prior(previous:ByteArray?,used:ByteArray):ByteArray?{
        if(cursor==shot.frames)return null
        require(used.isNotEmpty()&&used.size%stride==0)
        if(used.size>=2*stride)return used.copyOfRange(used.size-2*stride,used.size)
        val before=checkNotNull(previous)
        require(before.size==2*stride&&used.size==stride)
        return ByteArray(2*stride).also{out->
            before.copyInto(out,0,stride,2*stride)
            used.copyInto(out,stride)
        }
    }

    fun finish(row:JSONObject):JSONObject{
        require(cursor==shot.frames&&ordinal==interior.size)
        require((first!=null)==(openingInput!=null)&&(last!=null)==(endingInput!=null))
        if(direct){
            val observed=JSONArray().put(JSONObject().put("frame",0).put("source",openingInput!!.sha).put("plate",first))
            for(i in 0 until marks.length())observed.put(marks.getJSONObject(i))
            endingInput?.let{observed.put(JSONObject().put("frame",it.frame).put("source",it.sha).put("plate",last))}
            require(observed.length()==shot.originalKeys.size)
            row.put("originalKeys",observed)
            return row
        }
        if(marks.length()>0)row.put("drawings",marks)
        return row.put("keyInPlate",first).put("keyOutPlate",last)
    }

    companion object {
        fun verified(shot:E04Shot,row:JSONObject):JSONArray{
            val input=row.getJSONArray("drawings")
            require(input.length()==shot.drawings.size)
            return JSONArray().apply{
                for((index,key) in shot.drawings.withIndex()){
                    val item=input.getJSONObject(index)
                    require(item.getInt("frame")==key.frame&&item.get("source")==key.art.sha)
                    val digest=item.getString("plate")
                    require(NexusCorpusProtocol.sha.matches(digest))
                    put(JSONObject().put("frame",key.frame).put("source",key.art.sha).put("plate",digest))
                }
            }
        }
    }
}

@Composable internal fun AnimationDrawingEditor(shot:E04Shot,project:String,enabled:Boolean,update:(E04Shot)->Unit){
    if(shot.keyIn==null)return
    val drawings=shot.drawings
    if(shot.frames<3&&drawings.isEmpty())return
    Text("Interior drawings",style=MaterialTheme.typography.titleMedium)
    Text("Frame 0 is the opening. Each drawing pins a moment before projection. The last one can lead into free motion.")
    var entry by remember(shot.frames){mutableStateOf((shot.frames/2).toString())}
    val frame=entry.toIntOrNull()
    if(drawings.isNotEmpty())LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
        items(drawings,key={it.frame}){item->
            FilterChip(frame==item.frame,{entry=item.frame.toString()},enabled=enabled,label={Text("Frame "+item.frame)})
        }
    }
    OutlinedTextField(entry,{entry=it},Modifier.fillMaxWidth(),enabled=enabled,singleLine=true,
        label={Text("Local frame")})
    val drawing=drawings.firstOrNull{it.frame==frame}
    if(drawing!=null){
        Text(drawing.art.label())
        TextButton(enabled=enabled,onClick={update(shot.copy(drawings=drawings-drawing))}){Text("Remove this drawing")}
    }
    if(drawings.any{it.frame>=shot.frames-1})
        Text("A drawing is no longer inside this cut. Extend the shot or remove that drawing.",color=MaterialTheme.colorScheme.error)
    if(frame!=null&&frame in 1 until shot.frames-1)key(frame){
        Text(if(drawing==null)"Add at frame "+frame else "Replace at frame "+frame)
        AnimationArtPicker(enabled,project.takeIf{it.isNotBlank()}){art->
            val changed=(drawings.filterNot{it.frame==frame}+E04Drawing(frame,art)).sortedBy{it.frame}
            update(shot.copy(drawings=changed))
        }
    }else Text("Choose a whole frame after the opening and before the last frame.")
}
