package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import javax.crypto.KeyGenerator

/**
 * One separately authorized bounded component acquisition. The device key
 * binds actual observations and native optimizer state, never a package,
 * reviewer, release, or identity authority. A Keystore commit marker outside
 * the ordinary file store prevents an older file snapshot silently rewinding
 * a grant. No inference readiness or package admission is inferred here.
 */
internal object NexusCreatorTraining {
    private const val KEY = "nexus.creator.component.v1"
    private val REQUEST = NexusJournalWire.request
    private val RESULT = NexusJournalWire.progress
    private const val STEPS = NexusCreatorCurriculum.STEPS
    private const val SLICE = NexusCreatorCurriculum.CHECKPOINT
    private val p = NexusCorpusProtocol
    private fun sha(bytes: ByteArray) = p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun bridge() = Class.forName("org.asterion.runtime.InitialAcquisition", false, javaClass.classLoader)
        .getMethod("advance", ByteArray::class.java, ByteArray::class.java, ByteArray::class.java,
            ByteArray::class.java, PublicKey::class.java)
    private fun storedBridge(name: String): java.lang.reflect.Method =
        Class.forName("org.asterion.runtime.InitialAcquisition", false, javaClass.classLoader)
            .getMethod(name, ByteArray::class.java, ByteArray::class.java, ByteArray::class.java,
                ByteArray::class.java, PublicKey::class.java, File::class.java, java.lang.Long.TYPE)
            .also {
                require(java.lang.reflect.Modifier.isStatic(it.modifiers) &&
                    it.returnType == if (name == "verifyStored") java.lang.Void.TYPE else ByteArray::class.java)
            }

    private fun storedAvailable() = try {
        storedBridge("advanceStored")
        storedBridge("verifyStored")
        Class.forName("org.asterion.runtime.InitialAcquisition",false,javaClass.classLoader).getMethod("advanceRefinedStored",
            ByteArray::class.java,ByteArray::class.java,ByteArray::class.java,ByteArray::class.java,PublicKey::class.java,
            File::class.java,java.lang.Long.TYPE,ByteArray::class.java,ByteArray::class.java,ByteArray::class.java,ByteArray::class.java,File::class.java)
            .also{require(java.lang.reflect.Modifier.isStatic(it.modifiers)&&it.returnType==ByteArray::class.java)}
        Class.forName("org.asterion.runtime.InitialAcquisition",false,javaClass.classLoader).getMethod("advanceRecoveredStored",
            ByteArray::class.java,ByteArray::class.java,ByteArray::class.java,ByteArray::class.java,PublicKey::class.java,
            File::class.java,java.lang.Long.TYPE,ByteArray::class.java,ByteArray::class.java)
            .also{require(java.lang.reflect.Modifier.isStatic(it.modifiers)&&it.returnType==ByteArray::class.java)}
        true
    } catch (_: NoSuchMethodException) { false }

    fun available() = try {
        val method = bridge()
        java.lang.reflect.Modifier.isStatic(method.modifiers) && method.returnType == ByteArray::class.java
    } catch (_: ReflectiveOperationException) { false } catch (_: LinkageError) { false }

    /** A Library-scope allowance requires the stored component ABI. The old
     * in-memory path cannot attest to a retained signed storage envelope. */
    fun availableLibraryComponent(): Boolean = try {
        storedAvailable()
    } catch (_: ReflectiveOperationException) { false }
      catch (_: LinkageError) { false }
      catch (_: SecurityException) { false }
      catch (_: IllegalArgumentException) { false }

    fun continuationAvailable(): Boolean = available() && NexusCreatorSequence.available() && storedAvailable()

    fun architectureSourceDigest(c:Context,profile:String):String=
        checkNotNull(NexusIntegratedExecutables.operationalJournal(c,profile)){"Recover the acquired learning origin first"}.getString("requestSha256")
    internal data class ArchitectureSource(val baselineSha256:String,val requestSha256:String,val request:JSONObject)
    internal fun architectureSelectionSource(c:Context,profile:String):ArchitectureSource{
        val origin=checkNotNull(NexusIntegratedExecutables.architectureOrigin(c,profile)){"An authenticated acquired predecessor is required"}
        val parent=origin.journal
        val expected=parent.getString("requestSha256")
        val journal=Journal(c,parent.getString("job"),fullWriting=profile=="E07",full=NexusFullAcquisition.route(profile))
        val request=journal.read(0).also{require(sha(it.raw)==expected)}.json()
        return ArchitectureSource(origin.baselineSha256,expected,request)
    }
    fun architectureSource(c:Context,profile:String):JSONObject=architectureSelectionSource(c,profile).request

    /** Select a genuinely new Creator foundation only on first acquisition.
     * Existing learned parameters and optimizer lineage retain their original
     * profile; an architecture growth experiment remains separate. */
    private fun creatorGraph(request:JSONObject):NexusCreatorIntake.Graph{
        require(request.getString("profile")=="E09")
        val source=request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
        return NexusCreatorIntake.Graph.profile(source.getJSONObject("creatorProfile").getString("id"))
    }
    internal fun localCreatorGraph(c:Context,signal:CancellationSignal,initialPreparation:Boolean=false):NexusCreatorIntake.Graph{
        signal.throwIfCanceled()
        val parent=NexusIntegratedExecutables.acquisition(c,"E09")
        if(parent==null){
            // A retained edition without a complete private acquisition
            // must follow the existing recovery path, not initialize a new
            // model merely because its journal is temporarily unavailable.
            return if(NexusIntegratedExecutables.hasRetainedState(c,"E09"))NexusCreatorIntake.Graph.LEGACY
                else{val maximum=NexusPhoneBudget.automaticStudyMaximum(c.noBackupFilesDir)
                    val working=NexusResidentBudget.capacity(c)
                    NexusTextFoundationEnrollment.creator(c,maximum)?:if(initialPreparation)
                        NexusCreatorIntake.Graph.initial(maximum,working)?:throw NexusResidentBudget.MemoryPressure()
                    else NexusCreatorIntake.Graph.fresh(maximum,working)}
        }
        val route=checkNotNull(NexusFullAcquisition.route("E09"))
        require(parent.getBoolean("complete")&&parent.getString("profile")=="E09")
        val request=Journal(c,parent.getString("job"),full=route,signal=signal).read(0)
        require(sha(request.raw)==parent.getString("requestSha256"))
        return creatorGraph(request.json())
    }
    /** The signed terminal metadata, not a bulk parameter read, establishes
     * the maximum potential same-volume inheritance. The native refinement
     * later independently authenticates exact files before any update. */
    private val retainedCapacityMemo=java.util.concurrent.atomic.AtomicReference<NexusCreatorSpans.ParentCapacity?>(null)
    internal fun clearParentCapacityCache(){retainedCapacityMemo.set(null)}
    private fun creatorParentCapacity(c:Context,id:String,signal:CancellationSignal):NexusCreatorSpans.ParentCapacity?{
        val route=checkNotNull(NexusFullAcquisition.route("E09"))
        val child=Journal(c,id,full=route,signal=signal)
        val selection=child.retainedRefinementState()
        val record=if(selection!=null)selection.optJSONObject("parent")else NexusIntegratedExecutables.acquisition(c,"E09")
        if(record==null||record.optString("job")==id||record.optString("profile")!="E09"||!record.optBoolean("complete"))return null
        val parent=record.getString("job");require(p.uuid.matches(parent))
        val expected=NexusGenesisInput.hash(record.getString("checkpointSha256"))
        retainedCapacityMemo.get()?.takeIf{it.job==parent&&it.checkpoint==expected}?.let{return it}
        val journal=Journal(c,parent,full=route,signal=signal)
        val request=journal.read(0);require(sha(request.raw)==record.getString("requestSha256"))
        val step=NexusGenesisInput.terminal(request.json(),parent,"E09")?:return null
        val checkpoint=journal.read(step);val digest=sha(checkpoint.raw)
        require(digest==expected)
        return signedParentCapacity(c,parent,digest,checkpoint.json(),signal)
    }
    private fun signedParentCapacity(c:Context,parent:String,digest:String,checkpoint:JSONObject,signal:CancellationSignal,only:Set<String>?=null):NexusCreatorSpans.ParentCapacity{
        require(checkpoint.getBoolean("complete"))
        val parameters=checkpoint.getJSONObject("checkpoint").getJSONObject("parameters")
        val spans=linkedMapOf<String,Long>()
        require(only==null||only.all{parameters.has(it)})
        for(name in parameters.keys()){
            signal.throwIfCanceled();if(only!=null&&name !in only)continue
            val row=parameters.getJSONObject(name)
            for(slot in listOf("tensor","first","second")){
                val references=row.getJSONObject(slot).getJSONArray("nativeSpans")
                for(index in 0 until references.length()){
                    signal.throwIfCanceled();val reference=references.getJSONObject(index)
                    val key=NexusGenesisInput.hash(reference.getString("sha256"));val bytes=reference.getLong("bytes");require(bytes>0L)
                    spans.putIfAbsent(key,bytes)?.let{require(it==bytes)}
                }
            }
        }
        return NexusCreatorSpans.ParentCapacity(parent,digest,spans).also{
            if(only==null&&spans.size.toLong()*192L<=NexusResidentBudget.capacity(c)/64)retainedCapacityMemo.set(it)
        }
    }
    /** A cumulative library study pins its actual component predecessor in
     * the child request. Recover that exact selection for the credit on
     * resumed slices; use the current authorized head only before enrollment. */
    internal fun componentParentCapacityForJob(c:Context,id:String,profile:String,fallback:JSONObject?,signal:CancellationSignal):NexusCreatorSpans.ParentCapacity?{
        return try{
            val row=if(libraryComponentPresent(c,id,signal)){
                val child=Journal(c,id,signal=signal)
                val staged=if(child.head()!=null)child.read(0)else child.staged(0)
                if(staged==null)fallback else{
                    val request=staged.json();require(request.getString("profile")==profile)
                    val source=request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
                    listOf("componentWritingParent","componentAcousticParent","visualParent","componentCreatorParent").firstNotNullOfOrNull{source.optJSONObject(it)}
                }
            }else fallback
            if(row==null||row.optString("job")==id)return null
            val parent=row.getString("job");require(p.uuid.matches(parent))
            val expected=NexusGenesisInput.hash(row.getString("checkpointSha256"))
            val discovery=Journal(c,parent,signal=signal);val request=discovery.read(0)
            require(sha(request.raw)==row.getString("requestSha256")&&request.json().getString("profile")==profile)
            val fullVoice=if(profile=="E06")NexusGenesisInput.terminal(request.json(),parent,profile)else null
            val journal=if(fullVoice!=null)Journal(c,parent,full=checkNotNull(NexusFullAcquisition.route("E06")),signal=signal)else discovery
            if(fullVoice==null)retainedCapacityMemo.get()?.takeIf{it.job==parent&&it.checkpoint==expected}?.let{return it}
            val step=fullVoice?:STEPS
            require(journal.head()==step)
            val terminal=journal.read(step);require(sha(terminal.raw)==expected)
            val only=if(fullVoice!=null)NexusVoiceLibraryFoundation.template(c).getJSONObject("architecture").getJSONObject("parameters").keys().asSequence().toSet()else null
            signedParentCapacity(c,parent,expected,terminal.json(),signal,only)
        }catch(error:Exception){signal.throwIfCanceled();null}
    }
    internal fun creatorParentCapacityForReview(c:Context,id:String,signal:CancellationSignal):NexusCreatorSpans.ParentCapacity?=
        try{creatorParentCapacity(c,id,signal)}catch(error:Exception){signal.throwIfCanceled();null}
    internal fun creatorSuccessorMaximum(c:Context,id:String,signal:CancellationSignal):Long{
        val base=c.noBackupFilesDir.canonicalFile
        val physical=NexusPhoneBudget.automaticStudyMaximum(base)
        val retained=creatorParentCapacityForReview(c,id,signal)
        return NexusCreatorSpans.successorMaximum(base,id,physical,retained,signal)
    }
    internal fun creatorGraphForIntake(c:Context,job:String,signal:CancellationSignal):NexusCreatorIntake.Graph{
        signal.throwIfCanceled()
        val journal=Journal(c,job,full=checkNotNull(NexusFullAcquisition.route("E09")),signal=signal)
        return journal.staged(0)?.let{creatorGraph(it.json())}
            ?:journal.recovery()?.json()?.takeIf{it.optJSONObject("proposal")?.optJSONObject("architecture")!=null}
                ?.let{creatorGraph(it)}
            ?:localCreatorGraph(c,signal)
    }

    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    @Synchronized private fun enroll() {
        if (store().containsAlias(KEY)) return
        val params = KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1")).setDigests(KeyProperties.DIGEST_SHA256).build()
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
            initialize(params)
            generateKeyPair()
        }
    }

    private data class Signed(val raw: ByteArray, val proof: ByteArray) {
        fun verify(key: PublicKey) {
            require(Signature.getInstance("SHA256withECDSA").run {
                initVerify(key); update(raw); verify(proof)
            }) { "Private acquisition checkpoint signature differs" }
        }
        fun json() = NexusJournalWire.decode(raw, RESULT)
    }

    private fun sign(bytes: ByteArray): Signed {
        val key = store().getKey(KEY, null) as PrivateKey
        val proof = Signature.getInstance("SHA256withECDSA").run { initSign(key); update(bytes); sign() }
        return Signed(bytes, proof)
    }

    private class Journal(c: Context, private val id: String, fullWriting: Boolean = false,
                          full: NexusFullAcquisition.Route? = null,private val signal:CancellationSignal?=null) {
        private val telemetryContext=c.applicationContext
        fun deviceTelemetry(profile:String)=NexusTrainingTelemetry.retained(telemetryContext,profile,id)
        private val base = File(c.noBackupFilesDir.canonicalFile, "nexus-creator-components")
        private val dir = File(base, id)
        private val prefix = KEY + "." + id + "."
        val spans = File(dir, "spans")
        private val fullRoute=full
        private val isFullWriting=fullWriting
        private val defaultCadence=full?.slice ?: if (fullWriting) NexusGenesisWriting.SLICE else SLICE
        private val defaultTerminal=full?.steps ?: if (fullWriting) NexusGenesisWriting.STEPS else STEPS
        private var authenticatedTerminal:Int?=null
        private val terminal:Int get(){
            val route=fullRoute?.takeIf{it.profile=="E06"}
            if(route==null&&!isFullWriting)return defaultTerminal
            authenticatedTerminal?.let{return it}
            val file=AtomicFile(File(dir,"0.signed"))
            if(!file.baseFile.exists()&&!File(file.baseFile.path+".bak").exists())return defaultTerminal
            val row=readSigned(file,0).json()
            return (if(isFullWriting&&route==null){
                // E07 component-only helper journals still use their own
                // signed bounded recipe; full authored courses validate
                // the complete seven-role source before selecting terminal.
                if(row.optJSONObject("proposal")?.optJSONObject("architecture")?.optJSONObject("source")?.optJSONObject("ownedAssets")?.has("initialWriting")==true){
                    NexusGenesisWriting.admit(row,true);NexusGenesisWriting.terminal(row)
                }else defaultTerminal
            }else{val full=checkNotNull(route);NexusFullAcquisition.admit(row,full,id,true);NexusFullAcquisition.terminal(row,full)}).also{authenticatedTerminal=it}
        }
        private var authenticatedCadence:Int?=null
        private val cadence:Int get(){
            val route=fullRoute?.takeIf{it.profile=="E09"}?:return defaultCadence
            authenticatedCadence?.let{return it}
            // The step-zero signed request (including an unconfirmed atomic
            // stage) decides the only valid cadence. Never infer it from
            // numbered files or regenerate it from a new graph version.
            val file=AtomicFile(File(dir,"0.signed"))
            if(!file.baseFile.exists()&&!File(file.baseFile.path+".bak").exists())return defaultCadence
            val signed=readSigned(file,0)
            val row=signed.json()
            NexusFullAcquisition.admit(row,route,id,true)
            return NexusFullAcquisition.cadence(row,route).also{authenticatedCadence=it}
        }
        private val steps get()=0..terminal step cadence
        fun slice()=cadence
        init {
            require(p.uuid.matches(id) && dir.canonicalFile == dir && (dir.isDirectory || dir.mkdirs() || dir.isDirectory))
        }
        private fun target(step: Int, fullTerminal: Boolean = false): AtomicFile {
            require(if (fullTerminal) step in 1..10_000_000 else step in steps)
            val file = File(dir, step.toString() + ".signed")
            require(file.canonicalFile == file)
            return AtomicFile(file)
        }
        private fun limit(step: Int) = if (step == 0) REQUEST else RESULT
        fun publicKey() = checkNotNull(store().getCertificate(KEY)) { "Original enrollment key unavailable" }.publicKey

        fun checkActive(){signal?.throwIfCanceled()}

        // An immutable frame is committed as one AtomicFile transaction.
        // All aliases are still enrolled only after exact signed readback.
        private fun publish(file:AtomicFile,length:Long,emit:(DataOutputStream)->Unit){
            val target=file.baseFile
            require(target.canonicalFile==target&&target.parentFile==dir)
            checkActive()
            if(NexusPhoneBudget.spendable(dir)<length)throw NexusCreatorSpans.StorageUnavailable()
            val stream=file.startWrite()
            try{
                val guarded=NexusJournalWire.Pending(stream,length,{NexusPhoneBudget.spendable(dir)},::checkActive)
                emit(DataOutputStream(guarded))
                guarded.finish()
                stream.fd.sync()
                checkActive()
                file.finishWrite(stream)
            }catch(failure:Throwable){
                file.failWrite(stream)
                throw failure
            }
        }
        private fun publishSigned(file:AtomicFile,step:Int,signed:Signed){
            val length=NexusJournalWire.signedLength(signed.raw.size,signed.proof.size,step==0)
            // The signed array is already resident. Requiring four more
            // copies here could strand a complete slice before persistence.
            if(signed.raw.size>limit(step))throw NexusResidentBudget.MemoryPressure()
            publish(file,length){out->
                out.writeInt(signed.raw.size);out.writeInt(signed.proof.size)
                out.write(signed.raw);out.write(signed.proof)
            }
        }

        /** Step-zero preparation is separately signed and atomically
         * replaceable. It never advances the optimizer journal and cannot
         * be confused with a completed acquired edition. */
        fun seedPrefix(request:Signed):Signed?{
            val file=AtomicFile(File(dir,"seed-prefix.signed"))
            if(!file.baseFile.exists()&&!File(file.baseFile.path+".bak").exists())return null
            return readSigned(file,1).also{
                val row=it.json();require(row.getString("schema")=="asterion.initial-native-seed-prefix/1"&&
                    row.getJSONObject("identity").getString("job")==id&&
                    row.getJSONObject("identity").getString("requestSha256")==sha(request.raw)&&
                    row.getInt("optimizerStep")==0&&!row.getBoolean("acquisitionPerformed"))
            }
        }
        fun retainSeedPrefix(request:Signed,raw:ByteArray,prior:Signed?):Signed{
            checkActive();val signed=sign(raw);val row=signed.json();val identity=row.getJSONObject("identity")
            require(row.getString("schema")=="asterion.initial-native-seed-prefix/1"&&identity.getString("job")==id&&
                identity.getString("requestSha256")==sha(request.raw)&&row.getInt("optimizerStep")==0&&!row.getBoolean("acquisitionPerformed"))
            val initialized=row.getInt("initialized");val total=row.getInt("total")
            require(initialized in 1..total&&row.getBoolean("complete")== (initialized==total))
            if(prior!=null){val old=prior.json();require(initialized>old.getInt("initialized")&&total==old.getInt("total")&&
                p.same(old.getJSONObject("identity"),identity))}
            publishSigned(AtomicFile(File(dir,"seed-prefix.signed")),1,signed)
            return checkNotNull(seedPrefix(request)).also{require(sha(it.raw)==sha(raw))}
        }
        fun beforeSeed(maximum:Long){checkActive();NexusPhoneBudget.ready(telemetryContext,signal?:CancellationSignal())
            NexusCreatorSpans.admit(telemetryContext.noBackupFilesDir.canonicalFile,id,maximum,signal)}
        fun recovery():Signed?{
            val file=AtomicFile(File(dir,"recovery.signed"));val alias=prefix+"recovery"
            val exists=file.baseFile.exists()||File(file.baseFile.path+".bak").exists()
            require(exists||!store().containsAlias(alias)){"Recovery origin was removed"}
            if(!exists)return null
            val signed=readSigned(file,1);val row=signed.json()
            require(row.getString("schema")=="asterion.embedded-learning-recovery/1"&&row.getString("job")==id)
            if(!store().containsAlias(alias)){
                checkActive()
                require((head()?:0)==0){"An acquired journal cannot gain a new recovery origin"}
                val spec=KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                    .setDigests(KeyProperties.DIGEST_SHA256).build()
                KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256,"AndroidKeyStore").apply{init(spec);generateKey()}
            }
            return signed
        }

        fun recover(c:Context,profile:String,maximum:Long,signal:CancellationSignal):Signed?{
            NexusCreatorSpans.range(maximum)
            recovery()?.let{return it.also{require(it.json().getString("profile")==profile&&
                it.json().getLong("maximumStorageBytes")==maximum)}}
            if(staged(0)!=null||!NexusIntegratedExecutables.hasRetainedState(c,profile))return null
            val prior=NexusIntegratedExecutables.operationalJournal(c,profile)
            if(prior!=null&&!prior.has("voiceAcousticSuccessor")){
                val intact=try{
                    val origin=if(prior.optBoolean("weightsOnly"))weightParent(c,prior.getString("job"),profile,null,signal)
                        else fullTerminal(c,prior.getString("job"),profile,signal)
                    origin!=null&&origin.requestSha==prior.getString("requestSha256")&&
                        origin.checkpointSha==prior.getString("checkpointSha256")
                }catch(cancel:android.os.OperationCanceledException){throw cancel}
                catch(failure:Exception){
                    // An unavailable journal window is not a damaged parent.
                    // Never restart optimizer history on a pressure refusal.
                    NexusResidentBudget.preserveJournal(failure)
                    false
                }
                if(intact)return null
            }
            enroll()
            val raw=NexusLearningRecovery.recover(c,profile,id,spans,publicKey(),maximum,signal)
            signal.throwIfCanceled();val signed=sign(raw)
            publishSigned(AtomicFile(File(dir,"recovery.signed")),1,signed)
            checkActive()
            return checkNotNull(recovery())
        }

        // Fixed step aliases are non-exportable host commit witnesses, not
        // access grants. No automatic recreation from a stale local backup.
        fun head(): Int? {
            val ks = store()
            val expected=steps
            if(fullRoute?.profile=="E09"){
                for(step in 1..terminal){
                    if(step in expected)continue
                    val file=File(dir,step.toString()+".signed")
                    require(!ks.containsAlias(prefix+step)&&!file.exists()&&!File(file.path+".bak").exists()){
                        "Checkpoint outside the signed Creator cadence"
                    }
                }
            }
            val marks = expected.filter { ks.containsAlias(prefix + it) }
            if (marks.isEmpty()) {
                require(steps.drop(1).none { present(it) }) { "Missing device enrollment" }
                return null
            }
            require(marks == steps.take(marks.size)) { "Acquisition checkpoint history is incomplete" }
            val latest = marks.last()
            require(steps.none { it > latest + cadence && present(it) }) { "Uncommitted checkpoint gap" }
            return latest
        }

        private fun present(step: Int): Boolean {
            val file = target(step).baseFile
            val backup = File(file.path + ".bak")
            require(backup.canonicalFile == backup)
            return file.exists() || backup.exists()
        }

        fun staged(step: Int): Signed? = if (present(step)) read(step) else null

        fun read(step: Int): Signed = readSigned(target(step), step)

        // A genuine complete curriculum specifies its own terminal cursor.
        // Never reinterpret the fixed 4/8/12/16 component cadence as this run.
        fun enrolledTerminal(step: Int): Signed {
            val keys = store()
            require(keys.containsAlias(prefix + 0) && keys.containsAlias(prefix + step))
            return readSigned(target(step, fullTerminal = true), step)
        }

        private fun readSigned(file: AtomicFile, step: Int): Signed {
            checkActive()
            val result=file.openRead().use{raw->
                val input=DataInputStream(raw)
                val size=input.readInt();val proof=input.readInt()
                require(raw.channel.size()==NexusJournalWire.signedLength(size,proof,step==0)){
                    "A signed acquisition frame changed extent"
                }
                NexusJournalWire.admit(size,limit(step))
                val data=ByteArray(size)
                for(at in data.indices step (64 shl 10)){
                    checkActive()
                    input.readFully(data,at,minOf(64 shl 10,data.size-at))
                }
                val signature=ByteArray(proof).also{input.readFully(it)}
                require(input.read()==-1)
                Signed(data,signature)
            }
            checkActive()
            result.verify(publicKey())
            return result
        }

        private fun creatorRefinement(): String {
            require(store().containsAlias(prefix + "refinement"))
            val signed = readSigned(AtomicFile(File(dir, "refinement.signed")), 0)
            val row = signed.json()
            require(row.get("schema") == "nexus.refinement-selection/1" &&
                row.get("job") == id && row.get("profile") == "E09")
            return sha(signed.raw)
        }

        /** Saved only inside the actual enrolled foreground request and
         * refinement leases. The shortcut is independent of the worker's
         * campaign locator and cannot enable a charging continuation. */
        fun rememberCreator(c: Context, intake: NexusCreatorForeground, request: String) {
            require(intake.rememberSelection && intake.job == id)
            val address = checkNotNull(NexusIntegratedExecutables.creatorSelection(c, true))
            require(address.job == id)
            val body = NexusCreatorResume.record(address, request, creatorRefinement(), intake.source())
            val file = AtomicFile(File(dir, NexusCreatorResume.FILE))
            val backup = File(file.baseFile.path + ".bak")
            require(file.baseFile.canonicalFile == file.baseFile && backup.canonicalFile == backup)
            if (!file.baseFile.exists() && !backup.exists()) {
                checkActive()
                publishSigned(file, 0, sign(p.utf8(p.canonical(body))))
            }
            val stored = readSigned(file, 0)
            require(p.same(body, stored.json()))
            intake.resuming?.let { require(it.record == sha(stored.raw) && it.address == address) }
        }

        fun creatorSelection(address: NexusCreatorResume.Address): Pair<NexusCreatorResume.Witness, NexusCreatorResume.Source> {
            require(address.job == id)
            val step = checkNotNull(head())
            val request = read(0)
            val row = request.json()
            val route = checkNotNull(NexusFullAcquisition.route("E09"))
            NexusFullAcquisition.admit(row, route, id, true)
            val binding = row.getJSONObject("proposal").getJSONObject("architecture")
                .getJSONObject("source").getString("approvalBinding")
            val file = File(dir, NexusCreatorResume.FILE)
            require(file.canonicalFile == file)
            val record = readSigned(AtomicFile(file), 0)
            val witness = NexusCreatorResume.Witness(address, sha(request.raw), creatorRefinement(),
                sha(record.raw), step, if (step == 0) "" else sha(read(step).raw),NexusCreatorSpans.maximum(row))
            val source = NexusCreatorResume.verify(record.json(), address, witness.request, witness.refinement, binding)
            return witness to source
        }

        // A terminal receipt needs the exact visual scope. The digest already
        // belongs to the signed request. This copy grants no future URI access.
        fun visualScope(binding:String,approved:String?=null):String?{
            val target=File(dir,"visual-scope.utf8")
            require(target.canonicalFile==target)
            val file=AtomicFile(target)
            if(approved!=null){
                val data=p.utf8(approved)
                require(data.size in 1..(1 shl 20)&&sha(data)==binding)
                publish(file,data.size.toLong()){it.write(data)}
            }
            if(!target.exists()&&!File(target.path+".bak").exists())return null
            return file.openRead().use{
                require(it.channel.size() in 1L..(1L shl 20))
                val raw=it.readBytes()
                require(sha(raw)==binding)
                NexusGenesisInput.exact(raw,1 shl 20)
            }
        }

        fun responseSummary(latest:Signed?,end:Int):JSONObject? {
            val last=latest?.json()?.optJSONObject("responseTransfer")?:return null
            var visits=0L
            var total=0.0
            for(step in steps){
                if(step==0||step>end)continue
                val item=read(step).json().getJSONObject("responseTransfer")
                require(item.getString("schema")=="asterion.activation-replay/1"&&item.get("preservationEstablished")==false)
                for(field in listOf("component","graph","operator"))require(item.getString(field)==last.getString(field))
                visits=Math.addExact(visits,item.getLong("observations").also{require(it in 0L..cadence.toLong())})
                total+=item.getDouble("sumWeightedLoss").also{require(it.isFinite()&&it>=0)}
            }
            require(total.isFinite())
            return JSONObject().put("component",last.getString("component")).put("operator",last.getString("operator"))
                .put("graph",last.getString("graph")).put("visits",visits).put("sumWeightedLoss",total)
                .put("preservationEstablished",false)
        }

        fun experiments(request:JSONObject,end:Int):JSONObject? {
            if(!request.getJSONObject("authority").has("optimizerInvestigation"))return null
            var measured=0;var reduced=0;var guarded=0
            var isolated=0;var selected=0;var latest=""
            for(step in steps){
                if(step==0||step>end)continue
                val arm=checkNotNull(NexusLearningExperiment.record(request,step,read(step).json()))
                if(arm.has("selectedFactor")){
                    measured++
                    if(arm.getDouble("selectedFactor")==0.5)reduced++
                    if(!arm.isNull("guard"))guarded++
                    arm.optJSONObject("component")?.takeUnless{it.isNull("arm")}?.let{
                        isolated++
                        latest=it.getString("parameter")
                        if(it.getBoolean("selected"))selected++
                    }
                }
            }
            return JSONObject().put("observed",measured).put("reduced",reduced).put("guarded",guarded)
                .put("isolatedTrials",isolated).put("isolatedChosen",selected).put("latestParameter",latest)
                .put("qualification",false)
        }

        fun commit(step: Int, signed: Signed) {
            require(signed.raw.size in 1..limit(step) && signed.proof.size in 1..128)
            signed.verify(publicKey())
            val alias = prefix + step
            require(!store().containsAlias(alias))
            val existing = staged(step)
            if (existing != null) {
                require(existing.raw.contentEquals(signed.raw)) { "Unconfirmed acquisition step differs" }
                mark(alias, step)
                return
            }
            publishSigned(target(step),step,signed)
            require(read(step).raw.contentEquals(signed.raw))
            mark(alias, step)
        }

        /** Select once, before the first numerical slice. The signed binding
         * and device witness make pause/restart use the same parent even when
         * another acquisition later becomes the integrated current state. */
        fun voiceTopologyTransition():JSONObject?{
            val file=AtomicFile(File(dir,"refinement.signed"))
            return if(file.baseFile.exists()||File(file.baseFile.path+".bak").exists())readSigned(file,0).json().optJSONObject("voiceTopologyTransition")else null
        }
        fun retainedRefinementState():JSONObject?{
            val file=AtomicFile(File(dir,"refinement.signed"))
            if(!file.baseFile.exists()&&!File(file.baseFile.path+".bak").exists())return null
            return readSigned(file,0).json().also{require(it.getString("schema")=="nexus.refinement-selection/1"&&it.getString("job")==id)}
        }
        fun refinement(c:Context,profile:String):JSONObject?{
            val file=AtomicFile(File(dir,"refinement.signed"))
            val alias=prefix+"refinement"
            val exists=file.baseFile.exists()||File(file.baseFile.path+".bak").exists()
            require(exists||!store().containsAlias(alias)){"Refinement binding was removed"}
            if(!exists){
                val recovered=recovery()
                val selectedRequest=read(0)
                val voiceTarget=if(profile=="E06")NexusVoiceTopologyTransition.target(selectedRequest.json())else null
                val activeVoice=if(voiceTarget!=null)NexusIntegratedExecutables.preparationHead(c,"E06")else null
                val activeVoiceJournal=activeVoice?.let{NexusIntegratedExecutables.operationalJournal(c,"E06")}
                val activeTopology=activeVoiceJournal?.let{fullVoiceTopology(c,it.getString("job"),signal?:CancellationSignal())}
                val transition=activeVoice?.takeIf{activeTopology!=voiceTarget}?.let{
                    require(recovered==null&&(head()?:0)==0)
                    NexusVoiceTopologyTransition.record(it,activeVoiceJournal?.optString("checkpointSha256"),sha(selectedRequest.raw),checkNotNull(voiceTarget))
                }
                if(voiceTarget!=null&&activeTopology==voiceTarget)require(!selectedRequest.json().getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source").has("acousticInitialization")){
                    "A compatible full Voice edition is retained. Review the current training parent instead of initializing another acoustic foundation."
                }
                val parent=if((head()?:0)>0||recovered!=null||transition!=null)null else NexusIntegratedExecutables.acquisition(c,profile)
                    ?.takeIf{it.getString("job")!=id}
                if(parent!=null)require(parent.getBoolean("complete")&&parent.getString("profile")==profile)
                if(profile=="E06")NexusVoiceSupervisedCorrection.marker(selectedRequest.json())?.let{marker->
                    require(parent!=null&&parent.getString("requestSha256")==marker.getString("parentRequest")&&
                        parent.getString("checkpointSha256")==marker.getString("parentCheckpoint")){
                        "The exact measured Voice correction predecessor is no longer available."}
                }
                require(parent!=null||recovered!=null||transition!=null||!NexusIntegratedExecutables.hasRetainedState(c,profile)){
                    "The retained edition has no recoverable parameter acquisition journal. Cumulative refinement cannot safely initialize replacement parameters."
                }
                val row=JSONObject().put("schema","nexus.refinement-selection/1").put("job",id).put("profile",profile)
                    .put("parent",parent?:JSONObject.NULL)
                if(transition!=null)row.put("voiceTopologyTransition",transition)
                if(recovered!=null){require(parent==null);row.put("recoverySha256",sha(recovered.raw))}
                NexusIntegratedExecutables.retryBasis(c,profile)?.let{row.put("retryBasis",it)}
                if(profile=="E01"||profile=="E02"){
                    NexusIntegratedExecutables.imageReview(c,profile)?.takeIf{it.optBoolean("automatic")}?.let{
                        row.put("comparison",p.digest(it))
                    }
                }
                if(profile !in setOf("E01","E02")){
                    NexusIntegratedExecutables.probeReview(c,profile)?.takeIf{it.optBoolean("automatic")}?.let{
                        row.put("comparison",p.digest(it))
                    }
                }
                val signed=sign(p.utf8(p.canonical(row)))
                publishSigned(file,0,signed)
            }
            val signed=readSigned(file,0);val row=signed.json()
            require(row.getString("schema")=="nexus.refinement-selection/1"&&row.getString("job")==id&&row.getString("profile")==profile)
            if(!store().containsAlias(alias)){
                checkActive()
                val spec=KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                    .setDigests(KeyProperties.DIGEST_SHA256).build()
                KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256,"AndroidKeyStore").apply{init(spec);generateKey()}
            }
            if(NexusIntegratedExecutables.hasRetainedState(c,profile)){
                val active=NexusIntegratedExecutables.operationalJournal(c,profile)
                val recovered=recovery()
                val recoveredActive=if(recovered==null)false else{
                    val origin=recovered.json();val current=NexusIntegratedExecutables.current(c,profile,signal?:CancellationSignal())
                    row.optString("recoverySha256")==sha(recovered.raw)&&current!=null&&
                        current.binding.namespace==origin.getString("sourceNamespace")&&
                        current.binding.revision==origin.getString("sourceRevision")
                }
                val transitionActive=if(profile=="E06")NexusIntegratedExecutables.preparationHead(c,profile)?.let{baseline->
                    NexusVoiceTopologyTransition.matches(row.optJSONObject("voiceTopologyTransition"),baseline,active?.optString("checkpointSha256"),sha(read(0).raw),NexusVoiceTopologyTransition.target(read(0).json()))
                }==true else false
                require(transitionActive||recoveredActive||active!=null&&active.getString("checkpointSha256")==row.optJSONObject("parent")?.optString("checkpointSha256")){
                    "The learning parent is no longer active. Restore its edition before resuming."
                }
            }
            return row.optJSONObject("parent")
        }
        fun requireBinding(profile:String,parent:String,comparison:String,independent:Boolean=false){
            val row=readSigned(AtomicFile(File(dir,"refinement.signed")),0).json()
            require(store().containsAlias(prefix+"refinement")&&row.getString("job")==id&&
                row.getString("profile")==profile&&
                (if(independent&&comparison.isEmpty())!row.has("comparison") else row.getString("comparison")==comparison)&&
                row.getJSONObject("parent").getString("checkpointSha256")==parent)
        }
        fun frozenComparison():String{
            val row=readSigned(AtomicFile(File(dir,"refinement.signed")),0).json()
            require(row.getString("job")==id)
            return row.optString("comparison")
        }

        private fun mark(alias: String, step: Int) {
            checkActive()
            // Recover only the same verified bytes after a process death
            // between fsync and enrollment. Never overwrite an earlier step.
            val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setDigests(KeyProperties.DIGEST_SHA256).build()
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, "AndroidKeyStore").apply {
                init(spec); generateKey()
            }
            check(head() == step)
        }
    }

    /**
     * In a streamed receipt, last.sample may report an internal graph
     * traversal count rather than the selected observation. It is not
     * authority for a read or a claim. Bind the sole Nexus stage to its
     * signed cursor, actual ordered sample index and exact source evidence.
     * Keep the original receipt unchanged, including inconsistent telemetry.
     */
    internal fun observation(request: JSONObject, result: JSONObject, step: Int): JSONObject {
        require(request.getString("schema") == NexusCreatorSpans.SCHEMA)
        val plan = request.getJSONObject("proposal").getJSONObject("acquisition")
        val stages = plan.getJSONArray("stages")
        val samples = request.getJSONArray("samples")
        require(stages.length()==1&&
            (if(request.getString("profile")=="E08")samples.length() in 1..STEPS else samples.length()==STEPS)&&
            step in SLICE..STEPS&&step%SLICE==0)
        p.integer(stages.getJSONObject(0), "weight", 1, 1)
        p.integer(plan, "steps", STEPS.toLong(), STEPS.toLong())
        val last = result.getJSONObject("last")
        val checkpoint = result.getJSONObject("checkpoint")
        val cursors = checkpoint.getJSONObject("cursors")
        val stage = "stage-0"
        require(last.getString("stage") == stage && cursors.length() == 1)
        p.integer(last, "step", step.toLong(), step.toLong())
        p.integer(checkpoint, "step", step.toLong(), step.toLong())
        val cursor = p.integer(cursors, stage, 1, STEPS.toLong()).toInt()
        require(cursor == step)
        val ordinal=(cursor-1)%samples.length()
        val row=samples.getJSONObject(ordinal)
        val sha = row.getString("sampleSha256")
        require((0 until samples.length()).all { samples.getJSONObject(it).getString("stage") == stage } &&
            p.sha.matches(sha) && row.getJSONArray("evidence").length() == 1 &&
            p.sha.matches(row.getJSONArray("evidence").getString(0)) &&
            p.canonical(row.getJSONArray("evidence")) == p.canonical(last.getJSONArray("evidence")))
        val reported = last.opt("sample")
        return JSONObject().put("ordinal", ordinal).put("sampleSha256", sha)
            .put("reportedOrdinalMatches", reported is Number && reported.toDouble() == ordinal.toDouble())
    }

    internal fun checkProgress(request: JSONObject, result: JSONObject, requestSha: String, keySha: String,
                               previousSha: String?, step: Int): JSONObject {
        require(step in SLICE..STEPS && step % SLICE == 0)
        val profile = request.getString("profile")
        val plan = request.getJSONObject("proposal")
        val architecture = plan.getJSONObject("architecture")
        val names = architecture.getJSONObject("parameters").keys().asSequence().toSet()
        val stored = request.getString("schema") == NexusCreatorSpans.SCHEMA
        val expected = if (stored) "asterion.initial-native-progress/2" else "asterion.initial-native-progress/1"
        require(result.getString("schema") == expected && (!stored ||
            result.getString("storage") == "native-spans" && result.getLong("maximumStorageBytes") == NexusCreatorSpans.maximum(request)) &&
            result.getString("phase") == "private-component-acquisition" &&
            result.getString("profile") == profile && result.getString("job") == request.getString("job") &&
            result.getString("requestSha256") == requestSha && result.getString("sourceRevision") == requestSha &&
            result.getString("signerSha256") == keySha && result.has("previousSha256") &&
            (if (previousSha == null) result.isNull("previousSha256") else result.getString("previousSha256") == previousSha))
        for (key in listOf("accepted", "canonicalWrite", "qualityVerified", "sealedTruthConsumed", "packageCreated"))
            require(result.get(key) == false)
        val checkpoint = result.getJSONObject("checkpoint")
        val latest = result.getJSONObject("last")
        val changed = result.getJSONArray("changedParameters")
        val moved = result.getJSONArray("movedParameters")
        val roots = request.getJSONObject("authority").getJSONArray("originals")
        val lastRoots = latest.getJSONArray("evidence")
        NexusTrainingAcceleration.check(request,result)
        require(result.get("complete") == (step == STEPS) && result.get("acquisitionPerformed") == true &&
            checkpoint.getString("sourceRevision") == requestSha && checkpoint.getInt("step") == step &&
            latest.getInt("step") == step && latest.getDouble("loss").isFinite() &&
            latest.getDouble("gradientNorm").isFinite() && lastRoots.length() > 0 &&
            (0 until lastRoots.length()).all { i -> (0 until roots.length()).any { roots.getString(it) == lastRoots.getString(i) } })
        require(result.get("gradientMovement") == true && moved.length() > 0 &&
            (0 until moved.length()).all { moved.getString(it) in names } &&
            (0 until changed.length()).map { changed.getString(it) }.toSet() == names &&
            checkpoint.getJSONObject("parameters").keys().asSequence().toSet() == names)
        val tensor = result.getJSONObject("tensorSha256")
        require(tensor.keys().asSequence().toSet() == names && names.all { p.sha.matches(tensor.getString(it)) })
        val componentParent=architecture.getJSONObject("source").optJSONObject("componentAcousticParent")?:architecture.getJSONObject("source").optJSONObject("componentWritingParent")?:architecture.getJSONObject("source").optJSONObject("visualParent")?:architecture.getJSONObject("source").optJSONObject("componentCreatorParent")
        if(componentParent!=null){
            when(profile){"E07"->writingTopology(request);"E08"->visualTopology(request);"E09"->creatorStructureTopology(request);else->acousticTopology(request)}
            val inherited=result.getJSONObject("refinementBase")
            require(inherited.getString("requestSha256")==componentParent.getString("requestSha256")&&
                inherited.getString("checkpointSha256")==componentParent.getString("checkpointSha256")){
                "Native component learning did not inherit the selected checkpoint."
            }
        }
        val losses = plan.getJSONObject("acquisition").getJSONArray("stages").getJSONObject(0).getJSONArray("objectives")
        val objective = (0 until losses.length()).map { losses.getJSONObject(it).getString("kind") }.distinct().joinToString(" + ")
        return JSONObject().put("approvalBinding", architecture.getJSONObject("source").getString("approvalBinding"))
            .put("step", step).put("steps", STEPS).put("complete", step == STEPS)
            .put("profile", profile).put("objective", objective).put("loss", latest.getDouble("loss"))
            .put("originalCount", roots.length()).put("originalDigests", roots)
            .put("parameterCount", p.integer(result, "parameterElements", 1, if(stored)NexusCreatorSpans.maximum(request)/4 else NexusCreatorSpans.STORAGE_LIMIT))
            .apply { if (stored) put("lastObservation", observation(request, result, step))
                .put("maximumStorageBytes",NexusCreatorSpans.maximum(request))
                if(componentParent!=null)put("cumulative",true).put("parentCheckpoint",componentParent.getString("checkpointSha256")) }
    }

    private data class Head(val request: Signed, val previous: Signed?, val summary: JSONObject?)

    private fun open(journal: Journal, step: Int, id: String, inspectOnly: Boolean = false): Head {
        val approved = journal.read(0)
        val request = approved.json()
        val stored = request.getString("schema") == NexusCreatorSpans.SCHEMA
        require(request.getString("job") == id && (stored || request.getString("schema") == "asterion.initial-native-acquisition/1"))
        if (stored) NexusCreatorSpans(journal.spans,create=false).recheck(request,journal::checkActive)
        val requestSha = sha(approved.raw)
        val keySha = sha(journal.publicKey().encoded)
        var previous: Signed? = null
        var state: JSONObject? = null
        var historical = false
        // Reverify each exact predecessor independently of the visible head.
        for (n in SLICE..step step SLICE) {
            val current = journal.read(n)
            state = checkProgress(request, current.json(), requestSha, keySha, previous?.let { sha(it.raw) }, n)
                .put("digest", sha(current.raw))
            if (stored && !state.getJSONObject("lastObservation").getBoolean("reportedOrdinalMatches"))
                historical = true
            previous = current
        }
        // Never reinterpret, re-sign or resume an old inconsistent receipt.
        // On inspection, only the signature and original ordering are known.
        // The native tensor/optimizer state is deliberately NOT certified.
        require(!historical || inspectOnly) { "Historical sample receipt; start a new study" }
        if (!historical && stored && previous != null) verifyStored(journal, approved, previous)
        state?.put("historical", historical)?.put("requestSha256", requestSha)
            ?.put("continuationSupported", !historical && step == STEPS && stored &&
                NexusCreatorSequence.eligible(request, request.getString("profile")) && continuationAvailable())
        state?.put("inductionSupported", !historical && step == STEPS && stored &&
            NexusCreatorOperator.eligible(request) && continuationAvailable())
        return Head(approved, previous, state)
    }

    /** Caller holds the Creator draft lease throughout verification and handoff.
     * This is a read of committed native state, never an import/enrollment API. */
    // A restart is a refinement source only. Never hand this object to
    // lowering or pretend that the old optimizer journal is complete.
    internal fun weightParent(c:Context,id:String,profile:String,origin:JSONObject?,signal:CancellationSignal):NexusGenesisInput{
        val journal=Journal(c,id,fullWriting=profile=="E07",full=NexusFullAcquisition.route(profile),signal=signal)
        val request=journal.read(0)
        val count=checkNotNull(NexusGenesisInput.terminal(request.json(),id,profile))
        val terminal=journal.enrolledTerminal(count)
        val source=NexusGenesisInput(request.raw,request.proof,terminal.raw,terminal.proof,journal.publicKey(),journal.spans)
        source.requireTerminal(id,profile,count)
        val names=request.json().getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source").getJSONObject("parameterNames")
        val params=terminal.json().getJSONObject("checkpoint").getJSONObject("parameters")
        val weights=origin?.getJSONObject("parameters")
        val mapped=mutableSetOf<String>()
        require(params.length()>0&&params.length()==names.length())
        val buffer=ByteArray(65536)
        var missingMoment=false
        for(wire in params.keys()){
            val row=params.getJSONObject(wire)
            val name=names.getString(wire)
            require(name==wire.removePrefix("parameter/")&&mapped.add(name))
            val tensor=row.getJSONObject("tensor")
            if(weights!=null){
                val actual=weights.getJSONObject(name)
                for(field in listOf("dtype","shape","bytes","sha256"))
                    require(p.canonical(actual.get(field))==p.canonical(tensor.get(field))){"Imported weight differs from the signed learning index"}
            }
            for(key in listOf("first","second","tensor")){
                val slot=row.getJSONObject(key)
                var complete=true
                val spans=slot.getJSONArray("nativeSpans")
                require(spans.length()>0)
                val full=MessageDigest.getInstance("SHA-256")
                var bytes=0L
                for(i in 0 until spans.length()){
                    signal.throwIfCanceled()
                    val part=spans.getJSONObject(i)
                    val hash=NexusGenesisInput.hash(part.getString("sha256"))
                    val file=File(journal.spans,"acquisition-span-"+hash)
                    require(file.canonicalFile==file)
                    if(key!="tensor"&&java.nio.file.Files.notExists(file.toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS)){
                        missingMoment=true
                        complete=false
                        continue
                    }
                    val n=part.getLong("bytes")
                    require(n>0&&file.isFile&&file.length()==n){"A signed parameter span is missing"}
                    val sha=MessageDigest.getInstance("SHA-256")
                    val native=NexusGenesisInput.nativeDigest(n)
                    file.inputStream().use{input->
                        while(true){
                            signal.throwIfCanceled()
                            val read=input.read(buffer)
                            if(read<0)break
                            full.update(buffer,0,read);sha.update(buffer,0,read);native.update(buffer,0,read)
                            bytes=Math.addExact(bytes,read.toLong())
                        }
                    }
                    require(p.hex(sha.digest())==hash&&p.hex(native.digest())==part.getString("nativeDigest"))
                }
                if(complete)require(bytes==slot.getLong("bytes")&&p.hex(full.digest())==slot.getString("sha256"))
            }
        }
        require(missingMoment){"Complete optimizer files require ordinary authenticated readback"}
        if(weights!=null)require(weights.keys().asSequence().toSet()==mapped)
        return source
    }

    internal fun verifyTrial(c:Context,journal:JSONObject,profile:String,signal:CancellationSignal,independent:Boolean=false){
        val id=journal.getString("job")
        Journal(c,id).requireBinding(profile,journal.getString("parentCheckpoint"),journal.getString("comparison"),independent)
        val signed=checkNotNull(fullTerminal(c,id,profile,signal))
        require(signed.requestSha==journal.getString("requestSha256")&&signed.checkpointSha==journal.getString("checkpointSha256")&&
            signed.approval==journal.getString("approvalBinding"))
        if(profile=="E06"){
            val raw=Journal(c,id,full=NexusFullAcquisition.route("E06"),signal=signal).read(0)
            require(sha(raw.raw)==signed.requestSha)
            val marker=NexusVoiceSupervisedCorrection.marker(raw.json())
            val retained=journal.optJSONObject(NexusVoiceSupervisedCorrection.FIELD)
            require(if(marker==null)retained==null else retained!=null&&p.same(marker,retained))
        }
    }

    /** Read just the enrolled signed endpoints to estimate a volume.
     * Not a shortcut to fullTerminal's chain and stored payload verification. */
    internal fun editionFootprint(c:Context,profile:String,origin:JSONObject,signal:CancellationSignal):NexusEditionEstimate.Tensors {
        signal.throwIfCanceled()
        val id=origin.getString("job")
        val journal=Journal(c,id,signal=signal)
        val request=journal.read(0)
        require(sha(request.raw)==origin.getString("requestSha256"))
        val step=checkNotNull(NexusGenesisInput.terminal(request.json(),id,profile))
        signal.throwIfCanceled()
        val last=journal.enrolledTerminal(step)
        require(sha(last.raw)==origin.getString("checkpointSha256"))
        val progress=last.json()
        require(progress.getString("schema")=="asterion.initial-native-progress/2"&&
            progress.getString("storage")=="native-spans"&&progress.getString("job")==id&&
            progress.getString("profile")==profile&&progress.get("complete")==true&&
            progress.get("acquisitionPerformed")==true&&progress.getString("requestSha256")==sha(request.raw)&&
            progress.getString("signerSha256")==sha(journal.publicKey().encoded)&&
            progress.getJSONObject("checkpoint").getLong("step")==step.toLong())
        return NexusEditionEstimate.measure(progress,request.raw.size,last.raw.size,signal::throwIfCanceled)
    }

    internal fun fullVoiceTopology(c:Context,id:String,signal:CancellationSignal):String?=try{
        signal.throwIfCanceled()
        val journal=Journal(c,id,full=NexusFullAcquisition.route("E06"),signal=signal)
        val signed=journal.read(0);val request=signed.json()
        NexusFullAcquisition.admit(request,checkNotNull(NexusFullAcquisition.route("E06")),id,true)
        NexusVoiceTopologyTransition.target(request)?:request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source").getJSONObject("voiceProfile").getString("id")
    }catch(e:android.os.OperationCanceledException){throw e}catch(_:Exception){signal.throwIfCanceled();null}

    internal fun fullTerminal(c: Context, id: String, profile: String, signal: CancellationSignal): NexusGenesisInput? {
        val journal = Journal(c,id,signal=signal)
        val signed = journal.read(0)
        val request = signed.json()
        val step = NexusGenesisInput.terminal(request, id, profile) ?: return null
        // The app-native Writing enrollment is stronger than the generic
        // terminal pair. Reopen every signed slice and witness on every
        // later handoff, not just when displaying acquisition status.
        if (profile == "E07" && request.optJSONObject("proposal")?.optJSONObject("architecture")?.optJSONObject("source")?.optJSONObject("ownedAssets")?.has("initialWriting")==true) {
            val writing = Journal(c, id, fullWriting = true,signal=signal)
            if (writing.head() != step) return null
            val state = writingHead(writing, id, null, signal)
            require(signed.raw.contentEquals(state.approved.raw))
            return writingInput(writing, state)
        }
        val full = NexusFullAcquisition.route(profile)
        if (full != null) {
            val selected = Journal(c, id, full = full,signal=signal)
            if (step != NexusFullAcquisition.terminal(request,full) || selected.head() != step) return null
            val state = fullHead(selected, full, id, signal, signed.raw)
            val latest = checkNotNull(state.previous)
            return NexusGenesisInput(signed.raw, signed.proof, latest.raw, latest.proof,
                selected.publicKey(), selected.spans).also { it.requireTerminal(id,profile,step) }
        }
        val latest = journal.enrolledTerminal(step)
        return NexusGenesisInput(signed.raw, signed.proof, latest.raw, latest.proof,
            journal.publicKey(), journal.spans).also { it.requireTerminal(id,profile,step) }
    }

    /** Exact signed private donor journal. Native transfer admission checks
     * actual complete curriculum and independently reads only its masters. */
    private fun textFoundationDonor(c:Context,id:String,profile:String,signal:CancellationSignal):NexusGenesisInput{
        require(profile in setOf("E07","E09")&&p.uuid.matches(id));signal.throwIfCanceled()
        val journal=Journal(c,id,fullWriting=profile=="E07",full=NexusFullAcquisition.route(profile),signal=signal)
        val request=journal.read(0);val count=checkNotNull(NexusGenesisInput.terminal(request.json(),id,profile))
        val terminal=journal.enrolledTerminal(count)
        return NexusGenesisInput(request.raw,request.proof,terminal.raw,terminal.proof,journal.publicKey(),journal.spans).also{it.requireTerminal(id,profile,count)}
    }
    internal fun textFoundationCandidate(c:Context,target:String,signal:CancellationSignal):JSONObject?{
        val donor=if(target=="E07")"E09" else if(target=="E09")"E07" else return null
        val acquired=NexusIntegratedExecutables.generalFoundationJournal(c,donor)?:return null
        if(!acquired.optBoolean("complete"))return null
        val id=acquired.getString("job")
        return NexusCreatorDrafts(c,id).exclusive{
            val exact=textFoundationDonor(c,id,donor,signal)
            require(exact.requestSha==acquired.getString("requestSha256")&&exact.checkpointSha==acquired.getString("checkpointSha256"))
            val q=NexusJournalWire.decode(exact.portableJournal().request,NexusJournalWire.request)
            val arch=q.getJSONObject("proposal").getJSONObject("architecture");val source=arch.getJSONObject("source")
            val spec=source.getJSONObject("ownedArchitecture");val width=spec.getInt("context_width")
            if(width !in setOf(512,768,1024)||source.getString("purpose")!="initial-owned-acquisition"||
                arch.getJSONObject("parameters").keys().asSequence().count{it.startsWith("parameter/intent.")}!=33)return@exclusive null
            JSONObject().put("profile",donor).put("job",id).put("requestSha256",exact.requestSha).put("checkpointSha256",exact.checkpointSha).put("width",width)
        }
    }
    private fun bindTextFoundation(c:Context,reviewed:JSONObject,signed:JSONObject?,fresh:Boolean,signal:CancellationSignal){
        // A signed target is immutable and resumes its exact donor even if
        // the optional selection was cleared or another donor later learned.
        if(signed!=null){
            signed.getJSONObject("authority").optJSONObject("textFoundationTransfer")?.let{marker->
                reviewed.getJSONObject("authority").put("textFoundationTransfer",p.copy(marker))
                reviewed.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source").put("textFoundationInitialization",p.copy(marker))
            };return
        }
        if(!fresh)return
        val target=reviewed.getString("profile");val job=reviewed.getString("job")
        val width=reviewed.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
            .getJSONObject("ownedArchitecture").getInt("context_width")
        val explicit=NexusTextFoundationEnrollment.claim(c,target,job)
        // An ordinary fresh Train may reuse an already accepted exact
        // same-width foundation. Never choose a smaller/larger architecture
        // because another executable happens to exist and never add a
        // runtime dependency. A declined or incompatible donor is optional.
        val selected=explicit?:if(NexusTextFoundationEnrollment.automaticAllowed(c,target)){
            runCatching{textFoundationCandidate(c,target,signal)?.takeIf{it.getInt("width")==width}}
                .onFailure{signal.throwIfCanceled()}.getOrNull()
        }else null
        if(selected==null)return
        val id=selected.getString("job");val profile=selected.getString("profile")
        fun bind():JSONObject=NexusCreatorDrafts(c,id).exclusive{
            val donor=textFoundationDonor(c,id,profile,signal)
            require(donor.requestSha==selected.getString("requestSha256")&&donor.checkpointSha==selected.getString("checkpointSha256")){"The selected foundation changed."}
            val raw=donor.portableJournal()
            require(width==selected.getInt("width")){"Selected foundation needs its exact compatible fresh target architecture."}
            val bound=NexusTextFoundationTransfer.bindFreshTarget(reviewed,raw.request,raw.progress)
            NexusNativeHost.initialize(c)
            require(org.asterion.runtime.InitialAcquisition.textFoundationCompatible(raw.request,p.utf8(bound.toString()))){"Incompatible learned foundation"}
            signal.throwIfCanceled()
            if(explicit!=null)NexusTextFoundationEnrollment.reserve(c,target,job,selected)
            bound
        }
        val bound=if(explicit!=null)bind()else runCatching{bind()}.onFailure{signal.throwIfCanceled()}.getOrNull()?:return
        reviewed.put("authority",bound.getJSONObject("authority")).put("proposal",bound.getJSONObject("proposal"))
    }
    private fun advanceTextFoundation(c:Context,approved:JSONObject,journal:Journal,request:Signed,previous:Signed?,signal:CancellationSignal):ByteArray{
        val grant=approved.getJSONObject("authority").getJSONObject("textFoundationTransfer")
        val id=grant.getString("job");val profile=grant.getString("sourceProfile")
        return NexusCreatorDrafts(c,id).exclusive{
            val donor=textFoundationDonor(c,id,profile,signal)
            require(donor.requestSha==grant.getString("requestSha256")&&donor.checkpointSha==grant.getString("checkpointSha256")){"The approved foundation journal is not available."}
            val raw=donor.portableJournal()
            require(raw.key.encoded.contentEquals(journal.publicKey().encoded))
            NexusTextFoundationTransfer.advanceApproved(request.raw,request.proof,previous?.raw,previous?.proof,journal.publicKey(),journal.spans,
                NexusCreatorSpans.maximum(approved),raw.request,raw.requestSignature,raw.progress,raw.progressSignature,raw.spans)
        }
    }

    /** The first refinement admission verifies the parent's actual payload.
     * Subsequent committed child slices reauthenticate the same terminal
     * parent metadata and native lineage; they do not consume its tensors
     * again, so a bulk host reverify before every child step is redundant. */
    private fun continuedFullParent(c:Context,id:String,profile:String,signal:CancellationSignal):NexusGenesisInput{
        val journal=Journal(c,id,fullWriting=profile=="E07",full=NexusFullAcquisition.route(profile),signal=signal)
        val request=journal.read(0);val step=checkNotNull(NexusGenesisInput.terminal(request.json(),id,profile))
        require(journal.head()==step);val complete=journal.enrolledTerminal(step)
        return NexusGenesisInput(request.raw,request.proof,complete.raw,complete.proof,journal.publicKey(),journal.spans).also{it.requireTerminal(id,profile,step)}
    }
    private fun <T> refinement(c:Context,journal:Journal,profile:String,signal:CancellationSignal,
                               operation:(NexusGenesisInput?)->T):T{
        val selected=journal.refinement(c,profile)?:return operation(null)
        val id=selected.getString("job");require(p.uuid.matches(id))
        return NexusCreatorDrafts(c,id).exclusive{
            val parent=if(selected.optBoolean("weightsOnly"))weightParent(c,id,profile,null,signal)
                else if((journal.head()?:0)>0)continuedFullParent(c,id,profile,signal)
                else checkNotNull(fullTerminal(c,id,profile,signal)){"Refinement parent is incomplete"}
            require(parent.requestSha==selected.getString("requestSha256")&&
                parent.checkpointSha==selected.getString("checkpointSha256")){"Refinement parent changed"}
            operation(parent)
        }
    }
    private fun advanceStored(journal:Journal,request:Signed,previous:Signed?,parent:NexusGenesisInput?):ByteArray {
        val maximum=NexusCreatorSpans.maximum(request.json())
        val recovered=journal.recovery()
        if(recovered!=null){
            require(parent==null)
            return org.asterion.runtime.InitialAcquisition.advanceRecoveredStored(request.raw,request.proof,
                previous?.raw,previous?.proof,journal.publicKey(),journal.spans,maximum,
                recovered.raw,recovered.proof)
        }
        if(parent!=null)return parent.refine(request.raw,request.proof,previous?.raw,previous?.proof,journal.publicKey(),journal.spans)
        val bridge=storedBridge("advanceStored")
        val signedRequest=request.json()
        val source=signedRequest.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
        val direct=NexusInitialSeedPreparation.selected(signedRequest.getString("schema"),signedRequest.getString("profile"),source)
        if(previous!=null||!direct)return bridge.invoke(null,request.raw,request.proof,previous?.raw,previous?.proof,
            journal.publicKey(),journal.spans,maximum) as ByteArray
        var seed=journal.seedPrefix(request)
        while(true){
            journal.beforeSeed(maximum)
            val raw=bridge.invoke(null,request.raw,request.proof,seed?.raw,seed?.proof,
                journal.publicKey(),journal.spans,maximum) as ByteArray
            val row=NexusJournalWire.decode(raw,RESULT)
            if(row.optString("schema")!="asterion.initial-native-seed-prefix/1")return raw
            seed=journal.retainSeedPrefix(request,raw,seed)
        }
    }

    private fun verifyStored(journal: Journal, request: Signed, checkpoint: Signed) {
        storedBridge("verifyStored").invoke(null, request.raw, request.proof, checkpoint.raw, checkpoint.proof,
            journal.publicKey(), journal.spans, NexusCreatorSpans.maximum(request.json()))
    }

    // Unlike a component study this path accepts exactly the complete
    // foreground Writing intake. Neither a component cursor nor a staged
    // uncommitted checkpoint can be returned as an acquired candidate.
    fun fullWritingAvailable(): Boolean = NexusGenesisInput.available() && storedAvailable()

    private data class WritingHead(val approved: Signed, val request: JSONObject,
                                   val step: Int, val previous: Signed?,
                                   val matrices: NexusMatrixDeviceCheck.Ledger)

    private fun writingHead(journal: Journal, id: String, expected: JSONObject?,
                            signal: CancellationSignal): WritingHead {
        signal.throwIfCanceled()
        val latest = checkNotNull(journal.head())
        val approved = journal.read(0)
        val request = approved.json()
        require(NexusGenesisWriting.admit(request, true) == id)
        if (expected != null) NexusGenesisWriting.same(request,expected,signal::throwIfCanceled)
        NexusCreatorSpans(journal.spans, create = false).recheck(request,signal::throwIfCanceled)
        val requestSha = sha(approved.raw)
        val signer = sha(journal.publicKey().encoded)
        var previous: Signed? = null
        val matrices=NexusMatrixDeviceCheck.Ledger()
        for (step in NexusGenesisWriting.SLICE..latest step NexusGenesisWriting.SLICE) {
            signal.throwIfCanceled()
            val signed = journal.read(step)
            NexusGenesisWriting.checkpoint(request, signed.json(), step, requestSha, signer,
                previous?.let { sha(it.raw) },matrices)
            previous = signed
        }
        // Only the newest signed spans are expected to remain resident.
        // Historical receipts above are verified as a signed predecessor chain.
        if (previous != null) verifyStored(journal, approved, previous)
        signal.throwIfCanceled()
        return WritingHead(approved, request, latest, previous, matrices)
    }

    private fun writingInput(journal: Journal, head: WritingHead): NexusGenesisInput {
        require(head.step == NexusGenesisWriting.terminal(head.request))
        val terminal = checkNotNull(head.previous)
        return NexusGenesisInput(head.approved.raw, head.approved.proof, terminal.raw, terminal.proof,
            journal.publicKey(), journal.spans).also {
                it.requireTerminal(head.request.getString("job"), "E07", head.step)
            }
    }

    private fun writingResult(journal: Journal, head: WritingHead, signal: CancellationSignal): JSONObject {
        signal.throwIfCanceled()
        val request = sha(head.approved.raw)
        val checkpoint = sha(checkNotNull(head.previous).raw)
        val id = head.request.getString("job")
        val terminal=NexusGenesisWriting.terminal(head.request)
        val complete = head.step == terminal
        val production = complete && NexusGenesisJobs.writingBound(writingInput(journal, head), signal)
        return JSONObject().put("job", id).put("profile", "E07")
            .put("maximumStorageBytes",NexusCreatorSpans.maximum(head.request))
            .put("requestSha256", request).put("checkpointSha256", checkpoint)
            .put("approvalBinding", NexusGenesisWriting.approval(head.request))
            .put("step", head.step).put("steps", terminal)
            .put("complete", complete).put("productionSourceBound", production)
            .put("packageCreated", false).put("accepted", false)
    }

    /** Read-only checkpoint inspection. No selected URI, key generation,
     * automatic enrollment of fsynced results, or advancement on reopen. */
    fun fullWritingStatus(c: Context, job: String, signal: CancellationSignal): JSONObject? {
        signal.throwIfCanceled()
        require(p.uuid.matches(job))
        val root = File(c.noBackupFilesDir.canonicalFile, "nexus-creator-components")
        val dir = File(root, job)
        require(dir.canonicalFile == dir)
        if (!dir.exists()) return null
        require(dir.isDirectory)
        check(fullWritingAvailable())
        return NexusCreatorDrafts(c, job).exclusive {
            val journal = Journal(c, job, fullWriting = true,signal=signal)
            if ((journal.head() ?: 0) == 0) return@exclusive null
            NexusNativeHost.initialize(c)
            val head=writingHead(journal,job,null,signal)
            writingResult(journal,head,signal).apply{
                head.previous?.json()?.optJSONObject("refinementBase")?.optString("checkpointSha256")?.takeIf{p.sha.matches(it)}?.let{parent->
                    val selected=journal.retainedRefinementState()?.optJSONObject("parent")
                    if(selected?.optString("checkpointSha256")==parent)put("parentCheckpoint",parent)
                }
            }
        }
    }

    internal fun writingNeedsFreshEnrollment(head:Int?,hasSignedFrame:Boolean):Boolean {
        check(head==null||hasSignedFrame){"The witnessed Writing enrollment is missing. Restore the exact retained request."}
        return !hasSignedFrame
    }

    /** Caller holds the exact Creator draft lease and freshly rechecks the
     * selected originals in authorize(). A worker must supply a signed
     * existing request and may advance only its next approved slice. */
    fun runFullWriting(c: Context, request: JSONObject, signal: CancellationSignal,
                       authorize: () -> Unit,backgroundRequest:String?,
                       retainAuthorization:(String)->Unit,choice:NexusLearningExperiment.WritingChoice?=null,
                       progress: (String) -> Unit,independentNeutral:Boolean=false): JSONObject {
        return NexusTrainingTelemetry.attempt(c,"E07",request.getString("job"),"writing-acquisition"){
        require(backgroundRequest==null||choice==null)
        fun approve() {
            signal.throwIfCanceled()
            authorize()
            signal.throwIfCanceled()
        }
        signal.throwIfCanceled()
        check(fullWritingAvailable())
        val reviewed = p.copy(request)
        val id = NexusGenesisWriting.admit(reviewed, false)
        if(independentNeutral){
            require(backgroundRequest==null&&choice==null)
            val root=reviewed.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
            require(!root.has("libraryDerivedWriting")&&NexusNeutralWritingSource.boundary(root.getJSONObject("ownedAssets").getJSONObject("initialWriting")
                .getJSONArray("declaredBoundaries").getString(0)))
            val current=NexusIntegratedExecutables.acquisition(c,"E07")
            require(current==null||current.getString("job")==id){"The neutral first Writer cannot replace another acquired edition."}
        }
        approve()
        val maximum=NexusCreatorSpans.approvedMaximum(reviewed)
        val base=c.noBackupFilesDir.canonicalFile
        val journal = Journal(c, id, fullWriting = true,signal=signal)
        val enrolled=journal.head()
        val staged=journal.staged(0)
        if(backgroundRequest!=null)require(enrolled!=null&&staged!=null&&sha(staged.raw)==backgroundRequest){
            "A charging worker cannot open a new Writing request."
        }
        val freshEnrollment=writingNeedsFreshEnrollment(enrolled,staged!=null)
        val signed=staged?.json()
        val derived=reviewed.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source").optJSONObject("libraryDerivedWriting")
        val rawParent=signed?.getJSONObject("proposal")?.getJSONObject("architecture")?.getJSONObject("source")?.optJSONObject("componentWritingInitialization")
            ?:if(signed==null&&NexusIntegratedExecutables.acquisition(c,"E07")==null)derived?.getJSONObject("foundation")else null
        val inherited=rawParent?.let{writingFoundationCapacity(c,it,signal)}
        if(freshEnrollment)NexusCreatorSpans.review(c,"E07",id,maximum,signal,inherited)
        else {
            val existing=checkNotNull(signed)
            require(NexusGenesisWriting.admit(existing,true)==id&&NexusCreatorSpans.maximum(existing)==maximum&&
                NexusGenesisWriting.approval(existing)==NexusGenesisWriting.approval(reviewed)){
                "The saved Writing enrollment belongs to a different approval."
            }
            NexusCreatorSpans.verifyRetained(base,id,maximum,signal)
        }
        approve()
        val recovered=journal.recover(c,"E07",maximum,signal)
        if(freshEnrollment)NexusCreatorSpans.admit(base,id,maximum,signal,inherited)
        approve()
        val campaign=if(independentNeutral)null else NexusImprovementCampaign.claim(c,reviewed,signed,signal)
        NexusLearningExperiment.bind(reviewed,signed,campaign,choice)
        val previousRequest=if(signed!=null||recovered!=null)null else NexusIntegratedExecutables.acquisition(c,"E07")?.let{parent->
            Journal(c,parent.getString("job"),fullWriting=true).read(0).also{
                require(sha(it.raw)==parent.getString("requestSha256"))
            }.json()
        }
        // A first complete supervised Writer can inherit the actual shared
        // Library language bank. The 70 separate specialist slots still need
        // real narrative/revision/entailment observations.
        val writingSource=reviewed.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
        val explicitFoundation=signed?.getJSONObject("authority")?.has("textFoundationTransfer")==true||
            !independentNeutral&&signed==null&&previousRequest==null&&recovered==null&&!NexusArtworkPartitions.hasWritingFoundation(c)&&NexusTextFoundationEnrollment.pendingFor(c,"E07",id)!=null
        if(signed!=null){signed.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
            .optJSONObject("componentWritingInitialization")?.let{writingSource.put("componentWritingInitialization",it)}}
        else if(!independentNeutral&&previousRequest==null&&recovered==null&&!explicitFoundation){
            val scope=NexusLibraryNativeTraining.exactSource("",NexusCorpusConsent.scopes(c,NexusPartnerBridge.embeddedOwner(c)))
            if(scope!=null)NexusArtworkPartitions.writingHead(c,scope.account)?.let{head->
                writingSource.optJSONObject("libraryDerivedWriting")?.let{proof->
                    require(proof.getString("account")==scope.account&&p.same(head,proof.getJSONObject("foundation"))){
                        "The exact retained Library Writer foundation changed; keep the signed exercise course and reopen its source."
                    }
                }
                writingSource.put("componentWritingInitialization",head)
            }
        }
        NexusWritingWindows.adapt(c,reviewed,signed,previousRequest)
        NexusArchitectureEvolution.adapt(c,"E07",reviewed,signed,previousRequest,signal)
        bindTextFoundation(c,reviewed,signed,!independentNeutral&&previousRequest==null&&recovered==null&&!NexusArtworkPartitions.hasWritingFoundation(c),signal)
        NexusLearningExperiment.ensureTextCapacityWork(reviewed,signed!=null||recovered!=null||campaign!=null)
        recovered?.let{NexusLearningRecovery.restoreArchitecture(reviewed,it.json())}
        NexusGenesisWriting.admit(reviewed,false)
        progress(NexusPhoneBudget.estimate(reviewed))
        if (journal.head() == null) {
            val orphan = journal.staged(0)
            if (orphan != null) {
                val stored = orphan.json()
                NexusGenesisWriting.same(stored,reviewed,signal::throwIfCanceled)
                NexusCreatorSpans(journal.spans, create = false).recheck(stored,signal::throwIfCanceled)
                approve()
                journal.commit(0, orphan)
            } else {
                val stored = NexusCreatorSpans(journal.spans).stage(reviewed, signal::throwIfCanceled)
                NexusGenesisWriting.same(stored,reviewed,signal::throwIfCanceled)
                val raw = NexusSymbolicRequest.encode(stored)
                require(raw.size in 1..REQUEST)
                approve()
                enroll()
                journal.commit(0, sign(raw))
            }
        }
        return@attempt refinement(c,journal,"E07",signal){parent->
        val head = writingHead(journal, id, reviewed, signal)
        var step = head.step
        var previous = head.previous
        val key = journal.publicKey()
        val requestSha = sha(head.approved.raw)
        val signer = sha(key.encoded)
        val deadline = android.os.SystemClock.elapsedRealtime() + 180000L
        val terminal=NexusGenesisWriting.terminal(head.request)
        val window=if(campaign==null)null else NexusImprovementCampaign.authorize(c,head.request,requestSha,
            parent?.checkpointSha,journal.frozenComparison(),signal)
        if(backgroundRequest!=null)require(window!=null&&requestSha==backgroundRequest&&step<terminal)
        else if(window!=null){approve();retainAuthorization(requestSha)}
        val until=if(backgroundRequest==null)terminal else minOf(terminal,step+NexusGenesisWriting.SLICE)
        while (step < until && (if(window==null)android.os.SystemClock.elapsedRealtime()<deadline else System.currentTimeMillis() in window)) {
            approve()
            val next = step + NexusGenesisWriting.SLICE
            val pending = journal.staged(next)
            progress(if(pending!=null)"Confirming saved Writing checkpoint · step $next of ${terminal}"
                else "Learning on this phone · steps ${step + 1}–$next of ${terminal}")
            val deviceStart=if(pending==null)NexusTrainingTelemetry.sample(c)else null
            val bytes = storedSlice(pending?.raw,
                {NexusCreatorSpans.verifyRetained(base,id,maximum,signal);approve()},
                {NexusPhoneBudget.beforeSlice(c,signal,id,maximum,inherited);approve()},
                {if(head.request.getJSONObject("authority").has("textFoundationTransfer")){
                    require(parent==null);advanceTextFoundation(c,head.request,journal,head.approved,previous,signal)
                }else if(head.request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source").has("componentWritingInitialization"))
                    advanceWritingParent(c,head.request,journal,head.approved,previous,signal,full=true) else advanceStored(journal,head.approved,previous,parent)})
            require(bytes.size in 1..RESULT)
            signal.throwIfCanceled()
            val decoded=NexusJournalWire.decode(bytes, RESULT)
            NexusGenesisWriting.checkpoint(head.request, decoded,
                next, requestSha, signer, previous?.let { sha(it.raw) },head.matrices)
            approve()
            val signed = pending ?: sign(bytes)
            NexusLearningExperiment.record(head.request,next,decoded)
            verifyStored(journal, head.approved, signed)
            approve()
            journal.commit(next, signed)
            if(deviceStart!=null)runCatching{NexusTrainingTelemetry.retain(c,"E07",id,next.toLong(),
                NexusTrainingTelemetry.privateCost(NexusTrainingTelemetry.interval(deviceStart,NexusTrainingTelemetry.sample(c),(next-step).toLong()),decoded,head.request))}
            previous = signed
            step = next
            // Return the confirmed boundary before asking for workspace
            // for another slice. Recovery is not a new optimizer dispatch.
            if(pending!=null)break
        }
        writingReceipt(journal,head.copy(step=step,previous=previous),parent?.checkpointSha?:head.request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source").optJSONObject("componentWritingInitialization")?.getString("checkpointSha256"),signal)
        }
        }
    }

    private fun writingReceipt(journal:Journal,head:WritingHead,parentSha:String?,signal:CancellationSignal):JSONObject{
        val step=head.step
        val previous=head.previous
        return writingResult(journal,head,signal).put("cumulative",parentSha!=null).apply{
            if(parentSha!=null)put("parentCheckpoint",parentSha)
            previous?.json()?.optJSONObject("refinementBase")?.optJSONObject("capacityMigration")?.takeIf{it.optString("schema")=="asterion.text-foundation-transfer/1"}?.let{put("foundationInitialization",it)}
            val window=NexusWritingWindows.dimensions(head.request)
            put("contextWindow",window.first).put("decoderWindow",window.second)
            put("comparison",journal.frozenComparison())
            head.matrices.summary()?.let{put("matrixDeviceSummary",it)}
            put("optimizerExperiments",journal.experiments(head.request,step))
            put("responseSummary",journal.responseSummary(previous,step))
            journal.deviceTelemetry("E07")?.let{put("hostDeviceObservations",it)}
            previous?.json()?.optJSONObject("specialistCapacity")?.let{put("specialistCapacity",it)}
            previous?.json()?.optJSONObject("dispatch")?.let{put("lastNativeDispatch",it)}
            previous?.json()?.optJSONObject("refinementBase")?.optString("optimizerRestart")?.takeIf{it.isNotBlank()}?.let{put("optimizerRestart",it)}
            previous?.json()?.optJSONObject("refinementBase")?.optJSONObject("capacityMigration")?.let{put("capacityMigration",it)}
            previous?.json()?.optJSONObject("recoveryBase")?.let{NexusLearningRecovery.annotate(this,it)}
        }
    }

    /** Rejoin a terminal, witnessed Writing transaction after process death
     * between its last checkpoint and the integrated identity write. No
     * enrollment, optimizer dispatch or URI access is permitted here. */
    internal fun campaignWritingReceipt(c:Context,id:String,parent:String,signal:CancellationSignal):JSONObject?=
        NexusCreatorDrafts(c,id).exclusive{
            val journal=Journal(c,id,fullWriting=true,signal=signal)
            if(journal.head()!=NexusGenesisWriting.terminal(journal.read(0).json()))return@exclusive null
            NexusNativeHost.initialize(c)
            val state=writingHead(journal,id,null,signal)
            journal.requireBinding("E07",parent,journal.frozenComparison(),independent=true)
            writingReceipt(journal,state,parent,signal)
        }

    internal fun campaignOriginals(c:Context,profile:String,origin:JSONObject):org.json.JSONArray{
        val id=origin.getString("job")
        return NexusCreatorDrafts(c,id).exclusive{
            val journal=Journal(c,id,fullWriting=profile=="E07",full=NexusFullAcquisition.route(profile))
            val source=journal.read(0)
            require(sha(source.raw)==origin.getString("requestSha256"))
            val q=source.json()
            require(q.getString("job")==id&&q.getString("profile")==profile)
            q.getJSONObject("authority").getJSONArray("originals")
        }
    }

    /** Separate from the prior one-stage sandbox; no broad profile fallback.
     * Implementations are closed, source-owned and must recheck originals,
     * permissions and partition pins before and after each native operation. */
    fun fullAvailable(): Boolean = NexusGenesisInput.available() && storedAvailable()

    /** The stored acquisition ABI predates live codec projection. A checkpoint
     * verifier alone must never expose or enroll a projected learning job. */
    fun fullAvailable(profile: String): Boolean {
        if (NexusFullAcquisition.route(profile) == null || !fullAvailable()) return false
        // Fresh Creator learning is lowered directly. A historical paired
        // package keeps its own explicit lowerOperationalCreator checks.
        if (profile == "E09") return NexusGenesisInput.directCreatorAvailable()
        if (profile != "E01" && profile != "E02") return true
        return try {
            val api = Class.forName("org.asterion.runtime.InitialAcquisition", false, javaClass.classLoader)
            val marker = api.getDeclaredMethod("initialImageProjectionSchema")
            java.lang.reflect.Modifier.isStatic(marker.modifiers) &&
                java.lang.reflect.Modifier.isPublic(marker.modifiers) && marker.returnType == String::class.java &&
                marker.invoke(null) == NexusVisualIntake.FLOW
        } catch (_: ReflectiveOperationException) { false }
          catch (_: SecurityException) { false }
          catch (_: LinkageError) { false }
    }

    private fun fullHead(journal: Journal, route: NexusFullAcquisition.Route, id: String,
                         signal: CancellationSignal, expected: ByteArray? = null): WritingHead {
        signal.throwIfCanceled()
        val latest = checkNotNull(journal.head())
        val approved = journal.read(0)
        if (expected != null) require(expected.contentEquals(approved.raw)) { "Selection or approved program changed" }
        val request = approved.json()
        NexusFullAcquisition.admit(request, route, id, true)
        NexusCreatorSpans(journal.spans, create = false).recheck(request,signal::throwIfCanceled)
        val requestSha = sha(approved.raw)
        val signer = sha(journal.publicKey().encoded)
        var previous: Signed? = null
        val matrices=NexusMatrixDeviceCheck.Ledger()
        val slice=NexusFullAcquisition.cadence(request,route)
        for (step in slice..latest step slice) {
            signal.throwIfCanceled()
            val signed = journal.read(step)
            NexusFullAcquisition.checkpoint(route, request, signed.json(), step, requestSha, signer, previous?.let { sha(it.raw) },matrices)
            previous = signed
        }
        if (previous != null) verifyStored(journal, approved, previous)
        signal.throwIfCanceled()
        return WritingHead(approved, request, latest, previous, matrices)
    }

    /** A review never enrolls a slice or starts learning. Only an explicit
     * recovery may renew read access, after rechecking the signed progress,
     * scope and original bytes. Resuming still needs a separate owner tap. */
    internal fun reviewPausedCreator(c: Context, address: NexusCreatorResume.Address,
                                    signal: CancellationSignal,
                                    recovery: NexusCreatorResume.Recovery? = null): NexusCreatorForeground.Review =
        NexusIntegratedExecutables.learningLease(c, "E09") {
            signal.throwIfCanceled()
            require(address == NexusCreatorResume.availableWhileLeased(c))
            NexusCreatorDrafts(c, address.job).exclusive {
                val route = checkNotNull(NexusFullAcquisition.route("E09"))
                val journal = Journal(c, address.job, full = route, signal = signal)
                val (witness, source) = journal.creatorSelection(address)
                recovery?.requireExact(address.job, source, witness)
                val existing = if (recovery == null) NexusCreatorForeground.resume(c, source, witness, signal) else null
                if (witness.step > 0) NexusNativeHost.initialize(c)
                val head = fullHead(journal, route, address.job, signal)
                require(head.step == witness.step && sha(head.approved.raw) == witness.request &&
                    (head.previous?.let { sha(it.raw) } ?: "") == witness.checkpoint)
                val review = existing ?: NexusCreatorForeground.resume(c, source, witness, signal, checkNotNull(recovery))
                signal.throwIfCanceled()
                require(address == NexusCreatorResume.availableWhileLeased(c))
                review
            }
        }

    fun runFull(c: Context, intake: NexusForegroundIntake, signal: CancellationSignal,
                backgroundCampaign:String?=null,backgroundRequest:String?=null,
                progress: (String) -> Unit): JSONObject {
        return NexusTrainingTelemetry.attempt(c,intake.profile,intake.job,"full-acquisition"){
        require((backgroundCampaign==null)==(backgroundRequest==null))
        return@attempt NexusIntegratedExecutables.learningLease(c,intake.profile) {
            if(intake is NexusCreatorForeground) {
                if(backgroundCampaign==null)NexusImprovementCampaign.checkCreatorPurpose(c,checkNotNull(intake.purpose))
                else require(intake.purpose==null && intake.personal==null && intake.resuming==null)
            }
            if (intake is NexusCreatorForeground) intake.personal?.let { record ->
                require(backgroundCampaign==null && intake.rememberSelection)
                NexusCreatorPersonalPermit.requireOrigin(c,record.recipe)
                intake.recheck(c,signal)
            }
            if (intake is NexusCreatorForeground) intake.resuming?.let { witness ->
                signal.throwIfCanceled()
                require(backgroundCampaign == null && witness.address == NexusCreatorResume.availableWhileLeased(c))
                NexusCreatorDrafts(c, intake.job).exclusive {
                    val journal = Journal(c, intake.job, full = NexusFullAcquisition.route("E09"), signal = signal)
                    val (now, source) = journal.creatorSelection(witness.address)
                    require(now == witness && source == intake.source())
                    intake.recheck(c, signal)
                }
            }
            if(backgroundCampaign!=null)NexusImprovementCampaign.checkTrainingWorker(c,intake,
                backgroundCampaign,checkNotNull(backgroundRequest),signal)
            NexusVisualLessonVault.preflightImport(c,intake,signal)
            NexusIntegratedExecutables.learning(c,intake.profile,intake.job,"running","Learning from approved originals")
            try {
                val result=NexusPhoneBudget.exclusive(c,signal){
                    advanceFull(c,intake,signal,backgroundCampaign,backgroundRequest,progress)
                }
                val complete=result.getBoolean("complete")
                val localCreator=intake is NexusLocalCreatorGenesis
                NexusIntegratedExecutables.learning(c,intake.profile,intake.job,
                    if(complete&&!localCreator)"learned" else "paused",
                    if(complete&&localCreator)"Full Creator checkpoint retained for independent local observation"
                    else if(complete)"Learned checkpoint retained" else "Paused at a signed checkpoint",result)
                NexusImprovementCampaign.checkpointProgress(c,intake.profile,result,signal)
                if(result.getBoolean("complete")&&backgroundCampaign==null&&intake !is NexusLocalCreatorGenesis)
                    NexusIntegratedLearning.completed(c,intake.profile,signal)
                result
            } catch(failure:Throwable) {
                val transient=NexusResidentBudget.refusal(failure)?.let{it!=NexusResidentBudget.Refusal.REVIEW&&
                    it!=NexusResidentBudget.Refusal.UNAVAILABLE}==true
                runCatching { NexusIntegratedExecutables.learning(c,intake.profile,intake.job,
                    if(signal.isCanceled||transient)"interrupted" else "failed","Learning stopped; last usable state preserved") }
                throw failure
            }
        }
        }
    }

    /** Commit in advance to the *bytes* of exactly one potential next
     * request. This does not open a draft, consume current experiment
     * options, seal a journal or invoke an optimizer. */
    internal fun projectCreator(c:Context,intake:NexusCreatorForeground,parent:JSONObject,
                                signal:CancellationSignal):String {
        val route=checkNotNull(NexusFullAcquisition.route("E09"))
        require(parent.getString("profile")=="E09"&&parent.getString("job")!=intake.job)
        val signed=Journal(c,parent.getString("job"),full=route,signal=signal).read(0)
        require(sha(signed.raw)==parent.getString("requestSha256"))
        val future=Journal(c,intake.job,full=route,signal=signal)
        require(future.head()==null&&future.staged(0)==null&&future.recovery()==null)
        NexusVisualLessonVault.preflightImport(c,intake,signal)
        val reviewed=intake.prepare(c,signal)
        NexusArchitectureEvolution.adapt(c,"E09",reviewed,signed.json(),null,signal)
        NexusFullAcquisition.admit(reviewed,route,intake.job,false,intake.binding)
        return sha(NexusFullAcquisition.manifest(reviewed,signal::throwIfCanceled))
    }

    /** Caller holds the learning and phone leases. No new background job
     * can enter runFull: this path stops at the enrolled, signed step zero.
     * Only the ordinary retained-intake worker may perform the first slice. */
    internal fun stageCreator(c:Context,intake:NexusCreatorForeground,voucher:JSONObject,signal:CancellationSignal) {
        val store=NexusIntegratedExecutables
        NexusImprovementCampaign.checkCreatorStart(c,intake,voucher,signal)
        NexusVisualLessonVault.preflightImport(c,intake,signal)
        store.learning(c,"E09",intake.job,"running","Reopening the approved next Creator lessons")
        try {
            val enrolled=advanceFull(c,intake,signal,null,null,{},voucher)
            require(enrolled.getString("requestSha256")==voucher.getString("request")&&enrolled.getInt("step")==0)
            store.learning(c,"E09",intake.job,"paused","Next Creator request signed. Waiting for the first charging slice.")
        } catch (failure:Throwable) {
            runCatching { store.learning(c,"E09",intake.job,"interrupted","Follow-up interrupted before learning") }
            throw failure
        }
    }

    private fun advanceFull(c: Context, intake: NexusForegroundIntake, signal: CancellationSignal,
                            backgroundCampaign:String?,backgroundRequest:String?,progress: (String) -> Unit,
                            creatorStart:JSONObject?=null): JSONObject {
        signal.throwIfCanceled()
        val route = requireNotNull(NexusFullAcquisition.route(intake.profile))
        check(fullAvailable(route.profile))
        val id = intake.job
        val binding = NexusGenesisInput.hash(intake.binding)
        val maximum=NexusCreatorSpans.range(intake.maximumStorageBytes)
        val creator=intake as? NexusCreatorForeground
        val resumed=creator?.resuming
        if(resumed!=null)require(checkNotNull(creator).purpose is NexusCreatorAdvance.Private &&
            backgroundCampaign==null && backgroundRequest==null && creatorStart==null)
        val base=c.noBackupFilesDir.canonicalFile
        fun authorize() {
            signal.throwIfCanceled()
            require(intake.profile == route.profile && intake.job == id && intake.binding == binding&&
                intake.maximumStorageBytes==maximum)
            if(backgroundCampaign!=null)NexusImprovementCampaign.checkTrainingWorker(c,intake,
                backgroundCampaign,checkNotNull(backgroundRequest),signal)
            if(creatorStart!=null){
                require(intake is NexusCreatorForeground&&backgroundCampaign==null&&backgroundRequest==null)
                NexusImprovementCampaign.checkCreatorStart(c,intake,creatorStart,signal)
            }
            intake.recheck(c, signal)
            signal.throwIfCanceled()
        }
        authorize()
        val parentCapacity=if(route.profile=="E09")creatorParentCapacityForReview(c,id,signal)else null
        val composite=route.profile=="E06"&&NexusIntegratedExecutables.operationalJournal(c,"E06")?.has("voiceAcousticSuccessor")==true
        if(resumed==null&&!composite)NexusCreatorSpans.review(c,route.profile,id,maximum,signal,parentCapacity)
        val drafts = NexusCreatorDrafts(c, id)
        return drafts.exclusive {
            val journal = Journal(c,id,full=route,signal=signal)
            if(resumed!=null) {
                val (live,source)=journal.creatorSelection(resumed.address)
                require(live==resumed && source==checkNotNull(creator).source())
                live.verifyRetained(base,id,maximum,signal)
                authorize()
            }
            val recovered=if(creatorStart==null)journal.recover(c,route.profile,maximum,signal)
                else journal.recovery().also{require(it==null)}
            if(resumed==null)NexusCreatorSpans.admit(base,id,maximum,signal,parentCapacity.takeIf{recovered==null})
            val signedRequest=journal.staged(0)
            if(creatorStart!=null)require((journal.head()?:0)==0&&journal.staged(journal.slice())==null&&
                (signedRequest==null||sha(signedRequest.raw)==creatorStart.getString("request")))
            if(backgroundCampaign!=null)require(journal.head()!=null&&signedRequest!=null&&
                sha(signedRequest.raw)==backgroundRequest){"A charging worker cannot open a new learning request."}
            val selection=signedRequest?.json()?.getJSONObject("authority")
            val reviewed=if(intake is NexusVisualForeground){
                val previous=signedRequest?:if(recovered!=null)null else NexusIntegratedExecutables.acquisition(c,route.profile)?.let{parent->
                    Journal(c,parent.getString("job"),full=route).read(0).also{
                        require(sha(it.raw)==parent.getString("requestSha256"))
                    }
                }
                val source=previous?.json()?.getJSONObject("proposal")?.getJSONObject("architecture")?.getJSONObject("source")
                    ?:recovered?.json()?.optJSONObject("proposal")?.optJSONObject("architecture")?.optJSONObject("source")
                intake.prepareVisual(c,signal,source)
            }else intake.prepare(c,signal)
            require(NexusCreatorSpans.approvedMaximum(reviewed)==maximum)
            signedRequest?.let{require(NexusCreatorSpans.maximum(it.json())==maximum)}
            if(route.profile=="E08"){
                val e08Source=reviewed.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
                if(e08Source.optJSONObject("recognitionProfile")?.optString("id")=="visual-regions-64-v2"){
                    if(signedRequest!=null)signedRequest.json().getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
                        .optJSONObject("visualInitialization")?.let{e08Source.put("visualInitialization",it)}
                    else if(recovered==null&&NexusIntegratedExecutables.acquisition(c,"E08")==null)
                        NexusE08VisualTraining.parentSelection(c)?.let{selected->
                            require(selected.tier==e08Source.optString("recognitionCapacityTier","historic")){
                                "The retained visual foundation belongs to a different source tier. Keep its exact paired recognition architecture."
                            }
                            e08Source.put("visualInitialization",selected.pin)
                            selected.growth?.let{roster->signal.throwIfCanceled();NexusNativeHost.initialize(c);NexusE08PairedGrowth.apply(reviewed,roster)}
                        }
                }
            }
            val corrective=(intake as? NexusLocalCreatorGenesis)?.correctiveFocus()
            val exactCourse=(intake as? NexusLocalCreatorGenesis)?.exactSourceCourse()
            require(corrective==null||exactCourse==null)
            val localGrowth=corrective?.takeIf{it.has("plan")}
            val auto=corrective?.takeUnless{it.has("plan")}?.getString("role")?:exactCourse?.getString("role")
            val expectedParent=corrective?:exactCourse
            val localParent=if(expectedParent!=null&&selection==null&&recovered==null){
                val predecessor=checkNotNull(NexusIntegratedExecutables.acquisition(c,route.profile))
                require(predecessor.getString("requestSha256")==expectedParent.getString("parentRequest")&&
                    (exactCourse==null||predecessor.getString("job")==exactCourse.getString("parentJob"))&&
                    NexusIntegratedExecutables.focus(c,route.profile)==null&&NexusIntegratedExecutables.expansion(c,route.profile)==null){
                    "The automatic Creator course must retain its exact previously tested predecessor."
                }
                creatorRequest(c,predecessor.getString("job"),predecessor.getString("requestSha256"),signal).also{parent->
                    if(exactCourse!=null)require(NexusCreatorLearningPriority.independent(parent,route.roles,"native-construction"))
                }
            }else null
            val architectureParent=localParent?:if(signedRequest==null&&recovered==null&&NexusIntegratedExecutables.operationalJournal(c,route.profile)!=null)
                architectureSource(c,route.profile)else null
            NexusArchitectureEvolution.adapt(c,route.profile,reviewed,signedRequest?.json(),architectureParent,signal,localGrowth)
            if(route.profile=="E09")bindTextFoundation(c,reviewed,signedRequest?.json(),architectureParent==null&&recovered==null&&
                creatorStart==null&&NexusIntegratedExecutables.acquisition(c,"E09")==null&&!NexusIntegratedExecutables.hasRetainedState(c,"E09"),signal)
            if(route.profile=="E08"&&signedRequest==null&&recovered==null&&architectureParent!=null&&localGrowth==null&&NexusIntegratedExecutables.expansion(c,"E08")==null){
                val architecture=reviewed.getJSONObject("proposal").getJSONObject("architecture")
                if(architecture.getJSONObject("source").getJSONObject("recognitionProfile").getString("id")=="visual-regions-64-v2")
                    NexusE08PairedGrowth.choose(architecture,NexusResidentBudget.unclaimed(c),maximum)?.let{roster->
                        signal.throwIfCanceled();NexusNativeHost.initialize(c);NexusE08PairedGrowth.apply(reviewed,roster)
                    }
            }
            recovered?.let{NexusLearningRecovery.restoreArchitecture(reviewed,it.json())}
            if(route.profile=="E06"&&intake is NexusVoiceForeground&&recovered==null)
                NexusVoiceSupervisedCorrection.bind(c,reviewed,signedRequest?.json(),architectureParent,signal)
            if(localGrowth!=null)require(reviewed.getJSONObject("authority").optString("adapterFocus")=="new-components-only/1")
            val focus=if(selection==null)NexusIntegratedExecutables.focus(c,route.profile)?:auto
                else selection.optString("refinementFocus").takeIf{it.isNotBlank()}
            if(exactCourse!=null)require(focus=="native-construction"&&!reviewed.getJSONObject("authority").has("adapterFocus")){
                "Exact source course cannot update an unrelated role."
            }
            if(focus!=null){
                require(NexusIntegratedExecutables.acquisition(c,route.profile)!=null){"Component refinement needs an authenticated acquisition journal"}
                reviewed.getJSONObject("authority").put("refinementFocus",focus)
            }
            val storedSelection=signedRequest?.json()
            val personal=creator?.personal
            val campaign=if(personal!=null){
                require(creatorStart==null && backgroundCampaign==null)
                NexusImprovementCampaign.admitPersonalCreator(c,personal,reviewed,signal,
                    checkNotNull(checkNotNull(creator).purpose as? NexusCreatorAdvance.Private))
                null
            }else NexusImprovementCampaign.claim(c,reviewed,storedSelection,signal,creatorStart,creator,backgroundCampaign,
                intake as? NexusLocalCreatorGenesis)
            if(creatorStart==null){
                NexusLearningExperiment.bind(reviewed,storedSelection,campaign)
                if(route.profile=="E08")NexusE08CapacityTiers.bindWork(reviewed,storedSelection!=null||recovered!=null||campaign!=null)
            }else require(campaign!=null&&campaign.length()==0&&focus==null)
            NexusFullAcquisition.admit(reviewed, route, id, false, binding)
            progress(NexusPhoneBudget.estimate(reviewed))
            val expected = NexusFullAcquisition.manifest(reviewed,signal::throwIfCanceled)
            if(creatorStart!=null)require(sha(expected)==creatorStart.getString("request"))
            authorize()
            NexusVisualLessonVault.enrollImport(c,intake,signal)
            NexusNativeHost.initialize(c)
            drafts.open(binding)
            if (journal.head() == null) {
                val staged = journal.staged(0)
                if (staged != null) {
                    require(expected.contentEquals(staged.raw))
                    NexusCreatorSpans(journal.spans, create = false).recheck(staged.json(),signal::throwIfCanceled)
                    authorize()
                    journal.commit(0, staged)
                } else {
                    val stored = NexusCreatorSpans(journal.spans).stage(reviewed, signal::throwIfCanceled)
                    val raw = NexusSymbolicRequest.encode(stored)
                    require(expected.contentEquals(raw))
                    NexusFullAcquisition.admit(stored, route, id, true, binding)
                    authorize()
                    enroll()
                    journal.commit(0, sign(raw))
                }
            }
            refinement(c,journal,route.profile,signal){parent->
            val head = fullHead(journal, route, id, signal, expected)
            val terminal=NexusFullAcquisition.terminal(head.request,route)
            NexusVoiceSupervisedCorrection.marker(head.request)?.let{marker->require(parent!=null&&parent.requestSha==marker.getString("parentRequest")&&parent.checkpointSha==marker.getString("parentCheckpoint"))}
            val acousticParent=head.request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source").optJSONObject("acousticInitialization")
            require(acousticParent==null||(route.profile=="E06"&&parent==null))
            val textParent=head.request.getJSONObject("authority").optJSONObject("textFoundationTransfer")
            require(textParent==null||(route.profile=="E09"&&parent==null&&acousticParent==null))
            val visualParent=head.request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source").optJSONObject("visualInitialization")
            require(visualParent==null||(route.profile=="E08"&&parent==null))
            if(intake is NexusVisualForeground)journal.visualScope(binding,intake.approvalScope)
            val signer = journal.publicKey()
            val signerSha = sha(signer.encoded)
            val requestSha = sha(head.approved.raw)
            val deadline = android.os.SystemClock.elapsedRealtime() + 180000L
            var previous = head.previous
            var step = head.step
            val window=if(campaign==null)null else NexusImprovementCampaign.authorize(c,head.request,requestSha,
                parent?.checkpointSha,journal.frozenComparison(),signal)
            if (intake is NexusCreatorForeground && intake.rememberSelection && window == null &&
                backgroundCampaign == null && creatorStart == null) {
                authorize()
                journal.rememberCreator(c, intake, requestSha)
            }
            if(backgroundCampaign!=null)require(window!=null&&requestSha==backgroundRequest&&head.step<terminal)
            else if(window!=null){
                authorize()
                NexusImprovementCampaign.retainTrainingSource(c,intake,requestSha,signal)
            }
            if(creatorStart!=null){
                require(window!=null&&step==0&&requestSha==creatorStart.getString("request"))
                return@refinement JSONObject().put("requestSha256",requestSha).put("step",0)
            }
            val slice=NexusFullAcquisition.cadence(head.request,route)
            val until=if(backgroundCampaign==null)terminal else minOf(terminal,step+slice)
            while (step < until && (if(window==null)android.os.SystemClock.elapsedRealtime()<deadline else System.currentTimeMillis() in window)) {
                val next = step + slice
                authorize()
                val pending = journal.staged(next)
                progress(if(resumed!=null && pending!=null) "Confirming saved Creator checkpoint · step $next of ${terminal}"
                    else if (slice == 1) "Learning on this phone · step $next of ${terminal}"
                    else "Learning on this phone · steps ${step + 1}–$next of ${terminal}")
                val deviceStart=if(pending==null)NexusTrainingTelemetry.sample(c)else null
                val bytes = storedSlice(pending?.raw,
                    {resumed?.let{it.verifyRetained(base,id,maximum,signal);authorize()}},
                    {val credit=parentCapacity?.takeIf{parent!=null&&parent.job==it.job&&parent.checkpointSha==it.checkpoint};NexusPhoneBudget.beforeSlice(c,signal,id,maximum,credit);if(resumed!=null)authorize()},
                    {if(textParent!=null)advanceTextFoundation(c,head.request,journal,head.approved,previous,signal)
                     else if(visualParent!=null)advanceVisualParent(c,head.request,journal,head.approved,previous,signal,full=true)
                     else if(acousticParent!=null)advanceAcousticParent(c,head.request,journal,head.approved,previous,signal,fullVoice=true)
                     else advanceStored(journal,head.approved,previous,parent)})
                signal.throwIfCanceled()
                val decoded=NexusJournalWire.decode(bytes, RESULT)
                NexusFullAcquisition.checkpoint(route, head.request, decoded,
                    next, requestSha, signerSha, previous?.let { sha(it.raw) },head.matrices)
                authorize()
                val signed = pending ?: sign(bytes)
                NexusLearningExperiment.record(head.request,next,decoded)
                verifyStored(journal, head.approved, signed)
                authorize()
                journal.commit(next, signed)
                if(deviceStart!=null)runCatching{NexusTrainingTelemetry.retain(c,route.profile,id,next.toLong(),
                    NexusTrainingTelemetry.privateCost(NexusTrainingTelemetry.interval(deviceStart,NexusTrainingTelemetry.sample(c),(next-step).toLong()),decoded,head.request))}
                previous = signed
                step = next
                // Return the native-verified recovery boundary before
                // asking the phone for space to run any new optimization.
                if(resumed!=null && pending!=null)break
            }
            authorize()
            val checked = fullHead(journal, route, id, signal, expected)
            require(checked.step == step && checkNotNull(checked.previous).raw.contentEquals(checkNotNull(previous).raw))
            authorize()
            fullReceipt(journal,checked,route,id,parent?.checkpointSha?:acousticParent?.getString("checkpointSha256")?:visualParent?.getString("checkpointSha256"),(intake as? NexusVisualForeground)?.approvalScope)
            }
        }
    }

    private fun fullReceipt(journal:Journal,checked:WritingHead,route:NexusFullAcquisition.Route,
                            id:String,parentSha:String?,scope:String?):JSONObject{
        val step=checked.step
        val previous=checked.previous
        val requestSha=sha(checked.approved.raw)
        val binding=checked.request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source").getString("approvalBinding")
        val maximum=NexusCreatorSpans.maximum(checked.request)
        val terminal=NexusFullAcquisition.terminal(checked.request,route)
        val focus=checked.request.getJSONObject("authority").optString("refinementFocus").takeIf{it.isNotBlank()}
        return JSONObject().put("job",id).put("profile",route.profile).put("approvalBinding",binding)
                .put("maximumStorageBytes",maximum)
                .put("step",step).put("steps",terminal).put("complete",step == terminal)
                .put("requestSha256",requestSha).put("checkpointSha256",sha(checkNotNull(previous).raw))
                .put("packageCreated",false).put("qualityVerified",false).put("accepted",false)
                .put("cumulative",parentSha!=null)
                .apply{
                    if(focus!=null)put("refinementFocus",focus)
                    if(route.profile=="E06")NexusVoiceSupervisedCorrection.marker(checked.request)?.let{put(NexusVoiceSupervisedCorrection.FIELD,p.copy(it))}
                    journal.voiceTopologyTransition()?.let{put("voiceTopologyTransition",it)}
                    checked.previous?.json()?.optJSONObject("recoveryBase")?.let{NexusLearningRecovery.annotate(this,it)}
                    checked.previous?.json()?.optJSONObject("refinementBase")?.optJSONObject("capacityMigration")?.takeIf{it.optString("schema")=="asterion.text-foundation-transfer/1"}?.let{put("foundationInitialization",it)}
                    checked.previous?.json()?.optJSONObject("refinementBase")?.optString("optimizerRestart")?.takeIf{it.isNotBlank()}?.let{put("optimizerRestart",it)}
                    checked.previous?.json()?.optJSONObject("refinementBase")?.optJSONObject("capacityMigration")?.let{put("capacityMigration",it)}
                    if(scope!=null)put("visualScope",scope)
                    put("comparison",journal.frozenComparison())
                    checked.matrices.summary()?.let{put("matrixDeviceSummary",it)}
                    put("optimizerExperiments",journal.experiments(checked.request,step))
                    put("responseSummary",journal.responseSummary(checked.previous,step))
                    journal.deviceTelemetry(route.profile)?.let{put("hostDeviceObservations",it)}
                    checked.previous?.json()?.optJSONObject("specialistCapacity")?.let{put("specialistCapacity",it)}
                    checked.previous?.json()?.optJSONObject("dispatch")?.let{put("lastNativeDispatch",it)}
                    if(parentSha!=null)put("parentCheckpoint",parentSha)
                }
    }

    /** Only an already reverified audio selection can ask for its witnessed
     * progress. No fresh enrollment, repair, slice or release happens here. */
    internal fun reviewedAudioStep(c:Context,saved:NexusAudioStudySelection.Saved,signal:CancellationSignal):Int {
        val route=requireNotNull(NexusFullAcquisition.route(saved.profile))
        require(saved.profile in setOf("E05","E06")&&route.steps==STEPS&&route.slice==SLICE)
        check(fullAvailable(saved.profile))
        return NexusIntegratedExecutables.learningLease(c,saved.profile) {
            val keys by lazy { store() }
            val id=saved.job
            if(!libraryJournalPresent(c.noBackupFilesDir.canonicalFile,id,signal::throwIfCanceled){
                    keys.containsAlias(KEY+"."+id+"."+it)
                })return@learningLease 0
            NexusCreatorDrafts(c,id).exclusive{
                val journal=Journal(c,id,full=route,signal=signal)
                fun exact(request:JSONObject){
                    NexusFullAcquisition.admit(request,route,id,true,saved.binding)
                    require(NexusCreatorSpans.maximum(request)==saved.maximum){"The saved audio storage approval changed."}
                }
                val step=journal.head()
                if(step==null){
                    journal.staged(0)?.let{staged->
                        val request=staged.json()
                        exact(request)
                        NexusCreatorSpans(journal.spans,create=false).recheck(request,signal::throwIfCanceled)
                    }
                    return@exclusive 0
                }
                exact(journal.read(0).json())
                if(step>0)NexusNativeHost.initialize(c)
                val head=fullHead(journal,route,id,signal)
                require(head.step==step)
                signal.throwIfCanceled()
                head.step
            }
        }
    }

    internal fun reviewedAudioTerminal(c:Context,saved:NexusAudioStudySelection.Saved,signal:CancellationSignal):Int{
        val route=checkNotNull(NexusFullAcquisition.route(saved.profile));if(saved.profile!="E06")return route.steps
        return NexusCreatorDrafts(c,saved.job).exclusive{
            val journal=Journal(c,saved.job,full=route,signal=signal)
            val request=journal.staged(0)?.json()?:return@exclusive route.steps
            NexusFullAcquisition.admit(request,route,saved.job,true,saved.binding)
            NexusFullAcquisition.terminal(request,route)
        }
    }
    internal fun campaignReceipt(c:Context,profile:String,id:String,parent:String,signal:CancellationSignal):JSONObject?{
        if(profile=="E07")return campaignWritingReceipt(c,id,parent,signal)
        val route=requireNotNull(NexusFullAcquisition.route(profile))
        return NexusCreatorDrafts(c,id).exclusive{
            val journal=Journal(c,id,full=route,signal=signal)
            val terminal=if(profile=="E06")journal.staged(0)?.json()?.let{NexusFullAcquisition.terminal(it,route)}?:return@exclusive null else route.steps
            if(journal.head()!=terminal)return@exclusive null
            NexusNativeHost.initialize(c)
            val checked=fullHead(journal,route,id,signal)
            require(checked.step==terminal&&checked.previous!=null)
            journal.requireBinding(profile,parent,journal.frozenComparison(),independent=true)
            val scope=if(profile in setOf("E01","E02")){
                val source=checked.request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
                journal.visualScope(source.getString("approvalBinding"))?:return@exclusive null
            }else null
            fullReceipt(journal,checked,route,id,parent,scope)
        }
    }

    /** Re-check the independent admission, not merely a job label. Even if
     * the application acquires a newer compiler, an existing job continues
     * with its original exact signed topology, samples, budget and clock. */
    internal fun sameSelection(approved: JSONObject, incoming: JSONObject): Boolean {
        fun source(q: JSONObject) = q.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
        val original = p.copy(approved.getJSONObject("authority"))
            .put("maximumStorageBytes",NexusCreatorSpans.approvedMaximum(approved))
        val current = p.copy(incoming.getJSONObject("authority"))
            .put("maximumStorageBytes",NexusCreatorSpans.approvedMaximum(incoming))
        return approved.getString("job") == incoming.getString("job") &&
            approved.getString("profile") == incoming.getString("profile") &&
            source(approved).getString("approvalBinding") == source(incoming).getString("approvalBinding") &&
            source(approved).getString("task") == source(incoming).getString("task") &&
            p.same(original, current)
    }

    fun inspect(c: Context, id: String): JSONObject? {
        val journal = Journal(c, id)
        val step = journal.head() ?: return null
        // A killed process may leave one fsynced and authenticated result
        // ahead of its enrollment witness. Inspect it without committing.
        // Never allow inference until an explicit resume reopens and enrolls it.
        val pending = step < STEPS && journal.staged(step + SLICE) != null
        val inspectStep = if (pending) step + SLICE else step
        return open(journal, inspectStep, id, inspectOnly = true).summary?.apply {
            put("staged", pending)
            if (pending) put("continuationSupported", false).put("inductionSupported", false)
        }
    }

    /** Operator induction is separately consented. The selected source is
     * a prior signed construction, never E09 itself or an external package.
     * Always take the parent lock first. Distinct leaf IDs cannot recurse. */
    fun induction(c: Context, id: String, profile: String, approvalBinding: String, digest: String,
                  signal: CancellationSignal, progress: ((String) -> Unit)?): JSONObject? {
        signal.throwIfCanceled()
        require(continuationAvailable() && p.uuid.matches(id) && profile in (1..8).map { "E0" + it } &&
            p.sha.matches(approvalBinding) && p.sha.matches(digest))
        val journal = Journal(c,id,signal=signal)
        require(journal.head() == STEPS)
        val head = open(journal,STEPS,id)
        val current = checkNotNull(head.summary)
        val result = checkNotNull(head.previous)
        require(current.getBoolean("inductionSupported") && current.getString("profile") == profile &&
            current.getString("approvalBinding") == approvalBinding && current.getString("digest") == digest)
        val parent = NexusCreatorOperator.Source(id,profile,approvalBinding,digest,sha(head.request.raw))
        val child = parent.child
        if (progress == null && absent(c,child)) return null
        return NexusCreatorDrafts(c,child).exclusive {
            fun recheck() {
                signal.throwIfCanceled()
                require(journal.head() == STEPS && sha(journal.read(STEPS).raw) == digest &&
                    sha(journal.read(0).raw) == parent.requestSha)
            }
            recheck()
            val enrollment = Journal(c,child)
            enrollment.staged(0)?.let { require(NexusCreatorOperator.matches(parent,it.json())) }
            if (progress != null) {
                val prior = inspect(c,child)
                require(prior == null || (!prior.getBoolean("historical") &&
                    prior.getString("approvalBinding") == parent.approval && prior.getString("profile") == "E09"))
                if (prior == null || !prior.getBoolean("complete") || prior.getBoolean("staged")) {
                    progress("Reading the selected construction and optimizer trace")
                    val request = NexusCreatorOperator.author(parent,head.request.raw,result.raw,
                        journal.spans,signal::throwIfCanceled)
                    recheck()
                    run(c,request,signal,::recheck,progress)
                }
            }
            val receipt = inspect(c,child) ?: return@exclusive null
            val signed = enrollment.read(0)
            require(NexusCreatorOperator.matches(parent,signed.json()) && sha(signed.raw) == receipt.getString("requestSha256") &&
                receipt.getString("approvalBinding") == parent.approval && receipt.getString("profile") == "E09" &&
                receipt.getInt("originalCount") == 1 && receipt.getJSONArray("originalDigests").getString(0) == digest)
            recheck()
            receipt.put("job",child).put("component",NexusCreatorOperator.COMPONENT)
                .put("parentJob",id).put("parentProfile",profile).put("parentDigest",digest)
                .put("parentApprovalBinding",approvalBinding)
        }
    }

    /** Relock in dependency order, never upgrading an inspection to a fit.
     * Each source is a current, witnessed signed result of its own objective.
     * No K06/D23, independent admission or first-edition authority follows. */
    fun construction(c: Context, link: NexusCreatorConstruction.Source, action: NexusCreatorConstruction.Action,
                     expected: NexusCreatorConstruction.Receipt?, signal: CancellationSignal, progress: (String) -> Unit):
        NexusCreatorConstruction.Snapshot {
        signal.throwIfCanceled()
        require(continuationAvailable())
        val parent = link.parent
        val base = Journal(c,parent.job)
        val original = open(base,STEPS,parent.job)
        val row = checkNotNull(original.summary)
        require(base.head() == STEPS && row.getBoolean("inductionSupported") &&
            row.getString("profile") == parent.profile && row.getString("approvalBinding") == parent.binding &&
            row.getString("digest") == parent.digest && row.getString("requestSha256") == parent.requestSha)
        return NexusCreatorDrafts(c,parent.child).exclusive {
            val child = Journal(c,parent.child)
            require(child.head() == STEPS)
            val operator = open(child,STEPS,parent.child)
            val weights = checkNotNull(operator.previous)
            require(sha(operator.request.raw) == link.operatorRequest && sha(weights.raw) == link.operatorDigest)
            fun recheck() {
                signal.throwIfCanceled()
                for ((journal,pins) in listOf(base to (parent.requestSha to parent.digest),
                    child to (link.operatorRequest to link.operatorDigest))) {
                    require(journal.head() == STEPS && sha(journal.read(0).raw) == pins.first &&
                        sha(journal.read(STEPS).raw) == pins.second)
                }
            }
            recheck()
            val corpus = NexusCreatorConstruction.derive(link,operator.request.raw,weights.raw,child.spans,
                sha(child.publicKey().encoded),sha(child.read(STEPS-SLICE).raw),signal::throwIfCanceled)
            val id = link.job
            val learn = action == NexusCreatorConstruction.Action.LEARN
            if (!learn && absent(c,id)) {
                require(action == NexusCreatorConstruction.Action.READ && expected == null)
                return@exclusive NexusCreatorConstruction.Snapshot(null)
            }
            NexusCreatorDrafts(c,id).exclusive {
                val trial = Journal(c,id)
                fun latest(): NexusCreatorConstruction.Receipt? {
                    recheck()
                    trial.staged(0)?.let { require(NexusCreatorConstruction.matches(corpus,it.json())) }
                    val state = inspect(c,id) ?: return null
                    require(sha(trial.read(0).raw) == state.getString("requestSha256"))
                    return NexusCreatorConstruction.receipt(link,corpus,state)
                }
                val current = latest()
                if (action == NexusCreatorConstruction.Action.READ) {
                    require(expected == null)
                    NexusCreatorConstruction.Snapshot(current)
                } else {
                    require(expected == current) { "Construction changed; inspect it again" }
                    if (learn) {
                        require(current?.resumable != false)
                        run(c,corpus.request,signal,::recheck,progress)
                        NexusCreatorConstruction.Snapshot(checkNotNull(latest()))
                    } else {
                        require(action == NexusCreatorConstruction.Action.COMPARE && current?.complete == true)
                        val result = sequence(c,id,"E09",link.approval,current.digest,corpus.prefix,signal,corpus)
                        recheck()
                        NexusCreatorConstruction.Snapshot(current,
                            NexusCreatorConstruction.compare(corpus,result.getString("generated")))
                    }
                }
            }
        }
    }

    private fun absent(c: Context, id: String): Boolean {
        require(p.uuid.matches(id))
        if (File(c.noBackupFilesDir,"nexus-creator-components/" + id).isDirectory) return false
        // A missing disk snapshot must not turn a committed study into an
        // apparently fresh enrollment or create files on inspection.
        val keys = store()
        require((0..STEPS step SLICE).none { keys.containsAlias(KEY + "." + id + "." + it) }) {
            "The selected checkpoint is missing from this device"
        }
        return true
    }

    /** Caller holds the exact journal lock. Re-open the immutable, committed
     * request and its whole signed predecessor chain, not a cursor from UI. */
    fun continueSequence(c: Context, id: String, profile: String, binding: String, digest: String,
                         prompt: String, signal: CancellationSignal): JSONObject =
        sequence(c,id,profile,binding,digest,prompt,signal,null)

    private fun sequence(c: Context, id: String, profile: String, binding: String, digest: String,
                         prompt: String, signal: CancellationSignal, corpus: NexusCreatorConstruction.Corpus?): JSONObject {
        signal.throwIfCanceled()
        val journal = Journal(c,id,signal=signal)
        require(journal.head() == STEPS && continuationAvailable())
        val head = open(journal, STEPS, id)
        val enrollment = head.request.json()
        // The general prompt route must not bypass the two source locks.
        if (corpus == null) require(enrollment.getJSONObject("proposal").getJSONObject("architecture")
            .getJSONObject("source").getString("preparation") == "nexus-direct-originals/1")
        else require(prompt == corpus.prefix && NexusCreatorConstruction.matches(corpus,enrollment))
        val latest = checkNotNull(head.previous)
        val summary = checkNotNull(head.summary)
        require(summary.getBoolean("continuationSupported") && summary.getString("profile") == profile &&
            summary.getString("approvalBinding") == binding && summary.getString("digest") == digest)
        signal.throwIfCanceled()
        val bytes = NexusCreatorSequence.invoke(head.request.raw, head.request.proof, latest.raw, latest.proof,
            journal.publicKey(), journal.spans, prompt)
        signal.throwIfCanceled()
        require(journal.head() == STEPS && sha(journal.read(STEPS).raw) == digest)
        return NexusCreatorSequence.check(bytes, id, profile, binding, digest, summary.getString("requestSha256"), prompt)
    }

    /** The scheduler/draft lock directory is disposable. Only the exact
     * numerical journal and its existing device witnesses can describe
     * whether this approval has ever enrolled. This never enrolls a key. */
    internal fun libraryJournalPresent(base:File,id:String,checkActive:()->Unit,
                                       witnessed:(Int)->Boolean):Boolean {
        require(p.uuid.matches(id) && base.canonicalFile == base)
        val root=File(base,"nexus-creator-components")
        val dir=File(root,id)
        require(root.canonicalFile==root && dir.canonicalFile==dir)
        checkActive()
        val path=dir.toPath()
        val noFollow=java.nio.file.LinkOption.NOFOLLOW_LINKS
        if(java.nio.file.Files.isDirectory(path,noFollow))return true
        check(java.nio.file.Files.notExists(path,noFollow)){"The exact Library learning journal is unavailable"}
        for(step in 0..STEPS step SLICE){
            checkActive()
            check(!witnessed(step)){"The selected Library checkpoint is missing from this device"}
        }
        checkActive()
        return false
    }

    internal fun libraryComponentPresent(c:Context,id:String,signal:CancellationSignal):Boolean {
        val existingKeys by lazy { store() }
        return libraryJournalPresent(c.noBackupFilesDir.canonicalFile,id,signal::throwIfCanceled){
            existingKeys.containsAlias(KEY+"."+id+"."+it)
        }
    }

    /** Step zero is preparation, not a learned checkpoint; its request is
     * reusable only after the actual Keystore witness. A later cursor also
     * needs the exact committed numerical checkpoint at that step. */
    internal data class LibraryCursor(val job:String,val step:Int,val request:String,val checkpoint:String?) {
        fun requireResume(id:String,liveStep:Int?,liveRequest:String,liveCheckpoint:String?) {
            require(step in 0 until STEPS && step%SLICE==0 && p.uuid.matches(job) &&
                p.sha.matches(request) && id==job && liveStep==step && liveRequest==request &&
                (if(step==0)checkpoint==null && liveCheckpoint==null
                    else checkpoint!=null && p.sha.matches(checkpoint) && liveCheckpoint==checkpoint)) {
                "The saved Library cursor changed. Reopen this exact study."
            }
        }
    }

    internal data class LibraryReadback(val cursor:LibraryCursor,val progress:JSONObject?)

    /** Committed heads only; staged output and bare initial weights never count.
     * Caller holds this exact draft’s lock. Reading cannot enroll or train. */
    internal fun committedLibraryComponent(c: Context, id: String, signal: CancellationSignal,
                                           checkEnrollment:(JSONObject)->Unit): LibraryReadback? {
        check(availableLibraryComponent())
        if (!libraryComponentPresent(c,id,signal)) return null
        val journal = Journal(c, id, signal = signal)
        val step = journal.head()
        if (step == null) {
            // A crash before witness zero may leave a signed request. Its
            // exact private spans still have to be readable; never repair or
            // reinterpret this as a fresh scope while displaying status.
            journal.staged(0)?.let{staged->
                val request=staged.json()
                checkEnrollment(request)
                NexusCreatorSpans(journal.spans,create=false).recheck(request,signal::throwIfCanceled)
            }
            return null
        }
        if (step > 0) NexusNativeHost.initialize(c)
        val checked = open(journal, step, id)
        checkEnrollment(checked.request.json())
        signal.throwIfCanceled()
        val cursor=LibraryCursor(id,step,sha(checked.request.raw),checked.previous?.let{sha(it.raw)})
        return LibraryReadback(cursor,if(step==0)null else checkNotNull(checked.summary))
    }

    /** Independently observe a completed private component on a signed,
     * disjoint evaluation bank. The optimizer never sees these samples. */
    internal fun evaluateLaboratory(c:Context,id:String,holdout:JSONObject,signal:CancellationSignal):JSONObject{
        val journal=Journal(c,id,signal=signal);require(journal.head()==STEPS)
        val head=open(journal,STEPS,id);val last=checkNotNull(head.previous)
        val raw=NexusSymbolicRequest.value(holdout)
        val signed=sign(raw);signal.throwIfCanceled()
        val reply=org.asterion.runtime.InitialAcquisition.evaluateLaboratory(head.request.raw,head.request.proof,last.raw,last.proof,
            journal.publicKey(),journal.spans,NexusCreatorSpans.maximum(head.request.json()),signed.raw,signed.proof)
        signal.throwIfCanceled()
        return JSONObject(reply.toString(Charsets.UTF_8)).also{
            require(it.getString("schema")=="asterion.local-laboratory-comparison/1"&&it.getString("requestSha256")==sha(head.request.raw)&&
                it.getString("checkpointSha256")==sha(last.raw)&&it.getString("holdoutSha256")==sha(raw)&&
                !it.getBoolean("heldoutConsumedByOptimizer")&&!it.getBoolean("canonicalWrite"))
        }
    }

    /** Partial semantics can observe the actual signed raw pyramid without
     * manufacturing a full production E08 edition. No update to its weights,
     * training journal, signature approval or canonical filing occurs. */
    /** Sizing-only estimate: immutable fit page custody is separately
     * verified under the exact raw job lock when the pages are written. */
    internal fun rawSemanticPageRoom(c:Context,parent:JSONObject,signal:CancellationSignal):Long{
        val id=parent.getString("job")
        return NexusCreatorDrafts(c,id).exclusive{
            val journal=Journal(c,id,signal=signal)
            val request=journal.read(0)
            val last=journal.read(STEPS)
            require(sha(request.raw)==parent.getString("requestSha256")&&sha(last.raw)==parent.getString("checkpointSha256"))
            var occupied=0L
            val disposable=Regex("e08-raw-fit-[a-f0-9]{64}\\.json")
            java.nio.file.Files.newDirectoryStream(journal.spans.toPath()).use{entries->
                for(entry in entries){
                    signal.throwIfCanceled()
                    require(java.nio.file.Files.isRegularFile(entry,java.nio.file.LinkOption.NOFOLLOW_LINKS))
                    if(!disposable.matches(entry.fileName.toString()))occupied=Math.addExact(occupied,java.nio.file.Files.size(entry))
                }
            }
            minOf((NexusCreatorSpans.maximum(request.json())-occupied).coerceAtLeast(0L),NexusPhoneBudget.spendable(journal.spans))
        }
    }

    internal fun rawRecognitionApertures(c:Context,parent:JSONObject,observation:JSONObject,signal:CancellationSignal,
                                        pages:List<JSONObject>?=null,originalFile:File?=null,preparePage:((JSONObject)->JSONObject)?=null):JSONObject{
        val id=parent.getString("job")
        NexusNativeHost.initialize(c)
        return NexusCreatorDrafts(c,id).exclusive{
            val actual=visualTerminal(c,id,signal)
            require(actual.getString("requestSha256")==parent.getString("requestSha256")&&
                actual.getString("checkpointSha256")==parent.getString("checkpointSha256"))
            val journal=Journal(c,id,signal=signal);val request=journal.read(0);val last=journal.read(STEPS)
            val semanticPaged=observation.optString("schema")=="asterion.e08-raw-ordinary-semantic-paged-fit/1"
            val paged=semanticPaged||observation.optString("schema") in setOf("asterion.e08-raw-aperture-paged-fit/1","asterion.e08-raw-unlabeled-paged-study/1","asterion.e08-grounded-open-concept-fit/1")
            require(observation.optString("schema") in setOf("asterion.e08-raw-aperture-fit/1","asterion.e08-raw-aperture-query/1","asterion.e08-raw-aperture-local-review/1","asterion.e08-raw-unlabeled-paged-study/1",
                "asterion.e08-raw-aperture-extract/1","asterion.e08-raw-aperture-paged-fit/1","asterion.e08-grounded-open-concept-fit/1",
                "asterion.e08-raw-ordinary-project/1","asterion.e08-raw-ordinary-fit/1","asterion.e08-raw-ordinary-observe/1",
                "asterion.e08-raw-ordinary-semantic-fit/1","asterion.e08-raw-ordinary-semantic-paged-fit/1","asterion.e08-raw-ordinary-semantic-observe/1")&&
                observation.get("canonicalWrite")==false&&paged==(pages!=null&&preparePage!=null))
            val maximum=NexusCreatorSpans.maximum(request.json())
            val payload=p.copy(observation).put("rawRequestSha256",actual.getString("requestSha256"))
                .put("rawCheckpointSha256",actual.getString("checkpointSha256"))
            val prefix="e08-raw-fit-"
            val pageName=Regex("e08-raw-fit-[a-f0-9]{64}\\.json")
            val staged=mutableListOf<File>()
            try{
                if(originalFile!=null){
                    require(!paged&&observation.optString("schema") in setOf("asterion.e08-raw-aperture-extract/1",
                        "asterion.e08-raw-aperture-query/1","asterion.e08-raw-aperture-local-review/1"))
                    val originals=payload.getJSONArray("originals")
                    require(originals.length()==1)
                    val original=originals.getJSONObject(0)
                    val digest=original.getString("source")
                    require(digest.matches(Regex("[a-f0-9]{64}"))&&!original.has("recognition")&&!original.has("cachedField"))
                    val bytes=originalFile.length()
                    require(originalFile.canonicalFile==originalFile.absoluteFile&&originalFile.isFile&&bytes>0)
                    val namePattern=Regex("e08-raw-original-[a-f0-9]{64}\\.bin")
                    var occupied=0L
                    java.nio.file.Files.newDirectoryStream(journal.spans.toPath()).use{entries->
                        for(entry in entries){
                            signal.throwIfCanceled()
                            require(java.nio.file.Files.isRegularFile(entry,java.nio.file.LinkOption.NOFOLLOW_LINKS))
                            if(namePattern.matches(entry.fileName.toString()))java.nio.file.Files.delete(entry)
                            else occupied=Math.addExact(occupied,java.nio.file.Files.size(entry))
                        }
                    }
                    require(bytes<=maximum-occupied&&bytes<=NexusPhoneBudget.spendable(journal.spans)){
                        "Exact original requires more admitted private raw job storage."}
                    val target=File(journal.spans,"e08-raw-original-$digest.bin")
                    require(target.canonicalFile==target.absoluteFile&&!target.exists())
                    staged.add(target)
                    val hash=java.security.MessageDigest.getInstance("SHA-256")
                    originalFile.inputStream().use{input->
                        java.nio.channels.FileChannel.open(target.toPath(),java.nio.file.StandardOpenOption.CREATE_NEW,
                            java.nio.file.StandardOpenOption.WRITE).use{channel->
                            val buffer=ByteArray(65536);var count=0L
                            while(true){
                                signal.throwIfCanceled();val n=input.read(buffer);if(n<0)break
                                count=Math.addExact(count,n.toLong());require(count<=bytes);hash.update(buffer,0,n)
                                val data=java.nio.ByteBuffer.wrap(buffer,0,n)
                                while(data.hasRemaining()){signal.throwIfCanceled();channel.write(data)}
                            }
                            require(count==bytes&&p.hex(hash.digest())==digest)
                            channel.force(true)
                        }
                    }
                    original.put("originalFileBytes",bytes)
                }
                if(paged){
                    // The same exact job lock encloses staging, signed
                    // manifest admission, the native read, and cleanup.
                    // Only disposable private fit pages from a previously
                    // interrupted fit can be reclaimed, never model spans.
                    var occupied=0L
                    java.nio.file.Files.newDirectoryStream(journal.spans.toPath()).use{entries->
                        for(entry in entries){
                            signal.throwIfCanceled()
                            require(java.nio.file.Files.isRegularFile(entry,java.nio.file.LinkOption.NOFOLLOW_LINKS))
                            val name=entry.fileName.toString()
                            if(pageName.matches(name))java.nio.file.Files.delete(entry)
                            else occupied=Math.addExact(occupied,java.nio.file.Files.size(entry))
                        }
                    }
                    val manifest=JSONArray()
                    for(metadata in checkNotNull(pages)){
                        signal.throwIfCanceled()
                        val page=checkNotNull(preparePage)(metadata)
                        require(page.getString("source")==metadata.getString("source")&&
                            page.getString("partition")==metadata.getString("partition")&&!page.has("recognition"))
                        if(semanticPaged){
                            require(page.getString("group")==metadata.getString("group")&&page.getString("projectionDigest")==metadata.getString("projectionDigest")&&
                                p.digest(page.getJSONObject("projection"))==page.getString("projectionDigest")&&page.has("topics")&&!page.has("cachedField"))
                        }else require(page.getString("qualificationGroup")==metadata.getString("qualificationGroup")&&page.has("cachedField"))
                        val bytes=p.utf8(page.toString())
                        require(bytes.isNotEmpty())
                        val size=bytes.size.toLong()
                        require(size<=maximum-occupied&&size<=NexusPhoneBudget.spendable(journal.spans)){
                            "The exact reviewed E08 fit pages need more approved private job storage. No partial fit was substituted."
                        }
                        val digest=sha(bytes)
                        val target=File(journal.spans,prefix+digest+".json")
                        require(target.canonicalFile==target.absoluteFile&&!target.exists())
                        staged.add(target)
                        java.nio.channels.FileChannel.open(target.toPath(),java.nio.file.StandardOpenOption.CREATE_NEW,
                            java.nio.file.StandardOpenOption.WRITE).use{channel->
                            val data=java.nio.ByteBuffer.wrap(bytes)
                            while(data.hasRemaining()){signal.throwIfCanceled();channel.write(data)}
                            channel.force(true)
                        }
                        occupied=Math.addExact(occupied,size)
                        val entry=JSONObject().put("source",metadata.getString("source"))
                            .put("partition",metadata.getString("partition")).put("pageSha256",digest).put("pageBytes",size)
                        if(semanticPaged){
                            entry.put("group",metadata.getString("group")).put("projectionDigest",metadata.getString("projectionDigest")).put("custodyVersion",2)
                            // The exact staged page and its signed inventory
                            // must agree on every source/provenance pin. A
                            // disputed mirrored artist roster cannot be
                            // stripped from its held qualification boundary.
                            for(key in listOf("raster","location","duplicateGroup","artistGroup","publisherGroup","unresolvedArtistGroups","publicationGroups","perceptualHash",NexusE08HeldExposure.MARKER)){
                                require(p.canonical(page.opt(key))==p.canonical(metadata.opt(key))){"The exact semantic page provenance changed"}
                                if(metadata.has(key))entry.put(key,metadata.get(key))
                            }
                        }else entry.put("qualificationGroup",metadata.getString("qualificationGroup"))
                        manifest.put(entry)
                    }
                    require(manifest.length()>0)
                    payload.put("originals",manifest)
                }
                val wire=try{NexusSymbolicRequest.value(payload)}
                catch(failure:IllegalArgumentException){
                    // This optional joint fit includes the entire exact
                    // prior bank. If the signed control envelope cannot
                    // contain it, the caller retains both banks and can fit
                    // the fresh cohort alone. No prior mode is truncated.
                    if(semanticPaged&&payload.has("priorModels"))
                        throw IllegalStateException("E_RESOURCE_EXHAUSTED: semantic joint control envelope",failure)
                    throw failure
                }
                val signed=sign(wire)
                signal.throwIfCanceled()
                val reply=org.asterion.runtime.InitialAcquisition.observeRawRecognitionApertures(request.raw,request.proof,last.raw,last.proof,
                    journal.publicKey(),journal.spans,maximum,signed.raw,signed.proof)
                signal.throwIfCanceled()
                JSONObject(reply.toString(Charsets.UTF_8)).also{
                    require(it.getString("schema")=="asterion.e08-raw-aperture-concepts/1"&&it.getString("rawRequestSha256")==sha(request.raw)&&
                        it.getString("rawCheckpointSha256")==sha(last.raw)&&it.getString("sourcePayloadSha256")==sha(wire)&&
                        it.getBoolean("reviewOnly")&&!it.getBoolean("calibrated")&&!it.getBoolean("canonicalWrite")&&
                        !it.getBoolean("automaticFilingAuthority")&&(!paged||it.getInt("jointPagedOriginalCount")==checkNotNull(pages).size))
                }
            }finally{
                // Failed/cancelled fits never replace the prior model.
                // A failed cleanup is recoverable on the next exact job.
                staged.forEach{runCatching{it.delete()}}
            }
        }
    }

    /** Same learned acoustic component only. Topology excludes the owner
     * recording roster, but includes every graph, parameter and objective.
     * This is not a full Voice genesis/refinement certificate. */
    internal fun inspectCreatorGrowth(parent:JSONObject,plan:JSONObject,role:String,signal:CancellationSignal):JSONObject{
        signal.throwIfCanceled()
        val previous=parent.getJSONObject("proposal").getJSONObject("architecture")
        val expanded=JSONObject(org.asterion.runtime.InitialAcquisition.expandArchitecture(
            NexusSymbolicRequest.value(parent.getJSONObject("proposal")),NexusSymbolicRequest.value(plan)).toString(Charsets.UTF_8))
        signal.throwIfCanceled()
        val next=expanded.getJSONObject("architecture")
        val oldBank=previous.getJSONObject("parameters");val newBank=next.getJSONObject("parameters")
        require(oldBank.keys().asSequence().all{p.same(oldBank.getJSONObject(it),newBank.getJSONObject(it))})
        val oldGraphs=previous.getJSONObject("programs");val newGraphs=next.getJSONObject("programs")
        require(oldGraphs.keys().asSequence().filter{it!=role}.all{p.same(oldGraphs.getJSONObject(it),newGraphs.getJSONObject(it))}&&
            p.same(previous.getJSONObject("boundaries"),next.getJSONObject("boundaries")))
        val growth=next.getJSONObject("source").getJSONObject("nativeEvolution")
        val count=growth.getLong("newLearnedParameters")
        require(count>0&&NexusCreatorLearningPriority.independent(JSONObject().put("proposal",expanded),
            checkNotNull(NexusFullAcquisition.route("E09")).roles,role))
        return JSONObject().put("parametersAdded",count).put("parameterBytes",Math.multiplyExact(count,4L))
            .put("minimumMasterAndMomentBytes",Math.multiplyExact(count,20L))
            .put("initialization",growth.getString("behaviorAtInitialization"))
    }
    internal fun creatorRequest(c:Context,id:String,expected:String,signal:CancellationSignal):JSONObject{
        val journal=Journal(c,id,full=checkNotNull(NexusFullAcquisition.route("E09")),signal=signal)
        val signed=journal.read(0)
        require(sha(signed.raw)==expected)
        return signed.json().also{require(it.getString("profile")=="E09")}
    }
    internal fun evaluateFullCreatorLaboratory(c:Context,id:String,holdout:JSONObject,signal:CancellationSignal):JSONObject{
        val route=checkNotNull(NexusFullAcquisition.route("E09"))
        val journal=Journal(c,id,full=route,signal=signal)
        require(journal.head()==route.steps)
        val head=fullHead(journal,route,id,signal);val last=checkNotNull(head.previous)
        val raw=NexusSymbolicRequest.value(holdout);val signed=sign(raw);signal.throwIfCanceled()
        val reply=org.asterion.runtime.InitialAcquisition.evaluateLaboratory(head.approved.raw,head.approved.proof,last.raw,last.proof,
            journal.publicKey(),journal.spans,NexusCreatorSpans.maximum(head.request),signed.raw,signed.proof)
        signal.throwIfCanceled()
        return JSONObject(reply.toString(Charsets.UTF_8)).also{
            require(it.getString("schema")=="asterion.local-laboratory-comparison/1"&&it.getString("requestSha256")==sha(head.approved.raw)&&
                it.getString("checkpointSha256")==sha(last.raw)&&it.getString("holdoutSha256")==sha(raw)&&
                !it.getBoolean("heldoutConsumedByOptimizer")&&!it.getBoolean("canonicalWrite"))
            val count=holdout.getJSONArray("samples").length()
            require(it.getJSONArray("after").length()==count&&
                it.getJSONArray("before").length()==if(holdout.optString("comparisonMode")=="retained-model-only/1")0 else count)
        }
    }

    /** The portable envelope carries only the exact signed historical
     * authorities and their numerical pages, never the source corpus. */
    internal fun voiceSuccessorJournals(c:Context,lineage:JSONObject,signal:CancellationSignal):List<NexusGenesisInput.PortableJournal>{
        val fullId=lineage.getJSONObject("incumbent").getString("job")
        val donorId=lineage.getJSONObject("component").getString("job")
        require(fullId!=donorId&&p.uuid.matches(fullId)&&p.uuid.matches(donorId))
        val jobs=listOf(fullId,donorId).sorted()
        fun <T> leased(i:Int,action:()->T):T=if(i==jobs.size)action()else NexusCreatorDrafts(c,jobs[i]).exclusive{leased(i+1,action)}
        return leased(0){
            signal.throwIfCanceled()
            val full=Journal(c,fullId,full=checkNotNull(NexusFullAcquisition.route("E06")),signal=signal)
            val a=full.read(0);val step=checkNotNull(NexusGenesisInput.terminal(a.json(),fullId,"E06"));val z=full.enrolledTerminal(step)
            val donor=Journal(c,donorId,signal=signal);val d=donor.read(0);val w=donor.enrolledTerminal(STEPS)
            require(full.head()==step&&donor.head()==STEPS&&full.publicKey().encoded.contentEquals(donor.publicKey().encoded))
            listOf(NexusGenesisInput.PortableJournal(a.raw,a.proof,z.raw,z.proof,full.publicKey(),full.spans),
                NexusGenesisInput.PortableJournal(d.raw,d.proof,w.raw,w.proof,donor.publicKey(),donor.spans))
        }
    }

    internal fun recoverVoiceSuccessor(c:Context,current:NexusIntegratedExecutables.Revision,origin:JSONObject,job:String,
        spans:File,enrolled:java.security.PublicKey,maximum:Long,signal:CancellationSignal):ByteArray{
        require(current.binding.profile=="E06"&&p.uuid.matches(job))
        val lineage=origin.getJSONArray("lineage").getJSONObject(0).getJSONObject("voiceAcousticSuccessor")
        val incumbent=lineage.getJSONObject("incumbent");val component=lineage.getJSONObject("component")
        val fullId=incumbent.getString("job");val donorId=component.getString("job")
        require(setOf(fullId,donorId,job).size==3)
        val jobs=listOf(fullId,donorId).sorted()
        fun <T> leased(i:Int,action:()->T):T=if(i==jobs.size)action()else NexusCreatorDrafts(c,jobs[i]).exclusive{leased(i+1,action)}
        return leased(0){
            signal.throwIfCanceled()
            val full=Journal(c,fullId,full=checkNotNull(NexusFullAcquisition.route("E06")),signal=signal)
            val a=full.read(0);val step=checkNotNull(NexusGenesisInput.terminal(a.json(),fullId,"E06"))
            val z=full.enrolledTerminal(step)
            val donor=Journal(c,donorId,signal=signal);val d=donor.read(0);val w=donor.enrolledTerminal(STEPS)
            require(full.head()==step&&donor.head()==STEPS&&sha(a.raw)==incumbent.getString("requestSha256")&&sha(z.raw)==incumbent.getString("checkpointSha256")&&
                sha(d.raw)==component.getString("requestSha256")&&sha(w.raw)==component.getString("checkpointSha256"))
            require(enrolled.encoded.contentEquals(full.publicKey().encoded)&&enrolled.encoded.contentEquals(donor.publicKey().encoded))
            val byte=ByteArray::class.java;val long=java.lang.Long.TYPE
            val types=arrayOf(byte,byte,byte,byte,File::class.java,long,byte,byte,byte,byte,File::class.java,long,
                java.security.PublicKey::class.java,File::class.java,long,String::class.java,String::class.java,String::class.java,String::class.java)
            val args=arrayOf<Any>(a.raw,a.proof,z.raw,z.proof,full.spans,NexusCreatorSpans.maximum(a.json()),
                d.raw,d.proof,w.raw,w.proof,donor.spans,NexusCreatorSpans.maximum(d.json()),enrolled,spans,maximum,job,
                current.binding.namespace,current.binding.revision,origin.getString("modelRevision"))
            val runtime=Class.forName("org.asterion.runtime.InitialAcquisition")
            val raw=runtime.getDeclaredMethod("recoverVoiceSuccessorStored",*types).invoke(null,*args) as ByteArray
            val result=NexusJournalWire.decode(raw,NexusJournalWire.progress)
            require(result.getString("recoveryClass")=="verified-composite-voice-exact-optimizer"&&p.canonical(result.getJSONArray("sourceLineage"))==p.canonical(origin.getJSONArray("lineage"))&&
                p.same(result.getJSONObject("sourceParameterAcquisition"),origin.getJSONObject("parameter_acquisition")))
            val bank=result.getJSONObject("parameters");val embedded=origin.getJSONObject("parameters")
            require(bank.length()==embedded.length())
            for(name in bank.keys()){
                val actual=bank.getJSONObject(name).getJSONObject("tensor")
                require(actual.getString("sha256")==embedded.getJSONObject(name.removePrefix("parameter/")).getString("sha256"))
            }
            signal.throwIfCanceled();raw
        }
    }

    /** Exact composite candidate preparation, not a purported complete
     * full training receipt. The source pack is ordinary production data
     * lowered by the native Voice builder and independently regenerated. */
    internal data class VoiceSuccessorPack(val pack:NexusEditionPack.Result,val registry:JSONObject,val verification:JSONObject)
    internal fun prepareVoiceSuccessorPack(c:Context,component:JSONObject,incumbent:JSONObject,source:File,namespace:String,epoch:Long,
                                           limits:NexusPhoneBudget.Edition,signal:CancellationSignal):VoiceSuccessorPack{
        val fullId=incumbent.getString("job");val donorId=component.getString("job")
        require(fullId!=donorId&&p.uuid.matches(fullId)&&p.uuid.matches(donorId))
        val jobs=listOf(fullId,donorId).sorted()
        fun <T> leased(i:Int,action:()->T):T=if(i==jobs.size)action()else NexusCreatorDrafts(c,jobs[i]).exclusive{leased(i+1,action)}
        return leased(0){
            fun current(){
                signal.throwIfCanceled()
                val live=checkNotNull(NexusIntegratedExecutables.operationalJournal(c,"E06"))
                require(listOf("job","requestSha256","checkpointSha256").all{live.getString(it)==incumbent.getString(it)})
            }
            current()
            val full=Journal(c,fullId,full=checkNotNull(NexusFullAcquisition.route("E06")),signal=signal)
            val a=full.read(0);val step=checkNotNull(NexusGenesisInput.terminal(a.json(),fullId,"E06"))
            val z=full.enrolledTerminal(step);require(full.head()==step&&sha(a.raw)==incumbent.getString("requestSha256")&&sha(z.raw)==incumbent.getString("checkpointSha256"))
            val donor=Journal(c,donorId,signal=signal);val d=donor.read(0);val w=donor.enrolledTerminal(STEPS)
            require(donor.head()==STEPS&&sha(d.raw)==component.getString("requestSha256")&&sha(w.raw)==component.getString("checkpointSha256"))
            val actual=d.json().getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
            require(p.same(actual.getJSONObject("voiceIncumbentAcoustic"),incumbent))
            val key=full.publicKey();require(key.encoded.contentEquals(donor.publicKey().encoded))
            val byte=ByteArray::class.java;val long=java.lang.Long.TYPE
            val common=arrayOf(byte,byte,byte,byte,File::class.java,long,byte,byte,byte,byte,File::class.java,long,java.security.PublicKey::class.java)
            val arguments=arrayOf<Any>(a.raw,a.proof,z.raw,z.proof,full.spans,NexusCreatorSpans.maximum(a.json()),
                d.raw,d.proof,w.raw,w.proof,donor.spans,NexusCreatorSpans.maximum(d.json()),key)
            val runtime=Class.forName("org.asterion.runtime.InitialAcquisition")
            fun invoke(name:String,types:Array<Class<*>>,args:Array<Any>)=
                runtime.getDeclaredMethod(name,*common,*types).invoke(null,*arguments,*args) as ByteArray
            val registry=JSONObject(invoke("inspectVoiceSuccessorStored",emptyArray(),emptyArray()).toString(Charsets.UTF_8))
            val lineage=registry.getJSONObject("voiceAcousticSuccessor")
            require(registry.getString("profile")=="E06"&&p.same(lineage.getJSONObject("incumbent"),incumbent)&&
                lineage.getJSONObject("component").let{pin->listOf("job","requestSha256","checkpointSha256").all{pin.getString(it)==component.getString(it)}}&&
                lineage.getBoolean("fullIndependentComparisonRequired")&&!lineage.getBoolean("qualityAccepted"))
            val memory=NexusResidentBudget.preparationWindow(limits.memory,NexusResidentBudget.unclaimed(c))
            val pack=NexusEditionPack.write(source,limits.source,limits.sourceRoom(checkNotNull(source.parentFile)),memory,{current();NexusPhoneBudget.ready(c,signal)}){output->
                invoke("lowerVoiceSuccessorStored",arrayOf(String::class.java,long,long,java.io.OutputStream::class.java),
                    arrayOf<Any>(namespace,epoch,limits.source,output))
            }
            current()
            val verify=JSONObject(invoke("verifyVoiceSuccessorStored",arrayOf(String::class.java,long,byte),
                arrayOf<Any>(namespace,epoch,pack.plan)).toString(Charsets.UTF_8))
            require(verify.getString("schema")=="asterion.e06-acoustic-successor-verification/1"&&
                verify.getString("modelRevision")==registry.getString("modelRevision")&&verify.getString("planSha256")==sha(pack.plan)&&
                p.same(verify.getJSONObject("voiceAcousticSuccessor"),lineage)&&!verify.getBoolean("qualityAccepted"))
            current()
            VoiceSuccessorPack(pack,registry,verify)
        }
    }

    /** Reopen the composite candidate's actual signed parameter table and
     * compare every row to its precisely retained origin. Independent
     * output evaluation may use it, but recovery/activation remain scoped. */
    internal fun verifyVoiceSuccessorTrial(c:Context,pin:NexusPrivateReviewSource.Binding,journal:JSONObject,suite:JSONObject,signal:CancellationSignal){
        val lineage=journal.getJSONObject("voiceAcousticSuccessor")
        val incumbent=lineage.getJSONObject("incumbent");val component=lineage.getJSONObject("component")
        val fullId=incumbent.getString("job");val donorId=component.getString("job")
        require(fullId!=donorId&&pin.profile=="E06")
        val jobs=listOf(fullId,donorId).sorted()
        fun <T> leased(i:Int,action:()->T):T=if(i==jobs.size)action()else NexusCreatorDrafts(c,jobs[i]).exclusive{leased(i+1,action)}
        leased(0){
            val full=Journal(c,fullId,full=checkNotNull(NexusFullAcquisition.route("E06")),signal=signal)
            val a=full.read(0);val step=checkNotNull(NexusGenesisInput.terminal(a.json(),fullId,"E06"));val z=full.enrolledTerminal(step)
            val donor=Journal(c,donorId,signal=signal);val d=donor.read(0);val w=donor.enrolledTerminal(STEPS)
            require(sha(a.raw)==incumbent.getString("requestSha256")&&sha(z.raw)==incumbent.getString("checkpointSha256")&&
                sha(d.raw)==component.getString("requestSha256")&&sha(w.raw)==component.getString("checkpointSha256")&&
                full.head()==step&&donor.head()==STEPS)
            val before=z.json().getJSONObject("checkpoint").getJSONObject("parameters")
            val after=w.json().getJSONObject("checkpoint").getJSONObject("parameters")
            val changed=lineage.getJSONObject("replacedRows")
            val origin=NexusVisualKnowledge.comparison(c,pin,signal,suite){native->
                JSONObject(native.request(JSONObject().put("method","nativeLearningOrigin").put("expected",pin.revision).toString()))
            }
            require(origin.getString("modelRevision")==journal.getString("voiceSuccessorModel")&&
                p.same(origin.getJSONArray("lineage").getJSONObject(0).getJSONObject("voiceAcousticSuccessor"),lineage))
            val parameters=origin.getJSONObject("parameters");val history=origin.getJSONObject("parameter_acquisition")
            require(before.length()==parameters.length()&&before.length()==history.length()&&changed.length()>0)
            for(name in before.keys()){
                signal.throwIfCanceled()
                val row=if(changed.has(name))after.getJSONObject(name)else before.getJSONObject(name)
                val owned=name.removePrefix("parameter/")
                require(parameters.getJSONObject(owned).getString("sha256")==row.getJSONObject("tensor").getString("sha256")&&
                    p.same(history.getJSONObject(owned),row.getJSONObject("acquisition")))
            }
        }
    }

    /** Read actual incumbent acoustic weights through the exact compatible
     * spectral observation graph without running an optimizer or loading the
     * unrelated full linguistic/expressive bank. */
    internal fun evaluateFullVoiceAcoustic(c:Context,pin:JSONObject,holdout:JSONObject,signal:CancellationSignal):JSONObject{
        val id=pin.getString("job")
        return NexusCreatorDrafts(c,id).exclusive{
            val journal=Journal(c,id,full=checkNotNull(NexusFullAcquisition.route("E06")),signal=signal)
            val source=journal.read(0)
            val step=checkNotNull(NexusGenesisInput.terminal(source.json(),id,"E06"))
            val terminal=journal.enrolledTerminal(step)
            require(journal.head()==step&&sha(source.raw)==pin.getString("requestSha256")&&sha(terminal.raw)==pin.getString("checkpointSha256"))
            val raw=NexusSymbolicRequest.value(holdout);val signed=sign(raw);signal.throwIfCanceled()
            val reply=org.asterion.runtime.InitialAcquisition.evaluateLaboratory(source.raw,source.proof,terminal.raw,terminal.proof,
                journal.publicKey(),journal.spans,NexusCreatorSpans.maximum(source.json()),signed.raw,signed.proof)
            signal.throwIfCanceled()
            JSONObject(reply.toString(Charsets.UTF_8)).also{
                require(it.getString("schema")=="asterion.local-laboratory-comparison/1"&&it.getString("requestSha256")==sha(source.raw)&&
                    it.getString("checkpointSha256")==sha(terminal.raw)&&it.getString("holdoutSha256")==sha(raw)&&
                    !it.getBoolean("heldoutConsumedByOptimizer")&&!it.getBoolean("canonicalWrite")&&it.getJSONArray("before").length()==0)
            }
        }
    }

    /** A serving Voice can donate a private acoustic initialization once.
     * Numerical compatibility is checked from the actual signed graph;
     * a pending acquisition or a merely declared capacity is not a donor. */
    internal fun fullVoiceAcousticParent(c:Context,studioTemplate:JSONObject,signal:CancellationSignal):JSONObject?{
        val origin=NexusIntegratedExecutables.architectureOrigin(c,"E06")?:return null
        val learned=NexusIntegratedExecutables.acquisition(c,"E06")?:return null
        if(!learned.optBoolean("complete")||learned.optString("requestSha256")!=origin.journal.optString("requestSha256")||
            learned.optString("checkpointSha256")!=origin.journal.optString("checkpointSha256"))return null
        val pin=JSONObject().put("job",origin.journal.getString("job"))
            .put("requestSha256",origin.journal.getString("requestSha256")).put("checkpointSha256",origin.journal.getString("checkpointSha256"))
        return try{
            val id=pin.getString("job")
            NexusCreatorDrafts(c,id).exclusive{
                val journal=Journal(c,id,full=checkNotNull(NexusFullAcquisition.route("E06")),signal=signal)
                val enrolled=journal.read(0);val request=enrolled.json()
                val step=NexusGenesisInput.terminal(request,id,"E06")?:return@exclusive null
                if(journal.head()!=step)return@exclusive null
                val checkpoint=journal.enrolledTerminal(step)
                if(sha(enrolled.raw)!=pin.getString("requestSha256")||sha(checkpoint.raw)!=pin.getString("checkpointSha256")||
                    !checkpoint.json().getBoolean("complete"))return@exclusive null
                val arch=request.getJSONObject("proposal").getJSONObject("architecture")
                val specs=arch.getJSONObject("parameters")
                val target=studioTemplate.getJSONObject("architecture").getJSONObject("parameters")
                if(target.keys().asSequence().any{key->!specs.has(key)||!p.same(specs.getJSONObject(key),target.getJSONObject(key))})return@exclusive null
                // A portable serving edition may legitimately have retired
                // acquisition moments. Don't bind a successor that cannot
                // inherit its exact selected optimizer state.
                val bank=checkpoint.json().getJSONObject("checkpoint").getJSONObject("parameters")
                for(name in target.keys()){
                    val record=bank.getJSONObject(name)
                    for(slot in listOf("tensor","first","second")){
                        val references=record.getJSONObject(slot).getJSONArray("nativeSpans")
                        if(references.length()==0)return@exclusive null
                        for(i in 0 until references.length()){
                            signal.throwIfCanceled()
                            val span=references.getJSONObject(i)
                            val digest=NexusGenesisInput.hash(span.getString("sha256"))
                            val file=File(journal.spans,"acquisition-span-$digest")
                            if(!java.nio.file.Files.isRegularFile(file.toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS)||file.length()!=span.getLong("bytes"))return@exclusive null
                        }
                    }
                }
                pin
            }
        }catch(e:android.os.OperationCanceledException){throw e}catch(_:Exception){signal.throwIfCanceled();null}
    }

    internal fun acousticTopology(request:JSONObject):String{
        require(request.getString("profile")=="E06")
        val plan=request.getJSONObject("proposal");val arch=plan.getJSONObject("architecture");val source=arch.getJSONObject("source")
        require(source.getString("purpose")=="private-component-study"&&source.getString("task")=="voice.waveform-continuation"&&
            (source.getString("acousticSampling")=="verified-original-observed-mono-48khz-next-block-samples-and-deltas/1"||
                source.optString("voiceCapacityEdition")=="nexus.voice.studio48k.v3"&&source.getString("acousticSampling") in setOf("verified-original-observed-mono-48khz-studio-causal-pcm/2","verified-original-observed-mono-48khz-studio-spectral-pcm/3")))
        return p.digest(JSONObject().put("profile","E06").put("parameters",arch.getJSONObject("parameters"))
            .put("programs",arch.getJSONObject("programs")).put("boundaries",arch.getJSONObject("boundaries"))
            .put("acquisition",p.copy(plan.getJSONObject("acquisition")).apply{remove("seed");put("device","cpu")}))
    }
    /** Caller holds the exact component draft lock. This returns only a
     * verified terminal native checkpoint and its actual parent pointer. */
    internal fun acousticTerminal(c:Context,id:String,signal:CancellationSignal):JSONObject{
        val journal=Journal(c,id,signal=signal);require(journal.head()==STEPS)
        val head=open(journal,STEPS,id);val request=head.request.json();val last=checkNotNull(head.previous)
        val summary=checkNotNull(head.summary);require(summary.getBoolean("complete")&&!summary.getBoolean("historical"))
        return JSONObject().put("topology",acousticTopology(request)).put("job",id)
            .put("requestSha256",sha(head.request.raw)).put("checkpointSha256",sha(last.raw))
            .apply{request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
                 .let{source->
                    source.optJSONObject("voiceIncumbentAcoustic")?.let{put("incumbentAcoustic",it)}
                    if(!source.has("voiceIncumbentAcoustic"))source.optJSONObject("componentAcousticParent")?.let{put("parent",it)}
                }}
    }
    private data class ComponentParentFrames(val journal:Journal,val request:Signed,val checkpoint:Signed,val summary:JSONObject)
    /** Only after a child has an actual committed checkpoint. The exact
     * parent pins, enrolled signatures, role topology and native continuation
     * checks still apply; no numerical claim comes from metadata alone. */
    private fun continuedComponentParent(c:Context,id:String,profile:String,signal:CancellationSignal):ComponentParentFrames{
        val parent=Journal(c,id,signal=signal);require(parent.head()==STEPS)
        val request=parent.read(0);val terminal=parent.enrolledTerminal(STEPS);val q=request.json();val state=terminal.json()
        require(q.getString("profile")==profile&&q.getString("schema")==NexusCreatorSpans.SCHEMA&&
            state.getString("schema")=="asterion.initial-native-progress/2"&&state.getString("storage")=="native-spans"&&
            state.getString("job")==id&&state.getString("profile")==profile&&state.getBoolean("complete")&&state.getBoolean("acquisitionPerformed")&&
            state.getString("requestSha256")==sha(request.raw)&&state.getString("sourceRevision")==sha(request.raw)&&
            state.getString("signerSha256")==sha(parent.publicKey().encoded)&&state.getLong("maximumStorageBytes")==NexusCreatorSpans.maximum(q)&&
            state.getJSONObject("checkpoint").getInt("step")==STEPS&&state.getJSONObject("last").getInt("step")==STEPS)
        for(flag in listOf("qualityVerified","packageCreated","accepted","canonicalWrite","sealedTruthConsumed"))require(!state.getBoolean(flag))
        val topology=when(profile){"E06"->acousticTopology(q);"E07"->writingTopology(q);"E08"->visualTopology(q);"E09"->creatorStructureTopology(q);else->error("Unknown component parent")}
        val summary=JSONObject().put("topology",topology).put("job",id).put("requestSha256",sha(request.raw)).put("checkpointSha256",sha(terminal.raw))
        if(profile=="E08")q.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source").optJSONObject(NexusE08PairedGrowth.FIELD)?.let{summary.put(NexusE08PairedGrowth.FIELD,p.copy(it))}
        return ComponentParentFrames(parent,request,terminal,summary)
    }
    private fun advanceAcousticParent(c:Context,approved:JSONObject,journal:Journal,request:Signed,previous:Signed?,signal:CancellationSignal,
                                      fullVoice:Boolean=false):ByteArray{
        val source=approved.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
        val wanted=source.getJSONObject(if(fullVoice)"acousticInitialization" else "componentAcousticParent")
        if(fullVoice)require(approved.getString("profile")=="E06"&&source.getString("purpose")=="initial-owned-acquisition"&&
            source.getJSONObject("voiceProfile").getString("id")=="nexus.voice.library48k.v2")
        val parentId=wanted.getString("job");require(p.uuid.matches(parentId)&&parentId!=approved.getString("job"))
        return NexusCreatorDrafts(c,parentId).exclusive{
            if(!fullVoice&&source.has("voiceIncumbentAcoustic")){
                require(p.same(wanted,source.getJSONObject("voiceIncumbentAcoustic")))
                val donor=Journal(c,parentId,full=checkNotNull(NexusFullAcquisition.route("E06")),signal=signal);val sourceRequest=donor.read(0)
                val step=checkNotNull(NexusGenesisInput.terminal(sourceRequest.json(),parentId,"E06"))
                require(donor.head()==step&&sha(sourceRequest.raw)==wanted.getString("requestSha256"))
                val terminal=donor.enrolledTerminal(step)
                require(sha(terminal.raw)==wanted.getString("checkpointSha256")&&terminal.json().getBoolean("complete"))
                signal.throwIfCanceled()
                return@exclusive org.asterion.runtime.InitialAcquisition.advanceRefinedStored(request.raw,request.proof,previous?.raw,previous?.proof,
                    journal.publicKey(),journal.spans,NexusCreatorSpans.maximum(approved),sourceRequest.raw,sourceRequest.proof,terminal.raw,terminal.proof,donor.spans)
            }
            val continued=if(previous!=null)continuedComponentParent(c,parentId,"E06",signal)else null
            val actual=continued?.summary?:acousticTerminal(c,parentId,signal)
            if(!fullVoice)acousticTopology(approved) // Native verifies any exact local window migration.
            require(actual.getString("requestSha256")==wanted.getString("requestSha256")&&
                actual.getString("checkpointSha256")==wanted.getString("checkpointSha256")){"The completed acoustic component parent changed."}
            val parent=continued?.journal?:Journal(c,parentId,signal=signal);val sourceRequest=continued?.request?:parent.read(0);val checkpoint=continued?.checkpoint?:parent.read(STEPS)
            signal.throwIfCanceled()
            org.asterion.runtime.InitialAcquisition.advanceRefinedStored(request.raw,request.proof,previous?.raw,previous?.proof,
                journal.publicKey(),journal.spans,NexusCreatorSpans.maximum(approved),sourceRequest.raw,sourceRequest.proof,checkpoint.raw,checkpoint.proof,parent.spans)
        }
    }

    internal fun creatorStructureTopology(request:JSONObject):String{
        val plan=request.getJSONObject("proposal");val arch=plan.getJSONObject("architecture");val source=arch.getJSONObject("source")
        require(request.getString("profile")=="E09"&&source.getString("task")=="creator.structure-continuation"&&
            source.getString("creatorStructureLab")=="independent-structure-lab/1")
        return p.digest(JSONObject().put("parameters",arch.getJSONObject("parameters")).put("programs",arch.getJSONObject("programs"))
            .put("boundaries",arch.getJSONObject("boundaries")).put("acquisition",p.copy(plan.getJSONObject("acquisition")).apply{remove("seed");put("device","cpu")}))
    }
    internal fun creatorStructureTerminal(c:Context,id:String,signal:CancellationSignal):JSONObject{
        val journal=Journal(c,id,signal=signal);require(journal.head()==STEPS)
        val head=open(journal,STEPS,id);val request=head.request.json();val last=checkNotNull(head.previous)
        val summary=checkNotNull(head.summary);require(summary.getBoolean("complete")&&!summary.getBoolean("historical"))
        return JSONObject().put("topology",creatorStructureTopology(request)).put("job",id)
            .put("requestSha256",sha(head.request.raw)).put("checkpointSha256",sha(last.raw))
    }
    private fun advanceCreatorStructureParent(c:Context,approved:JSONObject,journal:Journal,request:Signed,previous:Signed?,signal:CancellationSignal):ByteArray{
        val wanted=approved.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source").getJSONObject("componentCreatorParent")
        val id=wanted.getString("job");require(id!=approved.getString("job"))
        return NexusCreatorDrafts(c,id).exclusive{
            val continued=if(previous!=null)continuedComponentParent(c,id,"E09",signal)else null
            val actual=continued?.summary?:creatorStructureTerminal(c,id,signal)
            require(actual.getString("topology")==creatorStructureTopology(approved)&&
                actual.getString("requestSha256")==wanted.getString("requestSha256")&&actual.getString("checkpointSha256")==wanted.getString("checkpointSha256"))
            val parent=continued?.journal?:Journal(c,id,signal=signal);val source=continued?.request?:parent.read(0);val checkpoint=continued?.checkpoint?:parent.read(STEPS)
            org.asterion.runtime.InitialAcquisition.advanceRefinedStored(request.raw,request.proof,previous?.raw,previous?.proof,
                journal.publicKey(),journal.spans,NexusCreatorSpans.maximum(approved),source.raw,source.proof,checkpoint.raw,checkpoint.proof,parent.spans)
        }
    }

    internal fun writingTopology(request:JSONObject):String{
        val plan=request.getJSONObject("proposal");val arch=plan.getJSONObject("architecture");val source=arch.getJSONObject("source")
        require(request.getString("profile")=="E07"&&source.getString("task")==NexusWritingLibrarySamples.STAGE&&source.getString("preparation")=="verified-original-ordered-utf8-continuation/1")
        return p.digest(JSONObject().put("parameters",arch.getJSONObject("parameters")).put("programs",arch.getJSONObject("programs"))
            .put("boundaries",arch.getJSONObject("boundaries")).put("acquisition",p.copy(plan.getJSONObject("acquisition")).apply{remove("seed");put("device","cpu")}))
    }
    internal fun writingTerminal(c:Context,id:String,signal:CancellationSignal):JSONObject{
        val journal=Journal(c,id,signal=signal);require(journal.head()==STEPS)
        val head=open(journal,STEPS,id);val request=head.request.json();val last=checkNotNull(head.previous)
        val summary=checkNotNull(head.summary);require(summary.getBoolean("complete")&&!summary.getBoolean("historical"))
        return JSONObject().put("topology",writingTopology(request)).put("job",id).put("requestSha256",sha(head.request.raw)).put("checkpointSha256",sha(last.raw))
            .apply{
                val source=request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
                put("baseArchitecture",p.copy(source.getJSONObject("ownedArchitecture")))
                source.optJSONObject("componentWritingParent")?.let{put("parent",it)}
            }
    }
    internal fun writingFoundationCapacity(c:Context,head:JSONObject,signal:CancellationSignal):NexusCreatorSpans.ParentCapacity{
        val id=head.getString("job");val actual=writingTerminal(c,id,signal);val digest=head.getString("checkpointSha256")
        require(actual.getString("requestSha256")==head.getString("requestSha256")&&actual.getString("checkpointSha256")==digest)
        retainedCapacityMemo.get()?.takeIf{it.job==id&&it.checkpoint==digest}?.let{return it}
        val journal=Journal(c,id,signal=signal);val terminal=journal.read(STEPS)
        require(sha(terminal.raw)==digest)
        return signedParentCapacity(c,id,digest,terminal.json(),signal)
    }
    /** A previously completed Library pass can initialize full-role
     * self-supervision directly from its already authenticated byte pages.
     * Never download or decode that original again merely for this course. */
    internal fun retainedWritingTeacher(c:Context,head:JSONObject,signal:CancellationSignal):Triple<String,String,List<NexusWritingLibrarySamples.Window>> =
        NexusCreatorDrafts(c,head.getString("job")).exclusive{
            val id=head.getString("job");val actual=writingTerminal(c,id,signal)
            require(actual.getString("requestSha256")==head.getString("requestSha256")&&actual.getString("checkpointSha256")==head.getString("checkpointSha256"))
            val journal=Journal(c,id,signal=signal);val request=journal.read(0).json()
            val source=request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
            val windows=source.getJSONArray("literalWindows");val samples=request.getJSONArray("samples")
            require(windows.length()>0&&windows.length()==samples.length())
            val original=windows.getJSONObject(0).getString("originalSha256");val projection=windows.getJSONObject(0).getString("projectionSha256")
            fun bytes(field:JSONObject,start:Int,length:Int):ByteArray{
                val values=field.getJSONArray("values");require(start>=0&&length>=0&&start+length<=values.length())
                return ByteArray(length){i->val token=values.getInt(start+i);require(token in 8..263);(token-8).toByte()}
            }
            val result=(0 until windows.length()).map{i->
                signal.throwIfCanceled();val descriptor=windows.getJSONObject(i)
                require(descriptor.getString("originalSha256")==original&&descriptor.getString("projectionSha256")==projection)
                val start=descriptor.getLong("prefixStart");val boundary=descriptor.getLong("targetStart");val end=descriptor.getLong("targetEnd")
                val row=samples.getJSONObject(i)
                val data=NexusCreatorSpans.observed(c.noBackupFilesDir.canonicalFile,id,row.getString("sampleSha256"))
                require(data.size.toLong()==row.getLong("sampleBytes"))
                val page=JSONObject(data.toString(Charsets.UTF_8));val fields=page.getJSONObject("fields")
                val a=bytes(fields.getJSONObject("brief_tokens"),if(start==0L)1 else 0,Math.toIntExact(boundary-start))
                val z=bytes(fields.getJSONObject("tokens"),1,Math.toIntExact(end-boundary))
                require(sha(a)==descriptor.getString("prefixSha256")&&sha(z)==descriptor.getString("targetSha256"))
                NexusWritingLibrarySamples.Window(start,boundary,a,z,descriptor.getBoolean("endOfWork"))
            }
            Triple(original,projection,result)
        }
    private fun advanceWritingParent(c:Context,approved:JSONObject,journal:Journal,request:Signed,previous:Signed?,signal:CancellationSignal,full:Boolean=false):ByteArray{
        val wanted=approved.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source").getJSONObject(if(full)"componentWritingInitialization" else "componentWritingParent")
        val id=wanted.getString("job");require(id!=approved.getString("job"))
        return NexusCreatorDrafts(c,id).exclusive{
            val continued=if(previous!=null)continuedComponentParent(c,id,"E07",signal)else null
            val actual=continued?.summary?:writingTerminal(c,id,signal)
            require((full||actual.getString("topology")==writingTopology(approved))&&actual.getString("requestSha256")==wanted.getString("requestSha256")&&actual.getString("checkpointSha256")==wanted.getString("checkpointSha256"))
            val parent=continued?.journal?:Journal(c,id,signal=signal);val source=continued?.request?:parent.read(0);val checkpoint=continued?.checkpoint?:parent.read(STEPS)
            org.asterion.runtime.InitialAcquisition.advanceRefinedStored(request.raw,request.proof,previous?.raw,previous?.proof,
                journal.publicKey(),journal.spans,NexusCreatorSpans.maximum(approved),source.raw,source.proof,checkpoint.raw,checkpoint.proof,parent.spans)
        }
    }
    internal fun visualTopology(request:JSONObject):String{
        val plan=request.getJSONObject("proposal");val arch=plan.getJSONObject("architecture");val source=arch.getJSONObject("source")
        require(request.getString("profile")=="E08"&&source.getString("task")==NexusE08VisualSamples.STAGE&&
            source.getString("preparation")=="verified-original-masked-visual/1")
        return p.digest(JSONObject().put("parameters",arch.getJSONObject("parameters")).put("programs",arch.getJSONObject("programs"))
            .put("boundaries",arch.getJSONObject("boundaries")).put("acquisition",p.copy(plan.getJSONObject("acquisition")).apply{remove("seed");put("device","cpu")}))
    }
    internal fun visualTerminal(c:Context,id:String,signal:CancellationSignal):JSONObject{
        val journal=Journal(c,id,signal=signal);require(journal.head()==STEPS)
        val head=open(journal,STEPS,id);val request=head.request.json();val last=checkNotNull(head.previous)
        val summary=checkNotNull(head.summary);require(summary.getBoolean("complete")&&!summary.getBoolean("historical"))
        return JSONObject().put("topology",visualTopology(request)).put("job",id)
            .put("requestSha256",sha(head.request.raw)).put("checkpointSha256",sha(last.raw)).also{row->
                request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source").optJSONObject(NexusE08PairedGrowth.FIELD)?.let{row.put(NexusE08PairedGrowth.FIELD,p.copy(it))}
            }
    }
    /** Presence is deliberately not admission. A partially staged signed
     * request is enough to prevent selecting a new sealed test post-enrollment. */
    internal fun localCreatorEnrollmentPresent(c:Context,id:String):Boolean{
        require(p.uuid.matches(id));val root=File(c.noBackupFilesDir.canonicalFile,"nexus-creator-components/$id")
        require(root.canonicalFile==root)
        return listOf("0.signed","0.signed.bak","0.signed.new").any{name->File(root,name).exists()}
    }
    internal fun ordinaryRawHeadPresent(c:Context,head:JSONObject):Boolean{
        val id=head.optString("job")
        if(!p.uuid.matches(id))return false
        val root=File(c.noBackupFilesDir.canonicalFile,"nexus-creator-components/$id")
        if(root.canonicalFile!=root||!root.isDirectory)return false
        return listOf("0.signed","$STEPS.signed").all{name->
            val f=File(root,name)
            f.canonicalFile==f&&(f.isFile||File(f.path+".bak").isFile)
        }
    }

    /** Reuse one actual global view already retained by the ordinary raw
     * curriculum. Only the exact signed request and its enrolled sample page
     * can supply this compact view. No new original transfer or persistent
     * full original copy; the acquired encoder may project it later. */
    internal fun ordinaryRawOverview(c:Context,id:String,requestSha:String,sha:String,signal:CancellationSignal):JSONObject?=
        NexusCreatorDrafts(c,id).exclusive{
            val journal=Journal(c,id,signal=signal)
            val approved=journal.read(0)
            require(this.sha(approved.raw)==requestSha)
            val request=approved.json()
            visualTopology(request)
            val originals=request.getJSONObject("authority").getJSONArray("originals")
            require(originals.length()==1&&originals.getString(0)==sha)
            val windows=request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source").getJSONArray("visualWindows")
            val index=(0 until windows.length()).firstOrNull{i->
                val w=windows.getJSONObject(i);val e=w.getJSONArray("orientedExtent");val r=w.getJSONArray("rect")
                w.getString("originalSha256")==sha&&w.getInt("phase")==0&&r.length()==4&&r.getInt(0)==0&&r.getInt(1)==0&&
                    r.getInt(2)==e.getInt(0)&&r.getInt(3)==e.getInt(1)
            }?:return@exclusive null
            val descriptor=request.getJSONArray("samples").getJSONObject(index)
            val row=if(descriptor.has("sampleSha256")){
                val bytes=NexusCreatorSpans.observed(c.noBackupFilesDir.canonicalFile,id,descriptor.getString("sampleSha256"))
                require(bytes.size.toLong()==descriptor.getLong("sampleBytes")&&this.sha(bytes)==descriptor.getString("sampleSha256"))
                JSONObject(bytes.toString(Charsets.UTF_8))
            }else descriptor
            signal.throwIfCanceled()
            require(row.getJSONArray("evidence").length()==1&&row.getJSONArray("evidence").getString(0)==sha)
            val fields=row.getJSONObject("fields");require(fields.getInt("window")==index)
            val tensor=fields.getJSONObject("originalRgb")
            require(tensor.getJSONArray("shape").toString()=="[1,3,64,64]"&&tensor.getString("dtype")=="f32le")
            val values=tensor.getJSONArray("values");require(values.length()==3*64*64)
            val raw=ByteArray(values.length()){i->values.getInt(i).also{n->require(n in 0..255&&values.getDouble(i)==n.toDouble())}.toByte()}
            val w=windows.getJSONObject(index);val px=this.sha(raw);require(px==w.getString("pixelSha256"))
            val extent=w.getJSONArray("orientedExtent")
            JSONObject().put("source",sha).put("pixelSha256",px).put("extent",JSONArray().put(extent.getInt(1)).put(extent.getInt(0)))
                .put("overviewRgb",p.hex(raw))
        }
    private fun advanceVisualParent(c:Context,approved:JSONObject,journal:Journal,request:Signed,previous:Signed?,signal:CancellationSignal,full:Boolean=false):ByteArray{
        val source=approved.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
        val wanted=source.getJSONObject(if(full)"visualInitialization" else "visualParent")
        if(full)require(approved.getString("profile")=="E08"&&source.getJSONObject("recognitionProfile").getString("id")=="visual-regions-64-v2")
        val id=wanted.getString("job");require(id!=approved.getString("job")&&p.uuid.matches(id))
        return NexusCreatorDrafts(c,id).exclusive{
            val continued=if(previous!=null)continuedComponentParent(c,id,"E08",signal)else null
            val actual=continued?.summary?:visualTerminal(c,id,signal)
            require((full||actual.getString("topology")==visualTopology(approved)||NexusE08PairedGrowth.compatibleParent(actual.optJSONObject(NexusE08PairedGrowth.FIELD),source.optJSONObject(NexusE08PairedGrowth.FIELD)))&&
                actual.getString("requestSha256")==wanted.getString("requestSha256")&&actual.getString("checkpointSha256")==wanted.getString("checkpointSha256")){
                "The completed visual component parent changed."
            }
            val parent=continued?.journal?:Journal(c,id,signal=signal);val initial=continued?.request?:parent.read(0);val checkpoint=continued?.checkpoint?:parent.read(STEPS)
            org.asterion.runtime.InitialAcquisition.advanceRefinedStored(request.raw,request.proof,previous?.raw,previous?.proof,
                journal.publicKey(),journal.spans,NexusCreatorSpans.maximum(approved),initial.raw,initial.proof,checkpoint.raw,checkpoint.proof,parent.spans)
        }
    }
    /** At most one authenticated native slice. No legacy in-memory fallback. */
    internal fun advanceLibraryComponent(c: Context, request: JSONObject, signal: CancellationSignal,
                                         stillApproved: () -> Unit, beforeNewSlice:()->Unit,
                                         progress: (String) -> Unit): JSONObject {
        check(availableLibraryComponent())
        require(request.getString("profile") in setOf("E01", "E02", "E06", "E07", "E08", "E09"))
        return runComponent(c,request,signal,stillApproved,progress,oneStoredSlice=true,beforeNewSlice=beforeNewSlice)
    }

    /** Advance only a known committed native cursor in the same signed job.
     * Caller holds the exact draft/custody leases and still validates whole
     * originals. No path, sample, request or checkpoint comes from the UI. */
    internal fun continueLibraryComponent(c:Context,previous:LibraryCursor,
                                          signal:CancellationSignal,stillApproved:()->Unit,
                                          beforeNewSlice:()->Unit,checkEnrollment:(JSONObject)->Unit,
                                          progress:(String)->Unit):JSONObject {
        check(availableLibraryComponent())
        stillApproved()
        check(libraryComponentPresent(c,previous.job,signal))
        val journal=Journal(c,previous.job,signal=signal)
        val step=journal.head()
        val signed=journal.read(0)
        previous.requireResume(previous.job,step,sha(signed.raw),step?.takeIf{it>0}?.let{sha(journal.read(it).raw)})
        val request=signed.json()
        require(request.getString("profile") in setOf("E01","E02","E06","E07","E08","E09"))
        checkEnrollment(request)
        return runComponent(c,request,signal,stillApproved,progress,oneStoredSlice=true,
            beforeNewSlice=beforeNewSlice,retained=previous)
    }

    /** Storage routing only. The caller still checks lineage, the exact
     * request/owner/digests, evaluation exclusions and native proof before
     * confirming a staged frame. Invalid retained work never starts fresh. */
    internal fun <T> storedSlice(staged:T?,checkRetained:()->Unit,reserveNew:()->Unit,compute:()->T):T{
        if(staged!=null){
            checkRetained()
            return staged
        }
        reserveNew()
        return compute()
    }

    private fun sameLibraryComponent(stored: JSONObject, incoming: JSONObject, signal: CancellationSignal) {
        require(stored.getString("schema") == NexusCreatorSpans.SCHEMA &&
            p.same(stored.getJSONObject("proposal"), incoming.getJSONObject("proposal")))
        val approved = stored.getJSONArray("samples")
        val expected = incoming.getJSONArray("samples")
        require(approved.length() == expected.length())
        for (i in 0 until approved.length()) {
            signal.throwIfCanceled()
            val old = approved.getJSONObject(i)
            val row = expected.getJSONObject(i)
            val pin = NexusSymbolicRequest.sample(incoming, row, check = signal::throwIfCanceled)
            require(old.getString("stage") == row.getString("stage") &&
                p.canonical(old.getJSONArray("evidence")) == p.canonical(row.getJSONArray("evidence")) &&
                old.getString("sampleSha256") == pin.sha && old.getInt("sampleBytes") == pin.bytes) {
                "An approved image observation changed. No sample was substituted."
            }
        }
    }

    fun run(c: Context, request: JSONObject, signal: CancellationSignal, beforeSlice: () -> Unit,
            progress: (String) -> Unit): JSONObject =
        runComponent(c, request, signal, beforeSlice, progress, oneStoredSlice = false)

    private fun runComponent(c: Context, incoming: JSONObject, signal: CancellationSignal, beforeSlice: () -> Unit,
                             progress: (String) -> Unit, oneStoredSlice: Boolean,
                             beforeNewSlice:(()->Unit)?=null,
                             retained:LibraryCursor?=null): JSONObject {
        return NexusTrainingTelemetry.attempt(c,incoming.getString("profile"),incoming.getString("job"),"component-acquisition"){
        val request=incoming
        val id = request.getString("job")
        val canStore = storedAvailable()
        require(!oneStoredSlice||(canStore&&beforeNewSlice!=null))
        require(retained==null||oneStoredSlice)
        if (oneStoredSlice) beforeSlice()
        val maximum=if(canStore)NexusCreatorSpans.approvedMaximum(request) else 0L
        val base=c.noBackupFilesDir.canonicalFile
        if(canStore&&!oneStoredSlice)NexusCreatorSpans.admit(base,id,maximum,signal)
        fun checkRetained(){NexusCreatorSpans.verifyRetained(base,id,maximum,signal)}
        fun reserveNew(){
            checkNotNull(beforeNewSlice)()
            beforeSlice() // Capacity accounting may have outlasted the exact live approval.
        }
        val journal = Journal(c, id,signal=signal)
        signal.throwIfCanceled()
        if(oneStoredSlice&&retained==null){
            val existing=if(journal.head()!=null)journal.read(0)else journal.staged(0)
            val authority=request.getJSONObject("authority")
            if(existing==null){
                authority.put(NexusTrainingAcceleration.FIELD,NexusTrainingAcceleration.MODE)
                // Studio Voice has tens of millions of admitted values and
                // exact spectral objectives: the tiny default work allowance
                // cannot even finish its first native slice. Use the existing
                // storage-derived signed ceiling, only on new enrollment.
                if(NexusSymbolicRequest.studioVoiceComponent(request)){
                    // The native output meter includes every persisted
                    // intermediate, not merely the live Adam checkpoint.
                    if(maximum<NexusVoiceLibraryFoundation.minimumStorageForRequest(request))
                        throw NexusCreatorSpans.StorageUnavailable()
                    NexusLearningExperiment.ensureTextCapacityWork(request,false)
                }
            }else{
                // Preserve an orphaned or witnessed request's exact numerical
                // policy. A new APK cannot silently re-enroll its predecessor.
                authority.remove(NexusTrainingAcceleration.FIELD)
                existing.json().getJSONObject("authority").opt(NexusTrainingAcceleration.FIELD)?.let{
                    authority.put(NexusTrainingAcceleration.FIELD,it)
                }
            }
            NexusTrainingAcceleration.bind(request)
        }
        if (journal.head() == null) {
            require(retained==null){"The witnessed Library request cannot be enrolled again."}
            val orphan = journal.staged(0)
            if (orphan != null) {
                require(sameSelection(orphan.json(), request))
                if (oneStoredSlice) {
                    checkRetained()
                    sameLibraryComponent(orphan.json(),request,signal)
                    beforeSlice()
                }
                journal.commit(0, orphan)
            } else {
                if(oneStoredSlice)reserveNew()
                val selected = if (canStore) NexusCreatorSpans(journal.spans).stage(request, signal::throwIfCanceled)
                    else request
                val raw = NexusSymbolicRequest.encodeComponent(selected,setOf(NexusWritingLibrarySamples.STAGE,NexusE08VisualSamples.STAGE))
                require(raw.size <= (if (selected.getString("schema") == NexusCreatorSpans.SCHEMA) REQUEST else 1 shl 20))
                signal.throwIfCanceled()
                beforeSlice()
                enroll()
                val signed = sign(raw)
                if (oneStoredSlice) beforeSlice()
                journal.commit(0, signed)
            }
        }
        var step = checkNotNull(journal.head())
        val head = open(journal, step, id)
        val approved = head.request.json()
        require(sameSelection(approved, request)) { "The authorized original selection or study changed" }
        val raw = head.request.raw
        val stored = approved.getString("schema") == NexusCreatorSpans.SCHEMA
        require(!oneStoredSlice || stored)
        if (retained!=null) {
            // open() has already authenticated step zero, each signed
            // predecessor, every sample span and the last native state.
            retained.requireResume(id,step,sha(raw),head.previous?.let{sha(it.raw)})
        } else if (oneStoredSlice) sameLibraryComponent(approved,request,signal)
        val method = if (stored) storedBridge("advanceStored") else bridge()
        var previous = head.previous
        val key = journal.publicKey()
        val requestSha = sha(raw); val keySha = sha(key.encoded)
        var summary = head.summary
        val deadline = android.os.SystemClock.elapsedRealtime() + 180000L
        val until = if (oneStoredSlice) minOf(STEPS, step + SLICE) else STEPS
        while (step < until && android.os.SystemClock.elapsedRealtime() < deadline) {
            signal.throwIfCanceled()
            beforeSlice()
            val next = step + SLICE
            val pending = journal.staged(next)
            progress(if(oneStoredSlice&&pending!=null)"Private component study · step ${next}/${STEPS} · confirming saved checkpoint"
                else "Private component study · step ${step}/${STEPS}")
            fun runNative():ByteArray=if(approved.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source").has("visualParent")){
                require(stored&&oneStoredSlice);advanceVisualParent(c,approved,journal,head.request,previous,signal)
            }else if(approved.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source").has("componentCreatorParent")){
                require(stored&&oneStoredSlice);advanceCreatorStructureParent(c,approved,journal,head.request,previous,signal)
            }else if(approved.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source").has("componentWritingParent")){
                require(stored&&oneStoredSlice);advanceWritingParent(c,approved,journal,head.request,previous,signal)
            }else if(approved.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source").has("componentAcousticParent")){
                require(stored&&oneStoredSlice)
                advanceAcousticParent(c,approved,journal,head.request,previous,signal)
            }else if(stored)
                method.invoke(null,raw,head.request.proof,previous?.raw,previous?.proof,key,
                    journal.spans,NexusCreatorSpans.maximum(approved)) as ByteArray
                else method.invoke(null,raw,head.request.proof,previous?.raw,previous?.proof,key) as ByteArray
            val deviceStart=if(oneStoredSlice&&pending==null)NexusTrainingTelemetry.sample(c)else null
            val bytes=if(oneStoredSlice)storedSlice(pending?.raw,::checkRetained,::reserveNew,::runNative)
                else pending?.raw?:runNative()
            require(bytes.size in 1..RESULT)
            signal.throwIfCanceled()
            beforeSlice()
            val decoded=NexusJournalWire.decode(bytes,if(stored) RESULT else 2 shl 20)
            val result = checkProgress(approved, decoded,
                requestSha, keySha, previous?.let { sha(it.raw) }, next)
            if (stored) require(result.getJSONObject("lastObservation").getBoolean("reportedOrdinalMatches")) {
                "This runtime reported the wrong sample; no learning receipt was committed"
            }
            val signed = pending ?: sign(bytes)
            if (stored) verifyStored(journal, head.request, signed)
            if (oneStoredSlice) beforeSlice()
            journal.commit(next, signed)
            if(deviceStart!=null)runCatching{NexusTrainingTelemetry.retain(c,approved.getString("profile"),id,next.toLong(),
                NexusTrainingTelemetry.privateCost(NexusTrainingTelemetry.interval(deviceStart,NexusTrainingTelemetry.sample(c),(next-step).toLong()),decoded,approved))}
            previous = signed
            step = next
            summary = result.put("digest", sha(bytes))
        }
        return@attempt checkNotNull(summary)
        }
    }
}
