package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.util.AtomicFile
import android.widget.EditText
import com.azrael.pixivdumpsync.NduCloudQueue
import com.azrael.pixivdumpsync.NduCloudScheduler
import com.azrael.pixivdumpsync.NduSettings
import com.azrael.pixivdumpsync.NduTeraboxClient
import com.openlocal.office.core.FgTeraboxClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.*
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/** Exact archive hierarchy preparation; the existing outbox owns actual
 * transfer and full-byte remote acceptance. The archive is never deleted. */
internal object NexusCloudArchiveExtraction {
    private const val KIND="nexus-extraction-folder"
    private const val CATEGORY="originals"
    data class Destination(val browser:String,val upload:String,val label:String)
    data class Folder(val path:String,val id:Long)
    data class Summary(val files:Int,val folders:Int,val verified:Int)
    private data class Child(val folder:Folder,val directory:Boolean)
    private data class Page(val folder:Folder,val children:List<String>,val more:Boolean)

    /** Folder selection grants access to the named folder only. */
    internal fun destinations(c:Context):List<Destination>{
        val owner=com.openlocal.office.core.FgPermanentStorage.current(c)?:return emptyList()
        return listOf(Destination(owner.browser,owner.upload,"Library"))
    }
    private fun checkpoint(c:Context,d:Destination,cloud:FgTeraboxClient,stop:AtomicBoolean){
        NexusArchiveSource.checkpoint(stop)
        val upload=NduSettings.uploadAccounts(c).singleOrNull{it.scope==d.upload&&it.browserScope==d.browser}
            ?:error("The original destination is unavailable")
        check(NduSettings.stillAuthorized(c,upload)){"TeraBox publication authorization changed"}
        cloud.requireScope(d.browser)
    }
    private fun read(file:AtomicFile):JSONObject?=try{
        JSONObject(String(file.readFully(),Charsets.UTF_8))
    }catch(e:FileNotFoundException){
        if(file.baseFile.exists()||File(file.baseFile.path+".bak").exists())throw e
        null
    }
    private fun write(file:AtomicFile,value:JSONObject){
        var out:FileOutputStream?=null
        try{
            out=file.startWrite();out.write(value.toString().toByteArray(Charsets.UTF_8));file.finishWrite(out)
        }catch(e:Throwable){out?.let{file.failWrite(it)};throw e}
    }
    private fun record(root:File,kind:String,path:String)=AtomicFile(File(root,
        NexusOriginalStore.sourceKey(JSONArray(listOf(kind,path)).toString())+".json"))
    internal fun childPath(parent:String,name:String):String{
        require(parent=="/"||NduSettings.validateDirectory(parent)==parent)
        require(NexusArchiveFolderExtraction.validOutputName(name)&&name.length<=240)
        return NduSettings.validateDirectory((if(parent=="/")"" else parent)+"/"+name)
    }
    internal fun bindingId(sha:String,source:String,d:Destination,parent:Folder,name:String,
                           member:NexusArchiveFolderExtraction.MemberPin?=null):String{
        require(NexusCorpusProtocol.sha.matches(sha)&&source.isNotBlank()&&d.browser.isNotBlank()&&d.upload.isNotBlank())
        require(if(parent.path=="/")parent.id==0L else parent.id>0)
        childPath(parent.path,name)
        val fields=JSONArray(listOf("nexus-cloud-archive/1",sha,source,d.browser,d.upload,parent.path,parent.id,name))
        if(member!=null)fields.put(JSONArray(listOf(member.format,member.path,member.bytes,member.crc)))
        return NexusOriginalStore.sourceKey(fields.toString())
    }
    /** Selection order is irrelevant, but every distinct pinned member and
     * source/destination identity participates in resumable job ownership. */
    private fun canonicalMembers(members:List<NexusArchiveFolderExtraction.MemberPin>):List<NexusArchiveFolderExtraction.MemberPin>{
        require(members.isNotEmpty()&&members.map{it.path}.distinct().size==members.size)
        return members.sortedBy{it.path}
    }
    private fun memberJson(members:List<NexusArchiveFolderExtraction.MemberPin>)=
        JSONArray(canonicalMembers(members).map{it.json()})
    internal fun selectedBindingId(sha:String,source:String,d:Destination,parent:Folder,name:String,
                                  members:List<NexusArchiveFolderExtraction.MemberPin>):String{
        val exact=canonicalMembers(members)
        if(exact.size==1)return bindingId(sha,source,d,parent,name,exact.single())
        return bindingId(sha,NexusCorpusProtocol.canonical(JSONObject().put("source",source)
            .put("scope","nexus.archive.selected-members/1").put("members",memberJson(exact))),d,parent,name)
    }
    private fun fold(name:String)=Normalizer.normalize(name,Normalizer.Form.NFC).lowercase(Locale.ROOT)
    private fun exact(c:Context,d:Destination,cloud:FgTeraboxClient,folder:Folder,stop:AtomicBoolean){
        checkpoint(c,d,cloud,stop)
        check(cloud.directoryIdentity(d.browser,folder.path)==folder.id){"Reserved TeraBox folder was replaced or moved: "+folder.path}
        checkpoint(c,d,cloud,stop)
    }
    /** Exhaust the selected parent only. Provider error never proves absence. */
    private fun child(c:Context,d:Destination,cloud:FgTeraboxClient,parent:Folder,name:String,stop:AtomicBoolean):Child?{
        val path=childPath(parent.path,name)
        exact(c,d,cloud,parent,stop)
        val seen=hashSetOf<String>()
        var match:Child?=null
        var page=1
        while(page>0){
            checkpoint(c,d,cloud,stop)
            val rows=cloud.listPage(parent.path,page)
            for(i in 0 until rows.length()){
                val row=rows.getJSONObject(i)
                val listed=row.getString("path")
                val leaf=row.getString("server_filename")
                check(listed.substringBeforeLast('/').ifEmpty{"/"}==parent.path&&listed.substringAfterLast('/')==leaf&&seen.add(listed)){
                    "Destination listing changed during pagination"
                }
                if(fold(leaf)==fold(name)){
                    check(match==null&&listed==path&&leaf==name){"Destination contains a colliding name: "+name}
                    val id=com.openlocal.office.core.FgCloudRevision.number(row,"fs_id",-1L);val type=row.getInt("isdir")
                    check(id>0&&type in 0..1){"Destination identity unavailable"}
                    match=Child(Folder(listed,id),type==1)
                }
            }
            if(rows.length()<FgTeraboxClient.pageSize()){
                exact(c,d,cloud,parent,stop);return match
            }
            page=Math.addExact(page,1)
        }
        error("Destination directory exceeded the provider page address space")
    }
    private fun directory(c:Context,d:Destination,cloud:FgTeraboxClient,parent:Folder,name:String,path:String,
                          file:AtomicFile,resume:Boolean,stop:AtomicBoolean):Folder{
        val target=childPath(parent.path,name)
        return NexusPublicationLock.withFolderLocks(c.filesDir,d.browser,listOf(parent.path,target),stop::get){
            val old=read(file)
            if(old!=null)check(old.getString("path")==path&&old.getString("target")==target&&
                old.getString("parent")==parent.path&&old.getLong("parentId")==parent.id){"Directory receipt scope changed"}
            exact(c,d,cloud,parent,stop)
            if(old?.has("id")==true){
                val retained=Folder(target,old.getLong("id"));exact(c,d,cloud,retained,stop)
                return@withFolderLocks retained
            }
            val existing=child(c,d,cloud,parent,name,stop)
            val j=old?:JSONObject().put("path",path).put("target",target).put("parent",parent.path)
                .put("parentId",parent.id).put("state","CREATE_INTENT")
            val result=if(existing!=null){
                // Only an explicit resume of a previously recorded intent can
                // reconcile a lost creation response, and only an empty folder.
                check(old?.optString("state")=="CREATE_INTENT"&&resume&&existing.directory){
                    "Existing output folder was not modified: "+target
                }
                exact(c,d,cloud,existing.folder,stop)
                check(cloud.listPage(target,1).length()==0){"Uncertain output folder contains other files; choose a different name"}
                existing.folder
            }else{
                write(file,j);exact(c,d,cloud,parent,stop)
                cloud.createCloudFolder(parent.path,name)
                checkpoint(c,d,cloud,stop)
                Folder(target,cloud.directoryIdentity(d.browser,target)).also{check(it.id>0)}
            }
            j.put("id",result.id).put("state","BOUND");write(file,j)
            exact(c,d,cloud,parent,stop);exact(c,d,cloud,result,stop)
            result
        }
    }
    internal data class ScopedPlan(val directories:List<String>,val files:List<NexusArchiveSession.Member>)
    internal fun scopedPlan(plan:NexusArchiveSession.Plan,member:NexusArchiveFolderExtraction.MemberPin?):ScopedPlan =
        if(member==null)ScopedPlan(if(plan.paged)plan.directories else NexusArchiveFolderExtraction.orderedDirectories(plan.directories),plan.files)
        else ScopedPlan(member.ancestors(plan),listOf(member.select(plan)))

    internal fun scopedSelection(plan:NexusArchiveSession.Plan,members:List<NexusArchiveFolderExtraction.MemberPin>):ScopedPlan{
        val exact=canonicalMembers(members)
        return ScopedPlan(NexusArchiveFolderExtraction.orderedDirectories(exact.flatMap{it.ancestors(plan)}),
            exact.map{it.select(plan)})
    }

    private fun validatePlan(plan:ScopedPlan,root:String){
        fun validatePath(path:String){
            var parent=root
            for(part in path.split('/'))parent=childPath(parent,part)
        }
        for(path in plan.directories)validatePath(path)
        for(member in plan.files){
            validatePath(member.originalPath)
            val name=member.originalPath.substringAfterLast('/')
            check(NduTeraboxClient.safeFileName(name)==name){"TeraBox cannot retain the exact filename: "+member.originalPath}
        }
    }
    internal const val EMPTY_SHA="e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"

    /** Empty files are real archive entries but not nonempty corpus originals.
     * Keep their independent exact-object receipt in the extraction journal.
     * Never enqueue fictitious bytes or declare success from create alone. */
    private fun materializeEmpty(c:Context,source:NexusArchiveSource.Lease,d:Destination,cloud:FgTeraboxClient,
        folder:Folder,member:NexusArchiveSession.Member,session:NexusArchiveSession,siblingName:(String)->Boolean,
        scratch:File,file:AtomicFile,identity:String,stop:AtomicBoolean):Boolean{
        val name=member.originalPath.substringAfterLast('/')
        val stageName=NexusCloudPublication.pinnedStageName(folder.id,EMPTY_SHA,name)
        check(!siblingName(fold(stageName))){"Archive member conflicts with the exact publication staging name"}
        val target=childPath(folder.path,name)
        val stage=childPath(folder.path,stageName)
        val proof=session.stageOne(member,scratch,stop::get)
        try{
            check(proof.sha256==EMPTY_SHA&&proof.file.isFile&&proof.file.length()==0L){"Empty archive member proof failed"}
        }finally{proof.file.delete()}
        return NexusPublicationLock.withFolderLock(c.filesDir,d.browser,folder.path,stop::get){
            val account=NduSettings.uploadAccounts(c).singleOrNull{it.scope==d.upload&&it.browserScope==d.browser}
                ?:error("The original destination is unavailable")
            fun active(){
                check(NduSettings.enabled(c)&&NduSettings.cloudOnly(c)&&NduSettings.stillAuthorized(c,account)){
                    "Reserved TeraBox publication authorization changed"
                }
                source.authority(stop);exact(c,d,cloud,folder,stop)
            }
            active()
            val old=read(file)
            if(old!=null)check(old.getString("path")==member.originalPath&&old.getString("identity")==identity&&
                old.getString("folder")==folder.path&&old.getLong("folderId")==folder.id&&old.getLong("bytes")==0L&&
                old.getLong("crc")==member.crc&&old.getString("sha")==EMPTY_SHA&&
                old.getString("stage")==stage&&old.getString("target")==target&&
                old.getString("state") in setOf("EMPTY_CREATE_INTENT","EMPTY_STAGE_BOUND","EMPTY_MOVE_INTENT","VERIFIED")){
                "Retained empty member identity differs"
            }
            val row=old?:JSONObject().put("path",member.originalPath).put("identity",identity)
                .put("folder",folder.path).put("folderId",folder.id).put("bytes",0L).put("crc",member.crc)
                .put("sha",EMPTY_SHA).put("stage",stage).put("target",target).put("state","EMPTY_CREATE_INTENT")
            var known=row.optLong("remoteId",0L)
            fun observe(leaf:String)=child(c,d,cloud,folder,leaf,stop)
            fun verify(location:Child,path:String,id:Long):Long{
                check(!location.directory&&location.folder.path==path&&location.folder.id==id){
                    "Empty member destination is occupied by a different object"
                }
                active();val at=cloud.verifyEmptyOriginal(d.browser,path,id);active();return at
            }
            fun finish(location:Child):Boolean{
                check(known>0){"Empty member has no retained remote identity"}
                val at=verify(location,target,known)
                check(observe(stageName)==null){"Empty staging object still exists; retained for review"}
                active();row.put("state","VERIFIED").put("readbackAt",at);write(file,row)
                return true
            }
            observe(name)?.let{existing->
                check(old!=null&&row.optString("state") in setOf("EMPTY_MOVE_INTENT","VERIFIED")){
                    "Existing archive member was not modified: "+target
                }
                return@withFolderLock finish(existing)
            }
            check(row.optString("state")!="VERIFIED"){"Previously published empty file moved or was removed; review its location"}
            var staged=observe(stageName)
            if(staged!=null){
                check(old!=null){"Existing staging object was not modified: "+stage}
            }else{
                check(known==0L&&row.optString("state")=="EMPTY_CREATE_INTENT"){
                    "Retained empty staging object moved or was removed"
                }
                write(file,row)
                val uploader=NduTeraboxClient.forAccount(c,account)
                uploader.connect();active()
                // If transport fails after creation, the retained intent is
                // reconciled by exact listing/readback on explicit retry.
                uploader.createEmptyStagedFile(folder.path,stageName,::active)
                staged=observe(stageName)?:error("TeraBox has not created the empty original")
            }
            val actual=checkNotNull(staged)
            if(known==0L)known=actual.folder.id
            verify(actual,stage,known)
            row.put("remoteId",known).put("state","EMPTY_STAGE_BOUND");write(file,row)
            check(observe(name)==null){"Existing archive member was not modified: "+target}
            active();row.put("state","EMPTY_MOVE_INTENT");write(file,row)
            var moveFailure:Exception?=null
            try{cloud.moveFileChecked(stage,folder.path,name,0L,known,"")}
            catch(e:Exception){moveFailure=e}
            active()
            val final=observe(name)?:throw moveFailure?:IOException("Empty file move has not been verified")
            finish(final)
        }
    }

    private fun materialize(c:Context,source:NexusArchiveSource.Lease,d:Destination,cloud:FgTeraboxClient,
        folder:Folder,member:NexusArchiveSession.Member,session:NexusArchiveSession,siblingName:(String)->Boolean,
        scratch:File,file:AtomicFile,job:String,stop:AtomicBoolean):Boolean{
        val registry=NexusRegistry(c);val name=member.originalPath.substringAfterLast('/')
        val identity="nexus-cloud-archive/1:"+job+":"+member.originalPath
        if(member.length==0L)return materializeEmpty(c,source,d,cloud,folder,member,session,siblingName,scratch,file,identity,stop)
        val old=read(file)
        if(old!=null)check(old.getString("path")==member.originalPath&&old.getString("identity")==identity&&
            old.getString("folder")==folder.path&&old.getLong("folderId")==folder.id&&old.getLong("bytes")==member.length&&
            old.getLong("crc")==member.crc){"Retained member identity differs"}
        exact(c,d,cloud,folder,stop);source.authority(stop)
        val savedSha=old?.getString("sha")
        if(savedSha!=null)check(NexusCorpusProtocol.sha.matches(savedSha)){"Invalid retained member proof"}
        val existing=registry.findSourceIdentity(KIND,d.upload,identity)
        if(existing!=null)check(savedSha==existing.sha256&&existing.length==member.length&&existing.displayName==name){"Registered member proof differs"}
        if(savedSha!=null){
            val uri=NexusLibraryProvider.uriFor(c,savedSha).toString()
            val receipt=NduCloudQueue(c).use{it.receiptForPublication(uri,d.upload,CATEGORY,name,folder.path,folder.id)}
            if(receipt!=null){
                check(receipt.readbackSha256==savedSha&&receipt.size==member.length&&
                    receipt.path==childPath(folder.path,name)){"Published member was moved or changed; no new upload assigned"}
                val actual=NexusCloudOperations.inspect(c,d.browser,receipt.path)
                check(actual.fsId==receipt.fsId&&actual.bytes==member.length&&actual.md5.equals(receipt.remoteMd5,true)){
                    "Previously published member changed; review its exact remote location"
                }
                val row=checkNotNull(old)
                row.put("state","VERIFIED").put("remoteId",actual.fsId).put("readbackAt",receipt.readbackAt)
                write(file,row)
                return true
            }
        }
        var retained=old
        val registered=if(existing==null||!registry.localPresent(existing)){
            val verified=session.stageOne(member,scratch,stop::get)
            try{
                check(savedSha==null||savedSha==verified.sha256){"Archive member proof changed"}
                val stageName=NexusCloudPublication.pinnedStageName(folder.id,verified.sha256,name)
                check(!siblingName(fold(stageName))){"Archive member conflicts with the exact publication staging name"}
                val row=retained?:JSONObject().put("path",member.originalPath).put("identity",identity)
                    .put("folder",folder.path).put("folderId",folder.id).put("bytes",member.length).put("crc",member.crc)
                    .put("sha",verified.sha256).put("state","VERIFIED_MEMBER")
                write(file,row);retained=row
                NexusCloudPublication.withArtworkIntakeLock(c){
                    source.authority(stop);checkpoint(c,d,cloud,stop)
                    val item=FileInputStream(verified.file).use{input->
                        registry.ingestForPublication(input,name,FgTeraboxClient.mime(name),KIND,d.upload,identity,
                            member.length,verified.sha256)
                    }
                    check(item.sha256==verified.sha256&&item.length==member.length&&item.displayName==name&&
                        registry.verifyOriginal(item)){"Registered archive member failed readback"}
                    item
                }
            }finally{verified.file.delete()}
        }else{
            check(registry.verifyOriginal(existing)){"Retained member bytes changed"}
            existing
        }
        val row=checkNotNull(retained)
        check(row.getString("sha")==registered.sha256&&registered.displayName==name)
        val stageName=NexusCloudPublication.pinnedStageName(folder.id,registered.sha256,name)
        check(!siblingName(fold(stageName))){"Archive member conflicts with the exact publication staging name"}
        row.put("location",registered.locationId).put("state","REGISTERED");write(file,row)
        exact(c,d,cloud,folder,stop);source.authority(stop)
        NexusCloudPublication.withArtworkIntakeLock(c){
            checkpoint(c,d,cloud,stop);source.authority(stop)
            source.selection.registered?.let{registry.linkDerivative(registered.sha256,it.sha256,"extracted_from",identity)}
            val uri=NexusLibraryProvider.uriFor(c,registered.sha256)
            NduCloudQueue(c).use{queue->
                queue.enqueueScoped(CATEGORY,name,uri,d.upload,folder.path,folder.id)
                check(queue.hasPublicationObligation(uri.toString(),d.upload,CATEGORY,name,folder.path,folder.id)){
                    "Exact archive publication reservation was not retained"
                }
            }
            row.put("state","QUEUED");write(file,row)
        }
        return false
    }
    private fun extract(c:Context,selection:NexusArchiveSource.Selection,d:Destination,parent:Folder,name:String,
                        stop:AtomicBoolean,progress:(Int,Int)->Unit,
                        members:List<NexusArchiveFolderExtraction.MemberPin>?=null):Summary{
        val cloud=FgTeraboxClient.forScope(c,d.browser);exact(c,d,cloud,parent,stop)
        val id=if(members==null)bindingId(selection.sha,selection.binding,d,parent,name) else selectedBindingId(selection.sha,selection.binding,d,parent,name,members)
        val root=File(c.filesDir,"nexus-extractions/cloud-folders").canonicalFile
        check(root.isDirectory||root.mkdirs()||root.isDirectory)
        val dir=File(root,id);check(dir.canonicalFile==dir&&(dir.isDirectory||dir.mkdirs()||dir.isDirectory))
        RandomAccessFile(File(dir,"lease.lock"),"rw").use{lock->
            lock.channel.lock().use{
                val manifest=AtomicFile(File(dir,"job.json"));val prior=read(manifest)
                val binding=JSONObject().put("protocol","nexus-cloud-archive/1").put("id",id)
                    .put("sha",selection.sha).put("source",selection.binding).put("bytes",selection.bytes)
                    .put("browser",d.browser).put("upload",d.upload).put("parent",parent.path)
                    .put("parentId",parent.id).put("name",name)
                members?.let{if(it.size==1)binding.put("member",it.single().json()) else binding.put("members",memberJson(it))}
                if(prior!=null)check(NexusCorpusProtocol.digest(prior.getJSONObject("binding"))==NexusCorpusProtocol.digest(binding)){
                    "Retained extraction destination differs"
                }
                val j=JSONObject().put("binding",binding).put("state","PREPARING")
                val scratch=File(dir,"scratch")
                check(scratch.canonicalFile==scratch&&(scratch.isDirectory||scratch.mkdirs()||scratch.isDirectory))
                scratch.listFiles()?.filter{it.name.startsWith("entry-")&&it.name.endsWith(".part")&&
                    java.nio.file.Files.isRegularFile(it.toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS)}?.forEach{it.delete()}
                try{
                    NexusArchiveSource.open(c,selection.uri,selection.title,selection.mime,stop).use{source->
                        check(NexusArchiveSource.same(selection,source.selection)){"Archive changed since selection"}
                        NexusArchiveSession.openPaged(c,source.file,stop::get).use{session->
                            val plan=if(members==null)scopedPlan(session.plan,null) else scopedSelection(session.plan,members);validatePlan(plan,childPath(parent.path,name))
                            source.verifyCurrent(stop);exact(c,d,cloud,parent,stop);write(manifest,j)
                            val output=directory(c,d,cloud,parent,name,"",record(dir,"directory",""),prior!=null,stop)
                            if(session.plan.paged&&members==null){
                                fun folderAt(path:String):Folder{
                                    if(path.isEmpty())return output
                                    val row=read(record(dir,"directory",path))?:error("Missing retained cloud archive parent")
                                    check(row.getString("path")==path&&row.getString("state")=="BOUND"){"Retained TeraBox folder identity changed"}
                                    var target=output.path;for(part in path.split('/'))target=childPath(target,part)
                                    check(row.getString("target")==target){"Retained TeraBox path changed"}
                                    return Folder(target,row.getLong("id"))
                                }
                                var processed=0;var accepted=0
                                val total=Math.addExact(plan.directories.size,plan.files.size)
                                for(path in plan.directories){
                                    source.authority(stop)
                                    val base=folderAt(path.substringBeforeLast('/',""))
                                    directory(c,d,cloud,base,path.substringAfterLast('/'),path,record(dir,"directory",path),prior!=null,stop)
                                    progress(++processed,total)
                                }
                                for(entry in plan.files){
                                    source.authority(stop)
                                    val parentPath=entry.originalPath.substringBeforeLast('/',"")
                                    val target=folderAt(parentPath)
                                    if(materialize(c,source,d,cloud,target,entry,session,
                                        {folded->session.plan.childName(parentPath,folded)},scratch,
                                        record(dir,"member",entry.originalPath),id,stop))accepted++
                                    progress(++processed,total)
                                    if(processed%8==0)NduCloudScheduler.requestImmediate(c)
                                }
                                exact(c,d,cloud,output,stop)
                                for(path in plan.directories)exact(c,d,cloud,folderAt(path),stop)
                                source.verifyCurrent(stop)
                                val pending=plan.files.size-accepted
                                val folders=Math.addExact(plan.directories.size,1)
                                j.put("state",if(pending==0)"READBACK_RECORDED" else "QUEUED")
                                    .put("files",plan.files.size).put("folders",folders)
                                    .put("verified",accepted).put("queued",pending).put("rootId",output.id)
                                write(manifest,j);NduCloudScheduler.requestImmediate(c)
                                return Summary(plan.files.size,folders,accepted)
                            }
                            val folders=hashMapOf("" to output)
                            val names=hashMapOf<String,MutableSet<String>>()
                            for(path in plan.directories)names.getOrPut(path.substringBeforeLast('/',"")){hashSetOf()}
                                .add(fold(path.substringAfterLast('/')))
                            for(member in plan.files)names.getOrPut(member.originalPath.substringBeforeLast('/',"")){hashSetOf()}
                                .add(fold(member.originalPath.substringAfterLast('/')))
                            var processed=0;var accepted=0
                            val total=Math.addExact(plan.directories.size,plan.files.size)
                            for(path in plan.directories){
                                source.authority(stop)
                                val base=folders.getValue(path.substringBeforeLast('/',""))
                                folders[path]=directory(c,d,cloud,base,path.substringAfterLast('/'),path,
                                    record(dir,"directory",path),prior!=null,stop)
                                progress(++processed,total)
                            }
                            for(member in plan.files){
                                source.authority(stop)
                                val base=member.originalPath.substringBeforeLast('/',"")
                                val target=folders.getValue(base)
                                if(materialize(c,source,d,cloud,target,member,session,{folded->folded in names[base].orEmpty()},
                                    scratch,record(dir,"member",member.originalPath),id,stop))accepted++
                                progress(++processed,total)
                                if(processed%8==0)NduCloudScheduler.requestImmediate(c)
                            }
                            for(folder in folders.values)exact(c,d,cloud,folder,stop)
                            source.verifyCurrent(stop)
                            val pending=plan.files.size-accepted
                            j.put("state",if(pending==0)"READBACK_RECORDED" else "QUEUED")
                                .put("files",plan.files.size).put("folders",folders.size)
                                .put("verified",accepted).put("queued",pending).put("rootId",output.id)
                            write(manifest,j);NduCloudScheduler.requestImmediate(c)
                            return Summary(plan.files.size,folders.size,accepted)
                        }
                    }
                }catch(e:Throwable){
                    runCatching{j.put("state",if(stop.get()||e is InterruptedIOException)"INTERRUPTED" else "INCOMPLETE")
                        .put("error",e.javaClass.simpleName);write(manifest,j)}
                    runCatching{NduCloudScheduler.requestImmediate(c)}
                    throw e
                }
            }
        }
    }
    fun choose(a:Activity,selection:NexusArchiveSource.Selection,d:Destination,
               member:NexusArchiveFolderExtraction.MemberPin?=null){
        browse(a,selection,d,listOf("/"),1,member?.let{listOf(it)})
    }
    fun chooseMembers(a:Activity,selection:NexusArchiveSource.Selection,d:Destination,
                      members:List<NexusArchiveFolderExtraction.MemberPin>){
        browse(a,selection,d,listOf("/"),1,canonicalMembers(members))
    }
    private fun browse(a:Activity,selection:NexusArchiveSource.Selection,d:Destination,path:List<String>,page:Int,
                       members:List<NexusArchiveFolderExtraction.MemberPin>?){
        NexusArchiveFolderExtraction.task(a,"Choose a folder",{stop,_->
            val cloud=FgTeraboxClient.forScope(a,d.browser);checkpoint(a,d,cloud,stop)
            val current=path.last();val id=cloud.directoryIdentity(d.browser,current)
            val rows=cloud.listCloudFolders(current,page);val children=rows.getJSONArray("folders")
            val values=(0 until children.length()).map{children.getJSONObject(it).getString("path")}.distinct()
            check(values.all{it.substringBeforeLast('/').ifEmpty{"/"}==current}){"Folder listing changed"}
            exact(a,d,cloud,Folder(current,id),stop)
            Page(Folder(current,id),values,rows.getBoolean("hasMore"))
        }){result->
            val actions=mutableListOf<Pair<String,()->Unit>>()
            actions.add("Extract here" to {confirm(a,selection,d,result.folder,members)})
            if(path.size>1)actions.add("Parent folder" to {browse(a,selection,d,path.dropLast(1),1,members)})
            for(child in result.children)actions.add(child.substringAfterLast('/') to {browse(a,selection,d,path+child,1,members)})
            if(page>1)actions.add("Previous page" to {browse(a,selection,d,path,page-1,members)})
            if(result.more&&page<100000)actions.add("Next page" to {browse(a,selection,d,path,page+1,members)})
            AlertDialog.Builder(a).setTitle(d.label+" · "+result.folder.path)
                .setItems(actions.map{it.first}.toTypedArray()){_,which->actions[which].second()}
                .setNegativeButton("Cancel",null).show()
        }
    }
    private fun confirm(a:Activity,selection:NexusArchiveSource.Selection,d:Destination,parent:Folder,
                        members:List<NexusArchiveFolderExtraction.MemberPin>?){
        val scope=if(members==null)"Retain all archive directories and queue every supported member to its exact folder."
            else "Queue only "+members.size+" selected file"+(if(members.size==1)" ("+NexusArchiveInspection.literal(members.single().path)+")" else "s")+" and preserve their parent folders."
        val suffix=if(members==null)" extracted" else
            " selected "+NexusOriginalStore.sourceKey(if(members.size==1)members.single().json().toString() else memberJson(members).toString()).take(8)
        val input=EditText(a).apply{setSingleLine();setText(selection.title.substringBeforeLast('.').take(160)+suffix)}
        val dialog=AlertDialog.Builder(a).setTitle("TeraBox output folder").setView(input)
            .setMessage("Create or resume a folder in "+d.label+" · "+parent.path+". Existing unrelated files are not replaced.")
            .setNegativeButton("Cancel",null).setPositiveButton("Review",null).create()
        dialog.setOnShowListener{
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                val name=input.text.toString()
                val target=runCatching{childPath(parent.path,name)}.getOrElse{input.error="Invalid folder name";return@setOnClickListener}
                dialog.dismiss()
                AlertDialog.Builder(a).setTitle("Confirm TeraBox extraction")
                    .setMessage(d.label+" · "+target+"\n\n"+scope+
                        " Cancel stops preparing new members; committed transfers remain in Activity, where they can be paused or cancelled. The original archive is retained.")
                    .setNegativeButton("Cancel",null).setPositiveButton("Extract / resume"){_,_->
                        NexusArchiveFolderExtraction.task(a,"Preparing TeraBox extraction",{stop,progress->
                            extract(a.applicationContext,selection,d,parent,name,stop,progress,members)
                        }){summary->
                            val pending=summary.files-summary.verified
                            AlertDialog.Builder(a).setTitle(if(pending==0)"Readback receipts recorded" else "TeraBox publication queued")
                                .setMessage(summary.folders.toString()+" folders bound to TeraBox.\n"+summary.verified+
                                    " of "+summary.files+" files have exact remote readback receipts. "+pending+
                                    " queued or awaiting readback. See Activity for transfer status. Reopen the same selection and exact destination to resume or recheck.")
                                .setPositiveButton("Close",null).show()
                        }
                    }.show()
            }
        }
        dialog.show()
    }
}
