package com.asterion.nexus

import org.json.JSONObject

/** Check every explicit phrase against one signed inventory before emitting
 * any samples. Only the native Voice producer can resolve automatic speech;
 * never turn these bounds into a fictitious duration or a fitted phone. */
internal object NexusVoiceScore {
    data class Bounds(val gap:Long,val minimum:Long,val maximum:Long,val sung:Int,
                      val minimumWave:Long,val minimumMiB:Long)
    fun bounds(lines:List<JSONObject>,inventory:NexusVoiceInventory.Snapshot,pause:Int,
               measured:Boolean,check:()->Unit={}):Bounds {
        val rate=inventory.rate
        require(rate in 1..384000&&inventory.capacity>0&&inventory.samples>0&&inventory.textBytes>0)
        require(lines.size in 1..1024&&pause in 0..5000)
        if(measured)require(lines.size==1&&pause==0&&rate in 8000..48000&&inventory.samples>=128){
            "Reviewed Voice needs one phrase at 8–48 kHz, with at least 128 frames."
        }
        val gap=(pause.toLong()*rate+500)/1000
        var low=gap*(lines.size-1)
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
                low+=least
                high+=inventory.samples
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
                    frames+=n
                    require(frames<=inventory.samples){"$name: sung notes exceed ${inventory.samples} frames at $rate Hz."}
                }
                require(frames>=least){"$name: the reviewed phrase must contain at least $least frames."}
                low+=frames
                high+=frames
                sung++
            }
        }
        val stride=if(measured)6L else 3L
        require(low<=minOf(Int.MAX_VALUE.toLong(),(0xffff_ffffL-36)/stride)){
            "Even the shortest possible performance exceeds one WAV. Split the script into separate takes."
        }
        val bytes=44L+low*stride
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
        require(NexusCorpusProtocol.utf8(line).size<=131072){"This phrase exceeds the editable script allowance."}
        return line
    }

    fun insert(script:String,line:String,reviewed:Boolean):String{
        require(!reviewed||script.isBlank()){"The reviewed route allows only one phrase. Your current phrase was kept."}
        require(line.isNotBlank()&&line.none{it=='\n'||it=='\r'})
        val next=if(script.isBlank())line else script+(if(script.endsWith('\n')||script.endsWith('\r'))"" else "\n")+line
        require(next.length<=131072&&NexusCorpusProtocol.utf8(next).size<=131072&&
            next.lineSequence().filter{it.isNotBlank()}.take(1025).count()<=1024){
            "The complete script cannot hold another phrase. Your draft was kept."
        }
        return next
    }

    data class Preview(val text:String,val issue:String?=null)
    fun preview(script:String,inventory:NexusVoiceInventory.Snapshot,pause:Int,limit:Long,
                measured:Boolean,listening:Boolean,check:()->Unit={}):Preview{
        return try{
            val rows=NexusVoicePhrases.scriptRows(script)
            if(listening)NexusListeningReview.requireReference(rows.joinToString(" "){it.getString("text")})
            val clock=bounds(rows,inventory,pause,measured,check)
            fun ms(n:Long)=(1000*n+inventory.rate/2)/inventory.rate
            val timing=if(clock.minimum==clock.maximum)"${clock.minimum} frames · ${ms(clock.minimum)} ms"
                else "Up to ${ms(clock.maximum)} ms including pauses. Speech timing depends on the voice."
            val text="${rows.size} phrases · ${clock.sung} sung · $timing"
            Preview(text,if(clock.minimumMiB>limit)
                "The notes and pauses alone need at least ${clock.minimumMiB} MiB. Shorten this take or change the limit." else null)
        }catch(e:IllegalArgumentException){Preview("",e.message?:"Check the explicit words, phones and notes.")}
    }
}
