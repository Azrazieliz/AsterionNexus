package com.asterion.nexus

import org.json.JSONObject
import java.util.ArrayDeque

/** Retrieve earlier narrative passages using the actual acquired parser's
 * retained typed propositions. Exact typed entity labels are retrieval
 * edges, never an assertion of co-reference or canonical story truth. */
internal object NexusWritingSemanticRecall {
    private val p=NexusCorpusProtocol
    private val hash=Regex("[0-9a-f]{64}")
    data class Source(val section:Int,val literalSha:String,val observation:JSONObject?)
    private data class Claim(val key:String,val trajectory:String,val entities:Set<String>,val labels:Set<String>,val perspective:Set<String>,val accessMatters:Set<String>,val scopedLinks:Set<String>,val scope:String)
    private data class Observation(val parser:String,val claims:List<Claim>)
    // Real memory grant; exceeding it abandons optional semantic retrieval,
    // retaining normal lexical selection. No section or claim count ceiling.
    private class Grant(private val maximum:Long){
        private var used=0L
        fun retain(bytes:Long):Boolean{if(bytes<0||bytes>maximum-used)return false;used+=bytes;return true}
    }
    private fun read(source:Source,grant:Grant,trajectoryAware:Boolean,perspectiveAware:Boolean,relationalAware:Boolean):Observation?{
        val row=source.observation?:return null
        if(row.optString("schema")!="asterion.writing-narrative-observation/1"||row.optString("literalSha256")!=source.literalSha||
            !hash.matches(source.literalSha)||row.opt("canonicalWrite")!=false||row.opt("independentAcceptance")!=false)return null
        val parser=row.optString("parserProgramDigest");if(!hash.matches(parser))return null
        val claims=row.optJSONArray("claims")?:return null
        val result=ArrayList<Claim>()
        for(i in 0 until claims.length()){
            val claim=claims.optJSONObject(i)?:return null
            val atom=claim.optJSONObject("atom")?:return null
            val predicate=atom.optString("predicate");val scope=atom.optString("scope");val arguments=atom.optJSONArray("arguments")?:return null
            val commitment=claim.optString("commitment");val speaker=claim.opt("speaker")
            val span=claim.optJSONArray("span")?:return null
            if(atom.length()!=4||predicate.isEmpty()||scope.isEmpty()||atom.opt("negative") !is Boolean||
                commitment !in setOf("asserted","quoted","hypothetical")||
                (commitment=="quoted"&&((speaker as? String).isNullOrEmpty()))||
                (commitment!="quoted"&&speaker!=JSONObject.NULL)||span.length()!=2||span.optLong(0,-1)<0||span.optLong(1,-1)<=span.optLong(0,-1)||
                !hash.matches(claim.optString("spanSha256")))return null
            val entities=linkedSetOf<String>();val labels=linkedSetOf<String>();val scopedLinks=linkedSetOf<String>()
            val participants=linkedSetOf<String>();val perspective=linkedSetOf<String>();val accessMatters=linkedSetOf<String>()
            labels+=NexusWritingMemory.profile(predicate).frequencies.keys
            for(j in 0 until arguments.length()){
                val term=arguments.optJSONObject(j)?:return null;val type=term.optString("type")
                if(term.length()!=2||type.isEmpty())return null
                val entity=term.opt("entity") as? String;val reference=term.opt("claim") as? String
                if(entity!=null){
                    if(entity.isEmpty())return null
                    entities+=p.digest(JSONObject().put("type",type).put("entity",entity));labels+=NexusWritingMemory.profile(entity).frequencies.keys
                    if(relationalAware)scopedLinks+=p.digest(JSONObject().put("parser",parser).put("scope",scope).put("type",type).put("entity",entity))
                    if(perspectiveAware&&type in setOf("character","person","agent","speaker","recipient"))participants+=entity
                }
                else if(reference!=null){if(!hash.matches(reference))return null;entities+=p.digest(JSONObject().put("type",type).put("claim",reference))
                    if(relationalAware)scopedLinks+=p.digest(JSONObject().put("parser",parser).put("scope",scope).put("claim",reference))}
                else if(term.has("literal")){val value=term.opt("literal");if(value is JSONObject||value is org.json.JSONArray)return null;if(value is String)labels+=NexusWritingMemory.profile(value).frequencies.keys}
                else return null
            }
            // Preserve actual polarity, scope and speaker distinctions.
            // An attributed statement is not the same evidence as asserted
            // prose, and a later opposite state must remain recallable.
            val digest=p.digest(JSONObject().put("atom",atom).put("commitment",commitment).put("speaker",speaker))
            // Exact predicate and typed argument tuple, not a normalized
            // name match. The scope, polarity and commitment stay in the
            // separate complete claim identity above.
            val trajectory=if(trajectoryAware)p.digest(JSONObject().put("predicate",predicate).put("arguments",arguments))else ""
            if(perspectiveAware){
                (speaker as? String)?.let{participants+=it;labels+=NexusWritingMemory.profile(it).frequencies.keys}
                // Exact acquired attribution can retrieve a speaker even
                // when the subject of their dialogue is an unrelated object.
                // The cross-scope label is only a retrieval hypothesis.
                for(who in participants){
                    perspective+=p.digest(JSONObject().put("parser",parser).put("speakerLabel",who))
                    perspective+=p.digest(JSONObject().put("parser",parser).put("scope",scope).put("speakerLabel",who))
                }
                val matter=when{
                    predicate in setOf("knows","learns","believes","hears","witnesses","suspects","remembers","forgets","discovers")&&arguments.length()==2->arguments.optJSONObject(1)
                    predicate in setOf("tells","reveals","informs","withholds","conceals","asks","warns","promises")&&arguments.length()==3->arguments.optJSONObject(2)
                    commitment=="quoted"->JSONObject().put("predicate",predicate).put("arguments",arguments)
                    else->null
                }
                if(matter!=null)for(who in participants)accessMatters+=p.digest(JSONObject().put("parser",parser).put("scope",scope).put("speakerLabel",who).put("matter",matter))
            }
            // Link only complete native proposition families in the exact
            // parser and scope; unlike a passage-level edge, an unrelated
            // co-occurring proposition cannot extend the connected path.
            if(relationalAware)scopedLinks+=p.digest(JSONObject().put("parser",parser).put("scope",scope).put("predicate",predicate).put("arguments",arguments))
            val size=256L+scope.length*2L+scopedLinks.size*192L+trajectory.length*2L+entities.sumOf{it.length.toLong()*2+96}+labels.sumOf{it.length.toLong()*2+96}+
                (perspective.size+accessMatters.size)*192L
            if(!grant.retain(size))throw NoMemory()
            result+=Claim(digest,trajectory,entities,labels,perspective,accessMatters,scopedLinks,scope)
        }
        return Observation(parser,result)
    }
    /**
     * Claim-level graph rather than one connected node per passage. A
     * frequently repeated protagonist forms a high-fanout connection; it
     * cannot accidentally bridge every other fact in their chapters. Exact
     * same-scope links are preferred, and lexical-only matches never expand
     * into another plot thread. The raw sections are reopened by native
     * carriage, not promoted as any new semantic observation.
     */
    private fun relationalEvidence(prior:Observation,earlier:Map<Int,Observation>,wanted:Set<String>,known:Set<String>,grant:Grant):Map<Int,Map<String,Double>>{
        data class Node(val section:Int,val claim:Claim)
        data class Hop(val id:Int,val cost:Long)
        val nodes=ArrayList<Node>()
        val links=HashMap<String,MutableList<Int>>()
        for((section,obs)in earlier)for(claim in obs.claims){
            if(!grant.retain(128))throw NoMemory()
            val id=nodes.size;nodes+=Node(section,claim)
            for(key in claim.scopedLinks){
                if(!grant.retain(96))throw NoMemory()
                links.getOrPut(key){ArrayList()}.add(id)
            }
        }
        val seeds=prior.claims.flatMapTo(hashSetOf()){it.scopedLinks}
        val activeScopes=prior.claims.mapTo(hashSetOf()){it.scope}
        val distances=LongArray(nodes.size){Long.MAX_VALUE}
        val work=java.util.PriorityQueue<Hop>(compareBy<Hop>{it.cost}.thenBy{it.id})
        for(key in seeds)for(i in links[key].orEmpty())if(distances[i]!=0L){
            distances[i]=0;work.add(Hop(i,0))
        }
        val expanded=hashSetOf<String>()
        while(work.isNotEmpty()){
            val hop=work.remove();if(distances[hop.id]!=hop.cost)continue
            for(key in nodes[hop.id].claim.scopedLinks){
                if(!expanded.add(key))continue
                val peers=links[key].orEmpty()
                val distance=Math.addExact(hop.cost,peers.size.toLong())
                for(peer in peers)if(distance<distances[peer]){
                    distances[peer]=distance
                    if(!grant.retain(40))throw NoMemory()
                    work.add(Hop(peer,distance))
                }
            }
        }
        val result=linkedMapOf<Int,MutableMap<String,Double>>()
        for(i in nodes.indices){
            val node=nodes[i];val claim=node.claim
            if(claim.key in known)continue
            val distance=distances[i]
            // Lexical-only/possible cross-scope continuations remain a
            // lower evidence weight. No invented cross-scope identity.
            val weight=if(distance!=Long.MAX_VALUE)1.0/(distance.toDouble()+1.0)
                else if(claim.scope in activeScopes&&claim.labels.any{it in wanted})0.125
                else continue
            if(!grant.retain(128))throw NoMemory()
            val record=result.getOrPut(node.section){linkedMapOf()}
            record[claim.key]=maxOf(record[claim.key]?:0.0,weight)
        }
        return result
    }
    /** When a complete incidence graph cannot fit, keep the strongest
     * directly supported candidates from every source rather than discarding
     * all semantic evidence or treating a partial graph as transitive closure.
     * Each source is read independently; the retained result is determined by
     * available bytes, not a document/section limit. */
    private fun directEvidence(query:NexusWritingMemory.Profile,preceding:Source,opening:Source?,
        earlier:Iterable<Source>,available:Long,trajectoryAware:Boolean,perspectiveAware:Boolean,
        relationalAware:Boolean):Map<Int,Map<String,Double>>{
        val portion=available/3
        if(portion<=0)return emptyMap()
        val prior=try{
            val grant=Grant(portion)
            read(preceding,grant,trajectoryAware,perspectiveAware,relationalAware)?:
                opening?.let{read(it,grant,trajectoryAware,perspectiveAware,relationalAware)}
        }catch(_:NoMemory){null}?:return emptyMap()
        val known=prior.claims.mapTo(hashSetOf()){it.key}
        fun links(claim:Claim):Set<String> = if(relationalAware)claim.scopedLinks
            else (if(trajectoryAware)claim.entities+claim.trajectory else claim.entities)+claim.perspective+claim.accessMatters
        val anchors=prior.claims.flatMapTo(hashSetOf(),::links)
        val activeScopes=prior.claims.mapTo(hashSetOf()){it.scope}
        val tracks=prior.claims.mapTo(hashSetOf()){it.trajectory}
        val access=prior.claims.flatMapTo(hashSetOf()){it.accessMatters}
        val speakers=prior.claims.flatMapTo(hashSetOf()){it.perspective}
        data class Candidate(val section:Int,val key:String,val score:Double,val bytes:Long)
        val order=compareBy<Candidate>{it.score}.thenBy{it.section}.thenBy{it.key}
        val retained=java.util.PriorityQueue(order)
        val current=hashMapOf<Pair<Int,String>,Candidate>();var bytes=0L
        for(source in earlier){
            val observation=try{read(source,Grant(portion),trajectoryAware,perspectiveAware,relationalAware)}
                catch(_:NoMemory){null}?:continue
            if(observation.parser!=prior.parser)continue
            for(claim in observation.claims){
                if(claim.key in known)continue
                val direct=links(claim).any{it in anchors}
                val lexical=claim.labels.any{it in query.frequencies}&&(!relationalAware||claim.scope in activeScopes)
                if(!direct&&!lexical)continue
                val score=if(relationalAware){if(direct)1.0 else .125}
                    else 1.0+(if(trajectoryAware&&claim.trajectory in tracks)1.0 else 0.0)+
                        (if(perspectiveAware&&claim.accessMatters.any{it in access})2.0
                        else if(perspectiveAware&&claim.perspective.any{it in speakers})0.5 else 0.0)
                val entry=Candidate(source.section,claim.key,score,256L+claim.key.length*2L)
                val id=entry.section to entry.key
                val existing=current[id]
                if(existing!=null){
                    if(order.compare(entry,existing)<=0)continue
                    current.remove(id);retained.remove(existing);bytes-=existing.bytes
                }
                if(entry.bytes>portion)continue
                // Do not evict already better evidence for a weaker item.
                if(bytes+entry.bytes>portion&&retained.peek()?.let{order.compare(entry,it)<=0}==true)continue
                while(bytes+entry.bytes>portion&&retained.isNotEmpty()){
                    val old=retained.remove();current.remove(old.section to old.key);bytes-=old.bytes
                }
                retained.add(entry);current[id]=entry;bytes+=entry.bytes
            }
        }
        val result=linkedMapOf<Int,MutableMap<String,Double>>()
        for(item in retained.sortedWith(compareBy<Candidate>{it.section}.thenBy{it.key}))
            result.getOrPut(item.section){linkedMapOf()}[item.key]=item.score
        return result
    }
    private class NoMemory:RuntimeException()
    /** Returns each reachable section's novel typed proposition evidence.
     * Exact prior parser ID and source digest are checked before using it.
     * The selected raw passages are independently rechecked natively later. */
    fun evidence(query:NexusWritingMemory.Profile,preceding:Source,opening:Source?,earlier:Iterable<Source>,available:Long,trajectoryAware:Boolean=false,perspectiveAware:Boolean=false,relationalAware:Boolean=false):Map<Int,Map<String,Double>>{
        if(available<=0||!earlier.iterator().hasNext())return emptyMap()
        return try{
            val grant=Grant(available)
            val prior=read(preceding,grant,trajectoryAware,perspectiveAware,relationalAware)?:opening?.let{read(it,grant,trajectoryAware,perspectiveAware,relationalAware)}?:return emptyMap()
            val known=prior.claims.mapTo(hashSetOf()){it.key}
            val tracks=if(trajectoryAware)prior.claims.mapTo(hashSetOf()){it.trajectory}else emptySet()
            val access=if(perspectiveAware)prior.claims.flatMapTo(hashSetOf()){it.accessMatters}else emptySet()
            val speakers=if(perspectiveAware)prior.claims.flatMapTo(hashSetOf()){it.perspective}else emptySet()
            fun links(claim:Claim):Set<String> = (if(trajectoryAware)claim.entities+claim.trajectory else claim.entities) + claim.perspective+claim.accessMatters
            val anchors=prior.claims.flatMapTo(hashSetOf(),::links)
            val wanted=query.frequencies.keys
            val observations=linkedMapOf<Int,Observation>();val byEntity=mutableMapOf<String,MutableSet<Int>>()
            for(source in earlier){
                val observation=read(source,grant,trajectoryAware,perspectiveAware,relationalAware)?:continue
                if(observation.parser!=prior.parser||observation.claims.isEmpty())continue
                if(observations.put(source.section,observation)!=null)return emptyMap()
                if(!relationalAware)for(claim in observation.claims)for(entity in links(claim)){
                    if(!grant.retain(64))throw NoMemory();byEntity.getOrPut(entity){linkedSetOf()}.add(source.section)
                }
            }
            if(relationalAware)return relationalEvidence(prior,observations,wanted,known,grant)
            val distance=mutableMapOf<Int,Int>();val queue=ArrayDeque<Int>()
            for((section,observation)in observations){
                if(observation.claims.any{claim->links(claim).any{it in anchors}||claim.labels.any{it in wanted}}){distance[section]=0;queue.add(section)}
            }
            val visited=hashSetOf<String>()
            while(queue.isNotEmpty()){
                val section=queue.removeFirst();val next=Math.addExact(distance.getValue(section),1)
                for(claim in observations.getValue(section).claims)for(entity in links(claim)){
                    if(!visited.add(entity))continue
                    for(peer in byEntity[entity].orEmpty())if(!distance.containsKey(peer)){distance[peer]=next;queue.add(peer)}
                }
            }
            val result=linkedMapOf<Int,Map<String,Double>>()
            for((section,d)in distance){
                val weight=1.0/(d.toDouble()+1.0);val claims=linkedMapOf<String,Double>()
                for(claim in observations.getValue(section).claims)if(claim.key !in known){
                    if(!grant.retain(128))throw NoMemory()
                    // A distinct earlier state on the same exact typed
                    // trajectory is especially informative for continuity.
                    // It may be a recounted event or a quoted alternative,
                    // never a verified contradiction or a new story truth.
                    val trajectoryBonus=if(trajectoryAware&&claim.trajectory in tracks)1.0 else 0.0
                    val speakerBonus=if(perspectiveAware&&claim.accessMatters.any{it in access})2.0
                        else if(perspectiveAware&&claim.perspective.any{it in speakers})0.5 else 0.0
                    claims[claim.key]=weight+trajectoryBonus+speakerBonus
                }
                if(claims.isNotEmpty())result[section]=claims
            }
            result
        }catch(_:NoMemory){directEvidence(query,preceding,opening,earlier,available,trajectoryAware,perspectiveAware,relationalAware)}
    }
}
