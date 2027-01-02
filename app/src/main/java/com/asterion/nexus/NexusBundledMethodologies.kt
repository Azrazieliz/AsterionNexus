package com.asterion.nexus

import android.app.ActivityManager
import android.content.Context
import android.os.CancellationSignal
import android.os.OperationCanceledException
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.ByteArrayInputStream
import java.io.SequenceInputStream
import java.util.Enumeration
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/** Exact source-authored K02 writer inputs compiled from the authorized
 * owner's taxonomy. Installation uses the ordinary protected local signer,
 * verified carrier admission, immutable Knowledge head, and result index.
 * A local signer is never embedded, transferred, or inferred from the asset.
 * Existing owner Knowledge (including evolved revisions) is never replaced. */
internal object NexusBundledMethodologies {
    private val p=NexusCorpusProtocol
    private const val ASSETS="nexus-owner-methodologies"
    private const val STAGING="nexus-owner-methodology-stage"

    /** First-use preparation must not depend on visiting Astra. Commit this
     * exact bundled manifest only after every independent package has been
     * installed/reconciled or is intentionally absent. The existing per-package
     * receipts preserve evolved heads and deliberate removals on recovery.
     * A changed bundle is reconsidered without resetting any owner history. */
    @Synchronized fun prepareInitial(c:Context,signal:CancellationSignal):Boolean{
        signal.throwIfCanceled()
        val raw=c.assets.open("$ASSETS/manifest.json").use{it.readBytes()}
        val pin=p.hex(MessageDigest.getInstance("SHA-256").digest(raw))
        val prefs=c.getSharedPreferences("nexus-owner-methodologies",Context.MODE_PRIVATE)
        return prepareManifest(pin,prefs.getString("prepared-manifest-sha256",null),
            reconcile={ensure(c,signal);signal.throwIfCanceled()},
            commit={check(prefs.edit().putString("prepared-manifest-sha256",it).commit())})
    }
    internal fun prepareManifest(exact:String,prior:String?,reconcile:()->Unit,commit:(String)->Unit):Boolean{
        require(p.sha.matches(exact))
        if(prior==exact)return false
        reconcile()
        commit(exact)
        return true
    }

    @Synchronized fun ensure(c:Context,signal:CancellationSignal):List<JSONObject>{
        signal.throwIfCanceled()
        val manifest=c.assets.open("$ASSETS/manifest.json").bufferedReader(Charsets.UTF_8).use{JSONObject(it.readText())}
        require(manifest.getString("schema")=="nexus.owner-methodology-bundle/1")
        val packages=manifest.getJSONArray("packages")
        val prefs=c.getSharedPreferences("nexus-owner-methodologies",Context.MODE_PRIVATE)
        val rows=ArrayList<JSONObject>()
        val failed=ArrayList<Throwable>()
        val namespaces=HashSet<String>()
        for(i in 0 until packages.length()){
            signal.throwIfCanceled()
            val source=packages.getJSONObject(i)
            val namespace=source.getString("namespace")
            val digest=source.getString("sha256")
            val bytes=source.getLong("bytes")
            require(p.uuid.matches(namespace)&&p.sha.matches(digest)&&bytes>0L&&namespaces.add(namespace))
            try{
                // A successful installation or explicit deletion is not an
                // instruction to recreate this file at every subsequent launch.
                val existing=NexusKnowledgeFiles.ownerMethodologyHead(c,namespace)
                // An intentionally removed selection does not need historical
                // source reconciliation and must never be revived by it.
                if(existing==null&&prefs.getBoolean(namespace,false))continue
                val retained=NexusKnowledgeFiles.ownerMethodologySource(c,namespace,digest)
                if(existing!=null&&retained!=null){
                    val previousSource=source.optString("previousSourceSha256").takeIf(p.sha::matches)
                    rows.add(NexusKnowledgeFiles.recoverOwnerMethodologyPromotion(c,namespace,digest,previousSource)?:existing)
                    require(prefs.edit().putBoolean(namespace,true).commit())
                    continue
                }
                // A newly supplied signed revision can be retained beside an
                // evolved head without replacing that head. A retained read
                // failure is likewise local to this independent package.
                val installed=NexusPhoneBudget.exclusive(c,signal){install(c,source,signal)}
                rows.add(installed)
                require(prefs.edit().putBoolean(namespace,true).commit())
            }catch(cancel:OperationCanceledException){throw cancel}
            catch(failure:Exception){signal.throwIfCanceled();failed.add(failure)}
        }
        // Try each independent package even if one temporarily cannot be
        // installed. Do not mask an actual signing/closure error as success.
        if(failed.isNotEmpty()){
            val failure=IllegalStateException("The compiled owner Methodologies are not all available.",failed.first())
            failed.drop(1).forEach(failure::addSuppressed);throw failure
        }
        return rows
    }

    private fun install(c:Context,source:JSONObject,signal:CancellationSignal):JSONObject{
        val namespace=source.getString("namespace")
        val digest=source.getString("sha256")
        val bytes=source.getLong("bytes")
        val previousSource=source.optString("previousSourceSha256").takeIf(p.sha::matches)
        val directory=File(c.noBackupFilesDir.canonicalFile,STAGING)
        require(directory.canonicalFile==directory&&(directory.isDirectory||directory.mkdirs()||directory.isDirectory))
        val stage=File(directory,"$namespace-$digest.asterion")
        val unused=File(directory,"$namespace-$digest.unpublished")
        require(stage.canonicalFile==stage&&unused.canonicalFile==unused)
        val total=ActivityManager.MemoryInfo().also{
            requireNotNull(c.getSystemService(ActivityManager::class.java)).getMemoryInfo(it)
        }.totalMem/4
        val available=NexusResidentBudget.unclaimed(c)
        val store=NexusPhoneBudget.spendable(directory)
        val memory=minOf(total,available)
        require(memory>bytes&&store>bytes){"Not enough current private workspace for this complete owner Methodology."}
        val public=NexusExecutableKeys.publicKey(c)
        val resources=NexusNativeTaskOptions.defaultResources().put("memory_bytes",memory).put("output_bytes",minOf(store,memory))
            .put("read_bytes",Math.multiplyExact(store,4L)).put("work",Math.multiplyExact(store,256L))
        val admission=NexusNativeTaskOptions.parse(JSONObject().put("trustedKeys",JSONObject().put(namespace,JSONArray().put(public)))
            .put("resources",resources).put("maximumStoreBytes",store)
            .put("maximumScratchStorageBytes",store).put("maximumScratchWriteBytes",store).toString())
        // An interrupted install resumes an already signed stage. The
        // candidate is in a filename fenced by exact compiled source SHA.
        if(stage.isFile){
            try{
                val retained=NexusKnowledgeFiles.importOwnerMethodology(c,stage,namespace,digest,admission,signal,previousSource)
                require(stage.delete()||!stage.exists());return retained
            }catch(cancel:OperationCanceledException){throw cancel}
            catch(failure:Exception){
                signal.throwIfCanceled()
                if(NexusResidentBudget.retryablePressure(failure))throw failure
                // Only this disposable unpublished candidate may be removed.
                // No already admitted Knowledge or user original is affected.
                require(stage.delete()||!stage.exists())
            }
        }
        require(bytes<=Int.MAX_VALUE&&NexusJournalWire.admitLocal(bytes,8))
        val raw=ByteArray(bytes.toInt())
        val parts=source.getJSONArray("chunks")
        val aggregate=MessageDigest.getInstance("SHA-256")
        var compressedBytes=0L
        var opened=0
        val streams=object:Enumeration<InputStream>{
            override fun hasMoreElements()=opened<parts.length()
            override fun nextElement():InputStream{
                signal.throwIfCanceled()
                val part=parts.getJSONObject(opened)
                val filename=part.getString("asset")
                val expected=source.getString("source")+".json.gz."+opened.toString().padStart(4,'0')
                val length=part.getInt("bytes")
                require(filename==expected&&filename.matches(Regex("[a-z]+\\.json\\.gz\\.[0-9]{4,}"))&&length in 1..(128 shl 10))
                val data=ByteArray(length)
                c.assets.open("$ASSETS/$filename").use{input->
                    var at=0
                    while(at<length){val n=input.read(data,at,length-at);require(n>0);at+=n}
                    require(input.read()==-1)
                }
                require(p.hex(MessageDigest.getInstance("SHA-256").digest(data))==part.getString("sha256"))
                aggregate.update(data);compressedBytes=Math.addExact(compressedBytes,length.toLong());opened++
                return ByteArrayInputStream(data)
            }
        }
        GZIPInputStream(SequenceInputStream(streams)).use{input->
            var at=0
            while(at<raw.size){signal.throwIfCanceled();val n=input.read(raw,at,minOf(raw.size-at,128 shl 10));require(n>0);at+=n}
            require(input.read()==-1)
        }
        require(opened==parts.length()&&compressedBytes==source.getLong("compressedBytes")&&
            p.hex(aggregate.digest())==source.getString("compressedSha256"))
        require(p.hex(MessageDigest.getInstance("SHA-256").digest(raw))==digest){"The bundled methodology source digest changed."}
        val literal=JSONObject(raw.toString(Charsets.UTF_8))
        require(literal.keys().asSequence().toSet()==setOf("namespace","profile","records","chunks","exports","ownedRoots","evidenceRoots","validationReceipts"))
        require(literal.getString("namespace")==namespace&&literal.getString("profile")=="K02")
        val request=p.copy(admission.trust).put("construct",true).put("edit",true).put("namespace",namespace)
            .put("profile","K02").put("authorityEpoch",System.currentTimeMillis())
            .put("maximumCandidateBytes",resources.getLong("output_bytes"))
            .put("budget",NexusNativeTaskOptions.acquisitionBudget(admission)).put("path",unused.path).put("stagingPath",stage.path)
        for(field in listOf("records","chunks","exports","ownedRoots","evidenceRoots","validationReceipts"))request.put(field,literal.get(field))
        NexusResidentBudget.requireOpening(c,request)
        val receipt=NexusExecutableKeys.withSigner(c){signer->
            NexusFirstFiles.constructIntegrated(request.put("signingKeyFile",signer.path).toString(),signal)
        }
        require(receipt.getBoolean("nativeProfileValid")&&receipt.getBoolean("closureVerified")&&!receipt.getBoolean("published")&&
            receipt.getString("namespace")==namespace&&receipt.getString("profile")=="K02"&&receipt.getString("candidateFile")==stage.path&&
            stage.isFile&&stage.length()==receipt.getLong("candidateBytes")&&p.sha.matches(receipt.getString("candidateSha256")))
        val retained=NexusKnowledgeFiles.importOwnerMethodology(c,stage,namespace,digest,admission,signal,previousSource)
        require(retained.getString("namespace")==namespace)
        require(stage.delete()||!stage.exists())
        return retained
    }
}
