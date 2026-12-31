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
import com.azrael.pixivdumpsync.NduBoundUpload
import com.azrael.pixivdumpsync.NduTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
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
    data class Pick(val scope:String,val path:String,val id:Long,val folder:Boolean,val bytes:Long,val modified:Long,
                    val checksum:String?=null)
    data class Node(val relative:String,val id:Long,val folder:Boolean,val bytes:Long,val modified:Long,
                    val md5:String,val sha:String){
        fun json()=JSONObject().put("relative",relative).put("id",id).put("folder",folder).put("bytes",bytes)
            .put("modified",modified).put("md5",md5).put("sha",sha)
        companion object{
            fun parse(j:JSONObject)=Node(j.getString("relative"),j.getLong("id"),j.getBoolean("folder"),
                j.getLong("bytes"),j.getLong("modified"),j.getString("md5"),j.getString("sha"))
        }
    }
    internal data class Child(val path:String,val id:Long,val folder:Boolean,val bytes:Long,val modified:Long)
    internal fun parent(path:String)=path.substringBeforeLast('/').ifEmpty{"/"}
    internal fun fold(name:String)=Normalizer.normalize(name,Normalizer.Form.NFC).lowercase(Locale.ROOT)
    private fun active(stop:AtomicBoolean,client:FgTeraboxClient,scope:String){
        if(stop.get()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Organization stopped")
        client.requireScope(scope)
    }
    /** A large selection used to compare every item to every other item
     * twice, on the UI thread. Only actual directory boundaries can be an
     * ancestor. Frozen order is still the order reviewed and performed. */
    private fun validatePicks(items:List<Pick>){
        val scope=requireNotNull(items.firstOrNull()).scope
        val paths=HashSet<String>()
        val ids=HashSet<Long>()
        for(item in items){
            require(item.scope==scope && item.id>0 && ids.add(item.id) && paths.add(item.path))
            require(item.checksum==null||!item.folder&&item.checksum.matches(Regex("[0-9a-f]{32}")))
            require(item.path.startsWith('/') &&
                NexusCloudOperations.target(parent(item.path),item.path.substringAfterLast('/'))==item.path)
        }
        for(path in paths){
            var slash=path.lastIndexOf('/')
            while(slash>0){
                require(path.substring(0,slash) !in paths){"Select a parent folder or its descendants, not both"}
                slash=path.lastIndexOf('/',slash-1)
            }
        }
    }
    internal fun targets(items:List<Pick>,destination:String,newName:String?):List<String>{
        validatePicks(items)
        require(newName==null||items.size==1)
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
    internal fun crossTargets(items:List<Pick>,destination:String):List<String>{
        validatePicks(items)
        val paths=items.map{NexusCloudOperations.target(destination,it.path.substringAfterLast('/'))}
        require(paths.map(::fold).distinct().size==paths.size){"Selected filenames collide in the destination"}
        return paths
    }
    internal fun list(client:FgTeraboxClient,scope:String,directory:String,id:Long,stop:AtomicBoolean):List<Child>{
        active(stop,client,scope)
        check(client.directoryIdentity(scope,directory)==id){"Folder identity changed"}
        val result=ArrayList<Child>();val paths=HashSet<String>();val ids=HashSet<Long>()
        var page=1
        while(true){
            active(stop,client,scope)
            val rows=client.listPage(directory,page)
            for(i in 0 until rows.length()){
                val row=rows.getJSONObject(i);val path=row.getString("path")
                val objectId=FgCloudRevision.number(row,"fs_id",-1L);val kind=row.getInt("isdir")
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
            // The provider page index has a real integer representation;
            // this is not a content or number-of-files policy.
            page=Math.incrementExact(page)
        }
    }
    internal fun locate(c:Context,client:FgTeraboxClient,scope:String,path:String,stop:AtomicBoolean,
                        parentId:Long?=null,refresh:Boolean=false,allowed:()->Boolean={true}):Child?{
        val wanted=fold(path.substringAfterLast('/'))
        var hit:Child?=null
        NexusOrganizationListing.walk(c,client,scope,parent(path),{stop.get()||!allowed()},parentId,refresh){_,row->
            if(fold(row.name)==wanted){
                check(hit==null&&row.path==path){"Ambiguous or colliding filename in destination"}
                hit=Child(row.path,row.id,row.folder,if(row.folder)0L else row.raw.getLong("size"),
                    FgCloudRevision.fromProviderSeconds(row.raw.optLong("server_mtime",-1)))
            }
        }
        return hit
    }
    private fun hex(bytes:ByteArray)=bytes.joinToString(""){String.format(Locale.ROOT,"%02x",it.toInt() and 255)}
    internal fun fileNode(client:FgTeraboxClient,scope:String,child:Child,relative:String,
                         hash:Boolean,stop:AtomicBoolean):Node{
        active(stop,client,scope)
        val before=client.selectedFileMetadata(child.path)
        val size=before.getLong("size");val modified=FgCloudRevision.fromProviderSeconds(before.optLong("server_mtime",-1))
        check(before.getString("path")==child.path&&before.getInt("isdir")==0&&FgCloudRevision.number(before,"fs_id",-1L)==child.id&&
            size==child.bytes&&size>=0L&&(child.modified<=0||modified==child.modified)){"Selected file changed"}
        val md5=NexusCloudObservation.checksum(before)
        var sha=""
        if(hash){
            val revision=FgCloudRevision.Selection(child.path,child.id,size,modified,md5.takeIf{it.isNotEmpty()})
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
    internal fun snapshot(client:FgTeraboxClient,scope:String,root:Child,hash:Boolean,stop:AtomicBoolean):List<Node>{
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
    private fun complete(rows:List<Node>):Boolean {
        val paths=HashMap<String,Boolean>()
        val ids=HashSet<Long>()
        for(row in rows){
            if(row.id<=0 || row.bytes<0 || !ids.add(row.id) || paths.put(row.relative,row.folder)!=null)return false
            if(row.relative.isNotEmpty() && row.relative.split('/').any{it.isBlank()||it=="."||it==".."})return false
        }
        return "" in paths && rows.all { row ->
            row.relative.isEmpty() || paths[row.relative.substringBeforeLast('/',"")]==true
        }
    }
    internal fun sameTree(expected:List<Node>,actual:List<Node>,copy:Boolean):Boolean{
        if(expected.size!=actual.size||!complete(expected)||!complete(actual))return false
        val byPath=actual.associateBy{it.relative}
        val sourceIds=expected.map{it.id}.toHashSet()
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
    private val receiptIO=Any()
    private fun write(c:Context,j:JSONObject):JSONObject = synchronized(receiptIO) {
        val file=journal(c,j.getString("id"));val out=file.startWrite()
        try{out.write(j.toString().toByteArray(Charsets.UTF_8));file.finishWrite(out)}
        catch(e:Exception){file.failWrite(out);throw e}
        j
    }
    private fun read(c:Context,id:String):JSONObject=synchronized(receiptIO) {
        JSONObject(String(journal(c,id).readFully(),Charsets.UTF_8)).also{
            check(it.getInt("version")==1&&it.getString("id")==id)
        }
    }

    /** Inspecting history or looking for a conflict used to materialize
     * every node of every completed tree, even for one pending path.
     * Always read current receipts, never a cached authorization. */
    internal fun summary(input:java.io.Reader,id:String,stop:AtomicBoolean?):JSONObject {
        val row=JSONObject()
        android.util.JsonReader(input).use { json->
            json.beginObject()
            while(json.hasNext()) {
                if(stop?.get()==true || Thread.currentThread().isInterrupted)
                    throw InterruptedIOException("History read stopped")
                val key=json.nextName()
                check(!row.has(key)){"Repeated operation field"}
                when(key) {
                    "version","created"->row.put(key,json.nextLong())
                    "copy"->row.put(key,json.nextBoolean())
                    "id","scope","source","target","state","kind","destinationScope","error"->row.put(key,json.nextString())
                    else->json.skipValue()
                }
            }
            json.endObject()
            check(json.peek()==android.util.JsonToken.END_DOCUMENT)
        }
        check(row.getLong("version")==1L && row.getString("id")==id && row.getLong("created")>=0L)
        row.getBoolean("copy")
        for(key in listOf("scope","source","target"))check(row.getString(key).isNotBlank())
        check(row.getString("state") in setOf("REQUESTED","UNKNOWN","UNDO_REQUESTED","UNDO_UNKNOWN",
            "NOT_APPLIED","COMPLETED","ROLLED_BACK")){"Unknown operation state"}
        return row
    }

    private fun anyReceipt(c:Context,stop:AtomicBoolean?,accept:(JSONObject)->Boolean):Boolean {
        java.nio.file.Files.newDirectoryStream(root(c).toPath()).use { stream ->
            for(path in stream) {
                val name=path.fileName.toString()
                val id=when {
                    name.endsWith(".json")->name.removeSuffix(".json")
                    name.endsWith(".json.bak") && !File(path.toString().removeSuffix(".bak")).exists()->
                        name.removeSuffix(".json.bak")
                    else->continue
                }
                val record=synchronized(receiptIO) {
                    journal(c,id).openRead().bufferedReader(Charsets.UTF_8).use{ summary(it,id,stop) }
                }
                if(accept(record))return true
            }
        }
        return false
    }

    data class HistoryPage(val rows:List<JSONObject>,val previous:Boolean,val next:Boolean)
    internal class HistoryWindow(private val anchor:JSONObject?,private val backwards:Boolean){
        private val newest=compareByDescending<JSONObject>{it.getLong("created")}.thenByDescending{it.getString("id")}
        private val order=if(backwards)newest.reversed() else newest
        private val queue=java.util.PriorityQueue<JSONObject>(25,order.reversed())
        private val visible=HashSet<String>()
        fun offer(row:JSONObject){
            if(anchor!=null && order.compare(row,anchor)<=0)return
            if(!visible.add(row.getString("id")))return
            queue.add(row)
            if(queue.size>25)visible.remove(queue.remove().getString("id"))
        }
        fun page():HistoryPage {
            val rows=queue.sortedWith(order).take(24)
            return if(backwards)HistoryPage(rows.reversed(),queue.size>24,true)
                else HistoryPage(rows,anchor!=null,queue.size>24)
        }
    }
    fun history(c:Context,anchor:JSONObject?,backwards:Boolean,stop:AtomicBoolean):HistoryPage {
        require(!backwards || anchor!=null)
        val window=HistoryWindow(anchor,backwards)
        anyReceipt(c,stop){row->window.offer(row);false}
        return window.page()
    }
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
    @Synchronized fun perform(c:Context,pick:Pick,target:String,copy:Boolean,stop:AtomicBoolean,
                              receiptId:String?=null,expectedDestinationId:Long?=null):JSONObject{
        val destination=parent(target);val scope=pick.scope
        require(targets(listOf(pick),destination,target.substringAfterLast('/')).single()==target)
        // The bulk manifest issues this immutable per-item journal identity
        // before any remote request. Process death can only reconcile it,
        // never dispatch a second request for the same selected original.
        receiptId?.let{id->
            val file=journal(c,id)
            if(file.baseFile.exists()||File(file.baseFile.path+".bak").exists()){
                val existing=read(c,id)
                check(existing.optString("kind").isEmpty()&&existing.getString("scope")==scope&&
                    existing.getString("source")==pick.path&&existing.getString("target")==target&&
                    existing.getBoolean("copy")==copy&&
                    (expectedDestinationId==null||existing.getLong("destinationId")==expectedDestinationId))
                val original=nodes(existing).single{it.relative.isEmpty()}
                check(original.id==pick.id&&original.folder==pick.folder&&(pick.folder||
                    original.bytes==pick.bytes&&(pick.modified<=0||original.modified==pick.modified)&&
                        (pick.checksum==null||original.md5==pick.checksum))){"Bulk receipt does not match the selected original"}
                return if(existing.getString("state") in setOf("REQUESTED","UNKNOWN"))reconcile(c,id,stop) else existing
            }
        }
        val client=FgTeraboxClient.forScope(c,scope)
        val selected=locate(c,client,scope,pick.path,stop)?:error("Selected item unavailable")
        check(selected.id==pick.id&&selected.folder==pick.folder&&(pick.folder||selected.bytes==pick.bytes)&&
            (pick.folder||pick.modified<=0||selected.modified==pick.modified)){"Selected item changed"}
        val before=snapshot(client,scope,selected,copy,stop)
        val root=before.single{it.relative.isEmpty()}
        check(pick.folder||pick.checksum==null||root.md5==pick.checksum){"Selected original checksum changed"}
        val destinationId=client.directoryIdentity(scope,destination)
        check(expectedDestinationId==null||destinationId==expectedDestinationId){"Bulk destination folder changed"}
        return NexusPublicationLock.withFolderLocks(c.filesDir,scope,locks(pick.path,target,before),stop::get){
            active(stop,client,scope)
            val exclusive=ArrayList<com.openlocal.office.core.FgActiveOriginalUse.Lease>()
            try{
                if(!copy)for(node in before.filterNot{it.folder}.sortedBy{it.id}){
                    active(stop,client,scope)
                    val path=crossPath(pick.path,node.relative)
                    exclusive.add(com.openlocal.office.core.FgActiveOriginalUse.tryDelete(c,scope,path,node.id)
                        ?:error("An original is in use; close it before moving the selection"))
                }
            check((copy||!NexusSubtitleGroupOrganization.conflicts(c,scope,pick.path,pick.id,tree=pick.folder))&&
                !NexusSubtitleGroupOrganization.conflicts(c,scope,target,tree=pick.folder)){"Matching video and subtitle group is being reconciled"}
            check(!conflicts(c,scope,listOf(pick.path,target))){"Reconcile the affected operation in cloud organization history first"}
            val current=locate(c,client,scope,pick.path,stop)?:error("Selected item unavailable")
            check(sameTree(before,snapshot(client,scope,current,false,stop),false)){"Selected tree changed"}
            check(client.directoryIdentity(scope,destination)==destinationId&&locate(c,client,scope,target,stop)==null){
                "Destination changed or contains an existing item"
            }
            val j=JSONObject().put("version",1).put("id",receiptId?:UUID.randomUUID().toString()).put("scope",scope)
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
            }finally{exclusive.asReversed().forEach{it.close()}}
        }
    }
    internal fun crossPath(root:String,relative:String):String=if(relative.isEmpty())root else root+"/"+relative
    internal fun crossRecord(c:Context,job:String,relative:String):AtomicFile{
        require(UUID.fromString(job).toString()==job)
        val dir=File(root(c),job).apply{check(isDirectory||mkdirs()||isDirectory)}
        return AtomicFile(File(dir,NexusOriginalStore.sourceKey(relative)+".json"))
    }
    internal fun readRecord(file:AtomicFile):JSONObject?=try{JSONObject(String(file.readFully(),Charsets.UTF_8))}
        catch(e:java.io.FileNotFoundException){if(file.baseFile.exists()||File(file.baseFile.path+".bak").exists())throw e;null}
    internal fun writeRecord(file:AtomicFile,row:JSONObject){
        val out=file.startWrite()
        try{out.write(row.toString().toByteArray(Charsets.UTF_8));file.finishWrite(out)}
        catch(e:Exception){file.failWrite(out);throw e}
    }
    internal fun sameCrossTree(expected:List<Node>,actual:List<Node>,identities:Map<String,Long>):Boolean{
        if(expected.size!=actual.size||expected.size!=identities.size||!complete(expected)||!complete(actual))return false
        val byPath=actual.associateBy{it.relative}
        return byPath.size==actual.size&&expected.all{old->
            val copied=byPath[old.relative]?:return@all false
            copied.id==identities[old.relative]&&copied.folder==old.folder&&copied.bytes==old.bytes&&
                (old.folder||old.sha.matches(Regex("[0-9a-f]{64}"))&&old.sha==copied.sha)
        }
    }
    internal fun overlaps(first:String,second:String):Boolean=
        first=="/"||second=="/"||first==second||first.startsWith(second+"/")||second.startsWith(first+"/")
    internal fun conflicts(c:Context,scope:String,paths:List<String>,except:String?=null):Boolean=
        NexusMixedStorageCopy.cloudConflicts(c,scope,paths,except)||
            NexusCloudOperations.pendingConflicts(c,scope,paths,except)||anyReceipt(c,null){j->
        if(j.optString("id")==except||j.getString("state") !in setOf("REQUESTED","UNKNOWN","UNDO_REQUESTED","UNDO_UNKNOWN"))false
        else{
            val affected=ArrayList<String>()
            if(j.getString("scope")==scope)affected.add(j.getString("source"))
            if(j.optString("destinationScope",j.getString("scope"))==scope)affected.add(j.getString("target"))
            affected.any{p->paths.any{q->overlaps(p,q)}}
        }
    }
    /** Historical cross-account journals stay bound to BOTH original IDs.
     * A missing historical owner never authorizes a substitute destination. */
    private fun crossLocked(c:Context,j:JSONObject,source:FgTeraboxClient,dest:FgTeraboxClient,
        account:NduSettings.UploadAccount,stop:AtomicBoolean):JSONObject{
        val scope=j.getString("scope");val destinationScope=j.getString("destinationScope")
        val from=j.getString("source");val to=j.getString("target");val rows=nodes(j);val job=j.getString("id")
        check(account.browserScope==destinationScope&&account.scope==j.getString("uploadScope"))
        val sourceFolders=listOf(parent(from))+rows.filter{it.folder}.map{crossPath(from,it.relative)}
        val destFolders=listOf(parent(to))+rows.filter{it.folder}.map{crossPath(to,it.relative)}
        val outputPaths=rows.map{fold(crossPath(to,it.relative))}.toSet()
        check(outputPaths.size==rows.size){"Selected tree contains colliding names"}
        return NexusPublicationLock.withScopedFolderLocks(c.filesDir,mapOf(scope to sourceFolders,destinationScope to destFolders),stop::get){
            fun authorized(){
                active(stop,source,scope);active(stop,dest,destinationScope)
                check(NduSettings.enabled(c)&&NduSettings.cloudOnly(c)&&NduSettings.stillAuthorized(c,account)){"Destination upload authorization changed"}
            }
            fun sourceCurrent(){
                authorized()
                check(source.directoryIdentity(scope,parent(from))==j.getLong("sourceParentId")){"Source parent changed"}
                val selected=locate(c,source,scope,from,stop)?:error("Selected source disappeared")
                val current=snapshot(source,scope,selected,true,stop)
                check(sameTree(rows,current,false)&&rows.map{it.relative to it.sha}==current.map{it.relative to it.sha}){"Recorded source tree changed"}
            }
            try{
                authorized();sourceCurrent()
                check(dest.directoryIdentity(destinationScope,parent(to))==j.getLong("destinationId")){"Destination parent changed"}
                check(!conflicts(c,scope,listOf(from),job)&&!conflicts(c,destinationScope,listOf(to),job)){
                    "Reconcile the other affected operation in cloud history first"
                }
                val outputIds=linkedMapOf<String,Long>();var uploader:NduTeraboxClient?=null
                fun upload():NduTeraboxClient{
                    uploader?.let{return it}
                    authorized()
                    return NduTeraboxClient.forAccount(c,account).also{it.connect();uploader=it;authorized()}
                }
                for(node in rows.sortedBy{it.relative}){
                    authorized()
                    val original=crossPath(from,node.relative);val output=crossPath(to,node.relative)
                    val outputParent=parent(output);val name=output.substringAfterLast('/')
                    val folderId=if(node.relative.isEmpty())j.getLong("destinationId")else
                        outputIds[node.relative.substringBeforeLast('/',"")]?:error("Output parent identity unavailable")
                    fun folderCheck(){
                        authorized();check(dest.directoryIdentity(destinationScope,outputParent)==folderId){"Recorded destination parent changed"}
                    }
                    val file=crossRecord(c,job,node.relative);val saved=readRecord(file)
                    if(saved!=null)check(saved.getString("relative")==node.relative&&saved.getLong("sourceId")==node.id&&
                        saved.getString("target")==output&&saved.getLong("parentId")==folderId&&saved.getString("sha")==node.sha){"Cross-account copy receipt changed"}
                    val row=saved?:JSONObject().put("relative",node.relative).put("sourceId",node.id)
                        .put("target",output).put("parentId",folderId).put("sha",node.sha)
                    folderCheck()
                    if(node.folder){
                        val id=if(saved==null){
                            check(locate(c,dest,destinationScope,output,stop)==null){"Destination folder already exists"}
                            row.put("state","CREATE_INTENT");writeRecord(file,row);folderCheck()
                            val created=dest.createDirectorySelected(destinationScope,outputParent,folderId,name)
                            check(created>0){"Created folder identity unavailable"}
                            row.put("id",created).put("state","BOUND");writeRecord(file,row);created
                        }else{
                            check(row.has("id")){"Unconfirmed folder creation; inspect the destination before retrying"}
                            row.getLong("id")
                        }
                        val observed=locate(c,dest,destinationScope,output,stop)
                        check(observed!=null&&observed.folder&&observed.id==id&&dest.directoryIdentity(destinationScope,output)==id){"Copied folder changed"}
                        outputIds[node.relative]=id;continue
                    }
                    check(folderId>=0&&(folderId==0L)==(outputParent=="/")){"Destination folder has no exact identity"}
                    val selected=locate(c,source,scope,original,stop)?:error("Source file unavailable")
                    check(!selected.folder&&selected.id==node.id&&selected.bytes==node.bytes&&
                        (selected.modified<=0||selected.modified==node.modified)){"Selected source revision changed"}
                    check(fileNode(source,scope,selected,node.relative,false,stop).modified==node.modified){"Selected source revision changed"}
                    val uri=FgTeraboxDocumentsProvider.uriForAccountVersion(scope,original,node.bytes,node.id.toString(),node.modified)
                    if(node.bytes==0L)source.verifyEmptyOriginal(scope,original,node.id)
                    outputIds[node.relative]=publishCopyFile(c,dest,account,destinationScope,output,folderId,
                        job,node.relative,node.bytes,node.sha,uri,outputPaths,file,row,saved!=null,stop,::authorized,::upload)
                }
                val selectedOutput=locate(c,dest,destinationScope,to,stop)?:error("Copied tree unavailable")
                val copied=snapshot(dest,destinationScope,selectedOutput,true,stop)
                check(sameCrossTree(rows,copied,outputIds)){"Complete copied hierarchy failed independent readback"}
                sourceCurrent();authorized()
                // Publish only verified observations to the existing shared
                // directory catalogue. Never rebuild unrelated accounts.
                val folderIdentities=linkedMapOf(parent(to) to j.getLong("destinationId"))
                rows.filter{it.folder}.forEach{folderIdentities[crossPath(to,it.relative)]=checkNotNull(outputIds[it.relative])}
                for((folder,id) in folderIdentities){
                    authorized()
                    check(dest.directoryIdentity(destinationScope,folder)==id){"Copied directory changed before indexing"}
                    var page=1
                    while(true){
                        authorized()
                        if(dest.refreshDirectoryPage(folder,page).length()<FgTeraboxClient.pageSize())break
                        check(page<Int.MAX_VALUE){"Cloud listing pagination overflow"};page++
                    }
                    check(dest.directoryIdentity(destinationScope,folder)==id){"Copied directory changed during indexing"}
                }
                authorized()
                NexusLibraryInventoryJob.scheduleContinuation(c)
                write(c,j.put("state","COMPLETED").put("resultId",selectedOutput.id).put("verifiedAt",System.currentTimeMillis()).put("error",""))
            }catch(e:Exception){
                write(c,j.put("state","UNKNOWN").put("error",e.message.orEmpty().take(240)))
            }
        }
    }
    /** Shared operation-owned publication for account/account and device/account
     * copies. The caller retains the source manifest, bound parent identity,
     * operation receipt and all relevant folder leases. */
    internal fun publishCopyFile(c:Context,dest:FgTeraboxClient,account:NduSettings.UploadAccount,
        destinationScope:String,output:String,folderId:Long,job:String,relative:String,bytes:Long,sha:String,
        uri:android.net.Uri,outputPaths:Set<String>,file:AtomicFile,row:JSONObject,retained:Boolean,
        stop:AtomicBoolean,authorized:()->Unit,uploader:()->NduTeraboxClient):Long{
        val outputParent=parent(output);val name=output.substringAfterLast('/')
        check(folderId>=0&&(folderId==0L)==(outputParent=="/")){"Destination folder has no exact identity"}
        check(account.browserScope==destinationScope&&sha.matches(Regex("[0-9a-f]{64}"))&&bytes>=0L)
        fun folderCheck(){
            authorized();check(dest.directoryIdentity(destinationScope,outputParent)==folderId){"Recorded destination parent changed"}
        }
        val operation=NexusOriginalStore.sourceKey(job+"\n"+relative)
        val stageName=NduBoundUpload.operationStageName(folderId,sha,name,operation)
        val stage=NexusCloudOperations.target(outputParent,stageName)
        check(fold(stage) !in outputPaths){"Selected output conflicts with its copy staging name"}
        val plan=if(bytes>0)NduBoundUpload.scan(c,uri,{authorized();false},sha,bytes)else null
        if(!retained){
            folderCheck()
            check(locate(c,dest,destinationScope,output,stop)==null&&locate(c,dest,destinationScope,stage,stop)==null){"Destination or operation stage is occupied"}
            row.put("stage",stage).put("state","UPLOAD_INTENT");writeRecord(file,row)
        }else check(row.getString("stage")==stage){"Recorded staging path changed"}
        fun verify(at:Child,expectedId:Long){
            check(!at.folder&&at.id==expectedId&&at.bytes==bytes){"Copied file identity changed"}
            folderCheck()
            check(fileNode(dest,destinationScope,at,relative,true,stop).sha==sha){"Copied bytes differ from selected original"}
            folderCheck()
        }
        fun finish(at:Child):Long{
            val id=row.optLong("id",0L)
            check(id>0&&row.getString("state") in setOf("MOVE_INTENT","VERIFIED")){"Existing final object is not bound to this copy"}
            verify(at,id)
            check(locate(c,dest,destinationScope,stage,stop)==null){"Operation stage remains; review before completion"}
            row.put("state","VERIFIED").put("readbackAt",System.currentTimeMillis());writeRecord(file,row)
            return id
        }
        val final=locate(c,dest,destinationScope,output,stop)
        if(final!=null)return finish(final)
        check(row.getString("state")!="VERIFIED"){"Previously verified output is missing"}
        var staged=locate(c,dest,destinationScope,stage,stop)
        val known=row.optLong("id",0L)
        if(staged==null){
            check(known==0L&&row.getString("state")=="UPLOAD_INTENT"){"Recorded stage or final copy is missing"}
            folderCheck()
            if(plan!=null){
                val proof=uploader().uploadOperationPinned(c,uri,stageName,outputParent,account.scope,plan,folderId,name,operation,
                    {authorized();false},::folderCheck)
                check(proof.path==stage&&proof.size==bytes&&proof.fsId>0){"Upload returned a different stage"}
                row.put("id",proof.fsId).put("state","STAGE_BOUND");writeRecord(file,row)
            }else uploader().createEmptyStagedFile(outputParent,stageName,::folderCheck)
            staged=locate(c,dest,destinationScope,stage,stop)?:error("Provider has not verified the created stage")
        }
        val actual=checkNotNull(staged)
        val id=row.optLong("id",0L).takeIf{it>0}?:actual.id
        verify(actual,id);row.put("id",id).put("state","STAGE_BOUND");writeRecord(file,row)
        folderCheck();check(locate(c,dest,destinationScope,output,stop)==null){"Final destination is occupied"}
        row.put("state","MOVE_INTENT");writeRecord(file,row)
        var failure:Exception?=null
        try{dest.moveFileChecked(stage,outputParent,name,bytes,id,if(plan!=null)plan.md5 else "")}
        catch(e:Exception){failure=e}
        val moved=locate(c,dest,destinationScope,output,stop)?:throw failure?:IOException("Copied stage move is not verified")
        return finish(moved)
    }
    /** Both source and destination were independently streamed and their
     * exact current revisions compared. Register both locations against the
     * proven content identity before confirming Copy; source-only ratings,
     * relationships and retained reading state need not wait for a later scan.
     * Linked 3D dependencies can vary by folder, so never alias their pixels. */
    private fun noteCopy(c:Context,client:FgTeraboxClient,scope:String,source:String,target:String,
                         originals:List<Node>,copies:List<Node>,stop:AtomicBoolean){
        val registry=NexusRegistry(c);val destination=copies.associateBy{it.relative}
        for(old in originals.filterNot{it.folder}){
            active(stop,client,scope)
            val next=checkNotNull(destination[old.relative])
            val from=crossPath(source,old.relative);val to=crossPath(target,old.relative)
            check(old.sha==next.sha&&old.bytes==next.bytes&&old.sha.matches(Regex("[0-9a-f]{64}")))
            // Some providers omit a verifiable checksum. The SHA equality
            // still proves the copy, but cannot create a signed remote binding
            // with an invented checksum. Ordinary index recovery can enrich it.
            if(old.bytes<=0L||old.md5.isEmpty()||next.md5.isEmpty()||old.md5!=next.md5)continue
            val priorName=from.substringAfterLast('/');val newName=to.substringAfterLast('/')
            val mime=FgTeraboxClient.mime(priorName)
            registry.registerVerifiedRemote(old.sha,scope,old.id,from,old.bytes,old.md5,mime,priorName)
            registry.registerVerifiedRemote(next.sha,scope,next.id,to,next.bytes,next.md5,mime,newName)
            registry.resolveCloudObjectRating(scope,old.id,old.bytes,old.modified,old.md5,old.sha)
            registry.resolveCloudObjectRating(scope,next.id,next.bytes,next.modified,next.md5,next.sha)
            val previous=NexusCloudPreviewSource(scope,from,priorName,old.bytes,old.modified,old.id.toString(),old.md5,
                NexusFolderPolicy.visible("Books",from,mime,false))
            val current=NexusCloudPreviewSource(scope,to,newName,next.bytes,next.modified,next.id.toString(),next.md5,
                NexusFolderPolicy.visible("Books",to,mime,false))
            if(!previous.linkedModel&&!current.linkedModel&&previous.kind==current.kind){
                // Local cache reuse is opportunistic; the authoritative
                // automatic producer still owns a missing/failed preview.
                runCatching{
                    com.openlocal.office.core.FgDerivedPreviewCache.copyVerifiedDurable(c,previous.key,current.key)
                    if(previous.audioSignalKey!=null&&current.audioSignalKey!=null)
                        com.openlocal.office.core.FgDerivedPreviewCache.copyVerifiedDurable(c,previous.audioSignalKey,current.audioSignalKey)
                }.onFailure{if(it is InterruptedIOException||it is InterruptedException)throw it}
            }
        }
        // Update only the copied folder and affected parent; the ordinary
        // persistent index will incrementally visit the new descendants.
        client.refreshDirectoryPage(parent(target),1)
        NexusLibraryInventoryJob.scheduleContinuation(c)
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
            val target=locate(c,client,scope,to,stop);val original=locate(c,client,scope,from,stop)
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
                noteCopy(c,client,scope,from,to,retained,destinationRows,stop)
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
    internal fun parentMatches(directory:String,observed:Long,expected:Long?)=
        (if(directory=="/")observed==0L else observed>0L)&&(expected==null||expected==observed)

    @Synchronized fun createFolder(c:Context,scope:String,directory:String,name:String,stop:AtomicBoolean,
                                   expectedParentId:Long?=null,allowed:()->Boolean={true}):JSONObject{
        val target=NexusCloudOperations.target(directory,name)
        fun current()=!stop.get()&&!Thread.currentThread().isInterrupted&&allowed()
        check(current()){"Folder request stopped"}
        val client=FgTeraboxClient.forScope(c,scope)
        val parentId=client.directoryIdentity(scope,directory)
        check(parentMatches(directory,parentId,expectedParentId)){"Selected parent folder changed"}
        return NexusPublicationLock.withFolderLocks(c.filesDir,scope,listOf(directory,target),{!current()}){
            active(stop,client,scope)
            check(current()){"Folder request superseded"}
            check(!conflicts(c,scope,listOf(directory,target))){"Reconcile the affected operation in cloud organization history first"}
            check(locate(c,client,scope,target,stop,parentId,allowed=allowed)==null){
                "Parent identity changed or folder name already exists"
            }
            check(current()){"Folder request superseded"}
            val j=JSONObject().put("version",1).put("id",UUID.randomUUID().toString()).put("scope",scope)
                .put("source",directory).put("target",target).put("destinationId",parentId)
                .put("kind","CREATE_FOLDER").put("copy",false).put("nodes",JSONArray())
                .put("created",System.currentTimeMillis()).put("state","REQUESTED")
            write(c,j)
            var admitted=false
            try{
                active(stop,client,scope)
                check(current()){"Folder request superseded"}
                val result=client.createDirectorySelected(scope,directory,parentId,name){
                    admitted=current()
                    admitted
                }
                write(c,j.put("resultId",result))
            }catch(e:Exception){
                val state=if(admitted)"UNKNOWN" else "NOT_APPLIED"
                return@withFolderLocks write(c,j.put("state",state).put("error",e.message.orEmpty().take(240)))
            }
            reconcileCreated(c,j,client,stop,allowed)
        }
    }
    private fun reconcileCreated(c:Context,j:JSONObject,client:FgTeraboxClient,stop:AtomicBoolean,allowed:()->Boolean={true}):JSONObject{
        try{
            val scope=j.getString("scope");val folder=j.getString("source");val target=j.getString("target")
            active(stop,client,scope)
            check(allowed()){"Folder verification paused"}
            val parentId=j.getLong("destinationId")
            val result=j.optLong("resultId",-1)
            check(result>0){"Provider did not return a confirmed new folder identity"}
            // Confirm the parent and direct child while refreshing the affected
            // index only. Duplicate or malformed pages can never prove success.
            val actual=locate(c,client,scope,target,stop,parentId,true,allowed)
            check(actual!=null&&actual.folder&&actual.id==result){"Created folder identity is unconfirmed"}
            NexusOrganizationListing.walk(c,client,scope,target,{stop.get()||!allowed()},result){_,_->
                error("Created folder was changed; review its contents")
            }
            active(stop,client,scope)
            check(allowed()&&client.directoryIdentity(scope,folder)==parentId){"Reserved parent identity changed"}
            return write(c,j.put("state","COMPLETED").put("error","").put("verifiedAt",System.currentTimeMillis()))
        }catch(e:Exception){return write(c,j.put("state","UNKNOWN").put("error",e.message.orEmpty().take(240)))}
    }
    internal data class Deletion(val scope:String,val path:String,val id:Long,val folder:Boolean,
                                 val bytes:Long,val modified:Long,val md5:String,val parentId:Long){
        fun uri()=FgTeraboxDocumentsProvider.uriForAccountSelection(scope,
            FgCloudRevision.Selection(path,id,bytes,modified,md5))
    }

    /** Freeze every descendant before the owner confirms the operation.
     * Each file must have an exact revision; directory deletion is leaf-first
     * and cannot silently include material appearing after this review. */
    fun prepareDeletion(c:Context,picks:List<Pick>,originals:List<android.net.Uri>,stop:AtomicBoolean):List<Deletion>{
        validatePicks(picks)
        val scope=picks.first().scope
        val client=FgTeraboxClient.forScope(c,scope)
        val exact=originals.associateBy{uri->
            val file=FgTeraboxDocumentsProvider.scopedFile(uri)
            check(file.scope==scope)
            checkNotNull(FgTeraboxDocumentsProvider.revisionForUri(uri)).objectId
        }
        val reviewed=ArrayList<Deletion>()
        for(pick in picks){
            active(stop,client,scope)
            if(!pick.folder){
                val uri=checkNotNull(exact[pick.id]){"Refresh the exact selected file"}
                val revision=checkNotNull(FgTeraboxDocumentsProvider.revisionForUri(uri))
                val remote=NexusCloudOperations.inspectSelected(c,uri)
                check(remote.fsId==pick.id&&remote.path==pick.path&&remote.bytes==pick.bytes&&remote.md5.isNotEmpty()&&
                    (pick.checksum==null||pick.checksum==remote.md5)){"Selected original changed"}
                reviewed.add(Deletion(scope,pick.path,pick.id,false,pick.bytes,revision.modified,remote.md5,
                    client.directoryIdentity(scope,parent(pick.path))))
                continue
            }
            val root=locate(c,client,scope,pick.path,stop)?:error("Selected folder unavailable")
            check(root.folder&&root.id==pick.id){"Selected folder changed"}
            val tree=snapshot(client,scope,root,false,stop)
            val identities=tree.filter{it.folder}.associate{it.relative to it.id}
            val parentId=client.directoryIdentity(scope,parent(pick.path))
            // Review the whole tree but operate only on exact positively
            // identified leaf originals. No recursive folder delete.
            for(node in tree.sortedWith(compareByDescending<Node>{it.relative.count{ch->ch=='/'}+(if(it.relative.isEmpty())0 else 1)}
                .thenBy{it.folder}.thenBy{it.relative})){
                val path=crossPath(pick.path,node.relative)
                val directoryId=if(node.relative.isEmpty())parentId else checkNotNull(identities[node.relative.substringBeforeLast('/',"")])
                check(node.folder||node.modified>0&&node.md5.isNotEmpty()){"A descendant requires fresh checksum and revision evidence"}
                reviewed.add(Deletion(scope,path,node.id,node.folder,node.bytes,node.modified,node.md5,directoryId))
            }
        }
        check(reviewed.map{it.id}.distinct().size==reviewed.size&&reviewed.map{it.path}.distinct().size==reviewed.size){"Ambiguous selection"}
        return reviewed.filterNot{it.folder}+reviewed.filter{it.folder}
    }

    /* TeraBox's available path-based delete can recursively remove a
     * folder. A final list() is not an atomic "delete only if empty" grant;
     * an external writer could add an unreviewed original before dispatch.
     * Do not send that operation. Verified selected leaf files may still be
     * removed independently and the containing directory remains intact. */
    @Synchronized fun reconcile(c:Context,id:String,stop:AtomicBoolean):JSONObject{
        val j=read(c,id);val scope=j.getString("scope");val client=FgTeraboxClient.forScope(c,scope)
        check(j.getString("state") in setOf("REQUESTED","UNKNOWN","UNDO_REQUESTED","UNDO_UNKNOWN"))
        if(j.optString("kind")=="CROSS_ACCOUNT_COPY"){
            val destinationScope=j.getString("destinationScope")
            val account=NduSettings.uploadAccounts(c).singleOrNull{it.browserScope==destinationScope&&it.scope==j.getString("uploadScope")}
                ?:error("Reconnect the recorded destination account")
            return crossLocked(c,j,client,FgTeraboxClient.forScope(c,destinationScope),account,stop)
        }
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
            check(!conflicts(c,scope,listOf(from,to),id)){"Reconcile the affected operation in cloud organization history first"}
            val current=locate(c,client,scope,from,stop)?:error("Moved item unavailable")
            check(sameTree(rows,snapshot(client,scope,current,false,stop),false)&&locate(c,client,scope,to,stop)==null&&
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
    private fun <T> task(a:Activity,label:String,action:(AtomicBoolean)->T,done:(T)->Unit,changed:()->Unit) =
        running(a,label,{stop,_->action(stop)},done,changed)

    private fun <T> running(a:Activity,label:String,action:(AtomicBoolean,(String)->Unit)->T,
                            done:(T)->Unit,changed:()->Unit){
        val stop=AtomicBoolean(false)
        val progress=AlertDialog.Builder(a).setTitle(label).setMessage("Checking the selected items")
            .setCancelable(false).setNegativeButton("Stop",null).show()
        worker.submit{
            val result=runCatching{action(stop){message->
                a.runOnUiThread{
                    if(active(a) && progress.isShowing && !stop.get())progress.setMessage(message)
                }
            }}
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

    /** Display only. Make hidden controls visible in every review and escape
     * the marker itself so two different provider names cannot look identical. */
    internal fun literal(path:String):String=buildString {
        var offset=0
        while(offset<path.length){
            val cp=path.codePointAt(offset)
            val hidden=Character.isISOControl(cp)||Character.getType(cp)==Character.FORMAT.toInt()||
                cp in 0x2028..0x2029||cp in 0xd800..0xdfff||cp in 0xfe00..0xfe0f||cp in 0xe0100..0xe01ef
            if(hidden||cp=='['.code&&path.startsWith("[U+",offset))
                append("[U+"+cp.toString(16).uppercase(Locale.ROOT).padStart(4,'0')+"]")
            else appendCodePoint(cp)
            offset+=Character.charCount(cp)
        }
    }

    /** Recycle the visible rows rather than formatting all selected paths
     * into a single dialog-sized string. All pairs remain inspectable. */
    private fun lines(a:Activity,size:Int,label:(Int)->String)=object:android.widget.BaseAdapter(){
        override fun getCount()=size
        override fun getItem(position:Int)=label(position)
        override fun getItemId(position:Int)=position.toLong()
        override fun areAllItemsEnabled()=false
        override fun isEnabled(position:Int)=false
        override fun getView(position:Int,convertView:android.view.View?,parent:android.view.ViewGroup):android.view.View {
            val row=convertView as? TextView ?: TextView(a).apply {
                val inset=(18*resources.displayMetrics.density).toInt()
                setPadding(inset,inset/2,inset,inset/2)
                textSize=15f
            }
            row.text=label(position)
            return row
        }
    }

    private data class Batch(val complete:Int,val note:String?)

    private fun review(a:Activity,items:List<NexusCloudTreeOrganization.Pick>,mode:String,
                       folder:String,newName:String?,changed:()->Unit){
        task(a,"Review "+items.size+" items",{stop->
            val result=NexusCloudTreeOrganization.targets(items,folder,newName)
            if(stop.get())null else result
        },{targets->
            if(targets!=null) {
                val count=items.size
                val title="Confirm "+mode.lowercase(Locale.ROOT)+" · "+count
                AlertDialog.Builder(a).setTitle(title).setAdapter(lines(a,count){index->
                    "${index+1}. "+literal(items[index].path)+"\n→ "+literal(targets[index])
                },null).setNegativeButton("Cancel",null).setPositiveButton(mode){_,_->
                    running(a,mode,{stop,progress->
                        var complete=0
                        var note:String?=null
                        for(index in items.indices) {
                            if(stop.get()){ note="Stopped before this item";break }
                            val item=items[index]
                            val target=targets[index]
                            progress("Verified $complete / $count\nChecking "+literal(item.path))
                            try {
                                // Tree receipts can each contain thousands of nodes.
                                // The original journal owns them, not this UI list.
                                val receipt=NexusCloudTreeOrganization.perform(a.applicationContext,item,target,mode=="Copy",stop)
                                if(receipt.getString("state")!="COMPLETED") {
                                    note="Not verified · Check history"
                                    break
                                }
                                complete++
                            } catch(error:Exception) {
                                note=if(stop.get())"Stopped · Check history" else
                                    "Not verified · "+literal(error.message.orEmpty().take(180).ifBlank{"Check history"})
                                break
                            }
                        }
                        Batch(complete,note)
                    },{batch->
                        AlertDialog.Builder(a).setTitle("${batch.complete} / $count verified")
                            .setAdapter(lines(a,count){index->
                                val status=when {
                                    index<batch.complete -> "Verified"
                                    index==batch.complete -> batch.note?:"Not verified"
                                    else -> "Not started"
                                }
                                "${index+1}. $status\n"+literal(targets[index])
                            },null).setPositiveButton("Close",null).show()
                    },changed)
                }.show()
            }
        },{})
    }

    /** Gallery has one ordinary action surface. Move/Copy preserve the
     * source filename and use the existing complete-tree verification journal.
     * Deletion is restricted to exact versioned original objects; no blind
     * recursive path deletion is dispatched. */
    fun show(a:Activity,selected:List<NexusCloudTreeOrganization.Pick>,
             originals:List<android.net.Uri> = emptyList(),changed:()->Unit){
        val items=selected.toList()
        if(items.isEmpty()||items.map{it.scope}.distinct().size!=1){
            AlertDialog.Builder(a).setMessage("Select items within the same storage.").setPositiveButton("Close",null).show();return
        }
        val options=buildList{
            add("Copy");add("Move")
            if(originals.size==items.count{!it.folder})add("Delete")
        }.toTypedArray()
        AlertDialog.Builder(a).setTitle("${items.size} selected").setItems(options){_,which->
            performSelected(a,items,originals,options[which],changed)
        }.setNegativeButton("Cancel",null).show()
    }

    /** Direct operation from a contextual action. This is only a UI
     * selection; the same reviewed destination/exact deletion path owns all
     * authorization, verification and recovery. */
    fun performSelected(a:Activity,selected:List<NexusCloudTreeOrganization.Pick>,
                        originals:List<android.net.Uri>,mode:String,changed:()->Unit){
        val items=selected.toList()
        if(items.isEmpty()||items.map{it.scope}.distinct().size!=1){
            AlertDialog.Builder(a).setMessage("Select items within the same storage.").setPositiveButton("Close",null).show();return
        }
        when(mode){
            "Delete"->{
                if(originals.size!=items.count{!it.folder})return
                if(items.any{it.folder})deleteTree(a,items,originals,changed)else deleteFiles(a,originals,changed)
            }
            "Copy","Move"->destination(a,items,mode,changed)
            else->throw IllegalArgumentException("Invalid Gallery action")
        }
    }

    /** Complete disk-backed leaf selection: one ordinary action decision,
     * one streamed preflight, one confirmation, and a durable cursor over
     * exact per-original operation receipts. */
    fun showBulk(a:Activity,issued:NexusGalleryBulkSelection.Ref,requestedMode:String?=null,
                 updated:(NexusGalleryBulkSelection.Ref)->Unit,changed:()->Unit){
        val context=a.applicationContext
        fun execute(ref:NexusGalleryBulkSelection.Ref,confirm:Boolean){
            running(a,ref.mode?:"Selected originals",{stop,progress->
                val active=if(confirm)NexusGalleryBulkSelection.authorize(context,ref) else ref
                NexusGalleryBulkSelection.execute(context,active,stop,progress)
            },{result->
                val latest=NexusGalleryBulkSelection.current(context,ref)
                updated(latest)
                if(result.state=="COMPLETE")changed()
                AlertDialog.Builder(a).setTitle("${result.verified} / ${result.total} verified")
                    .setMessage(result.note?:if(result.state=="COMPLETE")"Selected originals processed." else "Paused. Reopen File actions to continue the exact issued selection.")
                    .setPositiveButton("Close",null).show()
            },{})
        }
        fun review(mode:String,destination:String?){
            running(a,"Review ${issued.count} selected originals",{stop,progress->
                NexusGalleryBulkSelection.prepare(context,issued,mode,destination,stop,progress)
            },{prepared->
                updated(prepared)
                val message=if(mode=="Delete")
                    "Delete every one of the ${prepared.count} verified leaf originals in this frozen filtered inventory? Folders and excluded originals are unchanged."
                else "$mode every one of the ${prepared.count} selected originals to "+literal(checkNotNull(destination))+
                    ". Existing destination names will not be overwritten. Each original is independently verified."
                fun cancel(){
                    worker.submit{
                        val editable=runCatching{NexusGalleryBulkSelection.cancelPreparation(context,prepared)}.getOrNull()
                        if(editable!=null)a.runOnUiThread{if(active(a))updated(editable)}
                    }
                }
                AlertDialog.Builder(a).setTitle("Confirm $mode").setMessage(message)
                    .setOnCancelListener{cancel()}.setNegativeButton("Cancel"){_,_->cancel()}
                    .setPositiveButton(mode){_,_->execute(prepared,true)}.show()
            },{})
        }
        if(issued.state in setOf("AUTHORIZED","RUNNING","PAUSED")){
            AlertDialog.Builder(a).setTitle("Resume ${issued.mode}")
                .setMessage("${issued.verified} of ${issued.count} selected originals verified. Reconcile any issued receipt before continuing.")
                .setNegativeButton("Cancel",null)
                .setNeutralButton("Stop remaining"){_,_->
                    AlertDialog.Builder(a).setTitle("Stop this selected operation?")
                        .setMessage("Verified changes remain. An already submitted original keeps its exact recovery receipt; the unsent remainder will not be submitted.")
                        .setNegativeButton("Keep pending",null).setPositiveButton("Stop"){_,_->
                            NexusGalleryBulkSelection.requestStop(issued.id)
                            task(a,"Stop remaining",{_->NexusGalleryBulkSelection.cancelRemaining(context,issued)},
                                {cancelled->updated(cancelled);changed()}, {})
                        }.show()
                }
                .setPositiveButton("Resume"){_,_->execute(issued,false)}.show()
            return
        }
        if(issued.state=="COMPLETE"||issued.count<=0)return
        val options=arrayOf("Copy","Move","Delete")
        fun select(mode:String){
            require(mode in options)
            if(mode=="Delete")review(mode,null)
            else NexusMixedStorageActions.chooseCloudFolder(a,includeRoot=true,galleryMode=mode){scope,folder,_->
                if(scope!=issued.scope)AlertDialog.Builder(a).setMessage("Choose a folder in your connected storage.")
                    .setPositiveButton("Close",null).show()
                else review(mode,folder)
            }
        }
        if(requestedMode!=null)select(requestedMode)
        else AlertDialog.Builder(a).setTitle("${issued.count} selected originals").setItems(options){_,which->
            select(options[which])
        }.setNegativeButton("Cancel",null).show()
    }

    private fun destination(a:Activity,items:List<NexusCloudTreeOrganization.Pick>,mode:String,changed:()->Unit){
        NexusMixedStorageActions.chooseCloudFolder(a,includeRoot=true,galleryMode=mode){scope,folder,_->
            if(scope!=items.first().scope){
                AlertDialog.Builder(a).setMessage("Choose a folder in your connected storage.").setPositiveButton("Close",null).show()
            }else review(a,items,mode,folder,null,changed)
        }
    }

    private fun deleteTree(a:Activity,picks:List<NexusCloudTreeOrganization.Pick>,
                           originals:List<android.net.Uri>,changed:()->Unit){
        task(a,"Review selection",{stop->NexusCloudTreeOrganization.prepareDeletion(a.applicationContext,picks,originals,stop)},{rows->
            val files=rows.filterNot{it.folder}
            val folders=rows.count{it.folder}
            if(files.isEmpty()){
                AlertDialog.Builder(a).setTitle("Directory removal unavailable")
                    .setMessage("TeraBox does not expose a verified empty-only directory deletion. The selected folder was not removed.")
                    .setPositiveButton("Close",null).show()
            }else AlertDialog.Builder(a).setTitle("Delete ${files.size} reviewed files?")
                .setAdapter(lines(a,files.size+1){index->
                    if(index==0)"$folders containing folders will remain: the provider cannot safely guarantee an empty-only directory deletion."
                    else literal(files[index-1].path)
                },null)
                .setNegativeButton("Cancel",null).setPositiveButton("Delete files"){_,_->
                    running(a,"Delete reviewed files",{stop,progress->
                        var count=0;var note:String?=null
                        for(row in files){
                            if(stop.get()){note="Stopped before the next item";break}
                            progress("Verified $count / ${files.size}")
                            val outcome=runCatching{
                                val client=FgTeraboxClient.forScope(a.applicationContext,row.scope)
                                check(client.directoryIdentity(row.scope,NexusCloudTreeOrganization.parent(row.path))==row.parentId){"Selected folder changed"}
                                val expected=NexusCloudOperations.Remote(row.scope,row.id,row.path,row.bytes,row.md5)
                                NexusCloudOperations.deleteSelected(a.applicationContext,row.uri(),expected).state=="DELETED"
                            }.getOrDefault(false)
                            if(!outcome){note="Deletion not verified; later files were not submitted";break}
                            count++
                        }
                        Batch(count,note)
                    },{result->AlertDialog.Builder(a).setTitle("${result.complete} / ${files.size} verified")
                        .setMessage((result.note?:"Reviewed files deleted.")+" $folders folders retained.")
                        .setPositiveButton("Close",null).show()},changed)
                }.show()
        },{})
    }

    internal fun deleteFiles(a:Activity,originals:List<android.net.Uri>,changed:()->Unit){
        val selected=originals.toList()
        if(selected.isEmpty())return
        running(a,"Verify selected originals",{stop,progress->
            val context=a.applicationContext
            selected.mapIndexed{index,uri->
                check(!stop.get()){"Stopped before deletion"}
                checkNotNull(FgTeraboxDocumentsProvider.revisionForUri(uri)){"Selected original needs a current revision"}
                progress("Checking ${index+1} / ${selected.size}")
                NexusCloudOperations.inspectSelected(context,uri).also {
                    check(it.md5.isNotEmpty()){"Selected original has no verified checksum"}
                }
            }.also{rows->check(rows.map{it.account to it.fsId}.distinct().size==rows.size&&rows.map{it.account}.distinct().size==1){"Selection is not a unique set of exact originals"}}
        },{rows->
            AlertDialog.Builder(a).setTitle("Delete ${rows.size} selected originals?")
                .setAdapter(lines(a,rows.size){literal(rows[it].path)},null)
                .setNegativeButton("Cancel",null).setPositiveButton("Delete"){_,_->
                    running(a,"Delete selected originals",{stop,progress->
                        var count=0
                        var note:String?=null
                        for(i in selected.indices){
                            if(stop.get()){note="Stopped before this item";break}
                            progress("Verified $count / ${rows.size}")
                            val outcome=runCatching{NexusCloudOperations.deleteSelected(a.applicationContext,selected[i],rows[i])}
                            if(outcome.getOrNull()?.state!="DELETED"){
                                note="Deletion not verified; later items were not submitted"
                                break
                            }
                            count++
                        }
                        Batch(count,note)
                    },{result->
                        AlertDialog.Builder(a).setTitle("${result.complete} / ${rows.size} verified")
                            .setMessage(result.note?:"Selected originals deleted.").setPositiveButton("Close",null).show()
                    },changed)
                }.show()
        },{})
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
    fun history(a:Activity,changed:()->Unit)=historyPage(a,changed,null,false)

    private fun historyPage(a:Activity,changed:()->Unit,anchor:JSONObject?,backwards:Boolean){
        task(a,"Read cloud organization history",{
            NexusCloudTreeOrganization.history(a.applicationContext,anchor,backwards,it)
        },{page->
            val rows=page.rows
            val dialog=AlertDialog.Builder(a).setTitle("Organization history").setNegativeButton("Close",null)
            if(rows.isEmpty())dialog.setMessage("No recorded operations.")
            else {
                dialog.setItems(rows.map{literal(it.getString("source"))+" · "+it.getString("state")}.toTypedArray()){_,index->
                    detail(a,rows[index],changed)
                }
                if(page.previous)dialog.setNeutralButton("Newer"){_,_->historyPage(a,changed,rows.first(),true)}
                if(page.next)dialog.setPositiveButton("Older"){_,_->historyPage(a,changed,rows.last(),false)}
            }
            dialog.show()
        },{})
    }
    private fun detail(a:Activity,j:JSONObject,changed:()->Unit){
        val state=j.getString("state");val id=j.getString("id")
        val builder=AlertDialog.Builder(a).setTitle(when{
            j.optString("kind")=="CREATE_FOLDER"->"Folder creation receipt"
            j.optString("kind")=="CROSS_ACCOUNT_COPY"->"Cross-account copy receipt"
            j.getBoolean("copy")->"Copy receipt"
            else->"Move receipt"
        })
            .setMessage(literal(j.getString("source"))+" → "+literal(j.getString("target"))+"\n"+
                (if(j.optString("kind")=="CROSS_ACCOUNT_COPY")"Destination: "+
                    (FgTeraboxClient.accounts(a).singleOrNull{it.scope==j.optString("destinationScope")}?.label?:"Recorded disconnected account")+"\n" else "")+
                state+"\n"+j.optString("error"))
            .setPositiveButton("Close",null)
        if(state in setOf("REQUESTED","UNKNOWN","UNDO_REQUESTED","UNDO_UNKNOWN"))
            builder.setNeutralButton(if(j.optString("kind")=="CROSS_ACCOUNT_COPY")"Resume copy" else "Recheck"){_,_->task(a,"Reconcile",{NexusCloudTreeOrganization.reconcile(a.applicationContext,id,it)},{detail(a,it,changed)},changed)}
        if(state=="COMPLETED"&&!j.getBoolean("copy")&&!j.has("kind"))
            builder.setNeutralButton("Undo"){_,_->AlertDialog.Builder(a).setTitle("Restore original location?")
                .setMessage("Restore the exact verified object without overwriting an existing item.")
                .setNegativeButton("Cancel",null).setPositiveButton("Undo"){_,_->task(a,"Rollback",{NexusCloudTreeOrganization.undo(a.applicationContext,id,it)},{detail(a,it,changed)},changed)}.show()}
        builder.show()
    }
}
