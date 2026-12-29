package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Exact E07-authored whole form and section/role directions, not a
 * synthesized grid or a prescribed genre. The authored number of bars in
 * each section controls real native boundaries. No music, notes or sequence
 * is retrieved from another work. */
internal object NexusOriginalInstrumentalForm {
    const val POLICY="asterion.original-instrumental-role-context/1"
    private val p=NexusCorpusProtocol
    data class Section(val bars:Int,val intention:String,val parts:List<String>)
    data class Form(val source:String,val roles:List<String>,val sections:List<Section>){
        fun wire()=JSONObject().put("policy",POLICY).put("authorship",source).put("roles",JSONArray(roles))
            .put("sections",JSONArray(sections.map{JSONObject().put("bars",it.bars).put("intention",it.intention).put("parts",JSONArray(it.parts))}))
        fun ends(rate:Int,bpm:Int,beats:Int,bars:Int,total:Long):LongArray{
            require(rate>0&&bpm in 30..300&&beats in 1..16&&sections.sumOf{it.bars.toLong()}==bars.toLong())
            val unit=Math.multiplyExact(Math.multiplyExact(60L,rate.toLong()),beats.toLong())
            var through=0L
            return LongArray(sections.size){i->through=Math.addExact(through,sections[i].bars.toLong())
                Math.addExact(Math.multiplyExact(through,unit),bpm/2L)/bpm
            }.also{require(it.first()>0L&&it.last()==total&&it.asList().zipWithNext().all{(a,z)->a<z})}
        }
        /** Source-specific prior goals are passed to the actual encoder, not
         * a host rule for choosing the next sound. All witnesses come from
         * exact completed previous roles in this same original work. */
        private val formDigest by lazy{p.digest(wire())}
        fun context(role:Int,section:Int,ends:LongArray,rate:Int,witnesses:List<NexusOriginalEnsemble.Witness>):JSONObject{
            require(role in roles.indices&&section in sections.indices&&ends.size==sections.size&&witnesses.size==role)
            val first=if(section==0)0L else ends[section-1]
            val previous=JSONArray(witnesses.mapIndexed{i,w->
                val observed=w.sections.getJSONObject(section)
                require(w.sections.length()==ends.size&&observed.getInt("section")==section&&observed.getLong("start")==first&&
                    observed.getLong("end")==ends[section]&&p.sha.matches(observed.getString("pcmSha256"))&&
                    w.sound.profile=="E05"&&w.sound.rate==rate&&w.sound.samples.toLong()==ends.last())
                JSONObject().put("role",roles[i]).put("goal",observed.getString("goal"))
                    .put("rms",observed.getDouble("rms")).put("relativeDynamics",observed.getDouble("relativeDynamics"))
                    .put("source",w.sound.sha).put("pcm",observed.getString("pcmSha256"))
            })
            return JSONObject().put("policy",POLICY).put("authoredForm",formDigest)
                .put("section",section).put("sectionStart",first).put("sectionEnd",ends[section]).put("totalFrames",ends.last())
                .put("sampleRate",rate).put("role",roles[role]).put("sharedIntention",sections[section].intention)
                .put("roleIntention",sections[section].parts[role]).put("priorRoles",previous)
        }
    }
    private fun useful(v:String)=v.isNotBlank()&&v.none{it.isISOControl()}&&'|' !in v
    /** One explicit row for each role in every section; no missing authored
     * direction is manufactured. The owner-facing form remains natural text. */
    fun parse(text:String,roles:List<String>,bars:Int):Form?=runCatching{
        require(roles.size>=2&&roles.distinct().size==roles.size&&roles.all(::useful)&&bars>0)
        data class Pending(val bars:Int,val intention:String,val parts:MutableMap<String,String>)
        val sections=ArrayList<Pending>()
        for(line in text.lineSequence().filter{it.isNotBlank()}){
            val key=line.substringBefore(':').trim().lowercase(java.util.Locale.ROOT)
            require(':' in line)
            val fields=line.substringAfter(':').split('|').map(String::trim)
            require(fields.size==2&&fields.all(::useful))
            when(key){
                "form section"->{val n=fields[0].toIntOrNull();require(n!=null&&n>0);sections+=Pending(n,fields[1],linkedMapOf())}
                "part direction"->{val current=sections.last();require(fields[0] in roles&&current.parts.put(fields[0],fields[1])==null)}
                else->error("Unassigned authored musical form row")
            }
        }
        require(sections.isNotEmpty()&&sections.sumOf{it.bars.toLong()}==bars.toLong()&&sections.all{it.parts.keys==roles.toSet()})
        Form(p.digest(text),roles,sections.map{Section(it.bars,it.intention,roles.map(it.parts::getValue))})
    }.getOrNull()
    fun read(q:JSONObject,roles:List<String>,bars:Int):Form{
        require(q.getString("policy")==POLICY&&q.getJSONArray("roles").let{a->List(a.length(),a::getString)}==roles&&p.sha.matches(q.getString("authorship")))
        val rows=q.getJSONArray("sections")
        val sections=List(rows.length()){i->val row=rows.getJSONObject(i);val parts=row.getJSONArray("parts")
            Section(row.getInt("bars"),row.getString("intention"),List(parts.length(),parts::getString))}
        require(sections.isNotEmpty()&&sections.sumOf{it.bars.toLong()}==bars.toLong()&&sections.all{it.bars>0&&useful(it.intention)&&it.parts.size==roles.size&&it.parts.all(::useful)})
        return Form(q.getString("authorship"),roles,sections).also{require(p.same(q,it.wire()))}
    }
    fun request(idea:String,roles:List<String>,bars:Int)=buildString{
        append("Develop a distinct original instrumental structure for the following already authored arrangement. Retain its exact total of $bars bars and roles. Give one or more sections of individually chosen positive whole-bar lengths whose sum is $bars. For each, provide exactly one line Form section: [whole number of bars] | [shared musical intention], immediately followed by exactly one line Part direction: [exact role] | [that role's expressive direction in this section] for every role. No other lines, no copied compositions, no musical note sequences. Use genuinely complementary, evolving roles and deliberate contrasts. Roles: ")
        append(roles.joinToString("; "));append(". Original direction: ");append(idea)
    }
}
