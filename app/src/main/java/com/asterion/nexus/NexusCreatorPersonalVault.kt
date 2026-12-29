package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import com.asterion.nexus.NexusCreatorLessonSet.Problem
import com.asterion.nexus.NexusCreatorPersonalLesson.Recipe
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption

/**
 * A private, operator-sealed record protects the recipe on disk. It is not
 * the owner's signature or the native learning grant. Every reopening must
 * also rebuild the owner's signed scope against the exact selected originals.
 * No raw image, audio, evaluator material or held-out path is kept here.
 */
internal object NexusCreatorPersonalVault {
    private const val SCHEMA="nexus.creator-private-motion-record/1"
    private val p=NexusCorpusProtocol
    private fun hash(s:String)=s.also { require(p.sha.matches(it) && it.any { c-> c!='0' }) }

    data class Record(val job:String,val binding:String,val owner:String,val sheet:String,val proof:String,
                      val recipe:Recipe,val roots:List<String>) {
        init {
            require(p.uuid.matches(job))
            listOf(binding,owner,sheet).forEach { hash(it) }
            require(proof.length in 16..144 && proof.length%2==0 && proof.all { it in "0123456789abcdef" })
            require(roots.size==13 && roots.distinct()==roots && recipe.reserved !in roots)
            roots.forEach { hash(it) }
        }
        val train get()=(recipe.roots+roots).toSet()
        val held get()=setOf(recipe.reserved)
        fun wire()=JSONObject().put("schema",SCHEMA).put("job",job).put("binding",binding).put("owner",owner)
            .put("sheet",sheet).put("proof",proof).put("recipe",recipe.wire()).put("roots",JSONArray(roots))
        companion object {
            fun read(row:JSONObject):Record {
                val result=Record(row.getString("job"),row.getString("binding"),row.getString("owner"),row.getString("sheet"),
                    row.getString("proof"),Recipe.read(row.getJSONObject("recipe")),List(13){ row.getJSONArray("roots").getString(it) })
                require(p.same(row,result.wire()))
                return result
            }
        }
    }

    private val inProcess=java.util.concurrent.atomic.AtomicBoolean(false)
    private fun <T> locked(c:Context,body:(File)->T):T {
        if(!inProcess.compareAndSet(false,true))throw Problem("Another Creator lesson is being checked. Try again shortly.")
        return try { withFileLock(c,body) } finally { inProcess.set(false) }
    }

    private fun <T> withFileLock(c:Context,body:(File)->T):T {
        val dir=File(c.noBackupFilesDir.canonicalFile,"owned-creator-motion-v1")
        require(dir.canonicalFile==dir && (dir.isDirectory || dir.mkdirs() || dir.isDirectory))
        val lock=dir.toPath().resolve("scope.lock")
        return FileChannel.open(lock,StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS).use { channel ->
            val acquired=try { channel.tryLock() } catch (_:OverlappingFileLockException) { null }
            val lease=acquired ?:throw Problem("Another personal lesson is being saved. Try again shortly.")
            lease.use { body(dir) }
        }
    }

    private fun file(dir:File,id:String):AtomicFile {
        require(p.uuid.matches(id))
        val base=File(dir,"$id.json")
        for (suffix in listOf("",".bak",".new"))File(base.path+suffix).let { require(it.canonicalFile==it) }
        return AtomicFile(base)
    }

    private fun open(dir:File,id:String):Record =
        Record.read(checkNotNull(NexusPhoneReview.load(file(dir,id)))).also { require(it.job==id) }

    fun load(c:Context,job:String):Record=locked(c){open(it,job)}

    /** A pointer only. It cannot grant access or start learning. A
     * stopped job is offered by the signed journal, not by this list. */
    fun latest(c:Context,origin:String,signal:CancellationSignal):Record?=locked(c) { dir->
        var latest:Record?=null
        val now=System.currentTimeMillis()
        Files.newDirectoryStream(dir.toPath()).use { paths->
            for(path in paths) {
                signal.throwIfCanceled()
                val name=path.fileName.toString()
                if(!name.endsWith(".json") && !name.endsWith(".json.bak"))continue
                val record=open(dir,name.removeSuffix(".bak").removeSuffix(".json"))
                val recipe=record.recipe
                if(recipe.origin==origin && now in recipe.start until recipe.end &&
                    recipe.start>(latest?.recipe?.start ?: 0L))latest=record
            }
        }
        latest
    }

    private fun conflict():Nothing=throw Problem("A teaching original overlaps a protected comparison. Keep learning and review material separate.",exactBoundaryConflict=true)
    private fun checkPrior(c:Context,train:Set<String>,held:Set<String>,signal:CancellationSignal) {
        require(train.none { it in held })
        (train+held).forEach { hash(it) }
        if (NexusLibraryLearningApproval.containsAnyTeachingSha(c, held, signal)) conflict()
        val store=NexusIntegratedExecutables
        for(row in listOfNotNull(store.acquisition(c,"E09"),store.operationalJournal(c,"E09"))) {
            val learned=row.optJSONArray("acquiredRoots") ?: continue
            for (i in 0 until learned.length()) {
                signal.throwIfCanceled()
                if(learned.getString(i) in held)conflict()
            }
        }
        val suite=store.probeReview(c,"E09") ?:return
        val protected=train+held
        fun deny(rows:JSONArray?) {
            if(rows!=null) for(i in 0 until rows.length()) {
                signal.throwIfCanceled()
                if(rows.optString(i) in protected)conflict()
            }
        }
        deny(suite.optJSONArray("used"))
        suite.optJSONObject(NexusCreatorReview.FIELD)?.let {
            deny(it.optJSONArray("consumerEvidence")); deny(it.optJSONArray("competingEvidence"))
        }
        val cases=suite.optJSONArray("cases") ?:return
        for(i in 0 until cases.length()) {
            signal.throwIfCanceled()
            val brief=cases.optJSONObject(i)?.optString("brief").orEmpty()
            if(brief.isNotBlank() && p.digest(brief) in protected)conflict()
        }
    }

    private fun disjoint(dir:File,train:Set<String>,held:Set<String>,signal:CancellationSignal) {
        Files.newDirectoryStream(dir.toPath()).use { paths ->
            for(path in paths) {
                signal.throwIfCanceled()
                val name=path.fileName.toString()
                if(!name.endsWith(".json") && !name.endsWith(".json.bak"))continue
                val record=open(dir,name.removeSuffix(".bak").removeSuffix(".json"))
                if(record.recipe.reserved in train || record.train.any { it in held })conflict()
            }
        }
    }

    /** Digests only, no signer or decoder exposed to the other profile. */
    internal fun enforceBoundaries(c:Context,train:Set<String>,held:Set<String>,signal:CancellationSignal) {
        signal.throwIfCanceled()
        checkPrior(c,train,held,signal)
        locked(c) { disjoint(it,train,held,signal) }
        signal.throwIfCanceled()
    }

    /** Same negative study boundary as enforceBoundaries(train, emptySet),
     * but extracted once for dependency invalidation rather than testing
     * every ordinary Library source separately. */
    internal fun ordinaryStudyExclusions(c:Context,signal:CancellationSignal):Set<String>{
        val denied=hashSetOf<String>()
        fun add(rows:JSONArray?){if(rows!=null)for(i in 0 until rows.length()){
            signal.throwIfCanceled();denied.add(rows.optString(i))
        }}
        NexusIntegratedExecutables.probeReview(c,"E09")?.let{suite->
            add(suite.optJSONArray("used"));suite.optJSONObject(NexusCreatorReview.FIELD)?.let{
                add(it.optJSONArray("consumerEvidence"));add(it.optJSONArray("competingEvidence"))
            }
            suite.optJSONArray("cases")?.let{cases->for(i in 0 until cases.length()){
                signal.throwIfCanceled();val brief=cases.optJSONObject(i)?.optString("brief").orEmpty()
                if(brief.isNotBlank())denied.add(NexusCorpusProtocol.digest(brief))
            }}
        }
        locked(c){dir->Files.newDirectoryStream(dir.toPath()).use{paths->for(path in paths){
            signal.throwIfCanceled();val name=path.fileName.toString()
            if(name.endsWith(".json")||name.endsWith(".json.bak"))denied.add(open(dir,name.removeSuffix(".bak").removeSuffix(".json")).recipe.reserved)
        }}}
        signal.throwIfCanceled();return denied.filterTo(hashSetOf(),NexusCorpusProtocol.sha::matches)
    }

    /** No document access or device prompt under these metadata locks. */
    fun retain(c:Context,row:Record,signal:CancellationSignal){
        val protection=p.digest("signed-creator-holdout:"+row.job+":"+p.digest(row.wire()))
        NexusE08PersonalBridge.recordProtected(c,row.held,protection,confirmed=false)
        NexusLessonCustody.enroll(c,signal) {
        NexusVisualLessonVault.enforceBoundaries(c,row.train,row.held,signal)
        checkPrior(c,row.train,row.held,signal)
        locked(c) { dir->
            disjoint(dir,row.train,row.held,signal)
            val target=file(dir,row.job)
            val saved=NexusPhoneReview.load(target)
            if(saved==null) {
                val body=row.wire()
                if(NexusPhoneBudget.spendable(dir)<2L*p.utf8(body.toString()).size+4096)
                    throw NexusCreatorSpans.StorageUnavailable()
                signal.throwIfCanceled()
                NexusPhoneReview.save(target,body)
            }
            require(open(dir,row.job)==row)
        }
        }
        NexusE08PersonalBridge.recordProtected(c,row.held,protection)
    }
}
