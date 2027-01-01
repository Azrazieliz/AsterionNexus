package com.asterion.nexus

import org.json.JSONObject

/** Interpret only the native verifier's typed readback. None of these
 * checks can turn package-publisher trust into permission to run it. */
internal object NexusAudioTaskContract {
    private val p=NexusCorpusProtocol
    const val READBACK="nexus.signed-task-readback/1"
    private const val BODY="nexus.signed-task/1"
    private fun JSONObject.exact(vararg fields:String){
        require(keys().asSequence().toSet()==fields.toSet()){"Unexpected signed audio task fields."}
    }
    private fun JSONObject.whole(key:String,min:Long,max:Long):Long{
        val value=get(key)
        require(value is Int||value is Long){"The signed audio clock must use whole numbers."}
        return (value as Number).toLong().also{require(it in min..max)}
    }
    private fun text(v:Any,max:Int,line:Boolean):String{
        require(v is String&&v.isNotBlank())
        val wire=p.utf8(v)
        require(wire.size in 1..max&&wire.toString(Charsets.UTF_8)==v&&'\u0000' !in v)
        if(line)require(v==v.trim()&&v.none{it.isISOControl()||it=='\u2028'||it=='\u2029'})
        return v
    }

    data class Source(val profile:String,val namespace:String,val revision:String,val sha:String,val bytes:Long,
                      val manifest:String){
        init{
            require(profile in setOf("K01","K05")&&p.uuid.matches(namespace)&&p.sha.matches(revision)&&
                p.sha.matches(sha)&&bytes>0L&&p.sha.matches(manifest))
        }
        fun json()=JSONObject().put("profile",profile).put("namespace",namespace).put("revision",revision)
            .put("sha256",sha).put("bytes",bytes).put("manifestChunk",manifest)
        companion object{
            fun read(row:JSONObject,role:Boolean=false):Source{
                val fields=arrayOf("profile","namespace","revision","sha256","bytes","manifestChunk")
                if(role)row.exact(*fields,"role")else row.exact(*fields)
                return Source(row.getString("profile"),row.getString("namespace"),row.getString("revision"),
                    row.getString("sha256"),row.whole("bytes",1L,Long.MAX_VALUE),row.getString("manifestChunk"))
            }
        }
    }

    data class Receiver(val profile:String,val namespace:String,val revision:String,val sha:String){
        init{require(profile in setOf("E05","E06")&&p.uuid.matches(namespace)&&p.sha.matches(revision)&&p.sha.matches(sha))}
        fun json()=JSONObject().put("profile",profile).put("namespace",namespace).put("revision",revision).put("sha256",sha)
    }

    sealed interface Plan{
        data class Sound(val instruction:String,val score:List<String>,val bpm:Int,val beats:Int,val bars:Int,
                         val seed:String):Plan
        data class Voice(val phrases:List<String>,val pauseMs:Int,val seed:String):Plan{
            val script get()=phrases.joinToString("\n")
        }
    }

    data class Verified(val carrier:Source,val receiver:Receiver,val project:String,val task:String,val fingerprint:String,
                        val notBefore:Long,val expires:Long,val voice:Source?,val plan:Plan,val artist:Source?=null){
        fun current(now:Long){require(now>=notBefore&&now<expires){"This exact audio task approval is no longer current."}}
        fun witness()=JSONObject().put("schema","nexus.audio-task-witness/1").put("carrier",carrier.json())
            .put("receiver",receiver.json()).put("project",project).put("task",task).put("taskDigest",fingerprint)
            .apply{voice?.let{put("voiceEvidence",it.json())};artist?.let{put("artistCondition",it.json())}}
    }

    fun read(response:JSONObject,carrier:Source,receiver:Receiver,project:String,now:Long):Verified{
        require(project.isEmpty()||p.uuid.matches(project))
        val profile=if(receiver.profile=="E05")"K05" else "K01"
        require(carrier.profile==profile&&carrier.namespace!=receiver.namespace)
        response.exact("schema","carrier","task","taskDigest","body")
        require(response.get("schema")==READBACK&&Source.read(response.getJSONObject("carrier"))==carrier)
        val task=response.getString("task")
        val prefix=carrier.namespace+":"
        require(task.startsWith(prefix)&&p.uuid.matches(task.removePrefix(prefix)))
        val digest=response.getString("taskDigest")
        require(p.sha.matches(digest))
        val body=response.getJSONObject("body")
        body.exact("schema","purpose","issuer","epoch","notBefore","expiresAt","carrier","receiver","project","sources","request")
        val issuer=body.getString("issuer")
        require(body.get("schema")==BODY&&body.get("purpose")=="run"&&body.get("project")==project)
        require(p.uuid.matches(issuer)&&issuer!=carrier.namespace&&issuer!=receiver.namespace)
        body.whole("epoch",0L,Long.MAX_VALUE)
        val carrierRole=JSONObject().put("profile",profile).put("namespace",carrier.namespace).put("object",task)
        require(p.same(body.getJSONObject("carrier"),carrierRole)&&p.same(body.getJSONObject("receiver"),receiver.json()))
        val start=body.whole("notBefore",0L,Long.MAX_VALUE)
        val end=body.whole("expiresAt",1L,Long.MAX_VALUE)
        val q=body.getJSONObject("request")
        val roster=body.getJSONArray("sources")
        val voice:Source?
        val artist:Source?
        val plan:Plan
        if(receiver.profile=="E05"){
            q.exact("instruction","score","bpm","beats","bars","seed")
            require(roster.length()<=1){"Choose one exact Artist condition."}
            artist=if(roster.length()==1){
                val signed=roster.getJSONObject(0)
                require(signed.get("role")=="conditioning")
                Source.read(signed,role=true).also{
                    require(it.profile=="K05"&&it.namespace!=carrier.namespace&&it.namespace!=receiver.namespace)
                }
            }else null
            voice=null
            val score=q.getJSONArray("score")
            require(score.length()>0)
            require(NexusJournalWire.admitLocal(Math.multiplyExact(score.length().toLong(),256L),2))
            plan=Plan.Sound(text(q.get("instruction"),16384,false),
                List(score.length()){text(score.get(it),16384,true).also{s->require('|' !in s)}},
                q.whole("bpm",1L,Int.MAX_VALUE.toLong()).toInt(),q.whole("beats",1L,Int.MAX_VALUE.toLong()).toInt(),
                q.whole("bars",1L,Int.MAX_VALUE.toLong()).toInt(),text(q.get("seed"),256,true))
        }else{
            artist=null
            q.exact("phrases","pauseMs","seed")
            require(roster.length()==1){"Exact authorized vocal evidence is required."}
            val signed=roster.getJSONObject(0)
            require(signed.get("role")=="voice-evidence")
            voice=Source.read(signed,role=true)
            require(voice.profile=="K01"&&voice.namespace!=carrier.namespace&&voice.namespace!=receiver.namespace)
            val phrases=q.getJSONArray("phrases")
            require(phrases.length()>0)
            var extent=phrases.length().toLong()-1
            require(NexusJournalWire.admitLocal(Math.multiplyExact(phrases.length().toLong(),256L),2))
            val lines=List(phrases.length()){i->
                text(phrases.get(i),131072,true).also{extent=Math.addExact(extent,NexusJournalWire.utf8Extent(it))}
            }
            // The complete signed order is retained, not a 128 KiB prefix.
            // VoicePhrases independently meters each exact rendering window,
            // and its WAV grant/clock remains authoritative.
            require(NexusJournalWire.admitLocal(extent))
            plan=Plan.Voice(lines,q.whole("pauseMs",0L,5000L).toInt(),text(q.get("seed"),256,true))
        }
        return Verified(carrier,receiver,project,task,digest,start,end,voice,plan,artist).also{it.current(now)}
    }
}
