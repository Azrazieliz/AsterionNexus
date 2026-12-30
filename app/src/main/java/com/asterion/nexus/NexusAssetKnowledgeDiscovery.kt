package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONObject
import org.json.JSONArray

/** Enumerate signed, canonical Character heads in bounded persisted visits.
 * A query is a discovery hint, not a K01 association on a publisher result. */
internal object NexusAssetKnowledgeDiscovery {
    const val ACTION="asset-knowledge-discovery"
    private const val PREFIX="asset-k01:"
    fun advance(c:Context,stop:()->Boolean):Boolean {
        val now=System.currentTimeMillis()
        return NexusAssetKnowledgeFrontier(c).use{frontier->
            val (after,lastRepair)=frontier.frontier()
            // Normal work only reads newly indexed receipt ordinals. A
            // periodic journal repair recovers missed publication events or
            // process interruption, without walking all heads each wake.
            val repair=lastRepair==0L||now-lastRepair>=24*60*60_000L
            var repairCompleted=repair
            val changes=try{NexusResultIndex.characterChanges(c,after,32,repair)}
            catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(cancel:java.io.InterruptedIOException){throw cancel}
            catch(cancel:InterruptedException){throw cancel}
            catch(failure:Exception){
                if(!repair)throw failure
                repairCompleted=false
                NexusResultIndex.characterChanges(c,after,32,false)
            }
            frontier.advance(changes,now.takeIf{repairCompleted})
            var progressed=false
            val signal=CancellationSignal()
            NexusDownloadV11Store(c).use{db->
                for(item in frontier.due(now,16)){
                    if(stop()){signal.cancel();break}
                    val success=try{project(c,db,item,signal)}
                    catch(cancel:android.os.OperationCanceledException){throw cancel}
                    catch(cancel:java.io.InterruptedIOException){throw cancel}
                    catch(cancel:InterruptedException){throw cancel}
                    catch(_:Exception){false}
                    if(success){frontier.finish(item);progressed=true}
                    else frontier.retry(item,now)
                }
            }
            progressed||changes.isNotEmpty()
        }
    }

    private fun project(c:Context,db:NexusDownloadV11Store,item:NexusAssetKnowledgeFrontier.Pending,
                        signal:CancellationSignal):Boolean {
        val row=NexusKnowledgeFiles.current(c,item.namespace)?:return false
        if(row.optString("profile")!="K01"||row.optBoolean("provisionalUnresolvedCharacter")||row.optBoolean("authoredOriginalDesign"))return true
        // Process the actual current head, even when a historical receipt
        // was among the first indexed changes. No older receipt supersedes it.
        val pin=NexusKnowledgeFiles.binding(row)
        val id=PREFIX+pin.namespace
        val existing=db.objectiveById(id)
        if(existing!=null&&!existing.enabled)return true
        val character=row.optString("canonicalIdentity").ifBlank{row.optString("directReferenceIdentity")}
        val series=row.optString("seriesCode").ifBlank{row.optJSONObject("publicRosterProof")?.optString("series").orEmpty()}
        if(character.isBlank()||series.isBlank())return false
        val match=NexusK07Transfer.characterLookup(c,character,series,signal,exactIds=true).singleOrNull()?:return false
        val subject=match.getJSONObject("character")
        val seriesRow=match.getJSONObject("series")
        val association=NexusKnowledgeQuestions.characterLink(subject)?:return false
        if(association.namespace!=pin.namespace||association.revision!=pin.revision||association.manifest!=row.optString("manifestChunk"))return false
        if(NexusKnowledgeFiles.resolveAssociatedCharacter(c,association,signal)==null)return false
        val name=subject.optString("canonicalName").ifBlank{subject.optString("name")}
        val seriesName=seriesRow.optString("canonicalName").ifBlank{seriesRow.optString("name")}
        if(name.isBlank()||seriesName.isBlank())return false
        val aliases=subject.optJSONArray("aliases")?.let{a->(0 until a.length()).mapNotNull{j->
            when(val v=a.opt(j)){is String->v;is JSONObject->v.optString("name").takeIf(String::isNotBlank);else->null}
        }}.orEmpty().filter{it.isNotBlank()}.distinct()
        val meta=JSONObject().put("knowledgeNamespace",pin.namespace).put("knowledgeRevision",pin.revision)
            .put("knowledgeSha",pin.sha).put("characterId",character).put("seriesId",series)
            .put("characterName",name).put("seriesName",seriesName).put("characterAliases",JSONArray(aliases))
        val next=NexusDownloadV11Store.Objective(id,"3D Assets","$name $seriesName 3D model",
            aliases.map{"$it $seriesName 3D model"},"past+future",ACTION,meta.toString())
        if(NexusKnowledgeFiles.current(c,pin.namespace)?.optString("sha256")!=pin.sha)return false
        if(existing!=next)db.putObjective(next)
        return true
    }
    fun current(c:Context,o:NexusDownloadV11Store.Objective):Boolean{
        val meta=JSONObject(o.metadata)
        val current=NexusKnowledgeFiles.current(c,meta.optString("knowledgeNamespace"))?:return false
        return current.optString("profile")=="K01"&&current.optString("revision")==meta.optString("knowledgeRevision")&&
            current.optString("sha256")==meta.optString("knowledgeSha")
    }
    fun matches(w:NexusDownloadV11Contract.Work,o:NexusDownloadV11Store.Objective):Boolean{
        val proof=JSONObject(o.metadata)
        val observed=JSONObject(w.metadata)
        val name=proof.optString("characterName")
        val series=proof.optString("seriesName")
        fun phrase(value:String,text:String)=value.isNotBlank()&&Regex("(?<![\\p{L}\\p{N}])"+Regex.escape(value)+"(?![\\p{L}\\p{N}])",RegexOption.IGNORE_CASE).containsMatchIn(text)
        val names=listOf(name)+proof.optJSONArray("characterAliases")?.let{a->(0 until a.length()).map{a.optString(it)}}.orEmpty()
        val facts=listOf(w.title,observed.optString("character"),observed.optString("series"),observed.optString("description")).joinToString(" ")
        return names.any{phrase(it,facts)}&&phrase(series,facts)
    }
}
