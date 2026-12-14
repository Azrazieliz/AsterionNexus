package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject

/** Reviewer labels exactly one *meaningful* contrast, e.g. two spoken
 * words which differ at one sound. No phones or frames are filled in by
 * the producer. The signed inventory is only a dictionary, not truth. */
internal object NexusVoiceReview {
    val conditions=setOf("automatic-speech","speech","singing")
    const val check="independent-minimal-pair-and-clock"
    const val guide="Family ⇥ original request ⇥ expected words ⇥ supplied phones ⇥ notes in Hz/samples ⇥ transcribed phones ⇥ contrasting words ⇥ contrasting phones ⇥ wanted start end ⇥ contrast start end ⇥ contrasting WAV ⇥ wanted WAV. Use stereo PCM16 at the signed clock."
    const val directions="Use fresh recordings of the same speaker, delivery and context. Change one sound so the word means something different. Label the distinguishing sound on both recordings in sample frames, from the first frame through the first one outside it. Use different phrase lengths within automatic speech, corrected speech and singing. Only this contrast and the measured acoustic properties are reviewed, not general comprehension or speaker identity."

    fun interval(raw:String):List<Long>{
        val times=raw.trim().split(Regex("\\s+")).map(String::toLong)
        require(times.size==2&&times[0]>=0&&times[0]<times[1]&&times[1]<=1073741823L){
            "Use start and end sample frames, with the end outside the interval."
        }
        return times
    }
    fun distinct(positive:List<Int>,negative:List<Int>){
        require(positive.isNotEmpty()&&positive.size==negative.size&&positive.all{it>0}&&negative.all{it>0}&&
            positive.indices.count{positive[it]!=negative[it]}==1){
            "Independently transcribe both phrases. Change exactly one phone ID."
        }
    }
    fun inspect(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal):JSONObject{
        require(pin.profile=="E06")
        return NexusVisualKnowledge.read(c,pin,signal){native->
            val request=JSONObject().put("method","nativeVoicePhrase").put("mode","inspect").put("expected",pin.revision)
            JSONObject(native.request(request.toString())).also{info->
                require(info.getString("revision")==pin.revision)
                require(info.getInt("sampleRate") in 8000..48000){"The signed clock is outside the independently observed pitch range."}
            }
        }
    }
    fun checkSpan(pair:JSONObject,name:String,wave:JSONObject){
        val range=pair.getJSONArray(name)
        val frames=wave.getJSONArray("shape").getLong(2)
        require(range.getLong(1)<=frames&&range.getLong(1)-range.getLong(0)>=wave.getInt("sampleRate")/80){
            "Label at least 12.5 ms inside each recording, with end frame excluded."
        }
    }
    fun verify(rows:JSONArray,baseline:JSONObject,candidate:JSONObject){
        fun roster(info:JSONObject):Map<Int,Pair<String,String>>{
            val entries=info.getJSONArray("inventory")
            return (0 until entries.length()).associate{i->val item=entries.getJSONObject(i)
                item.getInt("id") to (item.getString("language") to item.getString("symbol"))
            }.also{require(it.size==entries.length())}
        }
        val before=roster(baseline)
        val after=roster(candidate)
        val lengths=mutableMapOf<String,MutableSet<Int>>()
        for(i in 0 until rows.length()){
            val row=rows.getJSONObject(i)
            val input=row.getJSONObject("case")
            val positive=row.getJSONArray("target")
            val negative=row.getJSONObject("contrast").getJSONArray("phones")
            val mode=when{
                input.getJSONArray("argument").length()==0->"automatic-speech"
                input.getJSONArray("notes").length()==0->"speech"
                else->"singing"
            }
            lengths.getOrPut(mode){mutableSetOf()}.add(positive.length())
            require(positive.length()<=minOf(baseline.getInt("phoneCapacity"),candidate.getInt("phoneCapacity"))){
                "Use a phrase that fits both signed phone inventories."
            }
            val languages=mutableSetOf<String>()
            for(j in 0 until positive.length()){
                val left=positive.getInt(j)
                val right=negative.getInt(j)
                for(id in listOf(left,right)){
                    val entry=checkNotNull(before[id]){"Phone $id is absent from the earlier inventory"}
                    require(after[id]==entry){"Phone $id changed language or meaning"}
                    languages.add(entry.first)
                }
                require(left==right||before[left]!=before[right]){"Choose a genuinely distinct sound, not an alternate ID."}
            }
            require(languages.size==1){"Use one language within each vocal contrast."}
        }
        require(lengths.keys==conditions&&lengths.values.all{it.size>=2}){"Vary phrase length in each vocal condition."}
    }
}
