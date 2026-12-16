package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.CancellationSignal
import android.util.AtomicFile
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import org.asterion.runtime.NativePackage
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

/** A separate construction exercise. It never opens a comparison case, uses a
 * qualification output as teaching material or changes activation decisions. */
internal object NexusArtComparison {
    private val p=NexusCorpusProtocol
    private val store=NexusIntegratedExecutables
    class Trial(val pin:NexusPrivateReviewSource.Binding,val samples:List<NexusImageComparison.Completed>,
                val pair:JSONObject,val prediction:JSONObject,val personalDigest:String?)
    private fun privateFile(c:Context,profile:String):AtomicFile {
        require(profile in setOf("E01","E02"))
        return AtomicFile(File(c.noBackupFilesDir,"nexus-personal-art-$profile.json"))
    }
    private fun read(input:java.io.InputStream,signal:CancellationSignal):JSONObject=input.use{
        val out=ByteArrayOutputStream()
        val block=ByteArray(32768)
        while(true){
            signal.throwIfCanceled()
            val n=it.read(block)
            if(n<0)break
            require(n>0&&out.size()+n<=1024*1024){"Comparison bank exceeds one MiB"}
            out.write(block,0,n)
        }
        JSONObject(out.toString("UTF-8"))
    }
    private fun personal(c:Context,profile:String,signal:CancellationSignal):JSONObject {
        val file=privateFile(c,profile)
        val input=try{file.openRead()}catch(e:java.io.FileNotFoundException){
            if(file.baseFile.exists())throw e
            return JSONObject().put("body",JSONObject().put("schema","asterion.art-comparisons/1")
                .put("regime","original-creation").put("profile",profile).put("criterion","preference").put("pairs",JSONArray()))
        }
        return read(input,signal).also{require(it.getJSONObject("body").getString("criterion")=="preference")}
    }
    private fun measured(sample:NexusImageComparison.Completed,seed:String):JSONObject{
        val bytes=ByteArray(4096)
        sample.pixels.forEachIndexed{i,pixel->
            bytes[4*i]=(pixel ushr 16).toByte();bytes[4*i+1]=(pixel ushr 8).toByte()
            bytes[4*i+2]=pixel.toByte();bytes[4*i+3]=(pixel ushr 24).toByte()
        }
        return JSONObject().put("sha256",sample.sha).put("rgba",p.hex(bytes)).put("seed",seed)
            .put("width",sample.width).put("height",sample.height)
    }
    fun draw(c:Context,profile:String,text:String,uri:Uri?,signal:CancellationSignal):Trial=store.learningLease(c,profile){
        NexusPhoneBudget.ready(c,signal)
        val brief=text.trim()
        require(brief.isNotEmpty()&&p.utf8(brief).size<=46)
        val pin=checkNotNull(store.current(c,profile,signal)){"Acquire an operational edition first"}.binding
        val bank=if(uri==null)personal(c,profile,signal)else{
            require(uri.scheme=="content")
            read(checkNotNull(c.contentResolver.openInputStream(uri)),signal).also{
                require(it.getJSONObject("body").getString("criterion") in setOf("composition","lighting","style-coherence"))
            }
        }
        val criterion=bank.getJSONObject("body").getString("criterion")
        val admission=store.retained(c,pin).admission
        val options=p.copy(admission.trust).put("compute",true).put("edit",false)
            .put("revision",pin.revision).put("preservedBaselineSha256",pin.sha)
        if(uri!=null)options.put("competenceAuthorities",checkNotNull(store.evaluatorTrust(c,profile)){
            "Enroll the independent reviewer before using their bank"
        })
        NexusNativeTaskOptions.applyOpeningGrant(options,admission)
        NexusNativeHost.initialize(c)
        NativePackage.openEmbedded(store.file(c,pin),options.toString(),NexusNativeHost.workspaceLibrary(c)).use{native->
            signal.setOnCancelListener(native::cancel)
            try{
                val seeds=List(2){p.digest(UUID.randomUUID().toString())}
                val samples=seeds.map{seed->
                    signal.throwIfCanceled()
                    NexusImageComparison.complete(native,pin,brief,seed)
                }
                val family=p.digest(brief.lowercase().replace(Regex("\\s+")," "))
                val pair=JSONObject().put("family",family).put("revision",pin.revision).put("producer",pin.sha)
                    .put("left",measured(samples[0],seeds[0])).put("right",measured(samples[1],seeds[1]))
                val query=JSONObject().put("method","nativeArtComparison").put("expected",pin.revision)
                    .put("criterion",criterion).put("pair",pair).put("bank",bank)
                signal.throwIfCanceled()
                val receipt=JSONObject(native.request(query.toString()))
                require(receipt.getString("schema")=="asterion.art-contrast/1"&&receipt.getString("revision")==pin.revision&&
                    receipt.getString("criterion")==criterion&&receipt.getBoolean("personal")==(uri==null)&&
                    !receipt.getBoolean("independentQualification")&&!receipt.getBoolean("published"))
                Trial(pin,samples,pair,receipt,if(uri==null)p.digest(bank)else null)
            }finally{signal.setOnCancelListener(null)}
        }
    }

    fun record(c:Context,trial:Trial,choice:String,signal:CancellationSignal)=store.learningLease(c,trial.pin.profile){
        require(choice in setOf("left","right","tie"))
        val bank=personal(c,trial.pin.profile,signal)
        require(p.digest(bank)==trial.personalDigest){"The preference history changed. Generate a fresh pair."}
        val rows=bank.getJSONObject("body").getJSONArray("pairs")
        require(rows.length()<48){"Personal bank full. Current comparisons remain available."}
        rows.put(p.copy(trial.pair).put("choice",choice))
        val bytes=p.utf8(bank.toString())
        require(bytes.size<=1024*1024&&NexusPhoneBudget.spendable(c.noBackupFilesDir)>=bytes.size)
        signal.throwIfCanceled()
        val file=privateFile(c,trial.pin.profile)
        val output=file.startWrite()
        try{
            output.write(bytes)
            signal.throwIfCanceled()
            file.finishWrite(output)
        }catch(e:Throwable){file.failWrite(output);throw e}
        require(p.same(bank,personal(c,trial.pin.profile,CancellationSignal())))
    }
}

@Composable
internal fun NexusArtComparisonUi(profile:String){
    val c=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    var expanded by remember(profile){mutableStateOf(false)}
    var brief by remember(profile){mutableStateOf("")}
    var trial by remember(profile){mutableStateOf<NexusArtComparison.Trial?>(null)}
    var active by remember(profile){mutableStateOf<CancellationSignal?>(null)}
    var reveal by remember(profile){mutableStateOf(false)}
    var message by remember(profile){mutableStateOf("")}
    DisposableEffect(profile){onDispose{active?.cancel()}}
    fun run(block:suspend (CancellationSignal)->Unit){
        val signal=CancellationSignal()
        active=signal;message=""
        scope.launch{
            try{block(signal)}
            catch(e:CancellationException){throw e}
            catch(e:Exception){message=e.message?:"Comparison stopped"}
            finally{active=null}
        }
    }
    fun draw(uri:Uri?)=run{signal->
        val text=brief
        trial=null;reveal=false
        trial=withContext(Dispatchers.IO){NexusArtComparison.draw(c,profile,text,uri,signal)}
        reveal=uri!=null
    }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->if(uri!=null)draw(uri)}
    TextButton(onClick={expanded=!expanded}){Text(if(expanded)"Hide preference preview" else "Compare small image previews")}
    if(!expanded)return
    Text("Optional: compare two small previews to teach Nexus your preferences. These are not finished images. Your choice stays on this phone.")
    val fits=brief.toByteArray(Charsets.UTF_8).size<=46
    OutlinedTextField(brief,{brief=it;trial=null},label={Text("Short prompt")},enabled=active==null,
        isError=!fits,supportingText=if(fits)null else {{Text("Shorten the prompt for this preview.")}})
    val ready=active==null&&brief.isNotBlank()&&fits
    Button(enabled=ready,onClick={draw(null)}){Text("Generate personal comparison")}
    Text("A separate signed bank from an enrolled evaluator can teach composition, lighting or stylistic coherence for this comparison. Only use material approved for critic training. No choice changes release status.")
    OutlinedButton(enabled=ready,onClick={picker.launch(arrayOf("application/json"))}){Text("Compare with signed reviewer bank")}
    if(active!=null)TextButton(onClick={active?.cancel()}){Text("Cancel comparison")}
    trial?.let{t->
        Row{
            t.samples.forEachIndexed{i,s->
                val image=remember(s){Bitmap.createBitmap(s.pixels,32,32,Bitmap.Config.ARGB_8888).asImageBitmap()}
                Image(image,if(i==0)"Left result" else "Right result",Modifier.weight(1f).aspectRatio(1f))
            }
        }
        if(!reveal){
            Row{
                for(choice in listOf("left","tie","right")){
                    TextButton(enabled=active==null&&t.prediction.getInt("groups")<48,onClick={run{signal->
                        withContext(Dispatchers.IO){NexusArtComparison.record(c,t,choice,signal)}
                        reveal=true;message="Saved for future personal comparisons."
                    }}){Text("Save $choice")}
                }
            }
            TextButton(enabled=active==null,onClick={reveal=true}){Text("Reveal prediction without saving")}
        }else{
            val r=t.prediction
            Text("Prior ${r.getString("criterion")} judgments · ${r.getInt("groups")} groups · ${r.getString("choice")}")
            val folds=r.optJSONObject("familyHoldouts")
            if(folds==null)Text("At least four distinct groups are needed.")
            else Text("Leaving one group out · ${folds.getInt("agree")} agree · ${folds.getInt("missOrAbstain")} missed or undecided · ${folds.getInt("ties")} ties. Uncalibrated.")
        }
    }
    if(message.isNotEmpty())Text(message)
}
