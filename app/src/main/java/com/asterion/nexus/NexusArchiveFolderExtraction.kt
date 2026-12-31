package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.AtomicFile
import android.widget.EditText
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.*
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Extract an exact archive to a newly named folder inside an explicitly
 * selected connected writable SAF tree. All archive directories, including
 * empty ones, and all member files, including empty files, are preserved.
 * No global import, overwrite, deletion of owner files, or inferred cloud
 * destination. Journal records use actual document IDs and per-file proofs. */
internal object NexusArchiveFolderExtraction {
    private val worker=Executors.newSingleThreadExecutor()
    private fun fold(name:String)=Normalizer.normalize(name,Normalizer.Form.NFC).lowercase(Locale.ROOT)
    internal fun validOutputName(name:String)=name.isNotBlank()&&name.length<=255&&name==name.trim()&&
        name!="."&&name!=".."&&!name.endsWith(".")&&name.none{it=='/'||it=='\\'||it==':'||it.isISOControl()}
    internal fun jobId(sha:String,sourceBinding:String,tree:String,parent:String,name:String):String{
        require(NexusCorpusProtocol.sha.matches(sha)&&validOutputName(name)&&sourceBinding.isNotBlank()&&tree.isNotBlank()&&parent.isNotBlank())
        return NexusOriginalStore.sourceKey(JSONArray(listOf("archive-folder-extraction-v1",sha,sourceBinding,tree,parent,name)).toString())
    }
    internal fun orderedDirectories(paths:Collection<String>):List<String> =
        paths.distinct().sortedWith(compareBy<String>{it.count{c->c=='/'}}.thenBy{it})
    internal fun ambiguousCreateCanBind(state:String,exactName:Boolean,emptyOrPrefix:Boolean,explicitResume:Boolean)=
        state=="CREATE_INTENT"&&exactName&&emptyOrPrefix&&explicitResume

    /** Bound from the displayed admitted member, never from editable path
     * text. CRC is only a selection field: decompression and SHA-256
     * readback are still mandatory for the reopened bytes. */
    data class MemberPin(val format:String,val path:String,val bytes:Long,val crc:Long){
        init{require(format.isNotBlank()&&path.isNotBlank()&&bytes>=0L)}
        fun json()=JSONObject().put("format",format).put("path",path).put("bytes",bytes).put("crc",crc)
        fun select(plan:NexusArchiveSession.Plan):NexusArchiveSession.Member{
            require(plan.format==format)
            return plan.find(path,bytes,crc)
        }
        fun ancestors(plan:NexusArchiveSession.Plan):List<String>{
            val required=linkedSetOf<String>()
            var parent=path.substringBeforeLast('/',"")
            while(parent.isNotEmpty()){
                required.add(parent)
                parent=parent.substringBeforeLast('/',"")
            }
            require(required.all{it in plan.directories}){"A selected member's recorded parent is unavailable."}
            return NexusArchiveFolderExtraction.orderedDirectories(required)
        }
    }

    private fun checkpoint(c:Context,tree:Uri,stop:AtomicBoolean){
        NexusArchiveSource.checkpoint(stop)
        check(NexusDeviceOrganization.hasWrite(c,tree)){"The destination folder permission was revoked"}
    }
    private fun uri(tree:Uri,id:String)=DocumentsContract.buildDocumentUriUsingTree(tree,id)
    private fun children(c:Context,tree:Uri,parent:String,stop:AtomicBoolean):List<NexusDeviceOrganization.Doc>{
        checkpoint(c,tree,stop)
        return NexusDeviceOrganization.children(c,tree,parent).also{checkpoint(c,tree,stop)}
    }
    private fun named(rows:List<NexusDeviceOrganization.Doc>,name:String):NexusDeviceOrganization.Doc?{
        val matches=rows.filter{fold(it.pick.name)==fold(name)}
        check(matches.size<=1){"Destination contains colliding names: "+name}
        return matches.singleOrNull()
    }
    private fun exact(c:Context,tree:Uri,parent:String,name:String,id:String,folder:Boolean,stop:AtomicBoolean):NexusDeviceOrganization.Doc{
        val value=named(children(c,tree,parent,stop),name)?:error("Expected output is unavailable: "+name)
        check(value.pick.id==id&&value.pick.name==name&&value.folder==folder){"Output identity or name changed: "+name}
        return value
    }
    private fun read(file:AtomicFile):JSONObject?{
        return try{JSONObject(String(file.readFully(),Charsets.UTF_8))}
        catch(e:FileNotFoundException){
            if(file.baseFile.exists()||File(file.baseFile.path+".bak").exists())throw e
            null
        }
    }
    private fun write(file:AtomicFile,value:JSONObject){
        var out:FileOutputStream?=null
        try{
            out=file.startWrite();out.write(value.toString().toByteArray(Charsets.UTF_8));file.finishWrite(out)
        }catch(e:Throwable){out?.let{file.failWrite(it)};throw e}
    }
    private fun memberRecord(dir:File,type:String,path:String)=AtomicFile(File(dir,
        NexusOriginalStore.sourceKey(JSONArray(listOf(type,path)).toString())+".json"))
    private fun sameRow(j:JSONObject,type:String,path:String,parent:String,name:String){
        check(j.getString("kind")==type&&j.getString("path")==path&&
            j.getString("parent")==parent&&j.getString("name")==name){"Retained output identity differs"}
    }
    private fun createdId(tree:Uri,result:Uri?):String{
        val value=result?:error("The provider did not return a created document")
        check(value.authority==tree.authority){"Provider returned an unrelated document"}
        return DocumentsContract.getDocumentId(value)
    }

    private fun directory(c:Context,tree:Uri,parent:String,name:String,path:String,file:AtomicFile,
                          resume:Boolean,stop:AtomicBoolean):String{
        var j=read(file)
        if(j!=null)sameRow(j,"directory",path,parent,name)
        val existingReceipt=j
        if(existingReceipt?.has("id")==true){
            val id=existingReceipt.getString("id")
            exact(c,tree,parent,name,id,true,stop)
            if(existingReceipt.optString("state")!="BOUND"){existingReceipt.put("state","BOUND");write(file,existingReceipt)}
            return id
        }
        val present=named(children(c,tree,parent,stop),name)
        if(j==null){
            check(present==null){"A folder or file already exists: "+name}
            j=JSONObject().put("kind","directory").put("path",path).put("parent",parent)
                .put("name",name).put("state","CREATE_INTENT")
            write(file,j)
        }
        val receipt=checkNotNull(j)
        if(present!=null){
            check(ambiguousCreateCanBind(receipt.getString("state"),present.folder&&present.pick.name==name,
                present.folder&&children(c,tree,present.pick.id,stop).isEmpty(),resume)){
                "Uncertain folder creation requires reconciliation; existing content was not modified: "+name
            }
            receipt.put("id",present.pick.id).put("state","BOUND");write(file,receipt)
            return present.pick.id
        }
        checkpoint(c,tree,stop)
        val id=createdId(tree,DocumentsContract.createDocument(c.contentResolver,uri(tree,parent),Document.MIME_TYPE_DIR,name))
        // Retain the returned identity before any subsequent provider query.
        receipt.put("id",id).put("state","RETURNED");write(file,receipt)
        exact(c,tree,parent,name,id,true,stop)
        receipt.put("state","BOUND");write(file,receipt)
        return id
    }

    /** Compare a retained private stage with the verified decompressed source.
     * Only that exact prefix is recoverable. Never truncate an unrelated file. */
    private fun prefix(c:Context,tree:Uri,doc:String,source:File,extent:Long,stop:AtomicBoolean):Long{
        checkpoint(c,tree,stop)
        val bytes=ByteArray(128*1024);val expected=ByteArray(bytes.size)
        var count=0L
        (c.contentResolver.openInputStream(uri(tree,doc))?:throw IOException("Output stage unavailable")).use{input->
            DataInputStream(FileInputStream(source)).use{original->
                while(true){
                    checkpoint(c,tree,stop)
                    val n=input.read(bytes);if(n<0)break
                    check(n>0&&n<=extent-count){"Output stage differs from the original member"}
                    original.readFully(expected,0,n)
                    for(i in 0 until n)check(bytes[i]==expected[i]){"Output stage contains different bytes"}
                    count+=n
                }
            }
        }
        checkpoint(c,tree,stop);return count
    }
    private fun verify(c:Context,tree:Uri,parent:String,name:String,id:String,bytes:Long,sha:String,stop:AtomicBoolean):NexusDeviceOrganization.Doc{
        val before=exact(c,tree,parent,name,id,false,stop)
        val digest=MessageDigest.getInstance("SHA-256")
        var count=0L
        (c.contentResolver.openInputStream(uri(tree,id))?:throw IOException("Output readback unavailable")).use{input->
            val buffer=ByteArray(256*1024)
            while(true){
                checkpoint(c,tree,stop)
                val n=input.read(buffer);if(n<0)break
                check(n>0&&n<=bytes-count){"Output readback extent changed"}
                digest.update(buffer,0,n);count+=n
            }
        }
        check(count==bytes&&NexusCorpusProtocol.hex(digest.digest())==sha){"Output member failed complete SHA-256 readback"}
        val after=exact(c,tree,parent,name,id,false,stop)
        check(before.pick==after.pick&&(after.pick.size<0||after.pick.size==bytes)){"Output changed during readback"}
        return after
    }
    private fun verifiedRow(file:AtomicFile,j:JSONObject,doc:NexusDeviceOrganization.Doc){
        j.put("state","VERIFIED").put("id",doc.pick.id).put("outputSize",doc.pick.size)
            .put("modified",doc.pick.modified).put("outputMime",doc.pick.mime).put("verifiedAt",System.currentTimeMillis())
        write(file,j)
    }
    private fun materialize(c:Context,tree:Uri,parent:String,entry:NexusArchiveSession.Member,
        session:NexusArchiveSession,privateDir:File,file:AtomicFile,resume:Boolean,
        source:NexusArchiveSource.Lease,stop:AtomicBoolean):NexusDeviceOrganization.Doc{
        val name=entry.originalPath.substringAfterLast('/')
        var retained=read(file)
        val before=retained
        if(before!=null){
            sameRow(before,"file",entry.originalPath,parent,name)
            check(before.getLong("bytes")==entry.length&&before.getLong("crc")==entry.crc){"Retained member differs from the selected archive"}
            if(before.getString("state")=="VERIFIED"){
                return verify(c,tree,parent,name,before.getString("id"),entry.length,before.getString("sha"),stop)
                    .also{verifiedRow(file,before,it)}
            }
            if(before.getString("state")=="COMMIT_INTENT"||before.getString("state")=="COMMIT_RETURNED"){
                val listing=children(c,tree,parent,stop)
                val final=named(listing,name)
                if(final!=null){
                    check(final.pick.name==name&&!final.folder&&named(listing,before.getString("stageName"))==null){"Rename outcome is ambiguous; no existing file was overwritten"}
                    if(before.has("returnedId"))check(final.pick.id==before.getString("returnedId")){"Committed output identity changed"}
                    return verify(c,tree,parent,name,final.pick.id,entry.length,before.getString("sha"),stop)
                        .also{verifiedRow(file,before,it)}
                }
            }
        }
        check(named(children(c,tree,parent,stop),name)==null){"An existing destination file was not overwritten: "+entry.originalPath}
        source.authority(stop)
        val staged=session.stageOne(entry,privateDir,stop::get)
        try{
            if(retained==null){
                // The staging name is never a final archive member name.
                // Keep the extension so SAF does not need to invent one.
                val extension=name.substringAfterLast('.',"").takeIf{it.matches(Regex("[A-Za-z0-9]{1,12}"))}
                val stageName=".nexus-"+UUID.randomUUID().toString()+(extension?.let{"."+it}?:"")
                check(named(children(c,tree,parent,stop),stageName)==null){"Private output stage name collision"}
                retained=JSONObject().put("kind","file").put("path",entry.originalPath).put("parent",parent).put("name",name)
                    .put("bytes",entry.length).put("crc",entry.crc).put("sha",staged.sha256)
                    .put("stageName",stageName).put("state","CREATE_INTENT")
                write(file,retained)
            }
            val j=checkNotNull(retained)
            check(j.getString("sha")==staged.sha256){"Archive member proof changed"}
            val stageName=j.getString("stageName")
            val existing=named(children(c,tree,parent,stop),stageName)
            val stageId=when{
                j.has("stageId")->{
                    val id=j.getString("stageId")
                    exact(c,tree,parent,stageName,id,false,stop)
                    id
                }
                existing!=null->{
                    check(ambiguousCreateCanBind(j.getString("state"),!existing.folder&&existing.pick.name==stageName,
                        !existing.folder&&prefix(c,tree,existing.pick.id,staged.file,entry.length,stop)<=entry.length,resume)){
                        "Uncertain private output creation could not be reconciled"
                    }
                    j.put("stageId",existing.pick.id).put("state","STAGE_BOUND");write(file,j)
                    existing.pick.id
                }
                else->{
                    checkpoint(c,tree,stop)
                    val id=createdId(tree,DocumentsContract.createDocument(c.contentResolver,uri(tree,parent),
                        FgTeraboxClient.mime(name),stageName))
                    j.put("stageId",id).put("state","STAGE_RETURNED");write(file,j)
                    exact(c,tree,parent,stageName,id,false,stop)
                    j.put("state","STAGE_BOUND");write(file,j)
                    id
                }
            }
            val already=prefix(c,tree,stageId,staged.file,entry.length,stop)
            if(already!=entry.length){
                // Only the journal-owned stage is rewritten, after comparing
                // its complete retained prefix and checking its exact ID.
                exact(c,tree,parent,stageName,stageId,false,stop)
                j.put("state","WRITING");write(file,j)
                checkpoint(c,tree,stop);source.authority(stop)
                (c.contentResolver.openOutputStream(uri(tree,stageId),"rwt")?:throw IOException("Output stage cannot be written")).use{out->
                    FileInputStream(staged.file).use{input->
                        val buffer=ByteArray(256*1024)
                        var count=0L
                        while(true){
                            checkpoint(c,tree,stop)
                            val n=input.read(buffer);if(n<0)break
                            check(n>0&&n<=entry.length-count)
                            out.write(buffer,0,n);count+=n
                        }
                        check(count==entry.length);out.flush()
                    }
                }
            }
            verify(c,tree,parent,stageName,stageId,entry.length,staged.sha256,stop)
            j.put("state","STAGED");write(file,j)
            check(named(children(c,tree,parent,stop),name)==null){"Destination appeared during extraction; no overwrite attempted"}
            source.authority(stop);checkpoint(c,tree,stop)
            j.put("state","COMMIT_INTENT");write(file,j)
            val id=createdId(tree,DocumentsContract.renameDocument(c.contentResolver,uri(tree,stageId),name))
            j.put("returnedId",id).put("state","COMMIT_RETURNED");write(file,j)
            val result=verify(c,tree,parent,name,id,entry.length,staged.sha256,stop)
            check(named(children(c,tree,parent,stop),stageName)==null){"Provider left an unresolved staging document"}
            verifiedRow(file,j,result);return result
        }finally{staged.file.delete()}
    }

    /** One exact source and one exact selected output location per job.
     * Each row is independently durable, rather than rewriting the whole
     * archive's manifest after every member. */
    private fun extract(c:Context,selection:NexusArchiveSource.Selection,tree:Uri,parent:String,name:String,
                        stop:AtomicBoolean,progress:(Int,Int)->Unit,member:MemberPin?=null):Int{
        checkpoint(c,tree,stop)
        val scope=if(member==null)selection.binding else NexusCorpusProtocol.canonical(JSONObject()
            .put("scope","nexus.archive.single-member/1").put("source",selection.binding).put("member",member.json()))
        val id=jobId(selection.sha,scope,tree.toString(),parent,name)
        val root=File(c.filesDir,"nexus-extractions/folders").canonicalFile
        check(root.isDirectory||root.mkdirs()||root.isDirectory)
        val dir=File(root,id);check(dir.canonicalFile==dir&&(dir.isDirectory||dir.mkdirs()||dir.isDirectory))
        RandomAccessFile(File(dir,"lease.lock"),"rw").use{lock->
            lock.channel.lock().use{
                val manifest=AtomicFile(File(dir,"job.json"))
                val prior=read(manifest)
                val binding=JSONObject().put("protocol","nexus-archive-folder/1").put("sha",selection.sha)
                    .put("bytes",selection.bytes).put("source",selection.binding).put("tree",tree.toString())
                    .put("parent",parent).put("name",name)
                member?.let{binding.put("selectedMember",it.json())}
                if(prior!=null)check(NexusCorpusProtocol.digest(prior.getJSONObject("binding"))==NexusCorpusProtocol.digest(binding)){"Extraction scope changed"}
                val j=JSONObject().put("binding",binding).put("state","RUNNING")
                write(manifest,j)
                val privateDir=File(dir,"scratch")
                check(privateDir.canonicalFile==privateDir&&(privateDir.isDirectory||privateDir.mkdirs()||privateDir.isDirectory))
                // Remove only our process-private uncommitted decompression
                // scratch files after acquiring the exclusive job lock.
                privateDir.listFiles()?.filter{it.name.startsWith("entry-")&&it.name.endsWith(".part")&&
                    java.nio.file.Files.isRegularFile(it.toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS)}?.forEach{it.delete()}
                try{
                    NexusArchiveSource.open(c,selection.uri,selection.title,selection.mime,stop).use{source->
                        check(NexusArchiveSource.same(selection,source.selection)){"Archive changed since selection; reopen its contents"}
                        NexusArchiveSession.openPaged(c,source.file,stop::get).use{session->
                            val plan=session.plan
                            val files=member?.let{listOf(it.select(plan))}?:plan.files
                            val directories=member?.ancestors(plan)?:if(plan.paged)plan.directories else orderedDirectories(plan.directories)
                            val total=Math.addExact(files.size,directories.size)
                            j.put("format",plan.format).put("files",files.size).put("directories",directories.size)
                                .put("expanded",member?.bytes?:plan.bytes);write(manifest,j)
                            val rootId=directory(c,tree,parent,name,"",memberRecord(dir,"directory",""),prior!=null,stop)
                            var complete=0
                            if(plan.paged&&member==null){
                                complete=pagedFolder(c,tree,rootId,plan,session,dir,privateDir,prior!=null,source,stop,progress)
                            }else{
                                val ids=hashMapOf("" to rootId)
                                val expected=hashMapOf<String,MutableMap<String,NexusDeviceOrganization.Doc>>()
                                val folderNames=hashMapOf<String,MutableMap<String,String>>()
                                for(path in directories){
                                    source.authority(stop)
                                    val parentPath=path.substringBeforeLast('/',"")
                                    val parentId=ids.getValue(parentPath)
                                    val leaf=path.substringAfterLast('/')
                                    val actual=directory(c,tree,parentId,leaf,path,memberRecord(dir,"directory",path),prior!=null,stop)
                                    ids[path]=actual
                                    folderNames.getOrPut(parentId){linkedMapOf()}[leaf]=actual
                                    progress(++complete,total)
                                }
                                for(entry in files){
                                    checkpoint(c,tree,stop);source.authority(stop)
                                    val parentId=ids.getValue(entry.originalPath.substringBeforeLast('/',""))
                                    val doc=materialize(c,tree,parentId,entry,session,privateDir,
                                        memberRecord(dir,"file",entry.originalPath),prior!=null,source,stop)
                                    expected.getOrPut(parentId){linkedMapOf()}[entry.originalPath.substringAfterLast('/')]=doc
                                    progress(++complete,total)
                                }
                                // Confirm hierarchy and exact names/IDs; never
                                // remove outside additions to manufacture a match.
                                for(idAt in ids.values){
                                    val wanted=expected[idAt].orEmpty()
                                    val wantedFolders=folderNames[idAt].orEmpty()
                                    val actual=children(c,tree,idAt,stop)
                                    check(actual.size==wanted.size+wantedFolders.size&&actual.all{doc->
                                        if(doc.folder)wantedFolders[doc.pick.name]==doc.pick.id
                                        else wanted[doc.pick.name]?.pick==doc.pick
                                    }){"Extracted hierarchy or verified file metadata changed; all retained files were preserved"}
                                }
                            }
                            exact(c,tree,parent,name,rootId,true,stop)
                            source.verifyCurrent(stop)
                            checkpoint(c,tree,stop)
                            j.put("state","VERIFIED").put("rootId",rootId).put("completed",complete)
                            write(manifest,j)
                            // Existing metadata maintenance discovers the new
                            // files without forcing a complete reindex.
                            runCatching{NexusLibraryInventoryJob.scheduleContinuation(c)}
                            return files.size
                        }
                    }
                }catch(e:Throwable){
                    runCatching{j.put("state",if(stop.get()||e is InterruptedIOException)"INTERRUPTED" else "INCOMPLETE")
                        .put("error",e.javaClass.simpleName);write(manifest,j)}
                    throw e
                }
            }
        }
    }

    /** Full ZIP folder extraction: each parent/document identity lives in
     * its durable existing per-path receipt, not a map of the entire archive
     * hierarchy. The roster's exact child lookup verifies every destination
     * folder without removing any unrelated additions. */
    private fun pagedFolder(c:Context,tree:Uri,rootId:String,plan:NexusArchiveSession.Plan,session:NexusArchiveSession,
        dir:File,privateDir:File,resume:Boolean,source:NexusArchiveSource.Lease,stop:AtomicBoolean,
        progress:(Int,Int)->Unit):Int{
        val total=Math.addExact(plan.files.size,plan.directories.size)
        fun parentId(path:String):String{
            if(path.isEmpty())return rootId
            val row=read(memberRecord(dir,"directory",path))?:error("Missing retained archive parent")
            check(row.getString("kind")=="directory"&&row.getString("path")==path&&row.getString("state")=="BOUND"){
                "Retained archive directory identity changed"
            }
            return row.getString("id")
        }
        var complete=0
        for(path in plan.directories){
            source.authority(stop)
            directory(c,tree,parentId(path.substringBeforeLast('/',"")),path.substringAfterLast('/'),path,
                memberRecord(dir,"directory",path),resume,stop)
            progress(++complete,total)
        }
        for(entry in plan.files){
            checkpoint(c,tree,stop);source.authority(stop)
            materialize(c,tree,parentId(entry.originalPath.substringBeforeLast('/',"")),entry,session,privateDir,
                memberRecord(dir,"file",entry.originalPath),resume,source,stop)
            progress(++complete,total)
        }
        fun verifyParent(path:String){
            val id=parentId(path);val actual=children(c,tree,id,stop)
            check(actual.size==plan.childCount(path)){"Extracted hierarchy changed; retained files were preserved"}
            val observed=HashSet<String>()
            for(doc in actual){
                checkpoint(c,tree,stop)
                val leaf=doc.pick.name
                val child=if(path.isEmpty())leaf else "$path/$leaf"
                check(observed.add(fold(leaf))&&plan.containsPath(child,doc.folder)){
                    "Extracted destination contains an unexpected or colliding path"
                }
                val kind=if(doc.folder)"directory" else "file"
                val receipt=read(memberRecord(dir,kind,child))?:error("Missing retained output receipt")
                sameRow(receipt,kind,child,id,leaf)
                check(receipt.getString("id")==doc.pick.id){
                    "Extracted output identity changed; retained files were preserved"
                }
                if(!doc.folder)check(receipt.getString("state")=="VERIFIED"&&
                    receipt.getLong("outputSize")==doc.pick.size&&receipt.getLong("modified")==doc.pick.modified&&
                    receipt.getString("outputMime")==doc.pick.mime){
                    "Extracted file metadata changed; retained files were preserved"
                }
            }
        }
        verifyParent("")
        for(path in plan.directories)verifyParent(path)
        return complete
    }

    internal fun <T> task(a:Activity,label:String,work:(AtomicBoolean,(Int,Int)->Unit)->T,done:(T)->Unit){
        val stop=AtomicBoolean(false)
        val dialog=AlertDialog.Builder(a).setTitle(label).setMessage("Checking the selected original and destination")
            .setNegativeButton("Cancel"){_,_->stop.set(true)}.create()
        dialog.setOnCancelListener{stop.set(true)};dialog.show()
        worker.execute{
            val result=runCatching{work(stop){completed,total->
                a.runOnUiThread{if(dialog.isShowing)dialog.setMessage(completed.toString()+" / "+total+" items processed")}
            }}
            a.runOnUiThread{
                if(a.isDestroyed||a.isFinishing)return@runOnUiThread
                if(dialog.isShowing)dialog.dismiss()
                result.onSuccess{if(!stop.get())done(it)}.onFailure{
                    if(!stop.get())AlertDialog.Builder(a).setTitle("Extraction incomplete")
                        .setMessage((it.message?:"The source or destination is unavailable")+
                            "\n\nReopen the same archive and destination to resume. No existing owner files are deleted.")
                        .setPositiveButton("Close",null).show()
                }
            }
        }
    }
    private fun label(a:Activity,tree:Uri):String=runCatching{
        val root=DocumentsContract.getTreeDocumentId(tree)
        a.contentResolver.query(uri(tree,root),arrayOf(Document.COLUMN_DISPLAY_NAME),null,null,null)?.use{
            if(it.moveToFirst())it.getString(0)else null
        }
    }.getOrNull()?.takeIf{it.isNotBlank()}?: "Connected folder"
    @JvmStatic fun choose(a:Activity,selection:NexusArchiveSource.Selection)=chooseScoped(a,selection,null)
    @JvmStatic fun chooseMember(a:Activity,source:NexusArchiveSource.Selection,member:MemberPin)=chooseScoped(a,source,member)
    /** Gallery extraction never offers a device destination or bulk registration. */
    @JvmStatic fun chooseCloudMember(a:Activity,source:NexusArchiveSource.Selection,member:MemberPin)=
        chooseCloudMembers(a,source,listOf(member))
    @JvmStatic fun chooseCloudMembers(a:Activity,source:NexusArchiveSource.Selection,members:List<MemberPin>){
        require(members.isNotEmpty())

        task(a,"Choose TeraBox destination",{_,_->NexusCloudArchiveExtraction.destinations(a)}){slots->
            val slot=slots.singleOrNull()
            if(slot!=null)NexusCloudArchiveExtraction.chooseMembers(a,source,slot,members)
            else AlertDialog.Builder(a).setTitle("TeraBox unavailable")
                .setMessage("Reconnect your Library before extracting the selected files.").setPositiveButton("Close",null).show()
        }
    }


    private fun chooseScoped(a:Activity,selection:NexusArchiveSource.Selection,member:MemberPin?){
        task(a,"Choose extraction location",{_,_->
            val cloud=NexusCloudArchiveExtraction.destinations(a)
            val roots=NexusSourceRegistry(a).roots().filter{it.authority!=FgTeraboxDocumentsProvider.AUTHORITY&&
                NexusDeviceOrganization.hasWrite(a,it)}.map{it to label(a,it)}
            cloud to roots
        }){(cloud,roots)->
            val options=mutableListOf<Pair<String,()->Unit>>()
            cloud.singleOrNull()?.let{slot->
                if(roots.isEmpty()){
                    NexusCloudArchiveExtraction.choose(a,selection,slot,member)
                    return@task
                }
                options.add("Library folders" to {NexusCloudArchiveExtraction.choose(a,selection,slot,member)})
            }
            for((tree,title) in roots){
                options.add(title to {browse(a,selection,tree,listOf(DocumentsContract.getTreeDocumentId(tree)),member)})
            }
            if(options.isEmpty())AlertDialog.Builder(a).setTitle("No writable destination")
                .setMessage("Open Library to connect or select a writable device folder.")
                .setPositiveButton("Close",null).show()
            else AlertDialog.Builder(a).setTitle(if(member==null)"Extract to connected folder" else "Extract just the selected file")
                .setItems(options.map{it.first}.toTypedArray()){_,which->options[which].second()}
                .setNegativeButton("Cancel",null).show()
        }
    }

    private fun browse(a:Activity,source:NexusArchiveSource.Selection,tree:Uri,path:List<String>,member:MemberPin?=null){
        val parent=path.last()
        task(a,"Choose destination",{stop,_->children(a,tree,parent,stop).filter{it.folder}}){folders->
            val options=mutableListOf("Extract here")
            if(path.size>1)options.add("Parent folder")
            options.addAll(folders.map{it.pick.name})
            AlertDialog.Builder(a).setTitle("Choose destination folder").setItems(options.toTypedArray()){_,which->
                when{
                    which==0->{
                        val entry=EditText(a).apply{setSingleLine();setText(source.title.substringBeforeLast('.').take(180)+
                            if(member==null)" extracted" else " selected")}
                        AlertDialog.Builder(a).setTitle("Output folder").setView(entry)
                            .setMessage((if(member==null)"All archive paths are retained." else
                                "Only "+NexusArchiveInspection.literal(member.path)+" and its parent folders are included.")+
                                " Create a new folder or resume this exact extraction. Existing files are never replaced.")
                            .setNegativeButton("Cancel",null).setPositiveButton("Extract / resume"){_,_->
                                val name=entry.text.toString()
                                if(!validOutputName(name)){
                                    AlertDialog.Builder(a).setTitle("Invalid folder name").setPositiveButton("Close",null).show()
                                }else task(a,"Extracting archive",{stop,progress->
                                    extract(a.applicationContext,source,tree,parent,name,stop,progress,member)
                                }){count->
                                    AlertDialog.Builder(a).setTitle("Extraction verified")
                                        .setMessage(count.toString()+" files extracted with their directory structure. The original archive is retained.")
                                        .setPositiveButton("Close",null).show()
                                }
                            }.show()
                    }
                    path.size>1&&which==1->browse(a,source,tree,path.dropLast(1),member)
                    else->browse(a,source,tree,path+folders[which-if(path.size>1)2 else 1].pick.id,member)
                }
            }.setNegativeButton("Cancel",null).show()
        }
    }
}
