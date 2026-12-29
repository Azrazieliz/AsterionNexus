package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.util.ArrayDeque

/** Manuscript-wide check of temporal relations already acquired by the
 * actual Writer. It cannot infer events from titles, word matching or plot
 * summaries. Quotation, hypothesis, parser/scope changes, negative claims,
 * and causal (rather than temporal) edges are not chronology evidence.
 * This is a conservative editorial witness, never adjudicated literary truth. */
internal object NexusOriginalWritingCoherence {
    private val p=NexusCorpusProtocol
    data class Source(val manuscript:String,val section:Int,val literal:String,val parser:String)
    data class Edge(val parser:String,val scope:String,val from:String,val to:String){
        fun reverse()=copy(from=to,to=from)
        fun wire()=JSONObject().put("parser",parser).put("scope",scope).put("from",from).put("to",to)
    }
    data class Witness(val source:Source,val edge:Edge,val span:JSONArray,val spanSha:String){
        fun wire()=edge.wire().put("manuscript",source.manuscript).put("section",source.section)
            .put("literalSha256",source.literal).put("span",span).put("spanSha256",spanSha)
    }
    data class Conflict(val current:Witness,val earlier:List<Witness>){
        val key get()=current.source.section to current.edge
        fun wire()=JSONObject().put("current",current.wire()).put("earlier",JSONArray(earlier.map{it.wire()}))
    }
    data class Section(val source:Source,val claims:Set<String>,val temporal:List<Pair<Witness,String>>,val access:NexusOriginalAccessContinuity.Reading?)
    data class Assessment(val sections:Map<Int,Section>,val conflicts:List<Conflict>,
                          val accessConflicts:List<NexusOriginalAccessContinuity.Conflict> = emptyList()){
        fun accessWire():JSONObject{
            val digest=java.security.MessageDigest.getInstance("SHA-256")
            // Fixed-size hash of every exact witness, not only the first
            // reported issue. Avoid a second manuscript-sized JSON payload.
            for(conflict in accessConflicts)digest.update(p.utf8(p.digest(conflict.wire())))
            return JSONObject().put("schema","nexus.original-manuscript-character-access/1")
            .put("observedSections",sections.values.count{it.access!=null})
            .put("unexplainedTransitionCount",accessConflicts.size)
            .put("firstUnexplainedTransition",accessConflicts.firstOrNull()?.wire()?:JSONObject.NULL)
            .put("transitionWitnessDigest",p.hex(digest.digest()))
            .put("canonicalWrite",false).put("independentQualityAccepted",false)
        }
        fun wire()=JSONObject().put("schema","nexus.original-manuscript-chronology/1")
            .put("observedSections",sections.size).put("opposingPathCount",conflicts.size)
            .put("firstOpposingPath",conflicts.firstOrNull()?.wire()?:JSONObject.NULL)
            .put("canonicalWrite",false).put("independentQualityAccepted",false)
    }
    private fun normalized(row:JSONObject)=p.digest(JSONObject().put("atom",row.getJSONObject("atom"))
        .put("commitment",row.getString("commitment")).put("speaker",row.get("speaker")))
    private fun edge(atom:JSONObject,parser:String):Edge?{
        if(atom.opt("negative")!=false)return null
        val scope=atom.optString("scope").takeIf{it.isNotBlank()}?:return null
        val args=atom.optJSONArray("arguments")?:return null
        if(args.length()!=2)return null
        val first=args.optJSONObject(0)?:return null;val second=args.optJSONObject(1)?:return null
        if(first.optString("type")!="event"||second.optString("type")!="event")return null
        val a=first.optString("entity").takeIf{it.isNotBlank()}?:return null
        val z=second.optString("entity").takeIf{it.isNotBlank()&&it!=a}?:return null
        return when(atom.optString("predicate")){
            "before"->Edge(parser,scope,a,z)
            "after"->Edge(parser,scope,z,a)
            else->null
        }
    }
    /** Caller first verifies the actual literal and all native claim spans. */
    fun section(manuscript:String,number:Int,observation:JSONObject):Section{
        require(number>0&&p.sha.matches(manuscript)&&p.sha.matches(observation.getString("literalSha256"))&&
            p.sha.matches(observation.getString("parserProgramDigest"))&&observation.getString("schema")=="asterion.writing-narrative-observation/1"&&
            !observation.getBoolean("canonicalWrite")&&!observation.getBoolean("independentAcceptance"))
        val source=Source(manuscript,number,observation.getString("literalSha256"),observation.getString("parserProgramDigest"))
        val rows=observation.getJSONArray("claims");val claims=linkedSetOf<String>();val temporal=mutableListOf<Pair<Witness,String>>()
        for(i in 0 until rows.length()){
            val row=rows.getJSONObject(i);val key=normalized(row);claims.add(key)
            if(row.getString("commitment")!="asserted"||!row.isNull("speaker"))continue
            val relation=edge(row.getJSONObject("atom"),source.parser)?:continue
            require(p.sha.matches(row.getString("spanSha256")))
            temporal.add(Witness(source,relation,row.getJSONArray("span"),row.getString("spanSha256")) to key)
        }
        return Section(source,claims,temporal,NexusOriginalAccessContinuity.reading(source,observation))
    }
    private class Graph(private val check:()->Unit){
        private val links=hashMapOf<Pair<String,String>,MutableMap<String,MutableMap<String,Witness>>>()
        fun add(row:Witness){
            val e=row.edge;links.getOrPut(e.parser to e.scope){hashMapOf()}.getOrPut(e.from){linkedMapOf()}.putIfAbsent(e.to,row)
        }
        fun path(e:Edge):List<Witness>?{
            val graph=links[e.parser to e.scope]?:return null
            val frontier=ArrayDeque<String>();frontier.add(e.from)
            val past=hashMapOf<String,Witness?>();past[e.from]=null
            while(frontier.isNotEmpty()){
                check()
                val node=frontier.removeFirst()
                if(node==e.to){
                    val found=mutableListOf<Witness>();var at=node
                    while(at!=e.from){val edge=checkNotNull(past[at]);found.add(edge);at=edge.edge.from}
                    return found.asReversed()
                }
                for((next,witness) in graph[node].orEmpty())if(!past.containsKey(next)){
                    past[next]=witness;frontier.add(next)
                }
            }
            return null
        }
    }
    /** Whole-document comparisons, not limited by whatever earlier snippets
     * happened to fit during generation. Earlier contradictory paths are
     * ambiguous, so they cannot make a new event-order assertion wrong. */
    class Ledger(private val check:()->Unit={}){
        private val graph=Graph(check)
        private val sections=linkedMapOf<Int,Section>();private val conflicts=mutableListOf<Conflict>()
        private val access=NexusOriginalAccessContinuity.Ledger(check)
        private val accessConflicts=mutableListOf<NexusOriginalAccessContinuity.Conflict>()
        fun gap(){check();access.gap()}
        fun prior(row:Section){check();row.temporal.forEach{graph.add(it.first)};access.accept(row.access,false)}
        fun current(row:Section){
            check();require(sections.put(row.source.section,row)==null)
            for((witness,_) in row.temporal.distinctBy{it.first.edge}){
                val reverse=graph.path(witness.edge.reverse())?:continue
                if(graph.path(witness.edge)!=null)continue
                conflicts.add(Conflict(witness,reverse))
            }
            accessConflicts.addAll(access.accept(row.access,true))
            row.temporal.forEach{graph.add(it.first)}
        }
        fun finish()=Assessment(sections.toMap(),conflicts.toList(),accessConflicts.toList())
    }
    fun noNewChronologyIssues(before:Assessment,after:Assessment):Boolean=
        before.sections.all{(n,s)->after.sections[n]?.source?.parser==s.source.parser}&&
            after.conflicts.all{n->before.conflicts.any{it.key==n.key}}
    fun noNewIssues(before:Assessment,after:Assessment):Boolean=
        noNewChronologyIssues(before,after)&&
            before.sections.all{(n,s)->s.access==null||after.sections[n]?.access?.let{next->
                // Introducing opposing assertions cannot hide the existing
                // state and its downstream observed continuity.
                s.access.ambiguous.containsAll(next.ambiguous)
            }==true}&&
            after.accessConflicts.all{n->before.accessConflicts.any{it.key==n.key}}
    /** Only an actual explicit repair can replace the prior draft. Merely
     * removing a conflicting claim (or failing to parse it) is not success.
     * Preserve every other observed proposition, including speaker scope. */
    fun explicitRepair(before:Assessment,after:Assessment,target:Int,check:()->Unit={}):Boolean{
        if(!noNewChronologyIssues(before,after)||after.conflicts.size>=before.conflicts.size)return false
        val old=before.sections[target]?:return false;val revised=after.sections[target]?:return false
        if(before.sections.any{(n,s)->n!=target&&after.sections[n]?.source?.literal!=s.source.literal})return false
        val lost=before.conflicts.filter{it.current.source.section==target&&after.conflicts.none{n->n.key==it.key}}
        if(lost.isEmpty())return false
        val excluded=old.temporal.filter{entry->lost.any{it.current.edge==entry.first.edge}}.map{it.second}.toSet()
        if(!revised.claims.containsAll(old.claims-excluded))return false
        val graph=Graph(check);revised.temporal.forEach{graph.add(it.first)}
        return lost.all{conflict->graph.path(conflict.current.edge.reverse())!=null}
    }
    fun explicitAccessRepair(before:Assessment,after:Assessment,target:Int):Boolean{
        if(!noNewIssues(before,after)||after.accessConflicts.size>=before.accessConflicts.size)return false
        val old=before.sections[target]?:return false;val revised=after.sections[target]?:return false
        if(before.sections.any{(n,s)->n!=target&&after.sections[n]?.source?.literal!=s.source.literal})return false
        if(!revised.claims.containsAll(old.claims))return false
        val lost=before.accessConflicts.filter{it.current.source.section==target&&after.accessConflicts.none{n->n.key==it.key}}
        return lost.isNotEmpty()&&lost.all{NexusOriginalAccessContinuity.explained(it,revised.access)}
    }
    /** Match actual native policy/rule authority before considering a retake
     * a nonregression. A missing readback cannot erase an established rule. */
    fun methodologyNoRegression(old:JSONObject,revised:JSONObject):Boolean{
        val before=old.optJSONObject("writtenMethodologyEvidence")?:return true
        val policies=before.optJSONArray("policies")?:return true // no observed rule to compare
        val after=revised.optJSONObject("writtenMethodologyEvidence")?:return false
        if(before.optString("literalSha256")!=old.optString("literalSha256")||after.optString("literalSha256")!=revised.optString("literalSha256"))return false
        val next=after.optJSONArray("policies")?:return false
        if(policies.length()!=next.length())return false
        for(i in 0 until policies.length()){
            val a=policies.getJSONObject(i);val z=next.getJSONObject(i)
            if(listOf("namespace","revision","sha256","policyDigest").any{a.opt(it)!=z.opt(it)})return false
            val x=a.optJSONObject("evaluation")?.optJSONArray("trace")?:return false
            val y=z.optJSONObject("evaluation")?.optJSONArray("trace")?:return false
            if(x.length()!=y.length())return false
            for(n in 0 until x.length()){
                val l=x.getJSONObject(n);val r=y.getJSONObject(n)
                if(listOf("rule","kind","span").any{p.canonical(l.opt(it))!=p.canonical(r.opt(it))})return false
                val previous=l.optString("status");val now=r.optString("status")
                if(previous in setOf("satisfied","exempt")&&now !in setOf("satisfied","exempt"))return false
                if(l.optString("kind")=="constraint"&&((previous!="not-satisfied"&&now=="not-satisfied")||
                            (previous=="not-satisfied"&&now in setOf("exempt","insufficient-observation"))))return false
            }
        }
        return true
    }
    fun correction(conflict:Conflict)="Recheck the actual earlier event chronology and this section's opposing event relation. " +
        "Preserve the complete story, character perspectives, unrelated claims, voice and Methodology. Where the intended plot supports a correction, " +
        "explicitly establish the correct earlier order in this passage, rather than deleting the event relation. " +
        "An intentional temporal loop or ambiguity is possible; do not invent facts to repair one. Exact observed paths: "+p.canonical(conflict.wire())
}
