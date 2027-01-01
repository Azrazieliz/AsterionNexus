package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.io.IOException

/** Recoverable, exact E03 material revision request behind the existing
 * surface editor. One project has one publication frontier; completed
 * derivative bytes and preceding models survive interruption or Activity
 * disposal. No request is reconstructed from whichever model is now active.
 */
internal object NexusGeometryMaterialRevisionJobs{
    private val p=NexusCorpusProtocol
    private fun prefs(c:Context)=c.getSharedPreferences("nexus-geometry-materials",Context.MODE_PRIVATE)
    private fun slot(project:String)="latest:"+p.digest(project)
    private fun pendingSlot(project:String)="pending:"+p.digest(project)
    fun directory(c:Context)=File(c.noBackupFilesDir.canonicalFile,"nexus-geometry-material-revisions").also{
        check(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))
    }
    fun file(c:Context,project:String,row:JSONObject):File{
        val dir=directory(c);val sha=row.getString("sha256")
        require(p.sha.matches(sha)&&row.getString("project")==project)
        return File(dir,"$sha.glb").canonicalFile.also{
            require(it.parentFile==dir&&it.isFile&&it.length()==row.getLong("bytes"))
        }
    }
    fun pending(c:Context,project:String):JSONObject?=prefs(c).getString(pendingSlot(project),null)?.let(::JSONObject)?.also{
        require(it.getString("schema")=="nexus.geometry-material-job/1"&&it.getString("project")==project)
    }
    fun latest(c:Context,project:String):JSONObject?=prefs(c).getString(slot(project),null)?.let(::JSONObject)
    fun source(c:Context,project:String,model:E04ModelSource?,revision:JSONObject?):JSONObject{
        if(revision!=null){
            file(c,project,revision)
            return JSONObject().put("kind","material").put("revision",revision)
                .put("sha256",revision.getString("sha256")).put("bytes",revision.getLong("bytes"))
        }
        val exact=checkNotNull(model)
        return JSONObject().put("sha256",exact.sha).put("bytes",exact.bytes).apply{
            when(exact){
                is E04ModelSource.Original->put("kind","original").put("original",exact.item.json())
                is E04ModelSource.Retained->{
                    require(exact.item.profile=="E03"&&exact.item.project.orEmpty()==project)
                    put("kind","retained").put("uri",NexusIntegratedResults.uri(c,exact.item).toString())
                }
            }
        }
    }
    @Synchronized fun begin(c:Context,project:String,source:JSONObject,edit:NexusGeometryMaterialEdit.Edit):JSONObject{
        val existing=pending(c,project)
        val q=JSONObject().put("schema","nexus.geometry-material-job/1").put("project",project)
            .put("source",source).put("previous",latest(c,project)?.getString("sha256").orEmpty())
            .put("edit",JSONObject().put("mesh",edit.mesh).put("primitive",edit.primitive).put("rgba",JSONArray(edit.rgba))
                .put("metallic",edit.metallic).put("roughness",edit.roughness))
        if(existing!=null){
            require(p.same(existing,q)){"Continue the existing surface revision first"}
            return existing
        }
        check(prefs(c).edit().putString(pendingSlot(project),q.toString()).commit())
        return q
    }
    private fun edit(q:JSONObject)=q.getJSONObject("edit").let{
        val colors=it.getJSONArray("rgba")
        NexusGeometryMaterialEdit.Edit(it.getInt("mesh"),it.getInt("primitive"),List(colors.length()){j->colors.getDouble(j)},it.getDouble("metallic"),it.getDouble("roughness"))
    }
    private fun <T> open(c:Context,project:String,source:JSONObject,signal:CancellationSignal,block:(File,String)->T):T{
        val sha=source.getString("sha256");val bytes=source.getLong("bytes")
        require(p.sha.matches(sha)&&bytes>0L)
        return when(source.getString("kind")){
            "material"->{
                val actual=source.getJSONObject("revision");require(actual.getString("sha256")==sha&&actual.getLong("bytes")==bytes)
                block(file(c,project,actual),sha)
            }
            "original"->{
                val actual=E04OriginalModel.read(source.getJSONObject("original"));require(actual.sha==sha&&actual.bytes==bytes)
                block(actual.open(c,signal),sha)
            }
            "retained"->{
                val (actual,_)=NexusIntegratedResults.resolve(c,Uri.parse(source.getString("uri")))
                require(actual.profile=="E03"&&actual.project.orEmpty()==project&&actual.sha==sha&&actual.bytes==bytes)
                E04ModelSource.Retained(actual).use{model->model.inspect(c,signal){f,current->current();block(f,sha).also{current()}}}
            }
            else->error("Unsupported exact surface revision source")
        }
    }
    @Synchronized private fun finish(c:Context,q:JSONObject,row:JSONObject){
        val project=q.getString("project")
        require(pending(c,project)?.let{p.same(it,q)}==true&&latest(c,project)?.getString("sha256").orEmpty()==q.getString("previous")){"Surface revision publication frontier changed"}
        check(prefs(c).edit().putString(slot(project),row.toString()).remove(pendingSlot(project)).commit())
    }
    fun execute(c:Context,q:JSONObject,signal:CancellationSignal):JSONObject{
        val project=q.getString("project");val source=q.getJSONObject("source")
        val id=p.digest(q);val dir=directory(c)
        require(q.getString("schema")=="nexus.geometry-material-job/1"&&pending(c,project)?.let{p.same(it,q)}==true)
        val history=AtomicFile(File(dir,"material-job-$id.signed"))
        val stage=File(dir,"material-job-$id.part").canonicalFile
        require(stage.parentFile==dir)
        return RandomAccessFile(File(dir,"material-project-${p.digest(project)}.lock"),"rw").use{handle->
            val lock=try{handle.channel.tryLock()}catch(_:java.nio.channels.OverlappingFileLockException){null}
            (lock?:throw IOException("This surface revision is already active")).use{
                signal.throwIfCanceled()
                var retained=NexusPhoneReview.load(history)
                if(retained==null){
                    val authored=edit(q)
                    val result=open(c,project,source,signal){actual,sha->
                        val prior=if(stage.isFile)try{NexusGeometryMaterialEdit.recover(actual,sha,stage,authored,signal)}
                            catch(e:Exception){signal.throwIfCanceled();if(NexusResidentBudget.retryablePressure(e))throw e
                                check(stage.delete()){"Could not clear the incomplete private surface revision"};null}
                        else null
                        prior?:NexusGeometryMaterialEdit.revise(actual,sha,stage,authored,signal)
                    }
                    val row=JSONObject().put("project",project).put("sourceSha256",source.getString("sha256"))
                        .put("sha256",result.sha).put("bytes",result.bytes).put("preservedBufferSha256",result.retainedBufferSha)
                        .put("requestDigest",id).put("previousRevision",q.getString("previous"))
                    NexusPhoneReview.save(history,JSONObject().put("schema","nexus.geometry-material-sealed/1")
                        .put("request",id).put("result",row))
                    retained=NexusPhoneReview.load(history)
                }
                val sealed=checkNotNull(retained)
                val row=sealed.getJSONObject("result");val sha=row.getString("sha256")
                require(sealed.getString("schema")=="nexus.geometry-material-sealed/1"&&sealed.getString("request")==id&&
                    row.getString("requestDigest")==id&&row.getString("project")==project&&row.getString("sourceSha256")==source.getString("sha256")&&p.sha.matches(sha))
                val target=File(dir,"$sha.glb").canonicalFile;require(target.parentFile==dir)
                if(target.isFile){
                    require(target.length()==row.getLong("bytes"))
                    NexusGeometryMaterialEdit.verify(target,sha,signal)
                }else{
                    require(stage.isFile&&stage.length()==row.getLong("bytes")){"The sealed material revision is missing"}
                    NexusGeometryMaterialEdit.verify(stage,sha,signal)
                    check(stage.renameTo(target)){"Could not retain the verified surface revision"}
                }
                signal.throwIfCanceled()
                // Complete publication only after the actual retained model's
                // buffers, skin and animation-preserving material edit verify.
                NexusGeometryLibrary.publishRevision(c,target,sha,row.getLong("bytes"),"surface",id,signal)
                finish(c,q,row)
                if(stage.exists()&&stage!=target)stage.delete()
                row
            }
        }
    }
}
