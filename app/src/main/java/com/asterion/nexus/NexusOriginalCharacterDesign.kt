package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import androidx.work.*
import org.json.JSONObject

/**
 * Original authorship and visual identification are different authorities.
 * A completed native design, explicitly intended for a verified native story
 * character before dispatch, can define a local project's working Character.
 * It cannot establish independent resemblance, public identity or approval.
 */
internal object NexusOriginalCharacterDesign {
    private val p=NexusCorpusProtocol
    private class Ledger(c:Context):SQLiteOpenHelper(c,"nexus-original-character-designs.db",null,2) {
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE offers(work TEXT PRIMARY KEY,due INTEGER NOT NULL,state TEXT NOT NULL,detail TEXT,owner_initiated INTEGER NOT NULL DEFAULT 0)")
            db.execSQL("CREATE INDEX offers_due ON offers(state,due)")
            db.execSQL("CREATE TABLE identities(identity TEXT PRIMARY KEY,project TEXT NOT NULL,work TEXT NOT NULL,namespace TEXT NOT NULL)")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
            require(oldVersion==1&&newVersion==2)
            db.execSQL("ALTER TABLE offers ADD COLUMN owner_initiated INTEGER NOT NULL DEFAULT 0")
        }
    }
    fun localIdentity(proof:JSONObject)="original-project:"+proof.getString("identityKey").also{require(p.sha.matches(it))}
    fun localSeries(project:String):String{require(p.uuid.matches(project));return "Original"}
    private fun historicalSeries(project:String)="Original project "+project.also{require(p.uuid.matches(it))}
    fun offer(c:Context,workId:String,ownerInitiated:Boolean=false){
        require(p.uuid.matches(workId))
        val pending=Ledger(c).use{ledger->
            val db=ledger.writableDatabase
            db.insertWithOnConflict("offers",null,ContentValues().apply{
                put("work",workId);put("due",0L);put("state","pending");put("owner_initiated",if(ownerInitiated)1 else 0)
            },SQLiteDatabase.CONFLICT_IGNORE)
            if(ownerInitiated)db.execSQL("UPDATE offers SET owner_initiated=1 WHERE work=? AND state='pending'",arrayOf(workId))
            db.rawQuery("SELECT owner_initiated FROM offers WHERE work=? AND state='pending'",arrayOf(workId)).use{if(it.moveToFirst())it.getInt(0)==1 else null}
        }?:return
        // Same underlying pending offer, same exact worker body as the
        // Knowledge scheduler. Immediate admission cannot issue twice.
        val request=OneTimeWorkRequestBuilder<NexusAuthoredCharacterWorker>().setInputData(workDataOf("work" to workId))
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true)
                .setRequiresCharging(!pending).build()).build()
        WorkManager.getInstance(c.applicationContext).enqueueUniqueWork("nexus-original-character-"+workId,ExistingWorkPolicy.KEEP,request)
    }
    private fun namespace(c:Context,project:String,key:String):String?=Ledger(c).use{ledger->
        ledger.readableDatabase.rawQuery("SELECT namespace FROM identities WHERE identity=? AND project=?",arrayOf(key,project)).use{
            if(it.moveToFirst())it.getString(0)else null
        }
    }
    /** The row metadata is only an index. Reopen the signed original definition
     * and actual operative native identity before returning a study selection. */
    private fun verify(c:Context,row:JSONObject,project:String,key:String,signal:CancellationSignal):JSONObject{
        if(row.optBoolean("authoredMethodologyDerivative")){
            val proof=row.getJSONObject("methodologyDerivativeLineage")
            val local=NexusMethodologyDerivative.localIdentity(proof)
            require(row.getString("project")==project&&row.getString("profile")=="K01"&&
                proof.getString("identityKey")==key&&proof.getString("project")==project&&
                row.getString("directReferenceIdentity")==local&&row.getString("directReferenceSeries")==proof.getString("series"))
            // The immutable signed derivative retains its verified parent
            // evidence. Later parent removal must not destroy this saved
            // working file or silently reconstruct the parent.
            val pin=NexusKnowledgeFiles.requireStudySelection(c,row)
            NexusVisualKnowledge.read(c,pin,signal){native->
                val info=JSONObject(native.request("{\"method\":\"inspect\"}"))
                require(info.getString("namespace")==pin.namespace&&info.getString("revision")==pin.revision&&info.getString("profile")=="K01")
                require(p.same(info.getJSONObject("discovery").getJSONObject("authoredMethodologyDerivative"),proof))
            }
            val descriptor=NexusK01IdentificationIntake.inspect(c,row,signal).getJSONObject("identity")
            require(descriptor.getString("canonicalForm")==local)
            return row
        }
        val proof=row.getJSONObject("originalProjectIdentity")
        require(row.getString("project")==project&&row.getString("profile")=="K01"&&
            row.getBoolean("authoredOriginalDesign")&&proof.getString("identityKey")==key&&
            proof.getString("project")==project&&!proof.getBoolean("ownerAccepted")&&!proof.getBoolean("independentIdentityAccepted")&&
            row.getString("directReferenceIdentity")==localIdentity(proof)&&
            row.getString("directReferenceSeries") in setOf(localSeries(project),historicalSeries(project)))
        val pin=NexusKnowledgeFiles.requireStudySelection(c,row)
        NexusVisualKnowledge.read(c,pin,signal){native->
            val info=JSONObject(native.request("{\"method\":\"inspect\"}"))
            require(info.getString("namespace")==pin.namespace&&info.getString("revision")==pin.revision&&info.getString("profile")=="K01")
            require(p.same(info.getJSONObject("discovery").getJSONObject("autonomousOriginalCharacter"),proof))
        }
        val descriptor=NexusK01IdentificationIntake.inspect(c,row,signal).getJSONObject("identity")
        val declared=descriptor.opt("series")
        val series=when(declared){
            is String->declared
            is JSONObject->listOf("name","canonicalId","code").map{declared.optString(it)}.firstOrNull{it.isNotBlank()}
            else->null
        }
        require(descriptor.getString("canonicalForm")==localIdentity(proof)&&
            (descriptor.optString("name")==proof.getString("identity")||
                proof.optBoolean("unnamedOriginal")&&NexusK01IdentificationIntake.nameReady(row,descriptor))&&series==row.getString("directReferenceSeries"))
        return row
    }
    private fun remember(c:Context,project:String,key:String,workId:String,row:JSONObject){
        val value=row.getString("namespace")
        Ledger(c).use{ledger->
            ledger.writableDatabase.insertWithOnConflict("identities",null,ContentValues().apply{
                put("identity",key);put("project",project);put("work",workId);put("namespace",value)
            },SQLiteDatabase.CONFLICT_IGNORE)
        }
        require(namespace(c,project,key)==value){"Original identity already has another working file"}
    }
    /** The ordinary creative continuation may condition on this working
     * Character only if its signed visual capability is actually selectable. */
    fun workingKnowledge(c:Context,project:String,identityKey:String,signal:CancellationSignal):JSONObject?{
        require(p.uuid.matches(project)&&p.sha.matches(identityKey))
        val id=namespace(c,project,identityKey)?:return null
        return try{
            val row=NexusKnowledgeFiles.current(c,id)?:return null
            val checked=verify(c,row,project,identityKey,signal)
            val available=NexusKnowledgeFiles.operationalMetadata(c,NexusKnowledgeFiles.binding(checked),signal)
            available.takeIf{NexusVisualKnowledge.accepts(it,"E01")}
        }catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){signal.throwIfCanceled();null}
    }
    /** Recover the publication/mapping interruption using the ordinary
     * project result index, without enumerating the complete Library. */
    private fun recover(c:Context,project:String,key:String,signal:CancellationSignal):JSONObject?{
        var cursor:NexusResultIndex.Cursor?=null
        val filter=NexusResultIndex.Filter(project=project,profile="K01",knowledgeOnly=true)
        do{
            signal.throwIfCanceled()
            val page=NexusResultIndex.page(c,filter,cursor,32)
            for(item in page.items){
                val row=NexusKnowledgeFiles.current(c,item.ref.id)?:continue
                if(row.optJSONObject("originalProjectIdentity")?.optString("identityKey")==key||
                    row.optJSONObject("methodologyDerivativeLineage")?.optString("identityKey")==key)
                    return verify(c,row,project,key,signal)
            }
            // An incomplete index cannot establish absence safely.
            require(!page.incomplete){"Original project result index is incomplete"}
            cursor=page.next
        }while(cursor!=null)
        return null
    }
    private fun complete(c:Context,work:String,state:String,detail:String){
        Ledger(c).use{it.writableDatabase.update("offers",ContentValues().apply{
            put("state",state);put("detail",detail);put("due",System.currentTimeMillis()+30*60*1000L)
        },"work=?",arrayOf(work))}
    }
    // Ordinary Knowledge maintenance is already serialized by its own duty;
    // no cross-specialist dispatcher or lock is introduced.
    @Synchronized fun runSlice(c:Context,signal:CancellationSignal):Boolean{
        val work=Ledger(c).use{ledger->ledger.readableDatabase.rawQuery(
            "SELECT work FROM offers WHERE state='pending' AND due<=? ORDER BY due,work LIMIT 1",arrayOf(System.currentTimeMillis().toString())).use{
            if(it.moveToFirst())it.getString(0)else null
        }}?:return false
        return runWork(c,work,signal)
    }
    internal fun pending(c:Context,work:String):Boolean=Ledger(c).use{ledger->
        ledger.readableDatabase.rawQuery("SELECT 1 FROM offers WHERE work=? AND state='pending'",arrayOf(work)).use{it.moveToFirst()}
    }
    @Synchronized internal fun runWork(c:Context,work:String,signal:CancellationSignal):Boolean {
        val explicit=Ledger(c).use{ledger->ledger.readableDatabase.rawQuery(
            "SELECT owner_initiated FROM offers WHERE work=? AND state='pending' AND due<=?",arrayOf(work,System.currentTimeMillis().toString())).use{
            if(it.moveToFirst())it.getInt(0)==1 else null
        }}?:return false
        if(!explicit&&!NexusInitiativePower.intensiveReady(c))return false
        val power=Thread{
            try{while(!Thread.currentThread().isInterrupted&&!signal.isCanceled){
                if(!explicit&&!NexusInitiativePower.intensiveReady(c)){signal.cancel();break};Thread.sleep(300L)
            }}catch(_:InterruptedException){}
        }.apply{isDaemon=true;start()}
        try{
            val proof=NexusOriginalInitiative.characterDesignReceipt(c,work,signal)
                ?:NexusMethodologyCharacterRetention.receipt(c,work,signal)
                ?:throw IllegalStateException("Exact authored design receipt is not yet available")
            val derived=proof.getString("schema")==NexusMethodologyDerivative.SCHEMA
            require((derived||proof.getString("schema")=="nexus.original-character-design/1")&&proof.getString("work")==work&&
                proof.getString("profile") in setOf("E01","E02")&&proof.getString("outputMime").startsWith("image/")&&
                !proof.getBoolean("ownerAccepted")&&!proof.getBoolean("independentIdentityAccepted"))
            val project=proof.getString("project");val key=proof.getString("identityKey");val title=proof.getString("identity")
            require(p.uuid.matches(project)&&p.sha.matches(key)&&title.isNotBlank()&&
                key==p.digest(JSONObject().put("project",project).put("identity",title).put("scope",proof.getString("scope"))))
            val mapped=namespace(c,project,key)
            if(mapped!=null){
                // If the owner removed a previously issued working file, do not
                // silently recreate it from a historical design offer.
                val row=NexusKnowledgeFiles.current(c,mapped)
                if(row==null){complete(c,work,"retired","Previously issued working Character is no longer selected");return true}
                verify(c,row,project,key,signal)
                complete(c,work,"issued","Existing authored working Character");return true
            }
            recover(c,project,key,signal)?.let{row->
                remember(c,project,key,work,row);complete(c,work,"issued","Recovered working Character");return true
            }
            require(proof.optString("designRole","primary")=="primary"){"A conditioned variant cannot create the primary definition"}
            val source=Uri.Builder().scheme("content").authority(c.packageName+".generated-content")
                .appendPath(proof.getString("profile")).appendPath(proof.getString("outputId")).appendPath(proof.getString("outputFile")).build()
            fun recheck(){
                signal.throwIfCanceled()
                val fresh=checkNotNull(NexusOriginalInitiative.characterDesignReceipt(c,work,signal)?:NexusMethodologyCharacterRetention.receipt(c,work,signal))
                require(p.same(fresh,proof)){"Design receipt changed"}
                if(derived)NexusMethodologyDerivative.verifyParent(c,proof,signal)
            }
            val row=if(derived){
                NexusMethodologyDerivative.verifyParent(c,proof,signal)
                NexusDirectReferenceCreator.run(c,"K01",title,
                    "Retain the actual authored visual derivative of the exact signed parent. Preserve the source lineage; no claim of canonical identity or independent resemblance.",
                    proof.getString("series"),NexusMethodologyDerivative.localIdentity(proof),listOf(source),null,null,project,signal,
                    libraryRoots=mapOf(source to proof.getString("outputSha")),derivedDesign=proof,recheck=::recheck)
            }else NexusDirectReferenceCreator.run(c,"K01",title,
                "Working original project character definition. "+proof.getString("designInstruction"),
                localSeries(project),localIdentity(proof),listOf(source),null,null,project,signal,
                libraryRoots=mapOf(source to proof.getString("outputSha")),originalDesign=proof,recheck=::recheck)
            verify(c,row,project,key,signal)
            remember(c,project,key,work,row)
            complete(c,work,"issued",if(derived)"Signed working derivative; exact parent retained without canonical mutation"
                else "Signed working authored Character; independent visual acceptance not established")
            return true
        }catch(cancel:OperationCanceledException){throw cancel}
        catch(failure:Exception){
            signal.throwIfCanceled()
            complete(c,work,"pending",failure.message.orEmpty().take(400))
            return false
        }finally{power.interrupt()}
    }
}

class NexusAuthoredCharacterWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result {
        val id=inputData.getString("work")?:return Result.failure()
        return try{
            val c=applicationContext
            if(!NexusOriginalCharacterDesign.pending(c,id))return Result.success()
            NexusOriginalCharacterDesign.runWork(c,id,signal)
            if(NexusOriginalCharacterDesign.pending(c,id))Result.retry()else Result.success()
        }catch(_:OperationCanceledException){if(isStopped)Result.success()else Result.retry()}
        catch(_:Exception){Result.retry()}
    }
}
