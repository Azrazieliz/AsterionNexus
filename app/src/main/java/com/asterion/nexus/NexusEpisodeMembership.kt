package com.asterion.nexus

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Membership belongs to a verified output, not its filename. Keep source
 * locations as well as numbers so inserting a late episode does not treat the
 * previous multi-episode output as one episode or concatenate it twice.
 */
internal object NexusEpisodeMembership {
    data class Member(val season:Int?,val number:Int,val sha:String,val location:Long,val name:String)
    data class Assembly(val title:String,val members:List<Member>)
    private fun file(context:Context,output:NexusRegistry.Item):AtomicFile {
        require(output.locationId>0&&NexusAssemblyRequest.HEX.matches(output.sha256))
        val root=File(context.noBackupFilesDir,"episode-membership")
        check(root.isDirectory||root.mkdirs()||root.isDirectory)
        return AtomicFile(File(root,"${output.sha256}-${output.locationId}.json"))
    }

    /** Legacy or deliberately non-numeric selections retain their renderer
     * journal without inventing episode numbers. */
    fun record(context:Context,output:NexusRegistry.Item,title:String,sources:List<NexusRegistry.Item>){
        val plan=NexusEpisodeOrder.plan(sources.map{it.displayName})
        val series=plan.outputTitle?:return
        if(!plan.recognized)return
        val members=sources.map { source ->
            val episode=requireNotNull(NexusEpisodeOrder.episode(source.displayName))
            Member(episode.season,episode.number,source.sha256,source.locationId,source.displayName)
        }
        check(members.all{it.location>0&&NexusAssemblyRequest.HEX.matches(it.sha)})
        val body=JSONObject().put("schema","nexus-episode-membership/1").put("output",output.sha256)
            .put("location",output.locationId).put("title",title)
            .put("series",series).put("episodes",JSONArray(members.map{m->
                JSONObject().put("season",m.season?:JSONObject.NULL).put("number",m.number)
                    .put("sha256",m.sha).put("location",m.location).put("name",m.name)
            }))
        val target=file(context,output)
        val out=target.startWrite()
        try{out.write(body.toString().toByteArray(Charsets.UTF_8));target.finishWrite(out)}
        catch(e:Exception){target.failWrite(out);throw e}
        check(read(context,output)==Assembly(series,members))
    }

    fun read(context:Context,output:NexusRegistry.Item):Assembly? {
        val target=file(context,output)
        if(!target.baseFile.isFile)return null
        val data=JSONObject(String(target.readFully(),Charsets.UTF_8))
        check(data.getString("schema")=="nexus-episode-membership/1"&&data.getString("output")==output.sha256&&
            data.getLong("location")==output.locationId)
        val rows=data.getJSONArray("episodes")
        val members=(0 until rows.length()).map{i->
            val row=rows.getJSONObject(i)
            Member(if(row.isNull("season"))null else row.getInt("season"),row.getInt("number"),
                row.getString("sha256"),row.getLong("location"),row.getString("name"))
        }
        check(members.isNotEmpty()&&members.all{it.location>0&&NexusAssemblyRequest.HEX.matches(it.sha)}&&
            members.distinctBy{it.season to it.number}.size==members.size)
        return Assembly(data.getString("series"),members)
    }

    /** Rebuild in genuine episode order from the original membership. Never
     * silently insert or duplicate a number, including a different cut. */
    fun extension(context:Context,output:NexusRegistry.Item,arrivals:List<NexusRegistry.Item>):NexusAssemblyRequest?{
        val prior=read(context,output)?:return null
        val registry=NexusRegistry(context)
        val old=prior.members.map{m->
            registry.findLocation(m.location,m.sha)?.takeIf{it.displayName==m.name}?:return null
        }
        val candidates=old+arrivals.filter{new->old.none{it.sha256==new.sha256}}
        if(candidates.size==old.size)return null
        val plan=NexusEpisodeOrder.plan(candidates.map{it.displayName})
        if(!plan.recognized||plan.outputTitle!=prior.title)return null
        val ordered=plan.indices.map{candidates[it]}
        return NexusAssemblyRequest(prior.title,ordered.map{it.sha256},locations=ordered.map{it.locationId})
    }
}
