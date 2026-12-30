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
    data class Member(val season:Int?,val number:Int,val sha:String,val location:Long,val name:String,
                      val outputRangesUs:List<Pair<Long,Long>> = emptyList())
    data class Assembly(val title:String,val members:List<Member>)
    private fun file(context:Context,output:NexusRegistry.Item):AtomicFile {
        require(output.locationId>0&&NexusAssemblyRequest.HEX.matches(output.sha256))
        val root=File(context.noBackupFilesDir,"episode-membership")
        check(root.isDirectory||root.mkdirs()||root.isDirectory)
        return AtomicFile(File(root,"${output.sha256}-${output.locationId}.json"))
    }

    /** A published TeraBox copy may be a different Registry location but
     * has the same verified bytes. Only identical saved memberships can
     * authorize interpreting those bytes as an assembled sequence. */
    fun forSource(context:Context,item:NexusRegistry.Item):Assembly?{
        if(item.sourceKind in setOf("nexus-assembly","nexus-video-edit"))return read(context,item)
        if(item.sourceKind!="cloud-verified")return null
        val registry=NexusRegistry(context)
        val locations=registry.retainedResultIndex().use{helper->
            helper.readableDatabase.rawQuery("""SELECT id FROM locations
                WHERE sha256=? AND account_key='device' AND source_kind IN ('nexus-assembly','nexus-video-edit')""",
                arrayOf(item.sha256)).use{r->buildList{while(r.moveToNext())add(r.getLong(0))}}
        }
        return locations.mapNotNull{location->registry.findLocation(location,item.sha256)?.let{read(context,it)}}
            .distinct().singleOrNull()
    }

    /** Legacy or deliberately non-numeric selections retain their renderer
     * journal without inventing episode numbers. */
    fun record(context:Context,output:NexusRegistry.Item,title:String,sources:List<NexusRegistry.Item>,
               ranges:Map<String,List<Pair<Long,Long>>> = emptyMap()){
        // An existing assembly is an ordered set of numbered episodes, not
        // an unnumbered single clip. Flatten its exact retained membership.
        val members=ArrayList<Member>()
        for(source in sources){
            val assembled=forSource(context,source)
            val spans=ranges[source.sha256].orEmpty()
            if(assembled!=null){
                val previousEnd=assembled.members.flatMap{it.outputRangesUs}.maxOfOrNull{it.second}
                val span=spans.singleOrNull()
                val unchanged=span!=null&&previousEnd!=null&&span.second-span.first==previousEnd
                members+=assembled.members.map{m->m.copy(outputRangesUs=if(unchanged)
                    m.outputRangesUs.map{(start,end)->start+span!!.first to end+span!!.first}else emptyList())}
            }else{
                val episode=NexusEpisodeOrder.episode(source.displayName)?:return
                members+=Member(episode.season,episode.number,source.sha256,source.locationId,source.displayName,spans)
            }
        }
        NexusEpisodeResources.rows(members.size,1024L,"Complete episode membership")
        val plan=NexusEpisodeOrder.plan(members.map{it.name})
        val series=plan.outputTitle?:return
        if(!plan.recognized)return
        check(members.all{it.location>0&&NexusAssemblyRequest.HEX.matches(it.sha)})
        // The worker can adopt a renderer which already recorded its exact
        // output spans; never replace those with an empty repeat registration.
        val retained=read(context,output)
        val resolved=if(ranges.isEmpty()&&retained!=null&&retained.members.map{it.copy(outputRangesUs=emptyList())}==
            members.map{it.copy(outputRangesUs=emptyList())})retained.members else members
        val body=JSONObject().put("schema","nexus-episode-membership/1").put("output",output.sha256)
            .put("location",output.locationId).put("title",title)
            .put("series",series).put("episodes",JSONArray(resolved.map{m->
                JSONObject().put("season",m.season?:JSONObject.NULL).put("number",m.number)
                    .put("sha256",m.sha).put("location",m.location).put("name",m.name)
                    .put("output_ranges_us",JSONArray(m.outputRangesUs.map{(start,end)->JSONArray().put(start).put(end)}))
            }))
        val target=file(context,output)
        val out=target.startWrite()
        try{out.write(body.toString().toByteArray(Charsets.UTF_8));target.finishWrite(out)}
        catch(e:Exception){target.failWrite(out);throw e}
        check(read(context,output)==Assembly(series,resolved))
    }

    private fun recoverExact(context:Context,output:NexusRegistry.Item):Assembly?{
        if(output.sourceKind!="nexus-assembly")return null
        return runCatching{
            val journal=NexusEpisodeOutput.journal(NexusRegistry(context),output,null)
            val proof=AtomicFile(File(context.filesDir,"nexus-assemblies/"+journal+".json")).openRead().use{
                JSONObject(String(NexusEpisodeResources.readReceipt(it,"Retained episode renderer journal"),Charsets.UTF_8))
            }
            check(proof.getString("state")=="INDEXED"&&proof.getString("output_sha256")==output.sha256)
            val rows=proof.getJSONArray("sources")
            val pins=proof.getJSONArray("source_locations")
            check(rows.length()==pins.length()&&rows.length()>=2)
            val members=(0 until rows.length()).map{i->
                val row=rows.getJSONObject(i);val pin=pins.getJSONObject(i)
                val sha=row.getString("sha256");val name=row.getString("name")
                check(pin.getString("sha256")==sha&&NexusAssemblyRequest.HEX.matches(sha)&&pin.getLong("location")>0)
                val ep=checkNotNull(NexusEpisodeOrder.episode(name))
                val start=row.getLong("start_us");val end=row.getLong("end_us");check(start>=0&&end>start)
                Member(ep.season,ep.number,sha,pin.getLong("location"),name,listOf(start to end))
            }
            val plan=NexusEpisodeOrder.plan(members.map{it.name})
            check(plan.recognized)
            Assembly(checkNotNull(plan.outputTitle),members)
        }.getOrNull()
    }

    fun read(context:Context,output:NexusRegistry.Item):Assembly? {
        val target=file(context,output)
        if(!target.baseFile.isFile)return recoverExact(context,output)
        val data=target.openRead().use{JSONObject(String(NexusEpisodeResources.readReceipt(it,"Episode membership"),Charsets.UTF_8))}
        check(data.getString("schema")=="nexus-episode-membership/1"&&data.getString("output")==output.sha256&&
            data.getLong("location")==output.locationId)
        val rows=data.getJSONArray("episodes")
        val members=(0 until rows.length()).map{i->
            val row=rows.getJSONObject(i)
            Member(if(row.isNull("season"))null else row.getInt("season"),row.getInt("number"),
                row.getString("sha256"),row.getLong("location"),row.getString("name"),
                row.optJSONArray("output_ranges_us")?.let{spans->(0 until spans.length()).map{j->
                    val span=spans.getJSONArray(j);val start=span.getLong(0);val end=span.getLong(1)
                    check(start>=0&&end>start);start to end
                }}.orEmpty())
        }
        check(members.isNotEmpty()&&members.all{it.location>0&&NexusAssemblyRequest.HEX.matches(it.sha)}&&
            members.distinctBy{it.season to it.number}.size==members.size)
        return Assembly(data.getString("series"),members)
    }

    /** Rebuild in genuine episode order from the original membership. Never
     * silently insert or duplicate a number, including a different cut. */
    fun extension(context:Context,output:NexusRegistry.Item,arrivals:List<NexusRegistry.Item>):NexusAssemblyRequest?{
        val prior=read(context,output)?:return null
        val new=arrivals.filter{source->prior.members.none{it.sha==source.sha256}}
        if(new.isEmpty())return null
        val names=prior.members.map{it.name}+new.map{it.displayName}
        val plan=NexusEpisodeOrder.plan(names)
        if(!plan.recognized||plan.outputTitle!=prior.title)return null
        // If every added episode follows the complete retained sequence,
        // concatenate the existing verified production with those new
        // originals, rather than downloading all previously merged episodes.
        val oldCount=prior.members.size
        if(plan.indices.take(oldCount)==prior.members.indices.toList()){
            val ordered=listOf(output)+plan.indices.drop(oldCount).map{new[it-oldCount]}
            return NexusAssemblyRequest(prior.title,ordered.map{it.sha256},locations=ordered.map{it.locationId})
        }
        // Inserting an earlier or missing middle episode rebuilds the exact
        // intended order from the original members; do not append it late.
        val registry=NexusRegistry(context)
        val old=prior.members.map{m->
            registry.findLocation(m.location,m.sha)?.takeIf{it.displayName==m.name}?:return null
        }
        val candidates=old+new
        val ordered=plan.indices.map{candidates[it]}
        return NexusAssemblyRequest(prior.title,ordered.map{it.sha256},locations=ordered.map{it.locationId})
    }
}
