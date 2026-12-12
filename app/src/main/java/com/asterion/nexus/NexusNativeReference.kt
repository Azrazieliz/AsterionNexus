package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import org.asterion.runtime.NativePackage
import org.asterion.runtime.PortraitReferenceWorkspace
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest

/** Score-free reviewer host. The owner selects a distinct signed reviewer,
 * a separately authorized exact source pair and actual native dependencies.
 * The reviewer never opens the producer's prediction package or scores as
 * its assigned presentation. Native code verifies the independent signer. */
internal object NexusNativeReference{
    private val P=NexusCorpusProtocol
    private const val MIB=1024L*1024
    data class Grant(val trust:NexusNativeTaskOptions.Admission,val namespace:String,val revision:String,
        val publicKey:String,val config:JSONObject,val previewBytes:Long,val displaySide:Int,val identity:String){
        val planId:String get()=config.getJSONObject("plans").keys().next()
        val plan:JSONObject get()=config.getJSONObject("plans").getJSONObject(planId)
    }
    private fun exact(row:JSONObject,fields:Set<String>){require(row.keys().asSequence().toSet()==fields){"Incomplete or unexpected independent review fields"}}
    private fun positive(j:JSONObject,k:String,max:Long=Long.MAX_VALUE)=NexusNativeTaskOptions.positiveInteger(j,k).also{require(it<=max)}
    /** Selection may be followed by minutes of document picking or copying.
     * Each original has its own rights window in addition to the pair's. */
    internal fun requireCurrent(plan:JSONObject,now:Long=System.currentTimeMillis()/1000){
        fun checkWindow(row:JSONObject,label:String){
            fun second(key:String):Long=when(val value=row.get(key)){
                is Int->value.toLong()
                is Long->value
                else->throw IllegalArgumentException("Invalid "+label+" time")
            }
            require(second("notBefore")<=now&&now<second("expires")){
                "The "+label+" is not currently authorized. Select a current reviewer opening."
            }
        }
        checkWindow(plan,"review plan")
        val sources=plan.getJSONObject("originals")
        checkWindow(sources.getJSONObject("left"),"left original")
        checkWindow(sources.getJSONObject("right"),"right original")
    }
    fun parse(text:String):Grant{
        val j=JSONObject(text)
        exact(j,setOf("trust","namespace","revision","publicKey","portraitReference","maximumPreviewBytes","maximumDisplaySide"))
        val t=NexusNativeTaskOptions.parse(j.getJSONObject("trust").toString())
        val namespace=P.text(j,"namespace",256)
        val revision=P.text(j,"revision",64);require(P.sha.matches(revision))
        val pub=P.text(j,"publicKey",64).lowercase();require(P.sha.matches(pub))
        val roots=t.trust.getJSONObject("trustedKeys").getJSONArray(namespace)
        val revoked=t.trust.optJSONArray("revokedKeys")
        require((0 until roots.length()).any{roots.getString(it).equals(pub,true)}&&
            (0 until (revoked?.length()?:0)).none{revoked!!.getString(it).equals(pub,true)}){"Independent reviewer key not approved"}
        val q=j.getJSONObject("portraitReference")
        exact(q,setOf("reviewGrant","evaluationGrant","consumerNamespace","maximumOriginalBytes","maximumFileBytes",
            "maximumReadWork","maximumStateBytes","maximumJournalBytes","plans"))
        require(q.get("reviewGrant")==true&&q.get("evaluationGrant")==true)
        val consumer=P.text(q,"consumerNamespace",256);require(consumer!=namespace)
        val originals=positive(q,"maximumOriginalBytes",1L shl 34)
        positive(q,"maximumFileBytes",64*MIB);positive(q,"maximumReadWork")
        require(positive(q,"maximumJournalBytes",t.maximumStoreBytes)>=positive(q,"maximumStateBytes",64*MIB))
        val plans=q.getJSONObject("plans")
        require(plans.length()==1){"Select one exact separately authorized independent pair per review opening"}
        val id=plans.keys().next();require(id.matches(Regex("[A-Za-z0-9._:-]{1,256}")))
        val plan=plans.getJSONObject(id)
        exact(plan,setOf("sourcePair","reviewMasks","originals","sourceWork","excludedPredictionProducer",
            "consumer","partition","notBefore","expires"))
        require(plan.getString("consumer")==consumer&&plan.getString("partition") in setOf("fit","selection","evaluation"))
        P.text(plan,"sourceWork",4096)
        val producer=plan.getJSONObject("excludedPredictionProducer")
        exact(producer,setOf("namespace","revision"))
        require(producer.getString("namespace")!=namespace&&P.sha.matches(producer.getString("revision")))
        requireCurrent(plan)
        val pair=plan.getJSONObject("sourcePair")
        val masks=plan.getJSONObject("reviewMasks")
        val input=plan.getJSONObject("originals")
        for(row in listOf(pair,masks,input))exact(row,setOf("left","right"))
        var total=0L
        for(side in listOf("left","right")){
            val region=pair.getJSONObject(side)
            exact(region,setOf("sha256","region","maskDigest"))
            require(P.sha.matches(region.getString("sha256"))&&P.sha.matches(region.getString("maskDigest"))&&region.getLong("region")>=0)
            val mask=masks.getJSONObject(side)
            exact(mask,setOf("schema","frame","shape","values","digest"))
            require(mask.getString("schema")=="asterion.grounded-review-mask/2"&&
                mask.getString("frame")=="E08-perception-grid"&&mask.getString("digest")==region.getString("maskDigest"))
            val source=input.getJSONObject(side)
            exact(source,setOf("resource","expires","notBefore","rightsReceipt","sha256","purposes","groups","bytes","mime","provenance"))
            require(source.getString("sha256")==region.getString("sha256")&&source.getString("mime").startsWith("image/"))
            P.text(source,"rightsReceipt",8192);source.getJSONObject("resource")
            val purposes=source.getJSONArray("purposes")
            require((0 until purposes.length()).any{purposes.getString(it)=="recognition-calibration"})
            require(source.getJSONArray("groups").length() in 1..4096)
            total=Math.addExact(total,positive(source,"bytes",originals))
        }
        require(total<=originals&&pair.getJSONObject("left").getString("sha256")!=pair.getJSONObject("right").getString("sha256"))
        val preview=positive(j,"maximumPreviewBytes",originals)
        val display=positive(j,"maximumDisplaySide",4096);require(display>=256)
        return Grant(t,namespace,revision,pub,P.copy(q),preview,display.toInt(),P.digest(j))
    }
    fun matchMaterial(g:Grant,material:JSONObject){
        requireCurrent(g.plan)
        exact(material,setOf("sourcePair","reviewMasks","predictionScoresSupplied"))
        require(material.get("predictionScoresSupplied")==false&&
            P.same(g.plan.getJSONObject("sourcePair"),material.getJSONObject("sourcePair"))&&
            P.same(g.plan.getJSONObject("reviewMasks"),material.getJSONObject("reviewMasks"))){
            "Score-free review material differs from the exact assigned pair and regions"
        }
    }
    private fun root(c:Context,g:Grant)=File(c.noBackupFilesDir,"asterion-native-independent-reference/"+g.identity).canonicalFile.also{
        check(it.isDirectory||it.mkdirs()||it.isDirectory)
    }
    fun retainedMaterial(c:Context):List<File>{
        val base=File(c.noBackupFilesDir,"asterion-native-research").canonicalFile
        return base.listFiles().orEmpty().filter{it.isDirectory&&P.sha.matches(it.name)&&it.canonicalFile.parentFile==base}
            .flatMap{dir->
                val folder=File(dir,"independent-review-material").canonicalFile
                if(folder.parentFile!=dir.canonicalFile)emptyList()else folder.listFiles().orEmpty().filter{
                    it.isFile&&P.sha.matches(it.name.removeSuffix(".json"))&&it.extension=="json"&&it.length() in 1..(16*MIB)&&it.canonicalFile.parentFile==folder
                }.toList()
            }.sortedBy{it.name}
    }
    fun workingPackage(c:Context,g:Grant)=File(c.filesDir,"asterion-documents/reference-"+g.revision+".asterion").canonicalFile
    private fun verify(c:Context,file:File,g:Grant){
        NexusNativeHost.initialize(c)
        NativePackage(file,g.trust.trust.toString()).use{runtime->
            val cap=JSONObject(runtime.request("{\"method\":\"capabilities\"}"))
            require(cap.getString("namespace")==g.namespace&&cap.getString("revision")==g.revision&&
                cap.getString("authority")=="Authorized"){"Independent reviewer is not the selected authorized signed revision"}
        }
    }
    fun adopt(c:Context,uri:Uri,g:Grant,signal:CancellationSignal):File{
        require(uri.scheme=="content")
        requireCurrent(g.plan)
        val destination=workingPackage(c,g);val dir=destination.parentFile!!
        check(dir.isDirectory||dir.mkdirs()||dir.isDirectory)
        require(destination.parentFile==File(c.filesDir,"asterion-documents").canonicalFile&&!destination.exists()){
            "Exact reviewer working copy already exists; reopen it instead"
        }
        val tmp=File.createTempFile("independent-reviewer-",".part",dir)
        try{
            val max=dir.usableSpace/2;require(max>0)
            val fd=c.contentResolver.openFileDescriptor(uri,"r",signal)?:throw IOException("Selected reviewer unavailable")
            ParcelFileDescriptor.AutoCloseInputStream(fd).use{input->
                tmp.outputStream().use{output->
                    val block=ByteArray(128*1024);var total=0L
                    while(true){
                        signal.throwIfCanceled()
                        val n=input.read(block);if(n<0)break
                        require(n>0&&n<=max-total){"Reviewer package exceeds available space"}
                        output.write(block,0,n);total+=n
                    }
                    output.fd.sync()
                }
            }
            verify(c,tmp,g);signal.throwIfCanceled()
            requireCurrent(g.plan)
            java.nio.file.Files.move(tmp.toPath(),destination.toPath())
            return destination
        }finally{tmp.delete()}
    }
    fun open(c:Context,g:Grant,material:JSONObject,key:Uri,dependencies:List<Uri>,signal:CancellationSignal):NexusNativeResearch.Session{
        matchMaterial(g,material)
        val target=workingPackage(c,g)
        require(target.isFile&&target.parentFile==File(c.filesDir,"asterion-documents").canonicalFile)
        verify(c,target,g)
        requireCurrent(g.plan)
        val signer=NexusNativeResearch.hostSigner(c,key,g.publicKey,signal)
        val resources=ArrayList<Closeable>();var runtime:NativePackage?=null
        try{
            val seed=NexusNativeResearch.packageSigner(c,key,signal);resources.add(seed)
            val pins=NexusNativeTaskOptions.DependencyPins.open(c,dependencies,signal);resources.add(pins)
            val dir=root(c,g);val journal=File(dir,"journal").canonicalFile
            check(journal.parentFile==dir&&(journal.isDirectory||journal.mkdirs()||journal.isDirectory))
            val config=P.copy(g.config).put("journal",journal.path)
            val task=NexusNativeTaskOptions.durable(c,g.revision,g.trust)
                .put("taskGrant",false).put("executionAuthorized",false).put("portraitReference",config)
            val options=P.copy(g.trust.trust).put("compute",true).put("edit",true).put("revision",g.revision)
                .put("signingKeyFile","/proc/self/fd/"+seed.fd).put("taskRuntime",task)
            if(dependencies.isNotEmpty())options.put("dependencies",pins.bindings)
            NexusNativeHost.configureTrustedCompute(c,options,g.trust)
            signal.throwIfCanceled()
            requireCurrent(g.plan)
            val actual=PortraitReferenceWorkspace.WorkspaceGrant(target,options,g.publicKey,signer,g.previewBytes,g.displaySide){receipt->
                retainReceipt(dir,journal,receipt)
            }.open(target,false)
            runtime=actual
            signal.setOnCancelListener(actual::cancel)
            try{
                val cap=JSONObject(actual.request("{\"method\":\"capabilities\"}"))
                require(cap.getString("namespace")==g.namespace&&cap.getString("revision")==g.revision&&
                    cap.getString("authority")=="Authorized"&&cap.getBoolean("edit"))
                signal.throwIfCanceled()
                requireCurrent(g.plan)
                return NexusNativeResearch.Session(actual,resources.asReversed().toList())
            }finally{signal.setOnCancelListener(null)}
        }catch(e:Throwable){
            try{runtime?.close()}catch(close:Throwable){e.addSuppressed(close)}
            for(resource in resources.asReversed())try{resource.close()}catch(close:Throwable){e.addSuppressed(close)}
            throw e
        }
    }
    private fun sha(file:File):String{
        val digest=MessageDigest.getInstance("SHA-256")
        file.inputStream().use{input->
            val buffer=ByteArray(128*1024)
            while(true){val n=input.read(buffer);if(n<0)break;if(n>0)digest.update(buffer,0,n)}
        }
        return P.hex(digest.digest())
    }
    private fun retainReceipt(root:File,journal:File,receipt:JSONObject){
        require(receipt.getString("protocol")=="asterion.native-portrait-reference/1"&&!receipt.getBoolean("canonicalWrite"))
        val row=P.copy(receipt)
        when(receipt.getString("state")){
            "unresolved"->require(!receipt.getBoolean("labelSupplied"))
            "independently-adjudicated"->{
                require(!receipt.getBoolean("calibrationAccepted"))
                val file=File(receipt.getString("path")).canonicalFile
                require(file.isFile&&file.path.startsWith(journal.path+File.separator)&&file.length() in 1..(64*MIB))
                row.put("packageSha256",sha(file)).put("packageBytes",file.length())
            }
            else->throw IOException("Unexpected independent adjudication state")
        }
        val folder=File(root,"receipts").canonicalFile
        check(folder.parentFile==root&&(folder.isDirectory||folder.mkdirs()||folder.isDirectory))
        val file=File(folder,P.digest(row)+".json")
        val encoded=P.canonical(row)
        if(file.exists()){require(file.readText()==encoded);return}
        val tmp=File.createTempFile("reference-",".part",folder)
        try{
            FileOutputStream(tmp).use{it.write(P.utf8(encoded));it.fd.sync()}
            java.nio.file.Files.move(tmp.toPath(),file.toPath())
        }finally{tmp.delete()}
    }
}
