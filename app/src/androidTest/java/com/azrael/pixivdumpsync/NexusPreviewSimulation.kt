package com.azrael.pixivdumpsync

import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.Color
import com.openlocal.office.core.FgRounderOriginalPreviews
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Real Android decode/temporary-storage acceptance, independent of provider credentials. */
internal object NexusPreviewSimulation {
    private const val RESTART_PREFS="nexus_preview_acceptance"
    fun verifyAfterProcessRestart(instrumentation:Instrumentation,status:(String)->Unit){
        val context=instrumentation.targetContext
        val prefs=context.getSharedPreferences(RESTART_PREFS,0)
        val key=prefs.getString("restart_key",null)?:error("Missing first-process cache receipt")
        val previous=prefs.getInt("seed_pid",-1)
        val current=android.os.Process.myPid()
        check(previous>0&&previous!=current){"Cache verification did not run in a new process"}
        check(!File(context.cacheDir,"nexus-preview-noise-fixture.png").exists()){"Source fixture was retained"}
        val before=com.openlocal.office.core.FgDerivedPreviewCache.statistics()
        check(com.openlocal.office.core.FgDerivedPreviewCache.hasCached(context,key)){"Persistent derived preview missing after restart"}
        val start=android.os.SystemClock.elapsedRealtime()
        val bitmap=com.openlocal.office.core.FgDerivedPreviewCache.load(context,key){
            error("Restart cache hit unexpectedly requested original regeneration")
        }
        val elapsed=android.os.SystemClock.elapsedRealtime()-start
        check(bitmap.width==1440&&bitmap.height==945){"Persisted decoded dimensions changed"}
        val pixel=bitmap.getPixel(720,472)
        check(kotlin.math.abs(Color.red(pixel)-123)<=12&&kotlin.math.abs(Color.green(pixel)-45)<=12&&kotlin.math.abs(Color.blue(pixel)-213)<=12){"Persisted preview detail/color changed"}
        val after=com.openlocal.office.core.FgDerivedPreviewCache.statistics()
        check(after.getLong("disk_hits")==before.getLong("disk_hits")+1){"Fresh process did not read disk cache"}
        check(after.getLong("generation_elapsed_ms")==before.getLong("generation_elapsed_ms")){"Fresh process generated pixels from source"}
        val upgradeKey=key+":upgrade"
        val retryAt=prefs.getLong("upgrade_retry_at",0L)
        check(retryAt>0L&&com.openlocal.office.core.FgDerivedPreviewCache.upgradeRetryAt(context,upgradeKey)==retryAt){"Preview upgrade checkpoint lost after process restart"}
        check(com.openlocal.office.core.FgDerivedPreviewCache.upgradeRetryAt(context,upgradeKey+":new-revision")==0L)
        com.openlocal.office.core.FgDerivedPreviewCache.clearUpgradeFailure(context,upgradeKey)
        check(com.openlocal.office.core.FgDerivedPreviewCache.upgradeRetryAt(context,upgradeKey)==0L)
        val header=ByteArray(12)
        java.io.DataInputStream(checkNotNull(com.openlocal.office.core.FgDerivedPreviewCache.openCached(context,key))).use{it.readFully(header)}
        check(String(header,0,4,Charsets.US_ASCII)=="RIFF"&&String(header,8,4,Charsets.US_ASCII)=="WEBP"){"Persisted preview stream is not WebP"}
        check(com.openlocal.office.core.FgDerivedPreviewCache.openCached(context,key+":unseen")==null)
        check(prefs.edit().remove("restart_key").remove("seed_pid").remove("upgrade_retry_at").commit())
        status("PERSISTENT_PREVIEW_UPGRADE_CHECKPOINT_OK revision-isolated retry survives restart and cached stream is WebP")
        status("PERSISTENT_PREVIEW_PROCESS_RESTART_OK old_pid="+previous+" new_pid="+current+" decoded=1440x945 disk_hit_ms="+elapsed+" source_requests=0")
    }
    fun run(instrumentation: Instrumentation, status: (String) -> Unit) {
        if(android.os.Build.VERSION.SDK_INT>=29){
            val target=instrumentation.targetContext
            val component=android.content.ComponentName(target.packageName,
                "androidx.work.impl.foreground.SystemForegroundService")
            val service=target.packageManager.getServiceInfo(component,0)
            check(service.foregroundServiceType and android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC != 0){
                "WorkManager foreground dataSync type is missing from the installed manifest"
            }
        }

        val context = instrumentation.targetContext
        val fixture = File(context.cacheDir, "nexus-preview-noise-fixture.png")
        val source = Bitmap.createBitmap(3200, 2100, Bitmap.Config.ARGB_8888)
        try {
            val random = java.util.Random(712631L)
            val row = IntArray(source.width)
            for (y in 0 until source.height) {
                for (x in row.indices) row[x] = if (x in 1450..1750 && y in 900..1200)
                    Color.rgb(123, 45, 213) else (random.nextInt() or 0xff000000.toInt())
                source.setPixels(row, 0, row.size, 0, y, row.size, 1)
            }
            fixture.outputStream().use { check(source.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { source.recycle() }
        try {
            check(fixture.length() > 16L * 1024 * 1024) { "Fixture did not cross the previous original-preview cap" }
            fun decode(size: Long) {
                val bitmap = fixture.inputStream().use { FgRounderOriginalPreviews.decodeOriginalPreview(context, it, size) }
                try {
                    check(bitmap.width == 1440 && bitmap.height == 945) { "Large original lost exact detail sizing" }
                    val pixel = bitmap.getPixel(720, 472)
                    check(kotlin.math.abs(Color.red(pixel) - 123) <= 1 &&
                        kotlin.math.abs(Color.green(pixel) - 45) <= 1 &&
                        kotlin.math.abs(Color.blue(pixel) - 213) <= 1) { "Large original color/detail changed" }
                    check(bitmap.allocationByteCount <= 7_200_000) { "Preview exceeded decoded pixel budget" }
                } finally { bitmap.recycle() }
            }
            // A previous process may die while owning a temporary decode slot.
            val staging = File(context.cacheDir, "nexus-preview-source-v1").apply { mkdirs() }
            File(staging, "slot-0.part").writeText("interrupted owned preview")
            decode(fixture.length())
            decode(-1L)
            val pool = Executors.newFixedThreadPool(3)
            try {
                val jobs = (0 until 3).map { pool.submit(Callable { decode(fixture.length()) }) }
                jobs.forEach { it.get(30, TimeUnit.SECONDS) }
            } finally { pool.shutdownNow() }
            // Visible original viewers hold the same slots as preview work.
            // A third request cannot delete or replace either live source.
            val first=fixture.inputStream().use{FgRounderOriginalPreviews.stageOriginal(context,it,fixture.length())}
            val second=fixture.inputStream().use{FgRounderOriginalPreviews.stageOriginal(context,it,fixture.length())}
            try{
                check(staging.listFiles().orEmpty().count{it.name.endsWith(".part")}==2)
                check(staging.listFiles().orEmpty().filter{it.name.endsWith(".part")}.sumOf{it.length()}<=
                    2*FgRounderOriginalPreviews.MAX_ORIGINAL_PREVIEW_BYTES)
                val started=java.util.concurrent.CountDownLatch(1)
                val failure=java.util.concurrent.atomic.AtomicReference<Throwable?>()
                val blocked=Thread{
                    started.countDown()
                    try{fixture.inputStream().use{FgRounderOriginalPreviews.stageOriginal(context,it,fixture.length()).close()}}
                    catch(problem:Throwable){failure.set(problem)}
                }
                blocked.start();check(started.await(2,TimeUnit.SECONDS))
                Thread.sleep(100);blocked.interrupt();blocked.join(3000)
                check(!blocked.isAlive&&failure.get() is InterruptedIOException){"A third original bypassed live source leases"}
                val bitmap=FgRounderOriginalPreviews.decodePreviewSource(first.source())
                try{check(bitmap.width==1440&&bitmap.height==945)}finally{bitmap.recycle()}
                check(staging.listFiles().orEmpty().count{it.name.endsWith(".part")}==2){"Live viewer source was removed by another decoder"}
            }finally{first.close();second.close()}
            try{first.source();error("Closed original lease remained readable")}catch(_:IOException){}
            decode(fixture.length())
            var read = 0L
            val oversized = object : InputStream() {
                override fun read(): Int { read++; return 0 }
                override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                    java.util.Arrays.fill(bytes, offset, offset + length, 0.toByte())
                    read += length
                    return length
                }
            }
            try {
                FgRounderOriginalPreviews.decodeOriginalPreview(context, oversized, -1L)
                error("Unknown-length original exceeded the temporary byte budget")
            } catch (_: IOException) {
                check(read <= FgRounderOriginalPreviews.MAX_ORIGINAL_PREVIEW_BYTES + 1L)
            }
            try {
                fixture.inputStream().use { FgRounderOriginalPreviews.decodeOriginalPreview(context, it, fixture.length() + 1) }
                error("Truncated original was decoded as complete")
            } catch (_: IOException) { }
            Thread.currentThread().interrupt()
            try {
                fixture.inputStream().use { FgRounderOriginalPreviews.decodeOriginalPreview(context, it, fixture.length()) }
                error("Interrupted preview continued")
            } catch (_: InterruptedIOException) { }
            finally { Thread.interrupted() }
            check(staging.listFiles().orEmpty().none { it.name.endsWith(".part") }) { "Temporary originals survived preview processing" }
            val fastPool=java.util.concurrent.Executors.newFixedThreadPool(3)
            val entered=java.util.concurrent.CountDownLatch(2)
            val release=java.util.concurrent.CountDownLatch(1)
            val keys=ArrayList<String>()
            var commonShard:Int?=null
            val stripes=HashSet<Int>()
            var serial=0
            while(keys.size<3){
                val key="quick-lane-fixture:"+System.nanoTime()+":"+(serial++)
                val digest=java.security.MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
                val shard=(digest[0].toInt() and 255)%32
                if(commonShard==null)commonShard=shard
                if(commonShard==shard&&stripes.add((digest[1].toInt() and 255) ushr 4))keys.add(key)
            }
            try{
                val slow=(0..1).map{i->fastPool.submit<Bitmap>{
                    com.openlocal.office.core.FgDerivedPreviewCache.load(context,keys[i]){
                        entered.countDown()
                        check(release.await(15,java.util.concurrent.TimeUnit.SECONDS))
                        com.openlocal.office.core.FgDerivedPreviewCache.Produced(
                            Bitmap.createBitmap(32,32,Bitmap.Config.ARGB_8888),false)
                    }
                }}
                check(entered.await(10,java.util.concurrent.TimeUnit.SECONDS)){"Original lanes did not become active"}
                val quick=fastPool.submit<Bitmap>{
                    com.openlocal.office.core.FgDerivedPreviewCache.load(context,keys[2],{
                        com.openlocal.office.core.FgDerivedPreviewCache.Produced(
                            Bitmap.createBitmap(32,32,Bitmap.Config.ARGB_8888),false)
                    },true)
                }
                check(quick.get(5,java.util.concurrent.TimeUnit.SECONDS).width==32){
                    "Provider thumbnail waited behind original decodes"}
                release.countDown()
                slow.forEach{it.get(10,java.util.concurrent.TimeUnit.SECONDS)}
            }finally{release.countDown();fastPool.shutdownNow()}

            // Exercise the production shared cache with the real large original,
            // cold decoded memory, concurrent consumers and distinct revisions/accounts.
            val key=com.openlocal.office.core.FgDerivedPreviewCache.identity("acceptance",java.util.UUID.randomUUID().toString(),"account-a","revision-1","1440")
            val generated=java.util.concurrent.atomic.AtomicInteger()
            fun load(identity:String):Bitmap=com.openlocal.office.core.FgDerivedPreviewCache.load(context,identity){
                generated.incrementAndGet()
                com.openlocal.office.core.FgDerivedPreviewCache.Produced(
                    fixture.inputStream().use{FgRounderOriginalPreviews.decodeOriginalPreview(context,it,fixture.length())},true)
            }
            val firstPreview=load(key)
            check(firstPreview.width==1440&&firstPreview.height==945)
            val before=com.openlocal.office.core.FgDerivedPreviewCache.statistics()
            check(load(key)===firstPreview&&generated.get()==1){"Memory hit regenerated the source"}
            com.openlocal.office.core.FgDerivedPreviewCache.clearMemory()
            check(com.openlocal.office.core.FgDerivedPreviewCache.hasCached(context,key)){"Persistent preview was not discoverable after decoded-memory eviction"}
            check(!com.openlocal.office.core.FgDerivedPreviewCache.hasCached(context,key+":unseen")){"Unknown revision incorrectly reported cached"}
            val diskPreview=checkNotNull(com.openlocal.office.core.FgDerivedPreviewCache.loadCached(context,key))
            check(com.openlocal.office.core.FgDerivedPreviewCache.loadCached(context,key+":unseen")==null)
            check(diskPreview.width==1440&&diskPreview.height==945&&generated.get()==1){"Disk hit regenerated the source"}
            val after=com.openlocal.office.core.FgDerivedPreviewCache.statistics()
            check(after.getLong("memory_hits")>before.getLong("memory_hits")&&after.getLong("disk_hits")>before.getLong("disk_hits"))
            val concurrentKey=key+":revision-2"
            val concurrent=Executors.newFixedThreadPool(3)
            try{
                val tasks=(0 until 3).map{concurrent.submit(Callable{load(concurrentKey).width})}
                tasks.forEach{check(it.get(30,TimeUnit.SECONDS)==1440)}
                check(generated.get()==2){"Concurrent preview requests regenerated a single identity"}
            }finally{concurrent.shutdownNow()}
            load(key+":account-b")
            check(generated.get()==3){"A different account or revision reused another identity"}
            val upgradeKey=key+":upgrade"
            com.openlocal.office.core.FgDerivedPreviewCache.clearUpgradeFailure(context,upgradeKey)
            com.openlocal.office.core.FgDerivedPreviewCache.recordUpgradeFailure(context,upgradeKey,System.currentTimeMillis()+900000L)
            val retryAt=com.openlocal.office.core.FgDerivedPreviewCache.upgradeRetryAt(context,upgradeKey)
            check(retryAt>System.currentTimeMillis())
            check(com.openlocal.office.core.FgDerivedPreviewCache.upgradeRetryAt(context,upgradeKey+":new-revision")==0L)
            check(context.getSharedPreferences(RESTART_PREFS,0).edit()
                .putLong("upgrade_retry_at",retryAt)
                .putString("restart_key",key).putInt("seed_pid",android.os.Process.myPid()).commit()){"Could not persist restart fixture receipt"}
            status("PERSISTENT_DERIVED_PREVIEW_OK memory/disk hits and single-flight; no original regeneration on warm access")
            status("BOUNDED_LARGE_PREVIEW_OK >16 MiB true-detail decode, shared viewer leases, bounded concurrency, byte exhaustion, interruption and slot recovery verified")
        } finally { fixture.delete() }
    }
}
