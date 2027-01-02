package com.asterion.nexus

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.CancellationSignal
import android.util.AtomicFile
import androidx.work.*
import org.asterion.runtime.NexusCorpusClient
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.security.MessageDigest

/** First independent held-out production trial for the actual learned E03.
 * It runs only after numerical acquisition and private materialization are
 * complete. The sealed original provides a literal direction and an independent
 * readback observation, never geometry inputs, gradients or new training data. */
internal object NexusGeometryHeldoutTrial {
    private val p=NexusCorpusProtocol
    private val running=java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    internal fun enter(id:String)=running.add(id)
    internal fun leave(id:String){running.remove(id)}
    private fun root(c:Context)=File(c.noBackupFilesDir.canonicalFile,"nexus-geometry-heldout-trial").also{check(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()))}
    private fun file(c:Context,id:String)=AtomicFile(File(root(c),"$id.signed")).also{require(p.sha.matches(id))}
    private fun referenceFile(c:Context,id:String)=AtomicFile(File(root(c),"$id-reference.signed")).also{require(p.sha.matches(id))}
    fun status(c:Context,id:String):JSONObject?=NexusPhoneReview.load(file(c,id))
    fun result(c:Context,id:String,signal:CancellationSignal):NexusGeometryPrivateTrial.Result?{
        val row=status(c,id)?:return null
        if(row.optString("state")!="complete")return null
        return NexusGeometryPrivateTrial.reopen(c,id,row.getString("trial"),signal)
    }
    private fun save(c:Context,id:String,state:String,message:String,trial:String?=null){
        val row=JSONObject().put("schema","nexus.geometry-heldout-trial/1").put("job",id).put("state",state).put("message",message.take(500)).put("updated",System.currentTimeMillis())
        trial?.let{row.put("trial",it)};NexusPhoneReview.save(file(c,id),row)
    }
    fun pauseLocal(c:Context,id:String,lab:String){
        val row=NexusNativeAcquisitionJobs.read(c,id)?:return
        if(row.optString("targetDerivative")=="E03"&&row.optString("localLab")==lab&&status(c,id)?.optString("state")!="complete")
            WorkManager.getInstance(c).cancelUniqueWork("nexus-e03-heldout-$id")
    }
    fun enqueue(c:Context,id:String,retryBlocked:Boolean=false,foreground:Boolean=false){
        val row=NexusNativeAcquisitionJobs.read(c,id)?:return
        if(row.optString("targetDerivative")!="E03"||row.optString("state")!="boundary"||row.optJSONObject("receipt")?.optJSONObject("privateCandidate")?.optBoolean("signedCandidateReopened")!=true)return
        val prior=status(c,id)?.optString("state")
        if(prior=="complete"||(prior=="blocked"&&!retryBlocked))return
        if(prior=="blocked")save(c,id,"waiting","Continuing the same independent Geometry trial")
        val conditions=Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true)
        if(!row.has("localLab"))conditions.setRequiredNetworkType(NetworkType.CONNECTED)
        else{
            val lab=row.getString("localLab")
            if(!NexusSelfTraining.localChildAllowed(c,"E03",lab))return
            val opening=NexusSelfTraining.workerOpening(c,"E03",lab)?:return
            if(foreground&&opening.automatic)return
            conditions.setRequiresCharging(opening.automatic).setRequiresDeviceIdle(opening.automatic)
        }
        val work=OneTimeWorkRequestBuilder<NexusGeometryHeldoutTrialWorker>().setInputData(workDataOf("job" to id))
            .setConstraints(conditions.build()).build()
        WorkManager.getInstance(c).enqueueUniqueWork("nexus-e03-heldout-$id",if(foreground&&row.has("localLab"))ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,work)
    }
    internal data class Reference(val proof:JSONObject,val direction:String)
    private fun reference(c:Context,g:NexusNativeAcquisition.Grant,cached:JSONObject?,signal:CancellationSignal,partition:String="sealed"):Reference{
        require(partition in setOf("sealed","development"))
        // The ordinary native training audit already bound and isolated this
        // actual bank. Reopen its exact observed admission; never use the
        // construction bank or invent a reference from model-produced bytes.
        val binding=g.evaluationBindings.getJSONObject(partition).getJSONObject("reference-correspondence")
        val inventory=binding.getString("inventoryId");val snapshot=binding.getString("snapshotId")
        val record=checkNotNull(NexusNativePreparation.read(c,binding.getString("jobId")))
        NexusNativePreparation.requireLiveConnection(c,record,true)
        NexusNativeHost.initialize(c)
        return NexusCorpusClient.embedded(c).use{client->NexusCorpusStorage.open(c).use storeScope@{store->
            val observed=store.requireObservedAdmission(client,inventory,snapshot)
            require(observed.getString("digest")==binding.getString("selectionDigest")&&observed.getString("revision")==binding.getString("snapshotRevision")&&observed.getLong("count")==binding.getLong("selectionCount")&&
                observed.getJSONObject("artworkPartition").getString("role")==partition)
            val count=binding.getLong("selectionCount");require(count>0)
            val ordinal=p.digest((if(partition=="sealed")g.job else "geometry-development/1")+binding.getString("selectionDigest")).take(15).toLong(16)%count
            val asset=store.selectedAssets(inventory,snapshot,ordinal,1).getJSONObject(0)
            val sha=asset.getString("originalSha256");val size=asset.getLong("originalBytes");require(size>0&&p.sha.matches(sha))
            val metadata=asset.optJSONObject("metadata")
            val path=(metadata?.opt("relativePath") as? String)?.takeIf{it.isNotBlank()}
                ?: (metadata?.opt("displayName") as? String) ?: asset.optString("displayName")
            val literal=path.substringAfterLast('/').substringBeforeLast('.').trim()
            require(literal.isNotBlank()){"The held-out model has no observed literal direction for a meaningful independent creation trial"}
            if(cached!=null){
                // Reopen the exact same sealed admission and original identity;
                // its already measured observation can survive process death.
                require(cached.getString("partition")==partition&&cached.getString("inventory")==inventory&&cached.getString("snapshot")==snapshot&&
                    cached.getString("snapshotRevision")==binding.getString("snapshotRevision")&&cached.getString("selectionDigest")==binding.getString("selectionDigest")&&
                    cached.getLong("ordinal")==ordinal&&cached.getString("originalSha256")==sha&&cached.getLong("originalBytes")==size&&
                    cached.getString("directionDigest")==p.digest(literal)&&cached.getJSONObject("observation").getBoolean("independentStructuralReadback"))
                return@storeScope Reference(cached,literal)
            }
            var lease=store.snapshot(snapshot);if(lease.getLong("expiresAtEpochMs")<=System.currentTimeMillis()+30_000){lease=client.renew(lease);store.retain(lease)}
            require(size<=NexusPhoneBudget.spendable(c.cacheDir)){"Free space for independently reading the held-out model"}
            val tmp=File.createTempFile("e03-heldout-",".glb",c.cacheDir).canonicalFile
            try{
                client.original(lease,asset,"library_read",signal).use{original->
                    val digest=MessageDigest.getInstance("SHA-256");var bytes=0L
                    FileInputStream("/proc/self/fd/"+original.descriptor()).use{input->tmp.outputStream().use{output->val block=ByteArray(128*1024);while(true){signal.throwIfCanceled();val n=input.read(block);if(n<0)break;require(n>0&&n<=size-bytes);digest.update(block,0,n);output.write(block,0,n);bytes+=n};output.fd.sync()}}
                    require(bytes==size&&p.hex(digest.digest())==sha);original.checkLive()
                }
                signal.throwIfCanceled()
                val observation=RandomAccessFile(tmp,"r").use{file->NexusGeometryTrialObservation.inspect(file,signal::throwIfCanceled,g.trust.maximumStoreBytes,g.trust.resources.getLong("memory_bytes")/8,shapeReadback=true)}
                Reference(JSONObject().put("partition",partition).put("inventory",inventory).put("snapshot",snapshot).put("snapshotRevision",binding.getString("snapshotRevision")).put("selectionDigest",binding.getString("selectionDigest"))
                    .put("ordinal",ordinal).put("originalSha256",sha).put("originalBytes",size).put("directionDigest",p.digest(literal)).put("observation",observation),literal)
            }finally{tmp.delete()}
        }}
    }
    private fun developmentFile(c:Context,id:String)=AtomicFile(File(root(c),"$id-development.signed")).also{require(p.sha.matches(id))}
    /** Development source observation is retained independently from the
     * sealed qualification. The matched incumbent trial can reuse the
     * exact original measurement and literal direction without a second
     * original-model transfer or decode. */
    fun development(c:Context,id:String,parent:JSONObject?,signal:CancellationSignal,progress:(String)->Unit):NexusGeometryPrivateTrial.Result{
        val row=checkNotNull(NexusNativeAcquisitionJobs.read(c,id));require(row.optString("targetDerivative")=="E03"&&row.optString("state")=="boundary")
        val grant=NexusNativeAcquisitionJobs.retainedAcquisitionGrant(c,row,signal)
        val candidate=row.getJSONObject("receipt").getJSONObject("privateCandidate").getString("sha256")
        fun validated(record:JSONObject,job:String):Reference{
            require(record.getString("schema")=="nexus.geometry-development-reference/1"&&record.getString("job")==job)
            val proof=record.getJSONObject("reference");val literal=record.getString("direction")
            require(proof.getString("partition")=="development"&&proof.getString("directionDigest")==p.digest(literal))
            return Reference(proof,literal)
        }
        val cache=NexusPhoneReview.load(developmentFile(c,id))
        val source=if(cache!=null){
            require(cache.getString("candidate")==candidate&&cache.getString("grant")==NexusNativeAcquisitionJobs.grantPin(grant))
            validated(cache,id)
        }else{
            val prior=parent?.optJSONObject("development")
            val inherited=prior?.let{
                val previous=checkNotNull(parent).getString("nativeJob");val record=checkNotNull(NexusPhoneReview.load(developmentFile(c,previous)))
                val reopened=NexusGeometryPrivateTrial.reopen(c,previous,it.getString("trial"),signal)
                require(reopened.receipt.getString("sha256")==it.getString("candidateSha256")&&p.digest(reopened.receipt.getJSONObject("observation"))==it.getString("candidateObservationDigest"))
                val retained=validated(record,previous)
                require(p.same(retained.proof,reopened.receipt.getJSONObject("identity").getJSONObject("development")))
                retained
            }
            progress(if(inherited==null)"Observing independent development geometry" else "Reusing exact incumbent development source")
            (inherited?:reference(c,grant,null,signal,"development")).also{exact->
                NexusPhoneReview.save(developmentFile(c,id),JSONObject().put("schema","nexus.geometry-development-reference/1").put("job",id)
                    .put("candidate",candidate).put("grant",NexusNativeAcquisitionJobs.grantPin(grant)).put("reference",exact.proof).put("direction",exact.direction))
            }
        }
        return NexusGeometryPrivateTrial.runDevelopment(c,id,source.proof,source.direction,signal,progress)
    }
    fun execute(c:Context,id:String,signal:CancellationSignal,progress:(String)->Unit):NexusGeometryPrivateTrial.Result{
        result(c,id,signal)?.let{return it}
        val row=checkNotNull(NexusNativeAcquisitionJobs.read(c,id));require(row.optString("targetDerivative")=="E03"&&row.optString("state")=="boundary")
        val g=NexusNativeAcquisitionJobs.retainedAcquisitionGrant(c,row,signal);require(g.sourceProfile=="E03")
        val candidate=row.getJSONObject("receipt").getJSONObject("privateCandidate").getString("sha256")
        val saved=NexusPhoneReview.load(referenceFile(c,id))
        saved?.let{require(it.getString("schema")=="nexus.geometry-heldout-reference/1"&&it.getString("job")==id&&it.getString("candidate")==candidate&&it.getString("grant")==NexusNativeAcquisitionJobs.grantPin(g))}
        progress(if(saved==null)"Observing a genuine independent held-out 3D original" else "Reusing the exact retained independent original observation")
        val source=reference(c,g,saved?.getJSONObject("reference"),signal)
        if(saved==null)NexusPhoneReview.save(referenceFile(c,id),JSONObject().put("schema","nexus.geometry-heldout-reference/1").put("job",id).put("candidate",candidate).put("grant",NexusNativeAcquisitionJobs.grantPin(g)).put("reference",source.proof))
        return NexusGeometryPrivateTrial.runHeldout(c,id,source.proof,source.direction,signal,progress)
    }
    internal class Waiting(message:String):java.io.IOException(message)
    internal fun retryable(error:Exception):Boolean{
        val message=error.message.orEmpty()
        return error is NexusNativeExecutionGate.Busy||message.startsWith("E_PARTNER_PENDING:")||
            message.startsWith("E_PENDING:")||message.startsWith("E_CONFLICT: metadata store is already owned")
    }
    fun run(c:Context,id:String,signal:CancellationSignal){try{
        val result=execute(c,id,signal){message->signal.throwIfCanceled();save(c,id,"running",message)}
        signal.throwIfCanceled();save(c,id,"complete","Actual held-out Geometry trial retained for inspection",result.id)
    }catch(e:android.os.OperationCanceledException){throw e}catch(e:Exception){
        val message=e.message?:"Independent Geometry trial unavailable"
        if(retryable(e)){
            save(c,id,"waiting","Waiting for the exact independent source; the same trial is retained");throw Waiting(message)
        }
        save(c,id,"blocked",message);throw e
    }}
}
class NexusGeometryHeldoutTrialWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val c=applicationContext;val id=inputData.getString("job")?:return Result.failure()
        val row=NexusNativeAcquisitionJobs.read(c,id)?:return Result.failure()
        val local=row.has("localLab")
        val opening=if(local)NexusSelfTraining.workerOpening(c,"E03",row.getString("localLab"))else null
        if(local&&(opening==null||opening.owner?.permits(c)==false))return Result.success()
        if(opening?.automatic==true&&!NexusInitiativePower.intensiveReady(c))return Result.retry()
        if(!NexusGeometryHeldoutTrial.enter(id))return Result.retry()
        val power=if(opening?.automatic==true)NexusInitiativePower.watch(c,signal)else null
        return try{
            val channel="nexus-geometry-qualification";val manager=c.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(channel,"Geometry review",NotificationManager.IMPORTANCE_LOW))
            val note=Notification.Builder(c,channel).setSmallIcon(android.R.drawable.ic_menu_gallery).setContentTitle("Asterion 3D").setContentText("Testing the learned model").setOngoing(true).build()
            setForegroundAsync(ForegroundInfo(maxOf(1,id.take(7).toInt(16)),note,ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)).get()
            NexusGeometryHeldoutTrial.run(c,id,signal);Result.success()
        }catch(e:android.os.OperationCanceledException){
            if(local&&!NexusSelfTraining.localChildAllowed(c,"E03",row.getString("localLab")))Result.success()else Result.retry()
        }catch(e:NexusGeometryHeldoutTrial.Waiting){Result.retry()}catch(e:Exception){Result.failure()}
        finally{power?.close();NexusGeometryHeldoutTrial.leave(id)}
    }
}
