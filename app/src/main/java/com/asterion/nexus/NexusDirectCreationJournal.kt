package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Durable frontier for ordinary E09 Create. The exact producer, original
 * roots and objective select one private construction. The native decoder is
 * not claimed resumable before it returns; afterwards the exact completed
 * native closure survives interrupted signing/indexing without decoding again. */
internal class NexusDirectCreationJournal private constructor(
    private val dir:File,private val control:AtomicFile,private val state:JSONObject,
    private val identity:JSONObject,private val maximum:Long
){
    private val p=NexusCorpusProtocol
    val namespace:String=state.getString("namespace").also{require(p.uuid.matches(it))}
    val artistOrdinaryExpression:Boolean=state.optBoolean("artistOrdinaryExpression")
    val themeSpatialIntervals:Boolean=state.optBoolean("themeSpatialIntervals")
    val stylePairwiseRelations:Boolean=state.optBoolean("stylePairwiseRelations")
    val seed:String=state.getString("seed").also{require(p.sha.matches(it))}
    private val resultFile=AtomicFile(File(dir,"native-result.json"))

    fun textSpecialistRoute(pin:NexusPrivateReviewSource.Binding,supply:()->JSONObject?):JSONObject?{
        if(!state.has("textSpecialistRoute")){
            // Old completed results retain their exact prior execution.
            val route=if(state.has("resultSha256"))null else supply()
            state.put("textSpecialistRoute",route?:JSONObject.NULL);NexusPhoneReview.save(control,state)
        }
        return state.optJSONObject("textSpecialistRoute")?.also{NexusTextSpecialistRouting.check(it,pin)}
    }
    fun retainedTextSpecialistRoute():JSONObject?=state.optJSONObject("textSpecialistRoute")

    fun completed(c:Context,producer:NexusPrivateReviewSource.Binding,profile:String,project:String,
                  signal:CancellationSignal):JSONObject?{
        val digest=state.optString("resultSha256").takeIf(p.sha::matches)?:return null
        val row=NexusKnowledgeFiles.recoverDirectCreation(c,namespace,producer,profile,project,digest,
            state.optString("completedSha256").takeIf(p.sha::matches),signal)?:return null
        finish(row)
        return row
    }

    /** The caller verifies the normal exact native closure contract on both
     * new and retained results, before signing any Knowledge file. */
    fun result(signal:CancellationSignal,invoke:()->String,validate:(String)->Unit):String{
        signal.throwIfCanceled()
        if(state.has("resultSha256")){
            val bytes=state.getLong("resultBytes")
            require(bytes in 1..maximum&&p.sha.matches(state.getString("resultSha256")))
            val raw=resultFile.openRead().use{
                require(it.channel.size()==bytes&&bytes<=Int.MAX_VALUE)
                String(it.readBytes(),Charsets.UTF_8)
            }
            require(p.utf8(raw).size.toLong()==bytes&&p.digest(raw)==state.getString("resultSha256")){"Retained native construction changed"}
            validate(raw);return raw
        }
        val raw=invoke();validate(raw);signal.throwIfCanceled()
        val bytes=p.utf8(raw)
        require(bytes.isNotEmpty()&&bytes.size.toLong()<=maximum&&bytes.size.toLong()<=NexusPhoneBudget.spendable(dir))
        val out=resultFile.startWrite()
        try{out.write(bytes);resultFile.finishWrite(out)}
        catch(failure:Throwable){resultFile.failWrite(out);throw failure}
        state.put("resultSha256",p.digest(raw)).put("resultBytes",bytes.size.toLong())
        NexusPhoneReview.save(control,state)
        return raw
    }
    fun finish(row:JSONObject){
        require(row.getString("namespace")==namespace&&row.getString("profile")==identity.getString("profile")&&
            row.getString("creationResultSha256")==state.getString("resultSha256")&&p.sha.matches(row.getString("sha256")))
        state.put("completedSha256",row.getString("sha256"))
        NexusPhoneReview.save(control,state)
        // The signed and reopened Knowledge is now the retained output.
        // Only this journal's disposable duplicate native closure is removed.
        resultFile.delete()
    }
    companion object{
        private val p=NexusCorpusProtocol
        internal fun identity(producer:NexusPrivateReviewSource.Binding,profile:String,project:String,
                              objective:JSONObject):JSONObject{
            require(producer.profile=="E09"&&profile.matches(Regex("K0[1-6]")))
            return JSONObject().put("schema","nexus.direct-creator-job/1").put("producer",producer.sha)
                .put("producerRevision",producer.revision).put("profile",profile).put("project",project)
                .put("objectiveSha256",p.digest(objective))
        }
        fun open(c:Context,producer:NexusPrivateReviewSource.Binding,profile:String,project:String,
                 objective:JSONObject,signal:CancellationSignal):NexusDirectCreationJournal{
            signal.throwIfCanceled()
            val identity=identity(producer,profile,project,objective)
            val root=File(c.noBackupFilesDir.canonicalFile,"nexus-direct-creator-jobs")
            require(root.canonicalFile==root&&(root.isDirectory||root.mkdirs()||root.isDirectory))
            val dir=File(root,p.digest(identity))
            require(dir.canonicalFile==dir&&(dir.isDirectory||dir.mkdir()||dir.isDirectory))
            val control=AtomicFile(File(dir,"job.signed"))
            val old=NexusPhoneReview.load(control)
            old?.let{require(p.same(it.getJSONObject("identity"),identity)){"The retained Creator request changed"}}
            val removed=old?.optString("completedSha256")?.takeIf(p.sha::matches)?.let{
                NexusKnowledgeFiles.directCreationRemoved(c,old.getString("namespace"),it)
            }==true
            // The owner has pressed Create again after deleting the result.
            // Retain the completed record, but don't restore a removed file.
            if(removed&&old!=null){
                val archive=AtomicFile(File(dir,"removed-"+old.getString("namespace")+".signed"))
                if(archive.baseFile.exists())require(p.same(checkNotNull(NexusPhoneReview.load(archive)),old))
                else NexusPhoneReview.save(archive,old)
            }
            val state=old?.takeUnless{removed}?:JSONObject().put("identity",identity).put("namespace",UUID.randomUUID().toString()).let{
                it.put("seed",p.digest(it.getString("namespace")+":"+identity.getString("objectiveSha256")))
                    .put("stylePairwiseRelations",profile=="K04").put("themeSpatialIntervals",profile=="K03").put("artistOrdinaryExpression",profile=="K05")
            }.also{NexusPhoneReview.save(control,it)}
            require(p.same(state.getJSONObject("identity"),identity)){"The retained Creator request changed"}
            val maximum=NexusIntegratedExecutables.retained(c,producer).admission.resources.getLong("output_bytes")
            require(maximum>0)
            return NexusDirectCreationJournal(dir,control,state,identity,maximum)
        }
    }
}
