package com.asterion.nexus

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.floor

/** Only the automatic Episode Assembly route uses this profile policy.
 * Preserve all selected video frames through scale-to-fit; use the main
 * audio track or the owner-approved mute output when the single-track
 * path cannot preserve a coherent supported audio format. */
internal object NexusEpisodeFallbackPolicy {
    data class Layout(val width:Double,val height:Double,val bitrate:Long,
                      val channels:Int,val rate:Int,val stageable:Boolean)
    fun profile(layouts:List<Layout>):NexusVideoExport.Profile?{
        if(layouts.isEmpty()||layouts.any{!it.width.isFinite()||!it.height.isFinite()||
                it.width<=0||it.height<=0||it.bitrate<=0})return null
        // Use the largest displayed source canvas within the existing
        // encoder envelope. Presentation.LAYOUT_SCALE_TO_FIT retains
        // each episode's aspect rather than cropping its narrative frame.
        val largest=layouts.maxByOrNull{it.width*it.height}!!
        val scale=minOf(1.0,3840.0/largest.width,2160.0/largest.height)
        val width=(floor(largest.width*scale/2).toInt()*2).coerceIn(320,3840)
        val height=(floor(largest.height*scale/2).toInt()*2).coerceIn(240,2160)
        val first=layouts.first()
        val audio=first.channels in 1..2&&first.rate in setOf(44100,48000)&&
            layouts.all{it.stageable&&it.channels==first.channels&&it.rate==first.rate}
        return NexusVideoExport.Profile(width,height,layouts.maxOf{it.bitrate}.coerceIn(500_000L,50_000_000L).toInt(),
            hevc=false,mute=!audio,omitOtherTracks=true,requiredAudioChannels=if(audio)first.channels else 0,
            requiredAudioRate=if(audio)first.rate else 0)
    }
}

/** Durable EDL for the existing transcode engine, not another renderer or
 * a second acquisition path. Bound to the ordered original SHA-256 list.
 * A restart reuses the exact cut/profile decisions and the existing export
 * proof journal. No source bytes are duplicated by this receipt. */
internal object NexusEpisodeFallback {
    data class Plan(val clips:List<NexusVideoExport.Clip>,val profile:NexusVideoExport.Profile,val evidence:String)
    private fun identity(title:String,ids:List<String>)="assembly-v2:"+title.trim()+":"+ids.joinToString(",")
    private fun receipt(context:Context,title:String,ids:List<String>):AtomicFile{
        require(title.trim().length in 1..150&&title.none{it=='/'||it=='\\'||it.isISOControl()}&&
            ids.size in 2..100&&ids.distinct().size==ids.size&&ids.all{it.matches(Regex("[a-f0-9]{64}"))})
        val dir=File(context.filesDir,"nexus-assemblies").canonicalFile
        check(dir.isDirectory||dir.mkdirs()||dir.isDirectory)
        return AtomicFile(File(dir,NexusOriginalStore.sourceKey(identity(title,ids))+".transcode.json"))
    }
    internal fun decode(raw:JSONObject,title:String,ids:List<String>):Plan{
        require(raw.getString("schema")=="nexus-episode-transcode/1"&&raw.getString("identity")==identity(title,ids))
        val profile=raw.getJSONObject("profile")
        val p=NexusVideoExport.Profile(profile.getInt("width"),profile.getInt("height"),profile.getInt("bitrate"),
            false,profile.getBoolean("mute"),true,profile.getInt("channels"),profile.getInt("rate"))
        require(p.width in 320..3840&&p.height in 240..2160&&p.width%2==0&&p.height%2==0&&p.bitrate in 500_000..50_000_000)
        require(if(p.mute)p.requiredAudioChannels==0&&p.requiredAudioRate==0 else p.requiredAudioChannels in 1..2&&p.requiredAudioRate in setOf(44100,48000))
        val rows=raw.getJSONArray("clips")
        require(rows.length()==ids.size)
        val evidence=JSONArray()
        val clips=ids.mapIndexed{i,id->
            val row=rows.getJSONObject(i)
            val duration=row.getLong("duration_ms");val start=row.getLong("start_ms");val end=row.getLong("end_ms")
            val track=row.getInt("audio_track")
            require(row.getString("sha256")==id&&duration>0&&start>=0&&start<end&&end<=duration&&end-start>=duration/2)
            require(if(p.mute)track==-1 else track>=0)
            val cut=start>0||end<duration
            require(row.getString("decision")==if(cut)"exact_repeated_edge" else "keep_unproven")
            evidence.put(JSONObject(row.toString()).put("policy","exact-av-packet-edge/1")
                .put("audio_policy",if(p.mute)"mute" else "main"))
            NexusVideoExport.Clip(id,start,end,track)
        }
        return Plan(clips,p,evidence.toString())
    }
    fun load(context:Context,title:String,ids:List<String>):Plan?{
        val file=receipt(context,title,ids)
        val bytes=try{file.readFully()}catch(_:FileNotFoundException){return null}
        require(bytes.size<=256*1024){"Assembly plan exceeds its retained extent"}
        return decode(JSONObject(bytes.toString(Charsets.UTF_8)),title,ids)
    }
    @Synchronized fun prepare(context:Context,title:String,ids:List<String>,
        sources:List<NexusVideoExport.Source>,profile:NexusVideoExport.Profile,
        progress:NexusEpisodeAssembly.ProgressListener):Plan{
        load(context,title,ids)?.let{return it}
        require(sources.map{it.item.sha256}==ids)
        val main=sources.map{it.audioTracks.firstOrNull()?.index?:-1}
        val bounds=NexusEpisodeAssembly.transcodePlanForSources(sources,main,progress)
        val clips=JSONArray()
        sources.forEachIndexed{i,source->
            val range=bounds[i]
            clips.put(JSONObject().put("sha256",ids[i]).put("duration_ms",source.duration)
                .put("start_ms",range[0]).put("end_ms",range[1])
                .put("audio_track",if(profile.mute)-1 else main[i])
                .put("decision",if(range[0]>0||range[1]<source.duration)"exact_repeated_edge" else "keep_unproven"))
        }
        val value=JSONObject().put("schema","nexus-episode-transcode/1").put("identity",identity(title,ids))
            .put("profile",JSONObject().put("width",profile.width).put("height",profile.height)
                .put("bitrate",profile.bitrate).put("mute",profile.mute)
                .put("channels",profile.requiredAudioChannels).put("rate",profile.requiredAudioRate))
            .put("clips",clips)
        val plan=decode(value,title,ids)
        if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Assembly cancelled")
        val file=receipt(context,title,ids);val stream=file.startWrite()
        try{stream.write(value.toString().toByteArray(Charsets.UTF_8));file.finishWrite(stream)}
        catch(e:Exception){file.failWrite(stream);throw e}
        return plan
    }
    fun export(context:Context,title:String,plan:Plan,onProgress:(Int)->Unit):NexusRegistry.Item=
        NexusVideoExport.export(context,title,plan.clips,plan.profile,AtomicBoolean(false),
            reviewEvidence=plan.evidence,onProgress=onProgress)
}
