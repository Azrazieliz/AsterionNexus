package com.asterion.nexus

import org.json.JSONObject

/** Check every explicit phrase against one signed inventory before emitting
 * any samples. Only the native Voice producer can resolve automatic speech;
 * never turn these bounds into a fictitious duration or a fitted phone. */
internal object NexusVoiceScore {
    data class Bounds(val gap:Long,val minimum:Long,val maximum:Long,val sung:Int,
                      val minimumWave:Long,val minimumMiB:Long)
    fun reviewedScript(lines:List<JSONObject>,pause:Int,phraseSequence:Boolean){
        require((lines.size==1&&pause==0)||(phraseSequence&&lines.size==2&&pause in 0..5000)){
            if(phraseSequence)"Choose two lines, or one line without a pause." else "This review covers one phrase with no pause."
        }
        for(line in lines)require(line.getJSONArray("phones").length()>0||line.getString("language").isEmpty()){
            "For automatic speech supply the words only. A specific language requires its signed phone IDs."
        }
        if(lines.size==2){
            val modes=lines.map{NexusVoiceReview.condition(it.getJSONArray("phones").length()==0,it.getJSONArray("notes").length()>0,pause)}
            require(modes.distinct().size==1&&lines.map{it.getString("language")}.distinct().size==1){
                "Use the same language and delivery on both lines: automatic speech, corrected speech or singing."
            }
        }
    }
    fun bounds(lines:List<JSONObject>,inventory:NexusVoiceInventory.Snapshot,pause:Int,
               measured:Boolean,check:()->Unit={},phraseSequence:Boolean=false,exactPause:((Int,Long)->Long)?=null):Bounds {
        val rate=inventory.rate
        require(rate in 1..384000&&inventory.capacity>0&&inventory.samples>0&&inventory.textBytes>0)
        require(lines.isNotEmpty()&&pause>=0)
        if(measured){
            reviewedScript(lines,pause,phraseSequence)
            require(rate in 8000..48000&&inventory.samples>=128){
                "Reviewed Voice needs 8–48 kHz and at least 128 frames per phrase."
            }
        }
        val gap=Math.addExact(Math.multiplyExact(pause.toLong(),rate.toLong()),500L)/1000L
        var low=if(exactPause==null)Math.multiplyExact(gap,lines.size-1L)else lines.indices.fold(0L){total,index->
            val n=exactPause(index,gap);require(n>=0);Math.addExact(total,n)
        }
        var high=low
        var sung=0
        val languages=HashSet<String>()
        val phones=HashMap<Int,String>()
        for((i,phone) in inventory.phones.withIndex()){
            if(i%256==0)check()
            require(phone.id>0&&phones.put(phone.id,phone.language)==null){"The edition has ambiguous phone IDs."}
            languages.add(phone.language)
        }
        for((i,row) in lines.withIndex()){
            check()
            val name="Phrase ${i+1}"
            val ids=row.getJSONArray("phones")
            val notes=row.getJSONArray("notes")
            val language=row.getString("language")
            require(ids.length()<=inventory.capacity&&NexusCorpusProtocol.utf8(row.getString("text")).size<=inventory.textBytes){
                "$name: split the line. This edition allows ${inventory.capacity} phones and ${inventory.textBytes} UTF-8 bytes."
            }
            require(language.isEmpty()||language in languages){"$name: choose an exact language from this edition’s inventory."}
            require(!measured||ids.length()>0||language.isEmpty()){"$name: supply just the words for automatic pronunciation."}
            for(j in 0 until ids.length()){
                valueCheck(j,check)
                require(language.isNotEmpty()&&phones[ids.getInt(j)]==language){
                    "$name: phone ${j+1} is not in this language’s inventory."
                }
            }
            val least=maxOf(if(measured)128 else 1,ids.length())
            if(notes.length()==0){
                require(least<=inventory.samples){"$name: the phrase cannot fit the edition’s frame limit."}
                low=Math.addExact(low,least.toLong())
                high=Math.addExact(high,inventory.samples.toLong())
            }else{
                require(notes.length()==ids.length()){"$name: give one note per phone."}
                var frames=0L
                for(j in 0 until notes.length()){
                    valueCheck(j,check)
                    val note=notes.getJSONObject(j)
                    val hz=note.getDouble("frequency_hz")
                    val n=note.getInt("samples")
                    require(hz.isFinite()&&hz>=1.0&&hz<=rate/2.0&&n>0){
                        "$name, note ${j+1}: use 1–${rate/2.0} Hz and a positive frame count."
                    }
                    frames=Math.addExact(frames,n.toLong())
                    require(frames<=inventory.samples){"$name: sung notes exceed ${inventory.samples} frames at $rate Hz."}
                }
                require(frames>=least){"$name: the reviewed phrase must contain at least $least frames."}
                low=Math.addExact(low,frames)
                high=Math.addExact(high,frames)
                sung++
            }
        }
        val stride=if(measured)6L else 3L
        require(low<=minOf(Int.MAX_VALUE.toLong(),(0xffff_ffffL-36)/stride)){
            "Even the shortest possible performance exceeds one WAV. Split the script into separate takes."
        }
        val bytes=NexusSoundWaveContainer.alignedBytes(low,if(measured)2 else 1)
        return Bounds(gap,low,high,sung,bytes,(bytes+1048575) shr 20)
    }
    private fun valueCheck(index:Int,check:()->Unit){if(index%256==0)check()}

    /** Explicit owner choices only. Convert the entered note ends, not each
     * independent length, so fractional frames never drift across a phrase. */
    data class Pick(val phone:NexusVoiceInventory.Phone,val hz:Double?,val milliseconds:Int?)
    fun line(inventory:NexusVoiceInventory.Snapshot,words:String,picks:List<Pick>,reviewed:Boolean):String{
        val text=words.trim()
        require(text.isNotEmpty()&&text.none{it=='|'||it=='\n'||it=='\r'}&&
            NexusCorpusProtocol.utf8(text).size<=inventory.textBytes){
            "Give one phrase of up to ${inventory.textBytes} UTF-8 bytes, without |."
        }
        require(picks.size in 1..inventory.capacity){"Choose 1–${inventory.capacity} phones for this phrase."}
        val language=picks.first().phone.language
        require(language.isNotBlank()&&language.trim()==language&&language.none{it=='|'||it.isISOControl()}){
            "This inventory language cannot be used for an explicit correction."
        }
        val sung=picks.first().hz!=null
        val ids=ArrayList<Int>()
        val notes=ArrayList<String>()
        var frame=0L
        var milliFrames=0L
        require(inventory.rate in 1..384000&&inventory.samples>0)
        for(pick in picks){
            require(pick.phone.language==language&&pick.phone.id>0&&pick.phone in inventory.phones){
                "Use one language and this edition’s phones for each phrase."
            }
            ids.add(pick.phone.id)
            require((pick.hz!=null)==sung&&(pick.milliseconds!=null)==sung){"Give pitch and duration for every sung phone."}
            if(sung){
                val hz=requireNotNull(pick.hz)
                val ms=requireNotNull(pick.milliseconds)
                require(hz.isFinite()&&hz>=1&&hz<=inventory.rate/2.0&&ms>0){
                    "Choose 1–${inventory.rate/2.0} Hz and a positive duration in milliseconds."
                }
                milliFrames+=ms.toLong()*inventory.rate
                val end=(milliFrames+500)/1000
                require(end>frame&&end<=inventory.samples){"The sung phrase must fit ${inventory.samples} frames at ${inventory.rate} Hz."}
                notes.add("$hz/${end-frame}")
                frame=end
            }
        }
        if(reviewed&&sung)require(frame>=128){"Include at least 128 frames in a reviewed sung phrase."}
        val line="$language | $text | "+ids.joinToString(" ")+(if(sung)" | "+notes.joinToString(" ")else "")
        NexusVoiceScript.admit(line)
        return line
    }

    fun insert(script:String,line:String,reviewed:Boolean,phraseSequence:Boolean=false):String{
        require(!reviewed||script.isBlank()||phraseSequence&&script.lineSequence().count{it.isNotBlank()}<2){
            if(phraseSequence)"Both reviewed lines are filled. Your draft was kept." else "The reviewed route allows only one phrase. Your current phrase was kept."
        }
        require(line.isNotBlank()&&line.none{it=='\n'||it=='\r'})
        val next=if(script.isBlank())line else script+(if(script.endsWith('\n')||script.endsWith('\r'))"" else "\n")+line
        NexusVoiceScript.admit(next)
        return next
    }

    data class Preview(val text:String,val issue:String?=null)
    fun preview(script:String,inventory:NexusVoiceInventory.Snapshot,pause:Int,limit:Long,
                measured:Boolean,listening:Boolean,check:()->Unit={},phraseSequence:Boolean=false,
                literalText:Boolean=false,exactPause:((Int,Long)->Long)?=null):Preview{
        return try{
            val rows=NexusVoiceScript.rows(script,literalText)
            if(listening)NexusListeningReview.requireReference(rows.joinToString(" "){it.getString("text")})
            val clock=bounds(rows,inventory,pause,measured,check,phraseSequence,exactPause)
            fun ms(n:Long)=Math.addExact(Math.multiplyExact(1000L,n),inventory.rate/2L)/inventory.rate
            val timing=if(clock.minimum==clock.maximum)"${clock.minimum} frames · ${ms(clock.minimum)} ms"
                else "Up to ${ms(clock.maximum)} ms including pauses. Speech timing depends on the voice."
            val text="${rows.size} phrases · ${clock.sung} sung · $timing"
            Preview(text,if(clock.minimumMiB>limit)
                "The notes and pauses alone need at least ${clock.minimumMiB} MiB. Shorten this take or change the limit." else null)
        }catch(e:NexusResidentBudget.MemoryPressure){Preview("","Live memory is insufficient to inspect this draft.")}
        catch(e:IllegalArgumentException){Preview("",e.message?:"Check the explicit words, phones and notes.")}
        catch(_:ArithmeticException){Preview("","The requested sample clock exceeds the WAV extent.")}
    }
}
