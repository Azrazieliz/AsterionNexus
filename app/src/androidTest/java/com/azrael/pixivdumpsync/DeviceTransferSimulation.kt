package com.azrael.pixivdumpsync

import android.app.Instrumentation
import android.os.Bundle
import android.util.Log
import com.asterion.videoflow.NativeMediaDownloader
import com.asterion.videoflow.EmbeddedYtDlpMetadata
import com.asterion.videoflow.EmbeddedYtDlpTransfer
import com.asterion.videoflow.LegacyYtDlpTransfer
import com.asterion.videoflow.VideoExtractorVersion
import com.asterion.nexus.NexusRegistry
import com.asterion.nexus.NexusOriginalStore
import com.asterion.nexus.NexusLibraryProvider
import com.asterion.nexus.NexusCloudRetention
import java.security.MessageDigest
import com.chaquo.python.Python
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.concurrent.thread

/**
 * Real phonepilot Android emulator test (not a mocked transfer).
 * Runs a controlled first-party HTTP server inside the emulator and executes
 * the same native downloader and embedded Chaquopy yt-dlp paths as VideoFlow.
 * Never contacts external adult providers, user accounts or unrelated media.
 */
class DeviceTransferSimulation:Instrumentation() {
    // Instrumentation.onCreate is a no-op: explicitly start the runner thread.
    // Otherwise onStart is never invoked, `am instrument -w` hangs until
    // the CI timeout, and no native/Python transfer is actually tested.
    private var isolatedFixture:Bundle?=null
    private var offlineRepairs:Bundle?=null
    private val legacyNexusArguments=setOf("nexus_offline_repairs","nexus_expected_revision",
        "nexus_cache_restart","nexus_live_adaptive","nexus_archive_fixture","nexus_seven_zip_fixture",
        "nexus_pdf_fixture","nexus_correction_fixture","nexus_creator_fixture")
    private var cacheRestart=false
    private var liveAdaptive=false
    private var archiveFixture=false
    private var sevenZipFixture=false
    private var pdfFixture=false
    private var correctionFixture=false
    private var creatorFixture=false
    override fun onCreate(arguments:Bundle?) {
        super.onCreate(arguments)
        // A new selector, its companion-only key, or an unrecognized Nexus
        // argument is resolved only by the strict isolated dispatcher.
        // Match presence, not a truthy value, so malformed requests cannot
        // fall through to either the legacy selector or a live branch.
        if(arguments!=null&&arguments.keySet().any{it.startsWith("nexus_")&&it !in legacyNexusArguments}){
            isolatedFixture=Bundle(arguments)
            start()
            return
        }
        // A missing/invalid companion argument must never fall through into
        // the general downloader simulation (or any of its live branches).
        if(arguments!=null && (arguments.containsKey("nexus_offline_repairs") ||
            arguments.containsKey("nexus_expected_revision"))){
            offlineRepairs=Bundle(arguments)
            start()
            return
        }
        cacheRestart=arguments?.getString("nexus_cache_restart")=="true"
        liveAdaptive=arguments?.getString("nexus_live_adaptive")=="true"
        archiveFixture=arguments?.getString("nexus_archive_fixture")=="true"
        sevenZipFixture=arguments?.getString("nexus_seven_zip_fixture")=="true"
        pdfFixture=arguments?.getString("nexus_pdf_fixture")=="true"
        correctionFixture=arguments?.getString("nexus_correction_fixture")=="true"
        creatorFixture=arguments?.getString("nexus_creator_fixture")=="true"
        start()
    }
    private fun reportFailure(t:Throwable){
        val chain=generateSequence(t){it.cause}.take(8).joinToString(" | "){
            it.javaClass.simpleName+": "+it.message.orEmpty().take(240)
        }
        val location=generateSequence(t){it.cause}.flatMap{it.stackTrace.asSequence()}
            .filter{it.className.startsWith("com.")}.take(5).joinToString(" <- ")
        Log.e("ASTERION_SIM","SIMULATION FAILED",t)
        status("FAIL "+chain+" at "+location)
        finish(-1,Bundle().apply{putString("error",chain);putString("location",location)})
    }
    private fun status(message:String){
        Log.i("ASTERION_SIM","AST_SIM: "+message)
        sendStatus(0,Bundle().apply{
            putString(Instrumentation.REPORT_KEY_STREAMRESULT,
                "AST_SIM: "+message+"\n")
        })
    }
    override fun onStart(){
        Log.i("ASTERION_SIM","AST_SIM: INSTRUMENTATION_ON_START")
        super.onStart()
        isolatedFixture?.let { args ->
            try{
                require(args.getString("nexus_expected_revision").orEmpty().matches(Regex("[0-9a-f]{40}"))){
                    "An exact source revision is required for an isolated fixture"
                }
                val keys=args.keySet().filter{it.startsWith("nexus_")}.toSet()
                val pass=when(keys){
                    setOf("nexus_offline_navigation","nexus_expected_revision","nexus_expected_font_scale")->{
                        require(args.getString("nexus_offline_navigation")=="true"){"Invalid coordinate fixture selector"}
                        com.asterion.nexus.NexusOfflineNavigationIntegrationFixture.run(this,args,::status)
                        "NEXUS_OFFLINE_COORDINATE_NAVIGATION_PASS"
                    }
                    setOf("nexus_gallery_receipt_recovery","nexus_expected_revision")->{
                        require(args.getString("nexus_gallery_receipt_recovery")=="true"){"Invalid gallery receipt fixture selector"}
                        com.azrael.galleryflow.NexusGalleryReceiptRecoveryFixture.run(this,args,::status)
                        "NEXUS_OFFLINE_GALLERY_RECEIPT_RECOVERY_PASS"
                    }
                    setOf("nexus_visual_library_fixture","nexus_expected_revision")->{
                        require(args.getString("nexus_visual_library_fixture")=="true"){"Invalid visual Library fixture selector"}
                        com.asterion.nexus.NexusVisualLessonLibraryFixture.run(this,args,::status)
                        "NEXUS_OFFLINE_VISUAL_LIBRARY_PASS"
                    }
                    setOf("nexus_art_output_fixture","nexus_expected_revision")->{
                        require(args.getString("nexus_art_output_fixture")=="true"){"Invalid art output fixture selector"}
                        com.asterion.nexus.NexusArtOutputFixture.run(this,args,::status)
                        "NEXUS_OFFLINE_ART_OUTPUT_PREVIEW_PASS"
                    }
                    com.asterion.nexus.NexusRetainedCanvasReadbackFixture.KEYS->{
                        com.asterion.nexus.NexusRetainedCanvasReadbackFixture.run(this,args,::status)
                        "NEXUS_OFFLINE_VISUAL_RETAINED_READBACK_PASS"
                    }
                    else->error("Unsupported or mixed isolated fixture arguments")
                }
                status(pass)
                finish(0,Bundle().apply{putString("result",pass)})
            }catch(t:Throwable){reportFailure(t)}
            return
        }
        offlineRepairs?.let { args ->
            try {
                OfflineRepairSimulation.run(this,args,::status)
                status(OfflineRepairSimulation.PASS)
                finish(0,Bundle().apply{putString("result",OfflineRepairSimulation.PASS)})
            } catch(t:Throwable) { reportFailure(t) }
            return
        }
        if(creatorFixture){
            try{
                com.asterion.nexus.NexusCreatorInstrumentedTest.verify(this,::status)
                finish(0,Bundle().apply{putString("result","NEXUS_CREATOR_FIXTURE_PASS")})
            }catch(t:Throwable){reportFailure(t)}
            return
        }
        if(correctionFixture){
            try{
                com.asterion.nexus.NexusNativePreviewRestorationTest.verify(this,::status)
                finish(0,Bundle().apply{putString("result","NEXUS_CORRECTION_FIXTURE_PASS")})
            }catch(t:Throwable){reportFailure(t)}
            return
        }
        if(pdfFixture){
            try{
                com.asterion.nexus.NexusPdfReferenceFixture.verify(targetContext)
                status("NATIVE_PDF_REFERENCE_FIXTURE_PASS")
                finish(0,Bundle().apply{putString("result","NATIVE_PDF_REFERENCE_FIXTURE_PASS")})
            }catch(t:Throwable){reportFailure(t)}
            return
        }
        if(archiveFixture){
            try{
                com.asterion.nexus.NexusRar5DecodeTest.verify(targetContext)
                status("NATIVE_RAR5_FIXTURE_PASS")
                finish(0,Bundle().apply{putString("result","NATIVE_RAR5_FIXTURE_PASS")})
            }catch(t:Throwable){reportFailure(t)}
            return
        }
        if(sevenZipFixture){
            try{
                com.asterion.nexus.NexusSevenZipDecodeFixture.verify(targetContext)
                status("NATIVE_7Z_FIXTURE_PASS")
                finish(0,Bundle().apply{putString("result","NATIVE_7Z_FIXTURE_PASS")})
            }catch(t:Throwable){reportFailure(t)}
            return
        }
        if (liveAdaptive) {
            try {
                NexusAdaptiveProviderSimulation.live(targetContext, ::status)
                finish(0, Bundle().apply { putString("result", "LIVE_ADAPTIVE_PASS") })
            } catch (failure: com.azrael.galleryflow.HttpStatusException) {
                if (failure.code !in setOf(401, 403, 429, 502, 503, 504)) reportFailure(failure)
                else {
                    status("ADAPTIVE_PUBLIC_ORIGINAL_EXTERNAL_HTTP_${failure.code}")
                    finish(0, Bundle().apply { putString("result", "LIVE_ADAPTIVE_EXTERNAL_BLOCK") })
                }
            } catch (failure: Throwable) {
                reportFailure(failure)
            }
            return
        }
        if(cacheRestart){
            try{
                NexusPreviewSimulation.verifyAfterProcessRestart(this,::status)
                finish(0,Bundle().apply{putString("result","CACHE_RESTART_PASS")})
            }catch(t:Throwable){reportFailure(t)}
            return
        }
        thread(name="android-real-downloader-simulation") {
            Log.i("ASTERION_SIM","AST_SIM: WORKER_STARTED")
            val context=targetContext
            val root=File(context.cacheDir,"actual-download-simulation")
            root.mkdirs()
            val payload=ByteArray(256_013){(it*13%251).toByte()}
            val server=ServerSocket(0,16,InetAddress.getByName("127.0.0.1"))
            val ended=java.util.concurrent.atomic.AtomicBoolean(false)
            val simultaneous=AtomicInteger(0)
            val maximumSimultaneous=AtomicInteger(0)
            val serverProblems=ConcurrentLinkedQueue<String>()
            val serving=thread(name="local-media-server",isDaemon=true){
                while(!ended.get()){
                    val peer=try{server.accept()}catch(_:SocketException){break}
                    thread(isDaemon=true){
                        try {
                            peer.use{socket->
                            socket.soTimeout=15_000
                            val reader=socket.getInputStream()
                                .bufferedReader(Charsets.ISO_8859_1)
                            val request=reader.readLine().orEmpty()
                            var rangeHeader=""
                            while(true){
                                val line=reader.readLine().orEmpty()
                                if(line.isEmpty())break
                                if(line.startsWith("Range:",true))rangeHeader=line
                            }
                            val chunked=request.contains("/chunked-original.mp4")
                            val slow=request.contains("/slow-original-")
                            val streaming=slow && request.startsWith("GET ")
                            val offset=if(chunked)Regex("""bytes=([0-9]+)-""")
                                .find(rangeHeader)?.groupValues?.get(1)?.toIntOrNull()?:0 else 0
                            check(offset in 0 until payload.size)
                            val end=if(chunked)minOf(offset+16_383,payload.size-1)
                                else payload.size-1
                            val length=end-offset+1
                            val header=(if(chunked){
                                "HTTP/1.1 206 Partial Content\r\n"+
                                "Content-Range: bytes "+offset+"-"+end+"/"+payload.size+"\r\n"
                            }else "HTTP/1.1 200 OK\r\n")+
                                "Content-Type: video/mp4\r\nContent-Length: "+
                                length+"\r\nETag: \"local-static-test\"\r\n"+
                                "Connection: close\r\n\r\n"
                            val out=socket.getOutputStream()
                            if(streaming){
                                val running=simultaneous.incrementAndGet()
                                maximumSimultaneous.accumulateAndGet(running){a,b->maxOf(a,b)}
                            }
                            try{
                                out.write(header.toByteArray(Charsets.US_ASCII))
                                if(!request.startsWith("HEAD ")) {
                                    if(streaming){
                                        // Real overlapping body delivery, not
                                        // merely two submitted or queued jobs.
                                        var position=offset
                                        while(position<=end){
                                            val n=minOf(2_048,end-position+1)
                                            out.write(payload,position,n)
                                            out.flush()
                                            position+=n
                                            Thread.sleep(15)
                                        }
                                    }else out.write(payload,offset,length)
                                }
                                out.flush()
                            }finally{
                                if(streaming)simultaneous.decrementAndGet()
                            }
                            }
                        } catch (disconnect: SocketException) {
                            // Loopback HTTP clients (especially yt-dlp) may close
                            // a HEAD/probe socket or end a completed response
                            // while the server is still writing. This is normal
                            // TCP cancellation, not an Android process crash.
                            // Real download integrity is checked independently
                            // against every original byte and the saved SHA.
                            val reason=disconnect.message.orEmpty()
                            if (listOf("Connection reset","Broken pipe","Socket closed")
                                    .none { reason.contains(it,ignoreCase=true) }) {
                                serverProblems.add("SocketException: "+reason.take(140))
                            } else Log.d("ASTERION_SIM","Fixture HTTP client closed connection: "+reason)
                        } catch (error: Throwable) {
                            serverProblems.add(error.javaClass.simpleName+": "+
                                error.message.orEmpty().take(140))
                            Log.e("ASTERION_SIM","Fixture HTTP service failed",error)
                        }
                    }
                }
            }
            val url="http://127.0.0.1:"+server.localPort+"/genuine-original.mp4"
            try {
                status("BEGIN "+context.packageName)
                Log.i("ASTERION_SIM","AST_SIM: SERVER_LISTENING "+server.localPort)
                val native=File(root,"native").apply{mkdirs()}
                Log.i("ASTERION_SIM","AST_SIM: NATIVE_BEGIN")
                val completed=NativeMediaDownloader.download(url,null,native)
                check(completed.readBytes().contentEquals(payload)){
                    "Native Android transfer produced corrupted bytes"
                }
                status("NATIVE_OK "+completed.length()+" bytes / exact SHA-equivalent")
                val ranged=File(root,"chunked").apply{mkdirs()}
                val rangeResult=NativeMediaDownloader.download(
                    "http://127.0.0.1:"+server.localPort+"/chunked-original.mp4",
                    null,ranged)
                check(rangeResult.readBytes().contentEquals(payload)){
                    "Contiguous 206 chunks failed to reconstruct complete original"
                }
                status("NATIVE_206_OK "+rangeResult.length()+" bytes / exact SHA-equivalent")

                // Real Android vertical slice: a complete HTTP original is
                // streamed into immutable Nexus originals, the durable
                // registry is reopened and its content:// URI serves exact bytes.
                // This is a controlled loopback provider, not an external
                // website/provider or an owner's file. It cannot certify
                // any public site as working.
                val originalSha=MessageDigest.getInstance("SHA-256")
                    .digest(payload).joinToString(""){ "%02x".format(it.toInt() and 255) }
                val registry=NexusRegistry(context)
                val entry=completed.inputStream().use{input->
                    registry.ingestForPublication(input,"Nexus emulator original.mp4",
                        "video/mp4","android-fixture","emulator",url,
                        payload.size.toLong(),originalSha)
                }
                check(entry.sha256==originalSha&&entry.length==payload.size.toLong()){
                    "Nexus registry did not attest complete original"
                }
                val persisted=NexusRegistry(context).search("Nexus emulator original",10)
                    .singleOrNull{it.sha256==originalSha}
                    ?:error("Nexus original not discoverable after registry reopening")
                check(NexusRegistry(context).isPublicationStaging(originalSha))
                check(NexusRegistry(context).publicationStaging(64).any{it.sha256==originalSha}){
                    "Unassigned temporary original was omitted from the publication queue projection"
                }
                check(NexusRegistry(context).searchDevicePage("Nexus emulator original",0,10,"All").isEmpty()){
                    "Unpublished temporary bytes appeared as an On device library file"
                }
                val processing=NexusCloudRetention.processingFile(context,persisted){false}
                val processed=processing.file
                processing.use{
                    check(processed!=NexusRegistry(context).original(persisted))
                    check(NexusOriginalStore.matches(processed,persisted.length,originalSha))
                }
                check(!processed.exists()&&NexusRegistry(context).localPresent(persisted)){
                    "Processing input cleanup removed the publication stage or retained a temporary copy"
                }
                check(NexusOriginalStore.matches(
                    NexusRegistry(context).original(persisted),
                    payload.size.toLong(),originalSha
                )){"Nexus immutable original readback failed"}
                val publishedUri=NexusLibraryProvider.uriFor(context,originalSha)
                val received=context.contentResolver.openInputStream(publishedUri)
                    ?.use{it.readBytes()}?:error("Nexus provider refused indexed original")
                check(received.contentEquals(payload)){
                    "Nexus content provider returned incomplete original bytes"
                }
                check(context.contentResolver.getType(publishedUri)=="video/mp4"){
                    "Nexus persisted original MIME is incorrect"
                }
                val repeated=completed.inputStream().use{input->
                    NexusRegistry(context).ingest(input,"Nexus emulator original.mp4",
                        "video/mp4","android-fixture","emulator",url,
                        payload.size.toLong(),originalSha)
                }
                check(repeated.sha256==entry.sha256){
                    "Repeated acquisition produced a different content identity"
                }
                check(NexusRegistry(context).searchDevicePage("Nexus emulator original",0,10,"All")
                    .singleOrNull()?.sha256==originalSha){
                    "An explicitly imported device file was hidden as publication staging"
                }
                check(NexusRegistry(context).publicationStaging(64).none{it.sha256==originalSha})
                status("NEXUS_STORAGE_POLICY_OK private staging omitted from On device / explicit import retained")
                status("NEXUS_ACQ_LIB_OK "+entry.length+" exact source bytes / SHA256="+
                    entry.sha256+" / indexed / uri readback / persisted / deduplicated")


                val startTogether=CountDownLatch(1)
                val transferProblems=ConcurrentLinkedQueue<String>()
                val pair=List(2){index->
                    thread(name="native-overlap-$index"){
                        try{
                            startTogether.await()
                            val folder=File(root,"parallel-$index").apply{mkdirs()}
                            val actual=NativeMediaDownloader.download(
                                "http://127.0.0.1:"+server.localPort+
                                    "/slow-original-$index.mp4",null,folder)
                            check(actual.readBytes().contentEquals(payload)){
                                "Parallel original $index has corrupt bytes"
                            }
                        }catch(t:Throwable){
                            transferProblems.add(t.javaClass.simpleName+":"+
                                t.message.orEmpty().take(150))
                        }
                    }
                }
                startTogether.countDown()
                pair.forEach{it.join(18_000)}
                check(pair.none{it.isAlive}){"Native parallel workers exceeded 18 seconds"}
                check(transferProblems.isEmpty()){
                    "Native parallel download failed: "+transferProblems.joinToString()
                }
                check(maximumSimultaneous.get()>=2){
                    "Two native original streams did not overlap in real body bytes"
                }
                status("PARALLEL_NATIVE_OK 2 complete originals; "+
                    "real concurrent streams="+maximumSimultaneous.get())
                val embedded=File(root,"chaquopy").apply{mkdirs()}
                Log.i("ASTERION_SIM","AST_SIM: PYTHON_BEGIN")
                LegacyYtDlpTransfer.initialize(context)
                // This MUST confirm actual loaded Python code. A successful
                // APK compilation and packaged wheel alone do not establish
                // that Chaquopy imports the current extractor rather than
                // the old AAR copy cached in sys.modules.
                check(VideoExtractorVersion.activate(context)){
                    "Pinned embedded Python extractor was not activated"
                }
                val runtime=Python.getInstance().getModule("yt_dlp.version")
                    .get("__version__")?.toString().orEmpty()
                check(runtime==VideoExtractorVersion.VERSION){
                    "Wrong active extractor version: $runtime"
                }
                EmbeddedYtDlpMetadata.checkRuntime()
                status("PYTHON_RUNTIME_OK version="+runtime)
                val template=File(embedded,"original.%(ext)s").absolutePath
                val exit=EmbeddedYtDlpTransfer.download(
                    url,null,null,null,embedded,template,"best")
                check(exit==0){"Embedded extractor returned nonzero exit code "+exit}
                val media=embedded.listFiles().orEmpty().filter{
                    it.isFile && !it.name.endsWith(".part")
                }.maxByOrNull{it.length()}
                    ?:error("Embedded extractor created no completed media")
                check(media.readBytes().contentEquals(payload)){
                    "Embedded extractor output did not match HTTP fixture"
                }
                status("EMBEDDED_OK "+media.length()+" bytes / exact SHA-equivalent")
                NexusNativeCancellationSimulation.run(this,::status)
                NexusMigrationSimulation.run(this,::status)
                NexusDiscoverySimulation.run(this,::status)
                NexusAdaptiveProviderSimulation.run(context,::status)
                PixivPublicationSimulation.run(this,::status)
                SearchEvidenceSimulation.run(this,::status)
                AcquisitionRecoverySimulation.run(this,::status)
                com.asterion.nexus.NexusArtworkStorageSimulation.run(this,::status)
                com.asterion.nexus.NexusCorpusInteropSimulation.run(this,::status)
                NexusAsterionPackageSimulation.run(this, ::status)
                NexusMediaSimulation.run(this,::status)
                NexusWorkspaceSimulation.run(this, ::status)
                NexusTranslationSimulation.run(this,::status)
                check(serverProblems.isEmpty()) {
                    "Unexpected fixture HTTP service failure: "+serverProblems.joinToString()
                }
                status("PASS")
                finish(0,Bundle().apply{putString("result","PASS")})
            }catch(t:Throwable){
                reportFailure(t)
            }finally{
                ended.set(true)
                server.close()
                serving.join(2_000)
                root.deleteRecursively()
            }
        }
    }
}
