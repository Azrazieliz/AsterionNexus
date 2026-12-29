package com.asterion.nexus

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.RandomAccessFile
import kotlin.math.PI

/**
 * Private work only. This namespace must never be enumerated as a signed
 * first edition, published file, review receipt, or native authority.
 * The run lock serializes recovery and edits across workers. An edit writes
 * its immutable body before advancing the head, preserving every parent.
 */
internal class NexusCreatorDrafts(c: Context, private val id: String) {
    private val p = NexusCorpusProtocol
    private val root = File(c.noBackupFilesDir, "nexus-creator-drafts").canonicalFile
    private val dir = File(root, id)
    init {
        require(p.uuid.matches(id) && root.parentFile == c.noBackupFilesDir.canonicalFile &&
            dir.canonicalFile == dir && (dir.isDirectory || dir.mkdirs() || dir.isDirectory))
    }
    private fun file(name: String) = File(dir, name).also { require(it.canonicalFile == it) }

    fun <T> exclusive(block: () -> T): T = RandomAccessFile(file("write.lock"), "rw").use { lock ->
        val held = try { lock.channel.tryLock() } catch (_: java.nio.channels.OverlappingFileLockException) { null }
        checkNotNull(held) { "A Creator job is updating this exact draft. Try again after it stops." }
        try { block() } finally { held.release() }
    }

    private fun read(name: String): String? {
        val target = AtomicFile(file(name))
        return try {
            target.openRead().use {
                val n = it.channel.size()
                require(NexusJournalWire.admitLocal(n)) { "Insufficient working memory for this exact Creator checkpoint" }
                val bytes = ByteArray(n.toInt())
                java.io.DataInputStream(it).readFully(bytes)
                require(it.read() == -1)
                String(bytes, Charsets.UTF_8)
            }
        } catch (missing: FileNotFoundException) {
            if (target.baseFile.exists()) throw missing
            null
        }
    }

    private fun write(name: String, text: String) {
        val data = p.utf8(text)
        require(NexusJournalWire.admitLocal(data.size.toLong()) && data.size.toLong()<=NexusPhoneBudget.spendable(dir))
        val target = AtomicFile(file(name))
        val out = target.startWrite()
        try {
            out.write(data)
            target.finishWrite(out)
        } catch (e: Throwable) {
            target.failWrite(out)
            throw e
        }
        check(read(name) == text) { "The Creator checkpoint could not be read back" }
    }

    /** One small exact pin per original plus an atomic digest-chain head.
     * A large roster never has to be rewritten or decoded as a monolithic
     * source array after each pin. Legacy inline journals migrate in place,
     * writing all immutable records before switching the head. */
    class Work internal constructor(val id:String,val binding:String,
        internal var chain:String,internal val roots:MutableSet<String> = HashSet(),
        var count:Int=0,var measured:Int=0,var firstSha:String?=null)
    private fun seed(binding:String)=p.digest(JSONObject().put("schema","nexus.creator-source-pins/2").put("id",id).put("binding",binding))
    private fun sourceName(index:Int)="original-$index.json"
    private fun exact(prior:JSONObject,source:JSONObject)=prior.getString("sha256")==source.getString("sha256")&&
        prior.getLong("length")==source.getLong("length")&&prior.getString("reference")==source.getString("reference")
    private fun step(chain:String,index:Int,row:JSONObject)=p.digest(JSONObject().put("parent",chain).put("index",index).put("source",row))
    private fun sourceAt(index:Int)=read(sourceName(index))?.let(::JSONObject)
    private fun observe(work:Work,row:JSONObject){
        val sha=row.getString("sha256")
        require(p.sha.matches(sha)&&row.getLong("length")>0&&p.sha.matches(row.getString("reference"))&&work.roots.add(sha)){
            "Missing, damaged or duplicate Creator original pin"
        }
        if(work.firstSha==null)work.firstSha=sha
        if(row.has("measurement"))work.measured++
        work.chain=step(work.chain,work.count,row)
        work.count=Math.incrementExact(work.count)
    }
    private fun persistHead(work:Work){
        write("work.json",JSONObject().put("schema","nexus.creator-source-pins/2")
            .put("id",id).put("binding",work.binding).put("count",work.count).put("chain",work.chain).toString())
    }
    private fun saveSource(index:Int,row:JSONObject):JSONObject{
        val prior=sourceAt(index)
        if(prior!=null){
            require(exact(prior,row)){"An interrupted original pin differs from the exact selected source"}
            return prior
        }
        write(sourceName(index),row.toString())
        return checkNotNull(sourceAt(index)).also{require(p.same(it,row))}
    }
    private fun load(binding:String?,create:Boolean,check:()->Unit={}):Work{
        val saved=read("work.json")
        if(saved==null){
            require(create&&binding!=null&&p.sha.matches(binding))
            return Work(id,binding,seed(binding)).also(::persistHead)
        }
        val head=JSONObject(saved)
        val actual=head.getString("binding")
        require(p.sha.matches(actual)&&head.getString("id")==id&&(binding==null||actual==binding)){
            "This request already has different source or objective pins. Start a new request."
        }
        val work=Work(id,actual,seed(actual))
        if(head.optString("schema")=="nexus.creator-source-pins/2"){
            val count=head.getInt("count");require(count>=0)
            for(i in 0 until count){check();observe(work,checkNotNull(sourceAt(i)){"Missing original pin"})}
            require(work.count==count&&work.chain==head.getString("chain")){"The Creator pin chain changed"}
        }else{
            require(!head.has("schema"))
            val rows=head.getJSONArray("sources")
            for(i in 0 until rows.length()){check();observe(work,saveSource(i,rows.getJSONObject(i)))}
            persistHead(work)
        }
        return work
    }
    /** Called under exclusive(). Binding immutable from first retained pin. */
    fun open(binding:String,check:()->Unit={}):Work=load(binding,true,check)

    /** Background reopen cannot create input authority or add another source. */
    fun requireOpening(binding:String,count:Int,check:()->Unit={}):Work{
        require(count>0)
        return load(binding,false,check).also{require(it.count==count)}
    }

    /** Already observed, historical evidence; not authorization to
     * consume the current source without checking its exact content. */
    fun retained(work:Work,index:Int,reference:String):Boolean{
        require(work.id==id&&index>=0&&p.sha.matches(reference))
        if(index>=work.count)return false
        require(checkNotNull(sourceAt(index)).getString("reference")==reference){"Creator source selection changed"}
        return true
    }

    fun pin(work:Work,index:Int,source:JSONObject){
        require(work.id==id&&index>=0)
        if(index<work.count){
            require(exact(checkNotNull(sourceAt(index)),source)){
                "Original ${index+1} changed. Restore it or start a separate request."
            }
        }else{
            require(index==work.count&&source.getString("sha256") !in work.roots){
                "The same original was selected twice. Include each exact original once."
            }
            observe(work,saveSource(index,source))
            persistHead(work)
        }
    }

    private fun body(digest: String): JSONObject {
        require(p.sha.matches(digest))
        val text = checkNotNull(read("motion-" + digest + ".json")) { "Missing motion revision" }
        require(p.digest(text) == digest) { "The motion draft changed on disk" }
        return JSONObject(text).also {
            require(it.getString("protocol") == "nexus.creator.motion-controls/1" && it.getString("job") == id)
            it.put("draftDigest", digest)
        }
    }

    fun motion(request: String? = null): JSONObject? {
        val head = read("motion.head") ?: return null
        require(p.sha.matches(head))
        val row = body(request ?: head)
        val work = load(null,false)
        require(row.getString("sourceSha256") == work.firstSha && row.getString("binding") == work.binding)
        return row
    }

    private fun commit(curve: JSONObject): JSONObject {
        val encoded = curve.toString()
        val key = p.digest(encoded)
        val name = "motion-" + key + ".json"
        val existing = read(name)
        if (existing == null) write(name, encoded) else check(existing == encoded)
        val saved = body(key)
        write("motion.head", key)
        return saved
    }

    fun initial(work: Work, curve: JSONObject): JSONObject {
        check(read("motion.head") == null)
        check(curve.getString("sourceSha256") == work.firstSha)
        return commit(curve.put("job", id).put("binding", work.binding).put("edition", 1))
    }

    fun edit(basis: String, frame: Int, shoulder: Double, elbow: Double): JSONObject {
        val live = checkNotNull(motion())
        require(live.getString("draftDigest") == basis) { "The motion draft changed. Reopen the current revision." }
        val edition = live.getInt("edition")
        require(edition > 0) { "Invalid motion draft revision" }
        require(shoulder in -100 * PI..100 * PI && elbow in -100 * PI..100 * PI)
        val keys = live.getJSONArray("controlsRadians")
        require(frame in 0 until keys.length())
        val old = keys.getJSONArray(frame)
        if (old.getDouble(0) == shoulder && old.getDouble(1) == elbow) return live
        keys.put(frame, JSONArray(listOf(shoulder, elbow)))
        live.remove("draftDigest")
        live.remove("maxObservationResidualM") // the old fit is not a measurement of an edited curve
        return commit(live.put("parentDraftDigest", basis).put("edition", Math.incrementExact(edition)).put("editedFrame", frame))
    }
}
