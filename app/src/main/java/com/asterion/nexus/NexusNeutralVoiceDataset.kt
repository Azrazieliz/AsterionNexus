package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Actual original public speech is separate from owner voice identity.
 * Speaker credit is retained only for source attribution and holdout grouping,
 * never as a character/artist enrollment or a conditioning input. Whole
 * transcript labels do not invent phone boundaries. */
internal object NexusNeutralVoiceDataset{
    const val ROOT="asterion/neutral-voice/"
    const val SHA="3ffa1ee26f51dba5c4aa17dfa05efa42737ef7ab0cde003ed61448d709f2fda5"
    const val SCHEMA="nexus.neutral-voice-public-corpus/1"
    const val FIELD="neutralPublicSpeech"
    private val p=NexusCorpusProtocol
    data class Source(val row:JSONObject){
        val file get()=row.getString("file");val sha get()=row.getString("sha256");val bytes get()=row.getLong("bytes")
        val role get()=row.getString("role");val speaker get()=row.getString("speakerCredit")
        fun family()="neutral-public-speech-speaker/1/"+p.digest(row.getString("sourceProject")+"\n"+speaker)
        fun wire()=p.copy(row)
    }
    fun parse(raw:ByteArray):List<Source>{
        require(p.hex(MessageDigest.getInstance("SHA-256").digest(raw))==SHA)
        val root=JSONObject(String(raw,Charsets.UTF_8));require(root.getString("schema")==SCHEMA)
        val items=root.getJSONArray("files");val rows=(0 until items.length()).map{i->Source(p.copy(items.getJSONObject(i))).also{s->
            val row=s.row;require(s.file.matches(Regex("(tatoeba-[0-9]+[.]mp3|lingua-[0-9]+[.]wav)"))&&p.sha.matches(s.sha)&&s.bytes in 1..524288L&&s.role in setOf("construction","sealed"))
            require(row.getString("mime")==if(s.file.endsWith(".mp3"))"audio/mpeg" else "audio/wav")
            require(s.speaker.isNotBlank()&&row.getString("transcript").isNotBlank()&&row.getString("transcriptCredit").isNotBlank()&&row.getString("transcriptLicense").isNotBlank())
            val license=row.getString("audioLicense");require(license in setOf("CC-BY-4.0","CC0-1.0"))
            require(row.getString("audioLicenseUrl")==(if(license=="CC0-1.0")"https://creativecommons.org/publicdomain/zero/1.0/" else "https://creativecommons.org/licenses/by/4.0/"))
            for(field in listOf("sourcePage","recordingUrl","audioAttributionUrl"))require(row.getString(field).startsWith("https://"))
        }}
        val construction=rows.filter{it.role=="construction"};val sealed=rows.filter{it.role=="sealed"}
        require(rows.map{it.sha}.distinct().size==rows.size&&rows.map{it.file}.distinct().size==rows.size&&
            construction.map{it.family()}.toSet().size>=2&&sealed.map{it.family()}.toSet().size>=2&&
            construction.map{it.family()}.toSet().intersect(sealed.map{it.family()}.toSet()).isEmpty()&&
            construction.map{it.row.getString("transcript")}.toSet().intersect(sealed.map{it.row.getString("transcript")}.toSet()).isEmpty())
        return rows
    }
    fun sources(c:Context)=c.assets.open(ROOT+"manifest.json").use{parse(it.readBytes())}
    private fun sourceFile(dir:File,s:Source)=File(dir,s.sha+if(s.file.endsWith(".mp3"))".mp3" else ".wav").also{require(it.canonicalFile==it.absoluteFile)}
    fun prepare(c:Context,dir:File,excluded:(String)->Boolean,signal:CancellationSignal):List<JSONObject>{
        val rows=mutableListOf<JSONObject>()
        for(source in sources(c)){
            signal.throwIfCanceled()
            if(source.role=="construction"&&excluded(source.sha))continue
            val file=sourceFile(dir,source)
            if(!file.isFile){
                val pending=File.createTempFile("e06-neutral-",".part",dir)
                try{
                    c.assets.open(ROOT+source.file).use{input->pending.outputStream().use{output->val block=ByteArray(32768)
                        while(true){signal.throwIfCanceled();val n=input.read(block);if(n<0)break;require(n>0&&n<=source.bytes-output.channel.position());output.write(block,0,n)};output.fd.sync()}}
                    require(NexusOriginalStore.matches(pending,source.bytes,source.sha){signal.throwIfCanceled()})
                    NexusAnimationTakes.publishStage(pending,file){require(NexusOriginalStore.matches(file,source.bytes,source.sha){signal.throwIfCanceled()})}
                }finally{pending.delete()}
            }
            require(NexusOriginalStore.matches(file,source.bytes,source.sha){signal.throwIfCanceled()})
            val temporary=if(source.file.endsWith(".mp3"))File.createTempFile("e06-neutral-",".wav",c.cacheDir)else null
            val test=try{
                val pcm=temporary?:file
                val decoded=if(temporary!=null)NexusAnimationOriginalAudio.convertExistingToWav(file,temporary,signal,acoustic=true)else source.sha
                NexusVoiceLabDataset.measure(pcm,signal).put("decodedSha256",decoded).put("decodedOriginalSha256",source.sha)
            }finally{temporary?.delete()}
            require(test.getBoolean("testPassed")&&NexusVoiceAcousticInput.projectedFrames(test.getLong("frames"),test.getInt("rate"))>=NexusVoiceLibraryFoundation.STUDIO_FRAMES)
            rows.add(JSONObject().put("sha256",source.sha).put("bytes",source.bytes).put("work",source.family()).put("origin","independent-public-speech-original")
                .put("file",file.name).put("test",test).put("testBinding",NexusVoiceLabFeatures.binding(source.sha,source.bytes,test)).put("preference",0.0)
                .put(FIELD,source.wire()).put("publicCorpusSha256",SHA).put("publicRole",source.role))
        }
        return rows
    }
    fun open(c:Context,dir:File,row:JSONObject,signal:CancellationSignal):File{
        require(row.getString("publicCorpusSha256")==SHA&&row.getString("origin")=="independent-public-speech-original")
        val s=sources(c).single{it.sha==row.getString("sha256")}
        require(p.same(s.wire(),row.getJSONObject(FIELD))&&s.bytes==row.getLong("bytes")&&s.family()==row.getString("work")&&s.role==row.getString("publicRole"))
        val file=sourceFile(dir,s);require(file.name==row.getString("file")&&NexusOriginalStore.matches(file,s.bytes,s.sha){signal.throwIfCanceled()})
        val test=row.getJSONObject("test");require(test.getBoolean("testPassed")&&test.getString("decodedOriginalSha256")==s.sha&&p.sha.matches(test.getString("decodedSha256"))&&
            row.getString("testBinding")==NexusVoiceLabFeatures.binding(s.sha,s.bytes,test))
        return file
    }
    /** Same exact integer sample allocation as NexusCreatorCurriculum.add.
     * Each actual held speaker independently must avoid regression and the
     * actual public samples must improve; synthetic exercises cannot hide a
     * failing public speech population. */
    fun qualification(evaluation:JSONArray,before:JSONArray,after:JSONArray,steps:Int=NexusCreatorCurriculum.STEPS):JSONObject?{
        val count=evaluation.length();require(count in 1..steps&&before.length()==steps&&after.length()==steps)
        val beforePublic=JSONArray();val afterPublic=JSONArray();val groups=linkedMapOf<String,Pair<Double,Double>>();val originals=JSONArray();var offset=0
        for(i in 0 until count){val sample=evaluation.getJSONObject(i);val n=steps/count+if(i<steps%count)1 else 0
            if(sample.has(FIELD)){
                require(sample.getString("publicRole")=="sealed"&&sample.getString("publicCorpusSha256")==SHA)
                val group=sample.getString("work");val pair=groups[group]?: (0.0 to 0.0);var b=pair.first;var a=pair.second
                for(k in offset until offset+n){val x=before.getDouble(k);val y=after.getDouble(k);require(x.isFinite()&&y.isFinite()&&x>=0.0&&y>=0.0);b+=x;a+=y;beforePublic.put(x);afterPublic.put(y)}
                groups[group]=b to a;originals.put(sample.getString("sha256"))
            }
            offset+=n
        }
        require(offset==steps)
        if(groups.isEmpty())return null
        val nonregression=groups.size>=2&&groups.values.all{it.second<=it.first+1e-8*(1+it.first)}
        return JSONObject().put("schema","nexus.public-speech-acoustic-heldout/1").put("corpusSha256",SHA)
            .put("speakerGroups",groups.size).put("originals",originals).put("samples",beforePublic.length())
            .put("before",beforePublic).put("after",afterPublic).put("speakerNonRegression",nonregression)
            .put("improved",nonregression&&NexusLabTestDecision.beneficial(beforePublic,afterPublic))
            .put("claimsPronunciation",false).put("claimsVocalIdentity",false).put("claimsNaturalSpeechSynthesis",false)
    }
}
