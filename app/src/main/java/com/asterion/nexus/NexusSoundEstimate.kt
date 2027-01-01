package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONObject

/** Predict the ordinary E05 output from this edition's own signed clock.
 * This is not permission to render, permission to enlarge a limit, or proof
 * that a prior journal exists. Production still obtains the native grid and
 * compares the exact WAV header, then admits only missing bytes. */
internal object NexusSoundEstimate {
    private const val MIB=1L shl 20
    private val p=NexusCorpusProtocol
    data class Edition(val rate:Int,val channels:Int,val window:Int,val prefix:Int,
                       val score:Int,val form:Int,val briefFloor:Int?,val merges:Boolean,val acousticGoal:Boolean=false,val sharedRhythm:Boolean=false,val harmonicGoal:Boolean=false,val wholeForm:Boolean=false,val timbreGoal:Boolean=false){
        init{
            require(rate>0&&channels in 1..(Short.MAX_VALUE/3)&&rate<=Int.MAX_VALUE/(3*channels)&&
                prefix>=2&&prefix<=window/2&&window-prefix>=4&&score>2&&form>1&&
                (briefFloor==null||briefFloor>0)){"The signed Sound layout cannot make this WAV."}
        }
        val phraseBytes=minOf(score-2,form-1)
        fun checkText(brief:String,sections:List<List<String>>){
            if(briefFloor!=null&&!merges)require(p.utf8(brief).size<=briefFloor){
                "Shorten the sound brief to $briefFloor UTF-8 bytes for this edition."
            }
            sections.forEachIndexed{i,row->
                require(row.all{p.utf8(it).size<=phraseBytes}){
                    "Section ${i+1}: keep each choice within $phraseBytes UTF-8 bytes."
                }
            }
        }
    }
    fun edition(row:JSONObject,revision:String):Edition{
        require(row.getString("revision")==revision)
        return Edition(row.getInt("sampleRate"),row.getInt("channels"),row.getInt("frames"),
            row.getInt("prefix"),row.getInt("scoreCapacity"),row.getInt("formCapacity"),
            if(row.has("briefUtf8Floor"))row.getInt("briefUtf8Floor")else null,
            row.optBoolean("briefHasMerges",true),
            row.optString("acousticMacroLanguagePolicy")=="asterion.sound-acoustic-macro-language/1",
            row.optString("sharedRhythmPolicy")=="asterion.sound-shared-master-rhythm/1",
            row.optString("harmonicGoalPolicy")=="asterion.sound-acquired-harmonic-goal/1",
            row.optString("wholeFormPolicy")=="asterion.sound-whole-form-clock/1",
            row.optString("timbreGoalPolicy")=="asterion.sound-acquired-timbre-goal/1")
    }
    fun lines(score:String):List<String>{
        if(score.isNotEmpty())require(NexusJournalWire.admitLocal(score.length.toLong(),16))
        return score.lineSequence().filter{it.isNotBlank()}.toList()
    }

    /** Retain the exact previous suffix the signed form can represent.
     * Every authored section remains in the output plan, not the JNI call. */
    fun formSuffix(previous:List<String>,options:List<String>,capacity:Int):List<String>{
        require(options.isNotEmpty()&&capacity>0)
        var used=options.minOf{NexusCorpusProtocol.utf8(it).size.toLong()}
        var first=previous.size
        while(first>0){
            val bytes=NexusCorpusProtocol.utf8(previous[first-1]).size.toLong()+1
            if(used+bytes>=capacity)break
            used+=bytes;first--
        }
        return previous.subList(first,previous.size)
    }

    data class TaskScore(val score:String,val fromBrief:Boolean,val problem:String?=null)

    /** An ordinary task can use the owner's own words as one short section.
     * Do not fabricate an arrangement, prune text to fit an edition, or
     * reinterpret a punctuation character as a hidden choice in the score. */
    fun taskScore(ordinary:Boolean,brief:String,explicitScore:String):TaskScore{
        if(!ordinary||explicitScore.isNotBlank())return TaskScore(explicitScore,false)
        val section=brief.lineSequence().map(String::trim).filter(String::isNotEmpty).joinToString(" ")
        return if('|' in section)TaskScore("",true,
            "For a single section, describe the sound without |, or set alternatives in Sound options.")
        else TaskScore(section,true)
    }

    fun sections(lines:List<String>,bpm:Int,beats:Int,bars:Int):List<List<String>>{
        require(bpm>0&&beats>0&&bars>0){"Use positive tempo, beats and bars for the musical clock."}
        return choices(lines)
    }
    fun choices(lines:List<String>):List<List<String>>{
        require(lines.isNotEmpty()){"Enter at least one score section."}
        return lines.mapIndexed{i,line->
            line.splitToSequence('|').map{it.trim()}.distinct().toList().also{options->
                require(options.isNotEmpty()&&options.all{it.isNotBlank()}){"Section ${i+1}: use nonempty choices separated by |."}
            }
        }
    }

    data class Space(val frames:Long,val wave:Long,val records:Long,val recordBytes:Long,val peak:Long){
        val minimumMiB get()=(wave+MIB-1)/MIB
    }
    fun space(layout:Edition,count:Int,bpm:Int,beats:Int,bars:Int,memory:Boolean,oneCopy:Boolean):Space{
        require(count>0&&bpm>0&&beats>0&&bars>0)
        val totalBars=Math.multiplyExact(count.toLong(),bars.toLong())
        val frames=NexusSampleClock.musicalFrame(totalBars,layout.rate,bpm,beats)
        require(frames>=count&&(!memory||frames>=totalBars)){"The actual musical clock must retain a nonempty frame interval for every section or remembered bar."}
        return spaceAt(layout,frames,if(memory)Math.toIntExact(totalBars) else count,memory,oneCopy)
    }
    fun durationEnds(rate:Int,count:Int,micros:Long):LongArray=NexusSampleClock.elapsedEnds(rate,count,micros)
    fun durationSpace(layout:Edition,count:Int,micros:Long,oneCopy:Boolean):Space=
        spaceAt(layout,durationEnds(layout.rate,count,micros).last(),count,false,oneCopy)
    fun parseDuration(seconds:String):Long=NexusSampleClock.parseDuration(seconds)
    fun partitionedSpace(layout:Edition,frames:Long,sections:Int,oneCopy:Boolean):Space=spaceAt(layout,frames,sections,false,oneCopy)
    private fun spaceAt(layout:Edition,frames:Long,sections:Int,memory:Boolean,oneCopy:Boolean):Space{
        val stride=3*layout.channels
        require(frames in 1..minOf(Int.MAX_VALUE.toLong(),(0xffff_ffffL-36)/stride)){
            "This score exceeds a single WAV. Shorten it or divide it into separate takes."
        }
        val wave=NexusSoundWaveContainer.alignedBytes(frames,layout.channels)
        val minimumWindow=layout.window-layout.prefix-minOf(layout.prefix/4,(layout.window-layout.prefix-2)/2)
        val rows=(frames+minimumWindow-1)/minimumWindow+sections
        val bytes=if(memory)NexusSoundPulse.RECORD_BYTES else 36L
        val peak=NexusPhoneBudget.privateAudioPeak(wave,rows*bytes+NexusIntegratedResults.PUBLICATION_RESERVE,oneCopy)
        return Space(frames,wave,rows,bytes,peak)
    }

    data class Snapshot(val layout:Edition,val oneCopy:Boolean,val spendable:Long,val fullArrangement:Boolean=false)
    fun inspect(c:Context,pin:NexusPrivateReviewSource.Binding,permit:String?,signal:CancellationSignal):Snapshot{
        require(pin.profile=="E05"&&pin.kind=="integrated")
        val route=NexusMeasuredProduction.current(c,pin,permit)
        val layout=NexusVisualKnowledge.read(c,pin,signal){native->
            val q=JSONObject().put("method","nativeSoundSequence").put("mode","inspect")
                .put("describePrompt",true).put("describeSharedRhythm",true).put("describeHarmonicGoals",true).put("describeWholeForm",true).put("describeTimbreGoals",true).put("expected",pin.revision)
            edition(JSONObject(native.request(q.toString())),pin.revision)
        }
        signal.throwIfCanceled()
        return Snapshot(layout,NexusPhoneBudget.samePrivateVolume(c),NexusPhoneBudget.spendable(c.noBackupFilesDir),route?.fullArrangement==true)
    }

    data class Preview(val summary:String,val problem:String?=null)
    fun durationPreview(info:Snapshot?,brief:String,score:String,seconds:String,approved:Long?):Preview{
        if(approved==null)return Preview("","Set a per-WAV storage allowance.")
        if(brief.isBlank()||score.isBlank())return Preview("")
        return try{
            val rows=lines(score);val choices=choices(rows);val micros=parseDuration(seconds)
            val layout=info?.layout?:return Preview("")
            layout.checkText(brief.trim(),choices)
            val size=durationSpace(layout,rows.size,micros,info.oneCopy)
            val summary="${size.frames.toDouble()/layout.rate} s · ${size.wave} bytes · 24-bit PCM · ${layout.rate} Hz · ${layout.channels} ch"+
                "\nAbout ${(size.peak+MIB-1)/MIB} MiB required including recovery."
            Preview(summary,if(size.minimumMiB>approved)"Set the WAV allowance to at least ${size.minimumMiB} MiB." else null)
        }catch(e:Exception){Preview("",e.message?:"Check elapsed duration.")}
    }
    fun preview(info:Snapshot?,brief:String,score:String,tempo:String,beats:String,bars:String,
                approved:Long?,memory:Boolean,reviewed:Boolean):Preview{
        if(approved==null)return Preview("","Set a per-WAV limit of 1–4,096 MiB.")
        if(brief.isBlank()||score.isBlank())return Preview("")
        val bpm=tempo.trim().toIntOrNull()?:0
        val beatCount=beats.trim().toIntOrNull()?:0
        val perSection=bars.trim().toIntOrNull()?:0
        return try{
            val rows=lines(score)
            val phrases=sections(rows,bpm,beatCount,perSection)
            if(memory)require((!reviewed||info?.fullArrangement==true)&&perSection>=2){"Use at least two bars per section to follow the previous bar."}
            if(reviewed){
                require(rows.none{'/' in it}){"Enter each reviewed section on its own line, without /."}
                NexusSoundReview.plan(rows.joinToString("/"),"${bpm}x${beatCount}x$perSection")
            }
            val layout=info?.layout?:return Preview("")
            layout.checkText(brief.trim(),phrases)
            if(memory)NexusSoundPulse(layout.rate,bpm,beatCount,perSection,layout.channels,layout.window,layout.prefix)
            val size=space(layout,rows.size,bpm,beatCount,perSection,memory,info.oneCopy)
            if(reviewed)require(layout.rate==16000&&layout.channels==2&&size.frames>layout.window){
                "Reviewed scores need stereo 16 kHz and more than one native window."
            }
            val ms=(size.frames*1000+layout.rate/2)/layout.rate
            val time="${ms/1000}.${(ms%1000).toString().padStart(3,'0')} s"
            val storage=if(info.oneCopy)"shared private file where possible" else "includes a retained copy"
            val summary="$time · ${size.wave} bytes · 24-bit PCM · ${layout.rate} Hz · ${layout.channels} ch\n"+
                "New take: about ${(size.peak+MIB-1)/MIB} MiB including journal and publication ($storage). "+
                "${info.spendable/MIB} MiB available after reserve."+
                if(size.peak>info.spendable)" Free space for a new take. A saved prefix may still resume." else ""
            Preview(summary,if(size.minimumMiB>approved)"Set the WAV limit to at least ${size.minimumMiB} MiB, or shorten the score." else null)
        }catch(e:Exception){Preview("",e.message?:"Check the score and clock.")}
    }
}
