package com.asterion.nexus

import android.system.Os
import android.system.OsConstants
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

/**
 * A silent prefix of a single cut, never a published take, grant, training
 * item or review. The same E04 work, clocks and inference cache feed final
 * rendering. Promotion must reproduce the actual ordered pixels.
 */
internal object NexusAnimationDraft{
    private val p=NexusCorpusProtocol
    private const val SCHEMA="nexus.e04-picture-draft/1"
    data class Selection(val index:Int,val frames:Int){
        fun check(take:E04Take){
            require(take.reviseOnly==null&&take.repair==null){"Use a full render to verify protected frames"}
            require(index in take.shots.indices&&frames in 1..take.shots[index].frames){"Choose a prefix inside this shot"}
        }
        fun needsOpening(index:Int,anchored:Boolean)=index==0&&this.index!=0&&!anchored
    }
    class Saved(val plan:String,val shot:String,val codec:NexusAnimationFrames,val file:File,
                val rgba:String,val appearance:String,val scope:String,val gaps:Long,val receipt:String){
        fun digest()=NexusAnimationSequence.unpack(rgba,32)
        fun verify(check:()->Unit){
            require(file.isFile&&file.canonicalFile==file)
            codec.readback(file,digest(),check)
        }
    }

    fun scope(edition:String,plan:String,layout:JSONObject,closure:JSONArray)=p.digest(JSONObject()
        .put("schema",SCHEMA).put("producer",edition).put("plan",plan)
        .put("layout",layout).put("knowledge",closure))

    private fun directory(base:File,plan:String,shot:String,create:Boolean):File?{
        require(p.sha.matches(base.name)&&p.sha.matches(plan)&&p.uuid.matches(shot))
        val path=p.digest(plan+":"+shot)
        if(!create){
            val folder=File(base,"drafts/"+path)
            if(!folder.exists())return null
            require(folder.isDirectory&&folder.canonicalFile==folder)
            return folder
        }
        return NexusAnimationTakes.directory(NexusAnimationTakes.directory(base,"drafts"),path)
    }

    /** Each extension must cover the previous longest prefix. A missing
     * body, malformed record or changed frame is never a fresh start. */
    fun latest(base:File,plan:String,shot:E04Shot,fps:Int,check:()->Unit):Saved?{
        val folder=directory(base,plan,shot.id,false)?:return null
        var longest=0
        Files.newDirectoryStream(folder.toPath()).use{files->
            for(file in files){
                check()
                val name=file.fileName.toString()
                if(!name.endsWith(".proof"))continue
                val count=name.removeSuffix(".proof").toInt()
                require(count in 1..shot.frames&&name=="$count.proof")
                longest=maxOf(longest,count)
            }
        }
        if(longest==0)return null
        val marker=File(folder,"$longest.proof")
        require(marker.canonicalFile==marker&&marker.isFile&&marker.length() in 1..4096L)
        val envelope=JSONObject(marker.readText())
        val row=envelope.getJSONObject("body")
        val receipt=p.digest(row)
        require(receipt==envelope.get("receipt")&&row.get("schema")==SCHEMA&&
            row.get("producer")==base.name&&row.get("plan")==plan&&row.get("shot")==shot.id&&
            row.getInt("frames")==longest&&row.getInt("fps")==fps&&row.get("audio")=="none"&&
            row.get("qualityAccepted")==false&&row.get("published")==false){"The draft proof changed"}
        fun hash(key:String)=row.getString(key).also{require(p.sha.matches(it))}
        val codec=NexusAnimationFrames(row.getInt("w"),row.getInt("h"),longest,fps)
        require(codec.stride.toLong()*24L<Runtime.getRuntime().maxMemory()){"Not enough safe memory to review this draft"}
        val gaps=row.getLong("coverageGaps")
        require(gaps in 0..Math.multiplyExact(codec.stride.toLong()/4,longest.toLong()))
        val rgba=hash("rgba")
        val file=File(folder,"$rgba.apng")
        require(file.canonicalFile==file&&file.isFile&&file.length()==row.getLong("bytes")&&file.length() in 1..codec.limit)
        return Saved(plan,shot.id,codec,file,rgba,hash("appearance"),hash("scope"),gaps,receipt)
    }

    class Guard(private val saved:Saved,scope:String,clock:NexusAnimationFrames,available:Int){
        private val digest=MessageDigest.getInstance("SHA-256")
        private var count=0
        init{
            require(saved.scope==scope&&saved.codec.w==clock.w&&saved.codec.h==clock.h&&saved.codec.fps==clock.fps){
                "Animation edition, grid or Knowledge changed. Keep this draft and start a new revision."
            }
            require(available>=saved.codec.count){"A longer draft exists. Play it or extend it."}
        }
        fun accept(bytes:ByteArray){
            if(count==saved.codec.count)return
            require(bytes.size==saved.codec.stride)
            digest.update(bytes);count++
        }
        fun finish(appearance:String):JSONObject{
            require(saved.appearance==appearance&&count==saved.codec.count&&p.hex(digest.digest())==saved.rgba){
                "The new pictures differ from the retained draft. It was preserved. Start another revision instead."
            }
            return JSONObject().put("receipt",saved.receipt).put("frames",count).put("rgbaSha256",saved.rgba)
        }
    }

    /** Readback on the work file has already succeeded. Adopt it without
     * copying or ever reopening the retained file for writing. A crash
     * between rename and marker creation leaves a reusable checked body. */
    fun save(base:File,plan:String,shot:E04Shot,codec:NexusAnimationFrames,work:File,
             proof:ByteArray,scope:String,appearance:String,gaps:Long,check:()->Unit){
        val folder=checkNotNull(directory(base,plan,shot.id,true))
        require(proof.size==32&&codec.count<=shot.frames&&work.canonicalFile==work&&work.isFile)
        val rgba=p.hex(proof)
        val file=File(folder,"$rgba.apng")
        require(file.canonicalFile==file)
        check()
        if(file.exists()){
            require(file.isFile)
            codec.readback(file,proof,check)
            work.delete()
        }else{
            Os.rename(work.path,file.path)
            val fd=Os.open(folder.path,OsConstants.O_RDONLY,0)
            try{Os.fsync(fd)}finally{Os.close(fd)}
        }
        val row=JSONObject().put("schema",SCHEMA).put("producer",base.name).put("plan",plan)
            .put("shot",shot.id).put("w",codec.w).put("h",codec.h).put("fps",codec.fps)
            .put("frames",codec.count).put("rgba",rgba).put("bytes",file.length())
            .put("scope",scope).put("appearance",appearance).put("coverageGaps",gaps)
            .put("published",false).put("qualityAccepted",false).put("audio","none")
        val envelope=JSONObject().put("body",row).put("receipt",p.digest(row))
        check()
        NexusAnimationTakes.write(File(folder,codec.count.toString()+".proof"),p.utf8(p.canonical(envelope)))
    }
}
