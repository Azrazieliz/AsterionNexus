package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.util.AtomicFile
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

internal object NexusBookAssembly {
    const val KIND="nexus-book-assembly"
    fun format(name:String):String?=when(name.substringAfterLast('.',"").lowercase(java.util.Locale.ROOT)){
        "epub"->"epub";"zip","cbz"->"zip";else->null
    }
    fun supports(names:List<String>):Boolean=names.size>=2&&names.map(::format).distinct().singleOrNull()!=null
    private fun manifest(c:Context,key:String):AtomicFile {
        require(key.matches(Regex("[a-f0-9]{64}")))
        val root=File(c.noBackupFilesDir,"book-assemblies")
        check(root.isDirectory||root.mkdirs()||root.isDirectory)
        return AtomicFile(File(root,"$key.json"))
    }
    fun offer(a:Activity,selected:List<NexusFileOpen.PlaybackItem>,stillSelected:()->Boolean){
        val selection=selected.toList()
        if(!stillSelected()||!supports(selection.map{it.name()}))return
        val type=checkNotNull(format(selection.first().name()))
        val parts=selection.map{NexusBookOwnership.edition(it.name(),type)}
        val parsed=parts.filterNotNull()
        val recognized=parsed.size==selection.size&&parsed.map{it.key.first}.distinct().size==1&&
            parsed.map{it.part}.distinct().size==parsed.size
        val ordered=if(recognized)selection.indices.sortedBy{parts[it]!!.part}.map{selection[it]}else selection
        val name=android.widget.EditText(a).apply{
            setSingleLine();hint="Book series name";setText(if(recognized)parsed.first().title else "")
        }
        val panel=android.widget.LinearLayout(a).apply{
            orientation=android.widget.LinearLayout.VERTICAL;setPadding(24,16,24,16)
            addView(name)
            addView(android.widget.TextView(a).apply{text=if(recognized)"Reading order:" else "Confirm the selected reading order:"})
            for((i,book) in ordered.withIndex())addView(android.widget.TextView(a).apply{text="${i+1}. ${book.name()}"})
        }
        val dialog=AlertDialog.Builder(a).setTitle("Assemble books")
            .setView(android.widget.ScrollView(a).apply{addView(panel)})
            .setNegativeButton("Cancel",null).setPositiveButton("Assemble",null).create()
        dialog.setOnShowListener{
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                val title=name.text.toString().trim()
                if(!NexusEpisodeOrder.validTitle(title)){name.error="Enter the common book name";return@setOnClickListener}
                if(!stillSelected()){dialog.dismiss();return@setOnClickListener}
                val payload=JSONObject().put("title",title).put("format",type)
                    .put("books",JSONArray(ordered.map{book->
                        JSONObject().put("uri",book.uri().toString()).put("name",book.name()).put("mime",book.mime())
                    }))
                val raw=payload.toString().toByteArray(Charsets.UTF_8)
                val key=NexusAssemblyRequest.digest(raw)
                val receipt=manifest(a,key)
                val stream=receipt.startWrite()
                try{stream.write(raw);receipt.finishWrite(stream)}
                catch(e:Exception){receipt.failWrite(stream);name.error="Could not save this selection";return@setOnClickListener}
                val request=OneTimeWorkRequestBuilder<NexusBookAssemblyWorker>()
                    .setInputData(workDataOf("selection" to key))
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
                val button=dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                button.isEnabled=false
                val workName="nexus-book-assembly-"+key
                Thread{
                    val admission=runCatching{
                        val manager=WorkManager.getInstance(a.applicationContext)
                        manager.enqueueUniqueWork(workName,ExistingWorkPolicy.KEEP,request)
                            .result.get(30,java.util.concurrent.TimeUnit.SECONDS)
                        val jobs=manager.getWorkInfosForUniqueWork(workName)
                            .get(30,java.util.concurrent.TimeUnit.SECONDS)
                        check(jobs.any{!it.state.isFinished||it.state==androidx.work.WorkInfo.State.SUCCEEDED}){
                            "Assembly was not admitted"
                        }
                        if(jobs.any{!it.state.isFinished})"Book assembly queued"
                        else "Assembled book saved in Library"
                    }
                    a.runOnUiThread{
                        if(!a.isFinishing&&!a.isDestroyed&&dialog.isShowing){
                            admission.onSuccess{
                                dialog.dismiss()
                                android.widget.Toast.makeText(a,it,android.widget.Toast.LENGTH_SHORT).show()
                            }.onFailure{
                                button.isEnabled=true
                                name.error="Could not confirm assembly. Retry this selection."
                            }
                        }
                    }
                }.start()
            }
        }
        dialog.show()
    }
    fun read(c:Context,key:String):JSONObject {
        val raw=manifest(c,key).readFully()
        check(NexusAssemblyRequest.digest(raw)==key){"Selected books changed"}
        return JSONObject(String(raw,Charsets.UTF_8))
    }
}
internal class NexusBookAssemblyWorker(context:Context,params:WorkerParameters):CoroutineWorker(context,params){
    override suspend fun doWork():Result{
        val context=applicationContext
        val key=inputData.getString("selection")?.takeIf{it.matches(Regex("[a-f0-9]{64}"))}?:return Result.failure()
        val registry=NexusRegistry(context)
        val identity="nexus-book-assembly/1:"+key
        val root=File(context.cacheDir,"book-assembly-"+key)
        try{
            val manager=context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel("book-assembly","Book assembly",NotificationManager.IMPORTANCE_LOW))
            setForeground(ForegroundInfo(4406,Notification.Builder(context,"book-assembly")
                .setSmallIcon(android.R.drawable.stat_sys_upload).setContentTitle("Assembling books").setOngoing(true).build(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC))
            val output=runInterruptible(Dispatchers.IO){
                val selected=NexusBookAssembly.read(context,key)
                val title=selected.getString("title");val format=selected.getString("format")
                check(NexusEpisodeOrder.validTitle(title)&&format in setOf("zip","epub"))
                val books=selected.getJSONArray("books");check(books.length()>=2)
                check(root.isDirectory||root.mkdirs()||root.isDirectory)
                val existing=registry.findSourceIdentity(NexusBookAssembly.KIND,"device",identity)
                if(existing!=null&&registry.verifyOriginal(existing)&&
                    NexusMediaEditionUpload.allowedForPublication(context,existing))return@runInterruptible existing
                val resultFile=File(root,"output.$format")
                if(resultFile.exists())check(resultFile.delete())
                val inputs=ArrayList<NexusRegistry.Item>()
                val stopped={isStopped||Thread.currentThread().isInterrupted}
                registry.job(identity,"QUEUED",0,null)
                NexusBookJoiner(resultFile,title,format=="epub",stopped,{NexusPhoneBudget.spendable(root)}).use{join->
                    for(i in 0 until books.length()){
                        if(stopped())throw java.io.InterruptedIOException()
                        val book=books.getJSONObject(i)
                        val uri=Uri.parse(book.getString("uri"))
                        val name=book.getString("name")
                        check(NexusBookAssembly.format(name)==format)
                        val selectedSource=NexusCloudIdentity.selected(context,uri)
                        check(NexusPhoneBudget.spendable(root)>selectedSource.bytes){"Free space to read the selected book"}
                        val source=File(root,"source.$format")
                        if(source.exists())check(source.delete())
                        try{
                            val item=source.outputStream().use{sink->
                                NexusCloudIdentity.verifySelectedTo(context,uri,name,book.getString("mime"),selectedSource,
                                    sink,stopped){received,total->
                                    setProgressAsync(workDataOf("book" to (i+1),"total" to books.length(),"received" to received,"bytes" to total))
                                }
                            }
                            check(source.length()==item.length)
                            join.add(source,name);inputs.add(item)
                        }finally{source.delete()}
                    }
                    join.finish()
                }
                check(inputs.map{it.sha256}.distinct().size==inputs.size){"Two selected books are the same original"}
                check(NexusPhoneBudget.spendable(root)>=resultFile.length()){"Free space to register the assembled book"}
                val digest=MessageDigest.getInstance("SHA-256")
                resultFile.inputStream().use{input->
                    val buffer=ByteArray(256*1024)
                    while(true){if(stopped())throw java.io.InterruptedIOException();val n=input.read(buffer);if(n<0)break;digest.update(buffer,0,n)}
                }
                val sha=digest.digest().joinToString(""){(it.toInt()and 255).toString(16).padStart(2,'0')}
                val mime=if(format=="epub")"application/epub+zip" else "application/zip"
                val item=resultFile.inputStream().use{registry.ingest(it,title+"."+format,mime,NexusBookAssembly.KIND,"device",identity,resultFile.length(),sha)}
                check(item.sha256==sha&&registry.verifyOriginal(item))
                for(source in inputs)registry.linkDerivative(item.sha256,source.sha256,"assembled_from","ordered-book-assembly")
                registry.job(identity,"INDEXED",item.length,null)
                NexusBookIndex(context).enqueue(item)
                item
            }
            // Use existing verified exact-edition upload admission. A failed
            // cloud upload does not erase the finished local production.
            val publication=runInterruptible(Dispatchers.IO){
                runCatching{
                    val selected=NexusBookAssembly.read(context,key).getJSONArray("books")
                    val parents=(0 until selected.length()).map{
                        val uri=Uri.parse(selected.getJSONObject(it).getString("uri"))
                        val source=com.openlocal.office.core.FgTeraboxDocumentsProvider.scopedFile(uri)
                        source.scope to source.path.substringBeforeLast('/',"")
                    }.distinct()
                    val parent=parents.singleOrNull()
                    if(parent!=null&&parent.second.isNotBlank()){
                        val folder=NexusPhoneUpload.approvedFolder(context,parent.first,parent.second){
                            isStopped||Thread.currentThread().isInterrupted
                        }
                        val edition=NexusPhoneUpload.edition(context,NexusLibraryProvider.uriForItem(context,output))
                        NexusPhoneUpload.prepare(context,folder,edition,{isStopped}){_,_->}.state
                    }else "Choose TeraBox destination"
                }.getOrElse{"Upload pending: "+(it.message?:"connection unavailable")}
            }
            return Result.success(workDataOf("output" to output.sha256,"location" to output.locationId,"publication" to publication.take(500)))
        }catch(e:CancellationException){throw e}
        catch(e:Exception){
            if(!isStopped&&com.openlocal.office.core.FgCloudTransportFault.interrupted(e))return Result.retry()
            return Result.failure(workDataOf("problem" to (e.message?:"Book assembly failed").take(500)))
        }finally{
            // Only private temporary stages owned by this exact request.
            root.deleteRecursively()
        }
    }
}
