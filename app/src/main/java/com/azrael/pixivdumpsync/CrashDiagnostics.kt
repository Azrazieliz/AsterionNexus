package com.azrael.pixivdumpsync

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.os.Build
import android.util.AtomicFile
import java.io.File
import java.io.PrintWriter
import java.io.Reader
import java.io.Writer
import java.util.Date

/** Crash reporting must itself stay bounded, including after an OOM and
 * when a platform trace contains tens of thousands of frames. */
internal object CrashTraceWindow {
    fun read(reader:Reader,limit:Int):String{
        require(limit in 1..48_000)
        val buffer=CharArray(minOf(limit,2048))
        val text=StringBuilder(minOf(limit,2048))
        while(text.length<limit){
            val n=reader.read(buffer,0,minOf(buffer.size,limit-text.length))
            if(n<=0)break
            text.append(buffer,0,n)
        }
        return text.toString()
    }
    class Capture(private val limit:Int):Writer(){
        init{require(limit in 1..48_000)}
        private val text=StringBuilder(minOf(limit,2048))
        override fun write(cbuf:CharArray,off:Int,len:Int){
            val n=minOf(len,limit-text.length)
            if(n>0)text.append(cbuf,off,n)
        }
        override fun write(value:String,off:Int,len:Int){
            val n=minOf(len,limit-text.length)
            if(n>0)text.append(value,off,off+n)
        }
        override fun write(c:Int){if(text.length<limit)text.append(c.toChar())}
        override fun flush()=Unit
        override fun close()=Unit
        override fun toString()=text.toString()
    }
}

/**
 * Crash capture is installed in EVERY Android process (including VideoFlow).
 * Separate atomic files retain the original process identity instead of
 * allowing one agent's exception to overwrite another's report.
 */
object CrashDiagnostics {
    @Volatile private var installed=false
    private const val DIRECTORY="crash-diagnostics-v2"
    /** Existing signed Control endpoint uses this bounded, message-free summary. */
    @JvmStatic fun signatures(context: Context): org.json.JSONArray {
        val files = File(context.filesDir, DIRECTORY).listFiles().orEmpty()
            .filter { it.isFile && it.name.endsWith(".txt") }
            .plus(File(context.filesDir, "last_asterion_crash.txt").takeIf { it.isFile }.let { listOfNotNull(it) })
            .sortedByDescending { it.lastModified() }.take(2)
        val records = org.json.JSONArray()
        for (file in files) runCatching {
            val text = file.reader().use { CrashTraceWindow.read(it,16_384) }
            val signature = CrashSignature.parse(text)
            records.put(org.json.JSONObject().put("recorded_at_ms", file.lastModified())
                .put("exception_classes", org.json.JSONArray(signature["exception_classes"]))
                .put("code_frames", org.json.JSONArray(signature["code_frames"])))
        }
        return records
    }
    private fun id(process:String):String =
        process.substringAfterLast(':').replace(Regex("[^A-Za-z0-9_-]"),"_")
            .take(70).ifBlank{"main"}
    fun install(context:Context){
        if(installed)return
        synchronized(this){
            if(installed)return
            val app=context.applicationContext
            val previous=Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler{worker,error->
                runCatching{
                    val process=Application.getProcessName().orEmpty()
                        .ifBlank{app.packageName}
                    val stack=if(error is OutOfMemoryError){
                        // Avoid an expensive cause/suppressed chain after a
                        // failed allocation. Keep the actual top code frames
                        // if available; Android independently retains exits.
                        val excerpt=CrashTraceWindow.Capture(4096)
                        val writer=PrintWriter(excerpt)
                        writer.println(error.javaClass.name)
                        val frames=error.stackTrace
                        for(i in 0 until minOf(frames.size,24))writer.println("\tat "+frames[i])
                        excerpt.toString()
                    }else CrashTraceWindow.Capture(48_000).also{
                        error.printStackTrace(PrintWriter(it))
                    }.toString()
                    val folder=File(app.filesDir,DIRECTORY).apply{mkdirs()}
                    val atomic=AtomicFile(File(folder,id(process)+".txt"))
                    val handle=atomic.startWrite()
                    try{
                        handle.write((
                            "Time: "+Date()+"\n"+
                            "Thread: "+worker.name+"\n"+
                            "Android: "+Build.VERSION.RELEASE+"\n"+
                            "Actual process: "+process+"\n"+stack
                        ).toByteArray(Charsets.UTF_8))
                        atomic.finishWrite(handle)
                    }catch(t:Throwable){
                        atomic.failWrite(handle)
                        throw t
                    }
                }
                previous?.uncaughtException(worker,error)
            }
            installed=true
        }
    }
    /**
     * Read Java exceptions plus Android's historical native-crash, ANR
     * and low-memory kill reports. A system kill never invokes Java's
     * Thread.UncaughtExceptionHandler.
     */
    fun safeForClipboard(context:Context):String?{
        val local=runCatching{
            File(context.filesDir,DIRECTORY).listFiles()
                .orEmpty().asSequence()
                .filter{it.isFile && it.name.endsWith(".txt")}
                .sortedByDescending{it.lastModified()}.take(6)
                .map{file->
                    val process=file.nameWithoutExtension.takeIf{it in processSuffixes}.orEmpty().ifBlank{"unknown"}
                    "Process: "+process+"\nTimestamp: "+Date(file.lastModified())+
                        "\n"+safeStack(file.reader().use{CrashTraceWindow.read(it,12_000)})
                }.toList()
                .joinToString("\n\n--- NEXT PROCESS ---\n\n")
        }.getOrDefault("")
        val legacy=runCatching{
            File(context.filesDir,"last_asterion_crash.txt")
                .takeIf{it.isFile}?.reader()?.use{safeStack(CrashTraceWindow.read(it,12_000))}
        }.getOrNull().orEmpty()
        val os=if(Build.VERSION.SDK_INT>=30)runCatching{
            val manager=context.getSystemService(ActivityManager::class.java)
            manager?.getHistoricalProcessExitReasons(
                context.packageName,0,30).orEmpty()
                .filter{it.reason in setOf(
                    android.app.ApplicationExitInfo.REASON_CRASH,
                    android.app.ApplicationExitInfo.REASON_CRASH_NATIVE,
                    android.app.ApplicationExitInfo.REASON_ANR,
                    android.app.ApplicationExitInfo.REASON_LOW_MEMORY)}
                .take(5).map{item->
                    val type=when(item.reason){
                        android.app.ApplicationExitInfo.REASON_CRASH->"Java crash"
                        android.app.ApplicationExitInfo.REASON_CRASH_NATIVE->"Native crash"
                        android.app.ApplicationExitInfo.REASON_ANR->"ANR"
                        android.app.ApplicationExitInfo.REASON_LOW_MEMORY->"Low memory kill"
                        else->"Unexpected process exit"
                    }
                    val trace=runCatching{
                        item.traceInputStream?.bufferedReader()?.use{
                            CrashTraceWindow.read(it,12_000)
                        }
                    }.getOrNull().orEmpty()
                    "Android recorded: "+type+
                        "\nTimestamp: "+Date(item.timestamp)+
                        "\nProcess: "+processLabel(item.processName,context.packageName)+
                        (if(item.rss>0)"\nLast recorded RSS: "+item.rss+" KiB" else "")+
                        (if(item.pss>0)"\nLast recorded PSS: "+item.pss+" KiB" else "")+
                        (if(trace.isNotBlank())"\n"+safeStack(trace) else "")
                }.joinToString("\n\n--- NEXT SYSTEM EXIT ---\n\n")
        }.getOrDefault("") else ""
        val sources=listOf(
            os.takeIf{it.isNotBlank()}?.let{"Android process exits:\n"+it},
            local.takeIf{it.isNotBlank()}?.let{"Per-process Java crash files:\n"+it},
            legacy.takeIf{it.isNotBlank()}?.let{"Legacy Java crash file:\n"+it}
        ).filterNotNull()
        return sources.joinToString("\n\n").ifBlank{null}
    }
    private val processSuffixes=setOf("main","emergency","terabox","torrent","videoflow_primary","videoflow_secondary")
    private fun processLabel(process:String?,owner:String):String{
        if(process==owner)return "main"
        if(process==null||!process.startsWith(owner+":"))return "unknown"
        return process.substringAfter(':').takeIf{it in processSuffixes}?:"unknown"
    }
    // Stack and platform descriptions are not safe text. Render only code
    // signatures that were admitted by the same parser as the Control view.
    internal fun safeStack(raw:String):String{
        val signature=CrashSignature.parse(raw)
        val classes=signature["exception_classes"].orEmpty()
        val frames=signature["code_frames"].orEmpty()
        return (classes+frames).joinToString("\n").ifBlank{"No supported code signature in this trace"}
    }
}
