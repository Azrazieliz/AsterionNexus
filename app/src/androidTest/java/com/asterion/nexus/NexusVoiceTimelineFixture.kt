package com.asterion.nexus
import android.content.Context
import org.json.*
import java.io.*
import java.util.concurrent.CancellationException
import java.security.MessageDigest
internal object NexusVoiceTimelineFixture {
fun verify(context:Context){
    val p=NexusCorpusProtocol
    val root=java.nio.file.Files.createTempDirectory(context.noBackupFilesDir.toPath(),"voice-paged").toFile()
    try {
        val work="b".repeat(64);val revision="a".repeat(64)
        val dir=File(root,work);check(dir.mkdir())
        val count=1800;val wave=File(dir,"phrases.wav")
        var chain=work
        val evidence="x".repeat(24*1024)
        RandomAccessFile(wave,"rw").use{file->
            for(i in 0 until count){
                val offset=44L+3L*i
                val pcm=NexusVoicePhraseAudio.write(file,offset,offset+3,0,JSONArray().put(i),ByteArray(6)){}
                val row=JSONObject().put("revision",revision).put("sampleRate",24000).put("channels",1)
                    .put("previous",chain).put("request",p.digest("phrase/"+i)).put("timeline",JSONObject().put("end",1))
                    .put("offset",offset).put("startFrame",i).put("pcmDigest",pcm).put("largeObservation",evidence)
                NexusVoiceTimeline.write(dir,i,row){};chain=p.digest(row)
            }
            val pad=NexusSoundWaveContainer.finalizePcm(file,count.toLong(),1,NexusArrangement.header(count,24000,1)){}
            check(pad==0)
            val actual=NexusVoicePhraseAudio.finalizedDigest(file,count,24000,1,0,revision,work,chain,
                count,{i->NexusVoiceTimeline.read(dir,i)},0,ByteArray(8192)){}
            check(actual==p.hex(MessageDigest.getInstance("SHA-256").digest(wave.readBytes())))
        }
        var seen=0
        try{
            NexusVoiceTimeline.seal(dir,work,count,chain){if(++seen==1750)throw CancellationException("fixture pause")}
            error("Cancellation did not interrupt index sealing")
        }catch(_:CancellationException){}
        check(!File(dir,"timeline.sha256").exists())
        val timeline=NexusVoiceTimeline.seal(dir,work,count,chain){}
        check(timeline.getLong("recordsBytes")>40L*1024*1024)
        val record=JSONObject().put("audioWork",work).put("chain",chain).put("phraseTimeline",timeline)
        check(record.toString().length<1024)
        val reopened=NexusVoiceTimeline.openDirectory(dir,record){}
        check(reopened.size==count&&reopened.row(1799).getInt("startFrame")==1799)
        val last=File(dir,"1799.json")
        val original=last.readText()
        last.writeText(original.replace("largeObservation","changedObservation"))
        check(runCatching{reopened.row(1799)}.isFailure)
        last.writeText(original)
        check(reopened.row(1799).getInt("startFrame")==1799)
        check(NexusVoiceTimeline.retainedBytes(record)>40L*1024*1024)
    }finally{root.deleteRecursively()}
}
}
