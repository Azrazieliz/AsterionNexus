package com.asterion.nexus

import android.content.Context
import org.json.JSONObject

/** Private exact performance directions. Retain the actual owner text and
 * edition/voice pins so an interrupted take is reopenable without retyping
 * anything or silently substituting an updated Character. */
internal object NexusVoiceDirections {
    data class EventChoice(val phone:Int,val line:String){
        init{
            require(phone>0)
            val row=NexusVoiceScript.rows(line,false).single()
            require(row.getJSONArray("phones").length()==1&&row.getJSONArray("phones").getInt(0)==phone&&row.getJSONArray("notes").length()==0)
        }
        fun wire()=JSONObject().put("phone",phone).put("line",line)
    }
    data class Direction(val producer:String,val revision:String,val project:String,val script:String,
                         val literal:Boolean,val seed:String,val pauseMs:Int,val maximumMiB:Long,
                         val character:String?,val listenerText:Boolean,val originalScript:String?=null,val event:EventChoice?=null,val singingPlan:String?=null,val delivery:NexusVoiceDelivery?=null,val ownedArtist:Boolean=false,val methodologySha:String?=null){
        init{
            require(NexusCorpusProtocol.sha.matches(producer)&&NexusCorpusProtocol.sha.matches(revision))
            require(character==null||NexusCorpusProtocol.sha.matches(character));require(methodologySha==null||NexusCorpusProtocol.sha.matches(methodologySha));require(!ownedArtist||character!=null)
            require(seed.isNotBlank()&&pauseMs in 0..5000&&maximumMiB in 1L..4096L)
            NexusVoiceScript.rows(script,literal)
            originalScript?.let{NexusVoiceScript.rows(it,literal)}
            require(event==null||literal&&!listenerText&&NexusVoiceScript.rows(event.line,false).single().getString("text")==script)
            singingPlan?.let{require(literal&&event==null);NexusOriginalSingingPlan.read(it,script,producer,revision)}
            require(delivery==null||delivery.active()&&singingPlan==null)
        }
        fun wire()=JSONObject().put("schema","nexus.voice-direction/1").put("producer",producer)
            .put("revision",revision).put("project",project).put("script",script).put("literal",literal)
            .put("seed",seed).put("pauseMs",pauseMs).put("maximumMiB",maximumMiB)
            .put("character",character?:JSONObject.NULL).put("listenerText",listenerText).apply{originalScript?.let{put("originalScript",it)};event?.let{put("event",it.wire())};singingPlan?.let{put("singingPlan",JSONObject(it))};delivery?.let{put("voiceDelivery",it.wire())};if(ownedArtist)put("ownedArtist",true);methodologySha?.let{put("methodologySha",it)}}
        fun matches(pin:NexusPrivateReviewSource.Binding,project:String,literal:Boolean)=
            pin.profile=="E06"&&producer==pin.sha&&revision==pin.revision&&this.project==project&&this.literal==literal
    }
    fun from(row:JSONObject):Direction{
        require(row.getString("schema")=="nexus.voice-direction/1")
        return Direction(row.getString("producer"),row.getString("revision"),row.getString("project"),
            row.getString("script"),row.getBoolean("literal"),row.getString("seed"),row.getInt("pauseMs"),
            row.getLong("maximumMiB"),row.optString("character").takeUnless{row.isNull("character")},row.getBoolean("listenerText"),row.optString("originalScript").takeIf{row.has("originalScript")},
            row.optJSONObject("event")?.let{EventChoice(it.getInt("phone"),it.getString("line"))},row.optJSONObject("singingPlan")?.let{NexusCorpusProtocol.canonical(it)},row.optJSONObject("voiceDelivery")?.let(NexusVoiceDelivery::from),row.optBoolean("ownedArtist"),row.optString("methodologySha").takeIf{row.has("methodologySha")})
    }
    private fun prefs(c:Context,project:String)=c.getSharedPreferences(
        "nexus-voice-direction-"+NexusCorpusProtocol.digest(project),Context.MODE_PRIVATE)
    private fun field(literal:Boolean)=if(literal)"speech" else "controlled"
    fun latest(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,literal:Boolean):Direction?=
        prefs(c,project).getString(field(literal),null)?.let{from(JSONObject(it))}
            ?.takeIf{it.matches(pin,project,literal)}
    fun save(c:Context,plan:Direction){
        check(prefs(c,plan.project).edit().putString(field(plan.literal),plan.wire().toString()).commit()){
            "Could not retain the exact Voice performance direction."
        }
    }
}
