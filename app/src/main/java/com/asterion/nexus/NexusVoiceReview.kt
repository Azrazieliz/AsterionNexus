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
    const val CHECK="protect-reviewed-voice-phrase-transitions"
    val additional=listOf("joined","paused").flatMap{prefix->conditions.map{"$prefix-$it"}}.toSet()
    val extended=conditions+additional
    val variants=extended.map{mode->mode.replace('-',' ').replaceFirstChar{it.uppercaseChar()}}
    fun phraseSequence(contract:JSONObject):Boolean{
        if(contract.optString("profile")!="E06"||contract.optString("activation")!="whole_revision")return false
        val cap=contract.optJSONObject("capabilities")?.optJSONObject("produce/voice")?:return false
        fun same(key:String,set:Set<String>):Boolean{
            val rows=cap.optJSONArray(key)?:return false
            return rows.length()==set.size&&List(rows.length()){rows.getString(it)}.toSet()==set
        }
        return same("conditions",extended)&&same("metrics",setOf("delivered-vocal-path"))&&
            same("exactChecks",setOf("aligned-phones-pitch-and-export",check,CHECK,NexusProductionMatrix.CHECK))
    }
    fun condition(automatic:Boolean,sung:Boolean,pause:Int?):String{
        val mode=if(automatic)"automatic-speech" else if(sung)"singing" else "speech"
        return when(pause){null->mode;0->"joined-$mode";else->"paused-$mode"}
    }
    fun condition(row:JSONObject):String{
        val input=row.getJSONObject("case")
        return condition(row.has("target")&&input.getJSONArray("argument").length()==0,input.getJSONArray("notes").length()>0,
            row.optJSONObject("contrast")?.optJSONObject("phrasePlan")?.getInt("pauseMs"))
    }

    /** Only the text split, explicit correction split (when provided) and
     * chosen pause are public controls. Recording clocks are evaluator-only. */
    fun phrases(text:String,split:Int):List<String>{
        val words=text.split(' ')
        require(split in 1 until words.size&&words.none{it.isBlank()||'|' in it}){"Use one space between words, with at least one word on each side of the break."}
        return listOf(words.take(split).joinToString(" "),words.drop(split).joinToString(" "))
    }
    fun plan(raw:String,text:String,other:String,expected:List<Int>,alternate:List<Int>):JSONObject{
        val fields=raw.trim().split(Regex("\\s+")).map(String::toInt)
        require(fields.size==5){"Give the word break, phone break, pause and both first-phrase end frames."}
        val (word,phone,pause,positive,negative)=fields
        require(phone in 1 until expected.size&&pause in 0..5000&&positive>=128&&negative>=128)
        val wanted=phrases(text,word)
        val rival=phrases(other,word)
        val changed=if(expected.take(phone)!=alternate.take(phone))0 else 1
        require(!wanted[changed].equals(rival[changed],true)&&wanted[1-changed]==rival[1-changed]){
            "Keep the other phrase identical. The contrasting phone and changed word must be in the same phrase."
        }
        return JSONObject().put("wordBreak",word).put("phoneBreak",phone).put("pauseMs",pause)
            .put("positiveEnd",positive).put("negativeEnd",negative)
    }
    /** Check the submitted stereo PCM16 bytes while the intake stream is
     * already open. Reject a mislabel before exposing either edition. */
    fun pauseBytes(plan:JSONObject?,name:String,rate:Int):LongRange?{
        if(plan==null||plan.getInt("pauseMs")==0)return null
        require(name=="positive"||name=="negative")
        val end=plan.getLong(name+"End")
        val frames=(plan.getLong("pauseMs")*rate+500)/1000
        return (4L*end) until (4L*(end+frames))
    }
    fun checkPause(range:LongRange?,offset:Long,block:ByteArray,count:Int){
        if(range==null||offset>range.last||offset+count<=range.first)return
        val from=maxOf(0L,range.first-offset).toInt()
        val limit=minOf(count.toLong(),range.last+1-offset).toInt()
        for(i in from until limit)require(block[i]==0.toByte()){
            "The annotated pause contains sound. Check both first-phrase end frames and the requested pause."
        }
    }
    fun checkBoundary(row:JSONObject,name:String,wave:JSONObject){
        val pair=row.getJSONObject("contrast")
        val plan=pair.optJSONObject("phrasePlan")?:return
        val wanted=row.getJSONArray("target")
        val other=pair.getJSONArray("phones")
        val first=(0 until plan.getInt("phoneBreak")).any{wanted.getInt(it)!=other.getInt(it)}
        val end=plan.getLong(name+"End")
        val start=end+(plan.getLong("pauseMs")*wave.getInt("sampleRate")+500)/1000
        val span=pair.getJSONArray(name)
        val notes=row.getJSONObject("case").getJSONArray("notes")
        if(name=="positive"&&notes.length()!=0){
            val all=(0 until notes.length()).sumOf{notes.getJSONObject(it).getLong("samples")}
            require(all+start-end==wave.getJSONArray("shape").getLong(2)){
                "The complete wanted WAV must last exactly the sung notes plus the requested pause."
            }
        }
        require(end>=128&&start+128<=wave.getJSONArray("shape").getLong(2)&&
            (if(first)span.getLong(1)<=end else span.getLong(0)>=start)){
            "Each recording needs both full phrases and the requested pause. Place the labelled phone inside its own phrase."
        }
    }
    const val guide="Family ⇥ original request ⇥ expected words ⇥ supplied phones ⇥ notes in Hz/samples ⇥ transcribed phones ⇥ contrasting words ⇥ contrasting phones ⇥ wanted start end ⇥ contrast start end ⇥ contrasting WAV ⇥ wanted WAV. Use mono or stereo PCM16 at the signed clock. For two phrases, insert one field before the WAV names: word break, phone break, pause in ms and first-phrase end frames for wanted and contrasting recordings, separated by spaces."
    const val directions="Use fresh recordings of the same speaker, delivery and context. Change one sound so the word means something different. Label the distinguishing sound on both recordings in sample frames, from the first frame through the first one outside it. Use different phrase lengths within automatic speech, corrected speech and singing. To review two-phrase scripts, include both joined and paused deliveries for each of those three modes, in addition to the single phrases. Record the whole pair in each WAV, with exact digital silence during any requested pause. Only this contrast and the measured acoustic properties are reviewed, not general comprehension or speaker identity."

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
            val plan=row.getJSONObject("contrast").optJSONObject("phrasePlan")
            val split=plan?.getInt("phoneBreak")?:positive.length()
            val mode=condition(row)
            if(plan!=null){
                val texts=phrases(input.getString("brief"),plan.getInt("wordBreak"))
                require(texts.all{NexusCorpusProtocol.utf8(it).size<=minOf(baseline.getInt("textBytes"),candidate.getInt("textBytes"))}){
                    "Each phrase must fit both signed editions."
                }
                val notes=input.getJSONArray("notes")
                if(notes.length()!=0){
                    val frames=(0 until split).sumOf{notes.getJSONObject(it).getLong("samples")}
                    require(frames==plan.getLong("positiveEnd")){"The sung break must match the note clock."}
                }
            }
            lengths.getOrPut(mode){mutableSetOf()}.add(positive.length())
            require(maxOf(split,positive.length()-split)<=minOf(baseline.getInt("phoneCapacity"),candidate.getInt("phoneCapacity"))){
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
        require((lengths.keys==conditions||lengths.keys==extended)&&lengths.values.all{it.size>=2}){"Vary phrase length in every delivery mode. For sequences include both joined and paused cases for each, plus single phrases."}
    }
}
