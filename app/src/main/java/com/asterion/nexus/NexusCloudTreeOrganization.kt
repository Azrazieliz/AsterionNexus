package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.util.AtomicFile
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.azrael.pixivdumpsync.NduCloudQueue
import com.azrael.pixivdumpsync.NduSettings
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxSearchIndex
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.text.Normalizer
import java.util.ArrayDeque
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Durable same-account organization for real files and complete selected
 * folder trees. No artwork-only filter and no replacement Library index.
 * A move retains provider identities; a copy requires independent byte
 * proof on both sides and does not remove its source. */
internal object NexusCloudTreeOrganization {
    data class Pick(val scope:String,val path:String,val id:Long,val folder:Boolean,val bytes:Long,val modified:Long)
    data class Node(val relative:String,val id:Long,val folder:Boolean,val bytes:Long,val modified:Long,
                    val md5:String,val sha:String){
        fun json()=JSONObject().put("relative",relative).put("id",id).put("folder",folder).put("bytes",bytes)
            .put("modified",modified).put("md5",md5).put("sha",sha)
        companion object{
            fun parse(j:JSONObject)=Node(j.getString("relative"),j.getLong("id"),j.getBoolean("folder"),
                j.getLong("bytes"),j.getLong("modified"),j.getString("md5"),j.getString("sha"))
        }
    }
    private data class Child(val path:String,val id:Long,val folder:Boolean,val bytes:Long,val modified:Long)
    private fun parent(path:String)=path.substringBeforeLast('/').ifEmpty{"/"}
    private fun fold(name:String)=Normalizer.normalize(name,Normalizer.Form.NFC).lowercase(Locale.ROOT)
    private fun active(stop:AtomicBoolean,client:FgTeraboxClient,scope:String){
        if(stop.get()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Organization stopped")
        client.requireScope(scope)
    }
    internal fun targets(items:List<Pick>,destination:String,newName:String?):List<String>{
        require(items.isNotEmpty()&&items.map{it.scope}.distinct().size==1)
        require(items.all{it.id>0&&it.path!="/"&&it.path.startsWith("/")})
        require(items.map{it.id}.distinct().size==items.size&&items.map{it.path}.distinct().size==items.size)
        require(newName==null||items.size==1)
        for(item in items)require(items.none{it!=item&&item.path.startsWith(it.path+"/")}){
            "Select a parent folder or its descendants, not both"
        }
        val paths=items.map{item->
            val name=newName?:item.path.substringAfterLast('/')
            val target=NexusCloudOperations.target(destination,name)
            require(target!=item.path&&!destination.startsWith(item.path+"/")&&destination!=item.path){
                "Choose a different destination outside the selected item"
            }
            target
        }
        require(paths.map(::fold).distinct().size==paths.size){"Selected filenames collide in the destination"}
        return paths
    }
    private fun list(client:FgTeraboxClient,scope:String,directory:String,id:Long,stop:AtomicBoolean):List<Child>{
        active(stop,client,scope)
        check(client.directoryIdentity(scope,directory)==id){"Folder identity changed"}
        val result=ArrayList<Child>();val paths=HashSet<String>();val ids=HashSet<Long>()
        for(page in 1..100000){
            active(stop,client,scope)
            val rows=client.listPage(directory,page)
            for(i in 0 until rows.length()){
                val row=rows.getJSONObject(i);val path=row.getString("path")
                val objectId=row.getLong("fs_id");val kind=row.getInt("isdir")
                val name=row.getString("server_filename")
                check(NexusCloudOperations.target(directory,name)==path&&paths.add(path)&&ids.add(objectId)&&
                    objectId>0&&kind in 0..1){"Incomplete or changing folder listing"}
                result.add(Child(path,objectId,kind==1,if(kind==1)0L else row.getLong("size"),
                    FgCloudRevision.fromProviderSeconds(row.optLong("server_mtime",-1))))
            }
            if(rows.length()<FgTeraboxClient.pageSize()){
                active(stop,client,scope);check(client.directoryIdentity(scope,directory)==id){"Folder identity changed"}
                return result
            }
        }
        error("Folder listing incomplete")
    }
    private fun locate(client:FgTeraboxClient,scope:String,path:String,stop:AtomicBoolean):Child?{
        val folder=parent(path);val id=client.directoryIdentity(scope,folder)
        val hits=list(client,scope,folder,id,stop).filter{fold(it.path.substringAfterLast('/'))==fold(path.substringAfterLast('/'))}
        check(hits.size<=1){"Ambiguous filename in destination"}
        return hits.singleOrNull()?.also{check(it.path==path){"Destination contains a colliding filename"}}
    }
    private fun hex(bytes:ByteArray)=bytes.joinToString(""){String.format(Locale.ROOT,"%02x",it.toInt() and 255)}
    private fun fileNode(client:FgTeraboxClient,scope:String,child:Child,relative:String,
                         hash:Boolean,stop:AtomicBoolean):Node{
        active(stop,client,scope)
        val before=client.fileDetails(child.path)
        val size=before.getLong("size");val modified=FgCloudRevision.fromProviderSeconds(before.optLong("server_mtime",-1))
        check(before.getString("path")==child.path&&before.getInt("isdir")==0&&before.getLong("fs_id")==child.id&&
            size==child.bytes&&size>=0L&&(child.modified<=0||modified==child.modified)){"Selected file changed"}
        val md5=NexusCloudObservation.checksum(before)
        var sha=""
        if(hash){
            val revision=FgCloudRevision.Selection(child.path,child.id,size,modified)
            if(size==0L){
                client.verifyEmptyOriginal(scope,child.path,child.id);sha=NexusCloudArchiveExtraction.EMPTY_SHA
            }else{
                val digest=MessageDigest.getInstance("SHA-256");val transport=MessageDigest.getInstance("MD5")
                var count=0L;val buffer=ByteArray(128*1024)
                client.openRangeStream(child.path,0,size,revision).use{input->
                    while(true){
                        active(stop,client,scope)
                        val n=input.read(buffer);if(n<0)break
                        if(n>0){check(n<=size-count){"Original extent changed"};count+=n;digest.update(buffer,0,n);transport.update(buffer,0,n)}
                    }
                }
                check(count==size&&(md5.isEmpty()||hex(transport.digest())==md5)){"Original byte verification failed"}
                sha=hex(digest.digest())
            }
            revision.requireDetails(client.fileDetails(child.path))
        }
        active(stop,client,scope)
        return Node(relative,child.id,false,size,modified,md5,sha)
    }
    private fun snapshot(client:FgTeraboxClient,scope:String,root:Child,hash:Boolean,stop:AtomicBoolean):List<Node>{
        val stack=ArrayDeque<Child>();stack.add(root)
        val rows=ArrayList<Node>();val seen=HashSet<Long>();val paths=HashSet<String>()
        while(stack.isNotEmpty()){
            active(stop,client,scope)
            val child=stack.removeLast()
            check(seen.add(child.id)&&paths.add(child.path)){"Repeated or cyclic cloud object"}
            val relative=if(child.path==root.path)"" else {
                check(child.path.startsWith(root.path+"/"));child.path.substring(root.path.length+1)
            }
            if(child.folder){
                rows.add(Node(relative,child.id,true,0L,0L,"",""))
                list(client,scope,child.path,child.id,stop).asReversed().forEach{stack.add(it)}
            }else rows.add(fileNode(client,scope,child,relative,hash,stop))
        }
        return rows.sortedBy{it.relative}
    }
    internal fun sameTree(expected:List<Node>,actual:List<Node>,copy:Boolean):Boolean{
        if(expected.size!=actual.size||expected.isEmpty())return false
        val byPath=actual.associateBy{it.relative}
        val sourceIds=expected.map{it.id}.toHashSet()
        if(byPath.size!=actual.size||actual.map{it.id}.distinct().size!=actual.size)return false
        return expected.all{old->
            val now=byPath[old.relative]?:return@all false
            old.folder==now.folder&&old.bytes==now.bytes&&
                if(copy)now.id !in sourceIds&&(old.folder||old.sha.matches(Regex("[0-9a-f]{64}"))&&old.sha==now.sha)
                else old.id==now.id&&(old.folder||
                    (old.modified<=0||now.modified==old.modified)&&(old.md5.isEmpty()||old.md5==now.md5))
        }
    }
    private fun root(c:Context)=File(c.filesDir,"nexus-cloud-tree-operations").apply{check(isDirectory||mkdirs()||isDirectory)}
    private fun journal(c:Context,id:String):AtomicFile{
        require(UUID.fromString(id).toString()==id)
        return AtomicFile(File(root(c),id+".json"))
    }
    private fun write(c:Context,j:JSONObject):JSONObject{
        val file=journal(c,j.getString("id"));val out=file.startWrite()
        try{out.write(j.toString().toByteArray(Charsets.UTF_8));file.finishWrite(out)}
        catch(e:Exception){file.failWrite(out);throw e}
        return j
    }
    private fun read(c:Context,id:String):JSONObject=JSONObject(String(journal(c,id).readFully(),Charsets.UTF_8)).also{
        check(it.getInt("version")==1&&it.getString("id")==id)
    }
    fun history(c:Context):List<JSONObject> =root(c).listFiles().orEmpty().filter{it.extension=="json"}
        .map{read(c,it.nameWithoutExtension)}.sortedByDescending{it.getLong("created")}
    private fun nodes(j:JSONObject):List<Node>{
        val a=j.getJSONArray("nodes")
        return (0 until a.length()).map{Node.parse(a.getJSONObject(it))}
    }
    private fun locks(source:String,target:String,rows:List<Node>):List<String>{
        val directories=rows.filter{it.folder}.flatMap{node->
            if(node.relative.isEmpty())listOf(source,target)else listOf("$source/${node.relative}","$target/${node.relative}")
        }
        return listOf(parent(source),parent(target))+directories
    }
    private fun note(c:Context,client:FgTeraboxClient,scope:String,from:String,to:String,rows:List<Node>){
        val registry=NexusRegistry(c);val upload=NduSettings.uploadAccount(c,scope)
        fun update(queue:NduCloudQueue?){
            for(node in rows.filter{it.folder}){
                val old=if(node.relative.isEmpty())from else "$from/${node.relative}"
                val new=if(node.relative.isEmpty())to else "$to/${node.relative}"
                check(client.directoryIdentity(scope,new)==node.id){"Relocated folder identity changed"}
                queue?.relocatePinnedDestination(checkNotNull(upload).scope,node.id,old,new)
            }
            for(node in rows.filter{!it.folder&&it.bytes>0L}){
                val old=if(node.relative.isEmpty())from else "$from/${node.relative}"
                val new=if(node.relative.isEmpty())to else "$to/${node.relative}"
                registry.noteRemoteMove(scope,node.id,old,new,node.bytes,node.md5)
                queue?.relocateVerified(checkNotNull(upload).scope,node.id,old,new,node.bytes)
            }
        }
        if(upload!=null)NduCloudQueue(c).use{update(it)}else update(null)
        FgTeraboxSearchIndex(c,client,scope,null).use{it.noteMoved(scope,from,to)}
    }
    @Synchronized fun perform(c:Context,pick:Pick,target:String,copy:Boolean,stop:AtomicBoolean):JSONObject{
        val destination=parent(target);val scope=pick.scope
        require(targets(listOf(pick),destination,target.substringAfterLast('/')).single()==target)
        val client=FgTeraboxClient.forScope(c,scope)
        val selected=locate(client,scope,pick.path,stop)?:error("Selected item unavailable")
        check(selected.id==pick.id&&selected.folder==pick.folder&&(pick.folder||selected.bytes==pick.bytes)&&
            (pick.folder||pick.modified<=0||selected.modified==pick.modified)){"Selected item changed"}
        val before=snapshot(client,scope,selected,copy,stop)
        val destinationId=client.directoryIdentity(scope,destination)
        return NexusPublicationLock.withFolderLocks(c.filesDir,scope,locks(pick.path,target,before),stop::get){
            active(stop,client,scope)
            check(history(c).none{it.getString("scope")==scope&&it.getString("state") in setOf("REQUESTED","UNKNOWN","UNDO_REQUESTED","UNDO_UNKNOWN")&&
                listOf(it.getString("source"),it.getString("target")).any{p->
                    listOf(pick.path,target).any{q->p==q||p.startsWith(q+"/")||q.startsWith(p+"/")}
                }}){"Reconcile the affected operation in cloud organization history first"}
            val current=locate(client,scope,pick.path,stop)?:error("Selected item unavailable")
            check(sameTree(before,snapshot(client,scope,current,false,stop),false)){"Selected tree changed"}
            check(client.directoryIdentity(scope,destination)==destinationId&&locate(client,scope,target,stop)==null){
                "Destination changed or contains an existing item"
            }
            val j=JSONObject().put("version",1).put("id",UUID.randomUUID().toString()).put("scope",scope)
                .put("source",pick.path).put("target",target).put("destinationId",destinationId)
                .put("sourceParentId",client.directoryIdentity(scope,parent(pick.path)))
                .put("copy",copy).put("created",System.currentTimeMillis()).put("state","REQUESTED")
                .put("nodes",JSONArray(before.map{it.json()}))
            write(c,j)
            val first=before.single{it.relative.isEmpty()}
            try{
                active(stop,client,scope)
                client.transferSelectedCloud(scope,pick.path,first.id,first.folder,first.bytes,first.modified,first.md5,
                    destination,destinationId,target.substringAfterLast('/'),copy)
            }catch(e:Exception){
                j.put("state","UNKNOWN").put("error",e.message.orEmpty().take(240));write(c,j)
            }
            reconcileLocked(c,j,client,stop,false)
        }
    }
    private fun reconcileLocked(c:Context,j:JSONObject,client:FgTeraboxClient,stop:AtomicBoolean,undo:Boolean):JSONObject{
        val scope=j.getString("scope");val copy=j.getBoolean("copy");val rows=nodes(j)
        val from=j.getString(if(undo)"target" else "source");val to=j.getString(if(undo)"source" else "target")
        val expectedParent=j.getLong(if(undo)"sourceParentId" else "destinationId")
        val formerParent=j.getLong(if(undo)"destinationId" else "sourceParentId")
        try{
            active(stop,client,scope)
            check(client.directoryIdentity(scope,parent(to))==expectedParent&&
                client.directoryIdentity(scope,parent(from))==formerParent){"Reserved folder identity changed"}
            val target=locate(client,scope,to,stop);val original=locate(client,scope,from,stop)
            if(target==null){
                check(original!=null&&sameTree(rows,snapshot(client,scope,original,false,stop),false)){"Source or destination identity unresolved"}
                return write(c,j.put("state",if(undo)"COMPLETED" else "NOT_APPLIED").put("error",""))
            }
            val destinationRows=snapshot(client,scope,target,copy,stop)
            check(sameTree(rows,destinationRows,copy)){"Destination tree does not match the recorded original"}
            if(copy){
                check(original!=null){"Original unavailable after copy"}
                val retained=snapshot(client,scope,original,true,stop)
                check(sameTree(rows,retained,false)&&rows.map{it.relative to it.sha}==retained.map{it.relative to it.sha}){"Source changed during copy"}
            }else{
                check(original==null){"Original location is still occupied; reconcile before retry"}
                note(c,client,scope,from,to,rows)
            }
            return write(c,j.put("state",if(undo)"ROLLED_BACK" else "COMPLETED").put("error","")
                .put("resultId",target.id).put("verifiedAt",System.currentTimeMillis()))
        }catch(e:Exception){
            return write(c,j.put("state",if(undo)"UNDO_UNKNOWN" else "UNKNOWN")
                .put("error",e.message.orEmpty().take(240)))
        }
    }
    /** Journal creation separately: there is no moved source and an
     * uncertain request cannot be retried without identifying its result. */
    @Synchronized fun createFolder(c:Context,scope:String,directory:String,name:String,stop:AtomicBoolean):JSONObject{
        val target=NexusCloudOperations.target(directory,name)
        val client=FgTeraboxClient.forScope(c,scope)
        val parentId=client.directoryIdentity(scope,directory)
        return NexusPublicationLock.withFolderLocks(c.filesDir,scope,listOf(directory,target),stop::get){
            active(stop,client,scope)
            check(history(c).none{it.getString("scope")==scope&&it.getString("state") in setOf("REQUESTED","UNKNOWN","UNDO_REQUESTED","UNDO_UNKNOWN")&&
                listOf(it.getString("source"),it.getString("target")).any{p->p==directory||p==target||target.startsWith(p+"/")||p.startsWith(target+"/")}
            }){"Reconcile the affected operation in cloud organization history first"}
            check(client.directoryIdentity(scope,directory)==parentId&&locate(client,scope,target,stop)==null){
                "Parent identity changed or folder name already exists"
            }
            val j=JSONObject().put("version",1).put("id",UUID.randomUUID().toString()).put("scope",scope)
                .put("source",directory).put("target",target).put("destinationId",parentId)
                .put("kind","CREATE_FOLDER").put("copy",false).put("nodes",JSONArray())
                .put("created",System.currentTimeMillis()).put("state","REQUESTED")
            write(c,j)
            try{
                active(stop,client,scope)
                val result=client.createDirectorySelected(scope,directory,parentId,name)
                write(c,j.put("resultId",result))
            }catch(e:Exception){return@withFolderLocks write(c,j.put("state","UNKNOWN").put("error",e.message.orEmpty().take(240)))}
            reconcileCreated(c,j,client,stop)
        }
    }
    private fun reconcileCreated(c:Context,j:JSONObject,client:FgTeraboxClient,stop:AtomicBoolean):JSONObject{
        try{
            val scope=j.getString("scope");val folder=j.getString("source");val target=j.getString("target")
            active(stop,client,scope)
            check(client.directoryIdentity(scope,folder)==j.getLong("destinationId")){"Reserved parent identity changed"}
            val result=j.optLong("resultId",-1)
            check(result>0){"Provider did not return a confirmed new folder identity"}
            val actual=locate(client,scope,target,stop)
            check(actual!=null&&actual.folder&&actual.id==result&&client.directoryIdentity(scope,target)==result){"Created folder identity is unconfirmed"}
            check(list(client,scope,target,result,stop).isEmpty()){"Created folder was changed; review its contents"}
            // Persist fresh metadata via the existing per-directory observation
            // and index mechanism, without starting a whole-account scan.
            for(page in 1..100000){
                active(stop,client,scope)
                if(client.refreshDirectoryPage(folder,page).length()<FgTeraboxClient.pageSize())break
            }
            return write(c,j.put("state","COMPLETED").put("error","").put("verifiedAt",System.currentTimeMillis()))
        }catch(e:Exception){return write(c,j.put("state","UNKNOWN").put("error",e.message.orEmpty().take(240)))}
    }
    @Synchronized fun reconcile(c:Context,id:String,stop:AtomicBoolean):JSONObject{
        val j=read(c,id);val scope=j.getString("scope");val client=FgTeraboxClient.forScope(c,scope)
        check(j.getString("state") in setOf("REQUESTED","UNKNOWN","UNDO_REQUESTED","UNDO_UNKNOWN"))
        if(j.optString("kind")=="CREATE_FOLDER")return NexusPublicationLock.withFolderLocks(c.filesDir,scope,
            listOf(j.getString("source"),j.getString("target")),stop::get){reconcileCreated(c,j,client,stop)}
        return NexusPublicationLock.withFolderLocks(c.filesDir,scope,
            locks(j.getString("source"),j.getString("target"),nodes(j)),stop::get){
            reconcileLocked(c,j,client,stop,j.getString("state").startsWith("UNDO"))
        }
    }
    @Synchronized fun undo(c:Context,id:String,stop:AtomicBoolean):JSONObject{
        val j=read(c,id);check(j.getString("state")=="COMPLETED"&&!j.getBoolean("copy")&&!j.has("kind"))
        val scope=j.getString("scope");val from=j.getString("target");val to=j.getString("source");val rows=nodes(j)
        val client=FgTeraboxClient.forScope(c,scope)
        return NexusPublicationLock.withFolderLocks(c.filesDir,scope,locks(from,to,rows),stop::get){
            val current=locate(client,scope,from,stop)?:error("Moved item unavailable")
            check(sameTree(rows,snapshot(client,scope,current,false,stop),false)&&locate(client,scope,to,stop)==null&&
                client.directoryIdentity(scope,parent(to))==j.getLong("sourceParentId")&&
                client.directoryIdentity(scope,parent(from))==j.getLong("destinationId")){"Moved tree or original destination changed"}
            val first=rows.single{it.relative.isEmpty()}
            write(c,j.put("state","UNDO_REQUESTED"))
            try{client.transferSelectedCloud(scope,from,first.id,first.folder,first.bytes,first.modified,first.md5,
                parent(to),j.getLong("sourceParentId"),to.substringAfterLast('/'),false)}
            catch(e:Exception){write(c,j.put("state","UNDO_UNKNOWN").put("error",e.message.orEmpty().take(240)))}
            reconcileLocked(c,j,client,stop,true)
        }
    }
}

internal object NexusCloudTreeActions{
    private val worker=Executors.newSingleThreadExecutor()
    private fun active(a:Activity)=!a.isDestroyed&&!a.isFinishing
    private fun <T> task(a:Activity,label:String,action:(AtomicBoolean)->T,done:(T)->Unit,changed:()->Unit){
        val stop=AtomicBoolean(false)
        val progress=AlertDialog.Builder(a).setTitle(label).setMessage("Verifying exact cloud objects and folder contents")
            .setCancelable(false).setNegativeButton("Stop",null).show()
        val future=worker.submit{
            val result=runCatching{action(stop)}
            a.runOnUiThread{
                if(!active(a))return@runOnUiThread
                progress.dismiss();changed()
                result.onSuccess(done).onFailure{
                    AlertDialog.Builder(a).setTitle("Organization incomplete").setMessage(it.message.orEmpty().ifBlank{"Check operation history"})
                        .setPositiveButton("Close",null).show()
                }
            }
        }
        progress.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener{
            stop.set(true);progress.setMessage("Stopping; any submitted operation retains its recovery receipt")
        }
    }
    fun show(a:Activity,items:List<NexusCloudTreeOrganization.Pick>,changed:()->Unit){
        if(items.isEmpty()||items.map{it.scope}.distinct().size!=1){
            AlertDialog.Builder(a).setMessage("Select items within one connected account.").setPositiveButton("Close",null).show();return
        }
        val options=if(items.size==1)arrayOf("Move","Rename","Copy") else arrayOf("Move","Copy")
        AlertDialog.Builder(a).setTitle("Organize ${items.size} selected item(s)").setItems(options){_,which->
            val mode=options[which]
            val layout=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL;val p=(20*resources.displayMetrics.density).toInt();setPadding(p,p,p,p)}
            val directory=EditText(a).apply{hint="Existing destination folder";setText(items.first().path.substringBeforeLast('/').ifEmpty{"/"});setSingleLine()}
            val name=EditText(a).apply{hint="Name";setText(items.first().path.substringAfterLast('/'));setSingleLine()}
            layout.addView(TextView(a).apply{text=if(mode=="Copy")"The original remains intact. Each copied file is independently byte-verified." else "No overwrite. Exact object and hierarchy receipts permit reconciliation and rollback."})
            if(mode!="Rename")layout.addView(directory)
            if(items.size==1)layout.addView(name)
            val dialog=AlertDialog.Builder(a).setTitle(mode).setView(layout).setNegativeButton("Cancel",null).setPositiveButton("Review",null).create()
            dialog.setOnShowListener{
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                    val targets=runCatching{NexusCloudTreeOrganization.targets(items,directory.text.toString(),
                        if(items.size==1)name.text.toString()else null)}.getOrElse{
                        if(items.size==1)name.error=it.message?:"Invalid destination" else directory.error=it.message?:"Invalid destination"
                        return@setOnClickListener
                    }
                    dialog.dismiss()
                    AlertDialog.Builder(a).setTitle("Confirm "+mode.lowercase()).setMessage(items.zip(targets).joinToString("\n"){(item,target)->item.path+" → "+target})
                        .setNegativeButton("Cancel",null).setPositiveButton(mode){_,_->
                            task(a,mode,{stop->
                                val receipts=ArrayList<JSONObject>()
                                for((item,target) in items.zip(targets)){
                                    if(stop.get())break
                                    val receipt=NexusCloudTreeOrganization.perform(a.applicationContext,item,target,mode=="Copy",stop)
                                    receipts.add(receipt)
                                    if(receipt.getString("state")!="COMPLETED")break
                                }
                                receipts
                            },{receipts->
                                AlertDialog.Builder(a).setTitle("Organization results")
                                    .setMessage(receipts.count{it.getString("state")=="COMPLETED"}.toString()+" / "+items.size+" verified\n"+
                                        receipts.joinToString("\n"){it.getString("target")+" · "+it.getString("state")})
                                    .setPositiveButton("Close",null).setNeutralButton("History"){_,_->history(a,changed)}.show()
                            },changed)
                        }.show()
                }
            }
            dialog.show()
        }.setNegativeButton("Cancel",null).show()
    }
    fun createFolder(a:Activity,scope:String,directory:String,changed:()->Unit){
        val name=EditText(a).apply{setSingleLine();hint="Folder name"}
        val dialog=AlertDialog.Builder(a).setTitle("Create cloud folder").setView(name).setNegativeButton("Cancel",null)
            .setPositiveButton("Create",null).create()
        dialog.setOnShowListener{
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                val entered=name.text.toString()
                runCatching{NexusCloudOperations.target(directory,entered)}.getOrElse{name.error="Invalid folder name";return@setOnClickListener}
                dialog.dismiss()
                task(a,"Create folder",{stop->NexusCloudTreeOrganization.createFolder(a.applicationContext,scope,directory,entered,stop)},
                    {detail(a,it,changed)},changed)
            }
        }
        dialog.show()
    }
    fun history(a:Activity,changed:()->Unit){
        task(a,"Read cloud organization history",{NexusCloudTreeOrganization.history(a.applicationContext)},{rows->
            if(rows.isEmpty())AlertDialog.Builder(a).setTitle("Organization history").setMessage("No recorded operations.").setPositiveButton("Close",null).show()
            else AlertDialog.Builder(a).setTitle("Organization history").setItems(rows.map{it.getString("source")+" · "+it.getString("state")}.toTypedArray()){_,index->
                detail(a,rows[index],changed)
            }.setNegativeButton("Close",null).show()
        },{})
    }
    private fun detail(a:Activity,j:JSONObject,changed:()->Unit){
        val state=j.getString("state");val id=j.getString("id")
        val builder=AlertDialog.Builder(a).setTitle(when{
            j.optString("kind")=="CREATE_FOLDER"->"Folder creation receipt"
            j.getBoolean("copy")->"Copy receipt"
            else->"Move receipt"
        })
            .setMessage(j.getString("source")+" → "+j.getString("target")+"\n"+state+"\n"+j.optString("error"))
            .setPositiveButton("Close",null)
        if(state in setOf("REQUESTED","UNKNOWN","UNDO_REQUESTED","UNDO_UNKNOWN"))
            builder.setNeutralButton("Recheck"){_,_->task(a,"Reconcile",{NexusCloudTreeOrganization.reconcile(a.applicationContext,id,it)},{detail(a,it,changed)},changed)}
        if(state=="COMPLETED"&&!j.getBoolean("copy")&&!j.has("kind"))
            builder.setNeutralButton("Undo"){_,_->AlertDialog.Builder(a).setTitle("Restore original location?")
                .setMessage("Restore the exact verified object without overwriting an existing item.")
                .setNegativeButton("Cancel",null).setPositiveButton("Undo"){_,_->task(a,"Rollback",{NexusCloudTreeOrganization.undo(a.applicationContext,id,it)},{detail(a,it,changed)},changed)}.show()}
        builder.show()
    }
}
