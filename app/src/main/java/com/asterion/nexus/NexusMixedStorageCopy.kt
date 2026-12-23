package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.AtomicFile
import com.azrael.pixivdumpsync.NduBoundUpload
import com.azrael.pixivdumpsync.NduSettings
import com.azrael.pixivdumpsync.NduTeraboxClient
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgTeraboxClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Explicit cloud/device copies use existing source grants and publication
 * mechanisms. This journal records operational effects, not a second
 * catalogue or canonical corpus. No operation deletes or moves its source. */
internal object NexusMixedStorageCopy {
    private val O=NexusDeviceOrganization
    private val C=NexusCloudTreeOrganization
    private const val UP="DEVICE_TO_CLOUD"
    private const val DOWN="CLOUD_TO_DEVICE"
    data class Node(val relative:String,val id:String,val mime:String,val declared:Long,
                    val modified:Long,val bytes:Long,val sha:String){
        val folder get()=mime==DocumentsContract.Document.MIME_TYPE_DIR
        fun json()=JSONObject().put("relative",relative).put("id",id).put("mime",mime)
            .put("declared",declared).put("modified",modified).put("bytes",bytes).put("sha",sha)
        companion object{
            fun parse(j:JSONObject)=Node(j.getString("relative"),j.getString("id"),j.getString("mime"),
                j.getLong("declared"),j.getLong("modified"),j.getLong("bytes"),j.getString("sha"))
        }
        fun pick(name:String)=NexusDeviceOrganization.Pick(id,name,mime,declared,modified)
    }
    private fun root(c:Context)=File(c.filesDir,"nexus-mixed-storage-copies").apply{
        check(isDirectory||mkdirs()||isDirectory)
    }
    private fun jobFile(c:Context,id:String):AtomicFile{
        require(UUID.fromString(id).toString()==id)
        return AtomicFile(File(root(c),id+".json"))
    }
    private fun nodeFile(c:Context,id:String,relative:String):AtomicFile{
        require(UUID.fromString(id).toString()==id)
        val directory=File(root(c),id).apply{check(isDirectory||mkdirs()||isDirectory)}
        return AtomicFile(File(directory,NexusOriginalStore.sourceKey(relative)+".json"))
    }
    private fun save(c:Context,j:JSONObject):JSONObject{
        C.writeRecord(jobFile(c,j.getString("id")),j);return j
    }
    private fun load(c:Context,id:String):JSONObject=checkNotNull(C.readRecord(jobFile(c,id))).also{
        check(it.getInt("version")==1&&it.getString("id")==id&&it.getString("kind") in setOf(UP,DOWN))
    }
    fun history(c:Context):List<JSONObject> = root(c).listFiles().orEmpty().filter{it.extension=="json"}
        .map{load(c,it.nameWithoutExtension)}.sortedByDescending{it.getLong("created")}
    private fun rows(j:JSONObject):List<Node>{
        val a=j.getJSONArray("nodes")
        return (0 until a.length()).map{Node.parse(a.getJSONObject(it))}
    }
    private fun pending(j:JSONObject)=j.getString("state") in setOf("PENDING","UNCERTAIN")
    internal fun cloudConflicts(c:Context,scope:String,paths:List<String>,except:String?=null):Boolean=
        history(c).any{j->pending(j)&&j.getString("id")!=except&&j.getString("scope")==scope&&
            paths.any{C.overlaps(it,j.getString("cloudPath"))}}
    internal fun deviceConflicts(c:Context,tree:Uri,ids:Set<String>,except:String?=null):Boolean=
        history(c).any{j->
            if(!pending(j)||j.getString("id")==except||Uri.parse(j.getString("tree")).authority!=tree.authority)false
            else{
                val affected=hashSetOf(j.getString("deviceParent"))
                if(j.getString("kind")==UP)affected.addAll(rows(j).map{it.id})
                else for(node in rows(j)){
                    C.readRecord(nodeFile(c,j.getString("id"),node.relative))?.optString("id")
                        ?.takeIf{it.isNotBlank()}?.let{affected.add(it)}
                }
                affected.any{it in ids}
            }
        }
    private fun path(root:String,relative:String)=if(relative.isEmpty())root else "$root/$relative"
    private fun leaf(relative:String,root:String)=if(relative.isEmpty())root else relative.substringAfterLast('/')
    private fun parent(relative:String)=relative.substringBeforeLast('/',"")
    private fun digest(input:InputStream,output:OutputStream?,expected:Long,active:()->Unit):Pair<Long,String>{
        val hash=MessageDigest.getInstance("SHA-256");val buffer=ByteArray(128*1024);var bytes=0L
        while(true){
            active();val n=input.read(buffer);if(n<0)break
            check(n>0){"Source stream made no progress"}
            bytes=Math.addExact(bytes,n.toLong())
            check(expected<0||bytes<=expected){"Original grew during transfer"}
            hash.update(buffer,0,n);output?.write(buffer,0,n)
        }
        active();check(expected<0||bytes==expected){"Original extent changed"}
        return bytes to NduBoundUpload.hex(hash.digest())
    }
    private fun captureDevice(c:Context,tree:Uri,root:NexusDeviceOrganization.Doc,active:()->Unit):List<Node>{
        val pending=ArrayDeque<Pair<NexusDeviceOrganization.Doc,String>>();pending.add(root to "")
        val found=ArrayList<Node>();val ids=HashSet<String>();val names=HashSet<String>()
        while(pending.isNotEmpty()){
            active();val (doc,relative)=pending.removeLast();val p=doc.pick
            check(ids.add(p.id)&&names.add(C.fold(relative))&&O.validName(p.name)){"Repeated identity or colliding source name"}
            check(O.document(c,tree,p.id).pick==p){"Selected source metadata changed"}
            if(doc.folder){
                found.add(Node(relative,p.id,p.mime,p.size,p.modified,0L,""))
                O.readChildren(c,tree,p.id).asReversed().forEach{child->
                    pending.add(child to path(relative,child.pick.name).trimStart('/'))
                }
            }else{
                val result=(c.contentResolver.openInputStream(O.uri(tree,p.id))?:error("Original bytes unavailable")).use{
                    digest(it,null,p.size,active)
                }
                found.add(Node(relative,p.id,p.mime,p.size,p.modified,result.first,result.second))
            }
            check(O.document(c,tree,p.id).pick==p){"Selected source changed during reading"}
        }
        return found.sortedBy{it.relative}
    }
    private fun captureCloud(client:FgTeraboxClient,scope:String,selected:NexusCloudTreeOrganization.Child,stop:AtomicBoolean):List<Node> =
        C.snapshot(client,scope,selected,true,stop).map{n->
            val name=leaf(n.relative,selected.path.substringAfterLast('/'))
            Node(n.relative,n.id.toString(),if(n.folder)DocumentsContract.Document.MIME_TYPE_DIR else FgTeraboxClient.mime(name),
                n.bytes,n.modified,n.bytes,n.sha)
        }
    internal fun sameContent(expected:List<Node>,actual:List<Node>,ids:Map<String,String>,preserveMime:Boolean):Boolean{
        if(expected.isEmpty()||expected.size!=actual.size||expected.size!=ids.size||
            actual.map{it.id}.distinct().size!=actual.size||ids.values.toSet().size!=ids.size)return false
        val byPath=actual.associateBy{it.relative}
        return byPath.size==actual.size&&expected.all{old->
            val now=byPath[old.relative]?:return@all false
            now.id==ids[old.relative]&&now.folder==old.folder&&now.bytes==old.bytes&&
                (!preserveMime||now.mime==old.mime)&&
                (old.folder||old.sha.matches(Regex("[0-9a-f]{64}"))&&old.sha==now.sha)
        }
    }
    private fun deviceBusy(c:Context,tree:Uri,ids:Set<String>){
        check(!O.pendingConflicts(c,tree,ids)){
            "Reconcile the affected operation in device organization history first"
        }
    }
    private fun admission(c:Context,tree:Uri,parent:String,scope:String,cloudPath:String,
                          id:Long,kind:String,name:String,nodes:List<Node>):JSONObject{
        check(nodes.isNotEmpty()&&nodes.first().relative==""&&nodes.map{it.relative}.distinct().size==nodes.size)
        check(nodes.all{it.id.isNotBlank()&&it.bytes>=0&&(it.folder||it.sha.matches(Regex("[0-9a-f]{64}")))})
        check(O.document(c,tree,parent).folder){"Selected device folder changed"}
        check(O.validName(name))
        return JSONObject().put("version",1).put("id",UUID.randomUUID().toString()).put("kind",kind)
            .put("scope",scope).put("cloudPath",cloudPath).put("cloudParentId",id).put("tree",tree.toString())
            .put("deviceParent",parent).put("name",name).put("created",System.currentTimeMillis())
            .put("state","PENDING").put("nodes",JSONArray(nodes.map{it.json()}))
    }
    fun fromDevice(c:Context,tree:Uri,parent:String,pick:NexusDeviceOrganization.Pick,scope:String,folder:String,
                   folderId:Long,stop:AtomicBoolean):JSONObject = synchronized(O){synchronized(C){
        O.readAccess(c,tree);O.checkpoint(stop)
        val source=O.exact(c,tree,parent,pick)
        val client=FgTeraboxClient.forScope(c,scope)
        fun active(){O.checkpoint(stop);O.readAccess(c,tree);client.requireScope(scope)}
        val account=NduSettings.uploadAccounts(c).singleOrNull{it.browserScope==scope}?:error("Connect the destination account for uploads")
        check(NduSettings.enabled(c)&&NduSettings.cloudOnly(c)&&NduSettings.stillAuthorized(c,account)){"Destination upload authorization unavailable"}
        val target=NexusCloudOperations.target(folder,pick.name)
        check(client.directoryIdentity(scope,folder)==folderId){"Selected destination folder changed"}
        check(C.locate(c,client,scope,target,stop)==null){"Destination already contains the selected name"}
        val nodes=captureDevice(c,tree,source,::active)
        for(node in nodes){
            val output=path(target,node.relative)
            check(NexusCloudOperations.target(C.parent(output),output.substringAfterLast('/'))==output)
            if(!node.folder)NduBoundUpload.operationStageName(0L,node.sha,output.substringAfterLast('/'),"0".repeat(64))
        }
        val j=admission(c,tree,parent,scope,target,folderId,UP,pick.name,nodes).put("uploadScope",account.scope)
        run(c,j,stop,true)
    }}
    fun fromCloud(c:Context,pick:NexusCloudTreeOrganization.Pick,tree:Uri,parent:String,stop:AtomicBoolean):JSONObject =
        synchronized(O){synchronized(C){
            check(O.hasWrite(c,tree)){"Choose a connected writable destination folder"}
            val client=FgTeraboxClient.forScope(c,pick.scope)
            val selected=C.locate(c,client,pick.scope,pick.path,stop)?:error("Selected cloud original unavailable")
            check(selected.id==pick.id&&selected.folder==pick.folder&&(pick.folder||selected.bytes==pick.bytes)&&
                (pick.folder||pick.modified<=0||selected.modified==pick.modified)){"Selected cloud original changed"}
            val name=pick.path.substringAfterLast('/')
            check(O.children(c,tree,parent).none{C.fold(it.pick.name)==C.fold(name)}){"Destination already contains the selected name"}
            val nodes=captureCloud(client,pick.scope,selected,stop)
            val parentId=client.directoryIdentity(pick.scope,C.parent(pick.path))
            val j=admission(c,tree,parent,pick.scope,pick.path,parentId,DOWN,name,nodes)
            run(c,j,stop,true)
        }}
    fun resume(c:Context,id:String,stop:AtomicBoolean):JSONObject=synchronized(O){synchronized(C){
        val j=load(c,id);check(pending(j)){"Copy is already complete"};run(c,j,stop,false)
    }}
    private fun run(c:Context,j:JSONObject,stop:AtomicBoolean,fresh:Boolean):JSONObject{
        val kind=j.getString("kind");val up=kind==UP
        val tree=Uri.parse(j.getString("tree"));val deviceParent=j.getString("deviceParent")
        val scope=j.getString("scope");val cloudPath=j.getString("cloudPath");val name=j.getString("name")
        val cloudParent=C.parent(cloudPath);val cloudParentId=j.getLong("cloudParentId")
        val job=j.getString("id");val manifest=rows(j);val first=manifest.first()
        val client=FgTeraboxClient.forScope(c,scope)
        val account=if(up)NduSettings.uploadAccounts(c).singleOrNull{it.scope==j.getString("uploadScope")&&it.browserScope==scope}
            ?:error("Reconnect the recorded destination account") else null
        fun active(){
            O.checkpoint(stop);O.readAccess(c,tree);client.requireScope(scope)
            if(up)check(NduSettings.enabled(c)&&NduSettings.cloudOnly(c)&&NduSettings.stillAuthorized(c,checkNotNull(account))){
                "Recorded destination upload authorization changed"
            }else check(O.hasWrite(c,tree)){"Recorded device destination authorization changed"}
        }
        fun sourceCurrent(){
            active()
            val actual=if(up)captureDevice(c,tree,O.exact(c,tree,deviceParent,first.pick(name)),::active)
                else captureCloud(client,scope,C.locate(c,client,scope,cloudPath,stop)?:error("Selected cloud source disappeared"),stop)
            check(actual==manifest){"Recorded original hierarchy or bytes changed"}
        }
        val folders=listOf(cloudParent)+manifest.filter{it.folder}.map{path(cloudPath,it.relative)}
        return NexusPublicationLock.withFolderLocks(c.filesDir,scope,folders,stop::get){
            var recorded=!fresh
            try{
                active()
                check(client.directoryIdentity(scope,cloudParent)==cloudParentId){"Recorded cloud parent changed"}
                val deviceIds=hashSetOf(deviceParent)
                if(up)deviceIds.addAll(manifest.map{it.id})
                else for(node in manifest)C.readRecord(nodeFile(c,job,node.relative))?.optString("id")
                    ?.takeIf{it.isNotBlank()}?.let{deviceIds.add(it)}
                deviceBusy(c,tree,deviceIds)
                check(!deviceConflicts(c,tree,deviceIds,job)&&!C.conflicts(c,scope,listOf(cloudPath),job)){
                    "Reconcile the other affected storage operation first"
                }
                sourceCurrent()
                if(fresh){
                    if(up)check(C.locate(c,client,scope,cloudPath,stop)==null){"Destination already exists"}
                    else check(O.children(c,tree,deviceParent).none{C.fold(it.pick.name)==C.fold(name)}){"Destination already exists"}
                    save(c,j);recorded=true
                }
                val result=if(up)toCloud(c,j,tree,client,checkNotNull(account),manifest,stop,::active)
                    else toDevice(c,j,tree,client,manifest,stop,::active)
                sourceCurrent();active()
                check(client.directoryIdentity(scope,cloudParent)==cloudParentId){"Recorded cloud parent changed"}
                NexusLibraryInventoryJob.scheduleContinuation(c)
                save(c,j.put("state","COMPLETED").put("resultId",result).put("error","").put("verifiedAt",System.currentTimeMillis()))
            }catch(e:Exception){
                if(!recorded)throw e
                save(c,j.put("state","UNCERTAIN").put("error",e.message.orEmpty().take(500)))
            }
        }
    }
    private fun toCloud(c:Context,j:JSONObject,tree:Uri,client:FgTeraboxClient,account:NduSettings.UploadAccount,
                        manifest:List<Node>,stop:AtomicBoolean,active:()->Unit):String{
        val scope=j.getString("scope");val root=j.getString("cloudPath");val job=j.getString("id");val name=j.getString("name")
        val ids=linkedMapOf<String,String>();val outputPaths=manifest.map{C.fold(path(root,it.relative))}.toSet()
        check(outputPaths.size==manifest.size){"Colliding cloud output paths"}
        var uploader:NduTeraboxClient?=null
        fun upload():NduTeraboxClient{
            uploader?.let{return it}
            active();return NduTeraboxClient(account.token,account.host).also{it.connect();uploader=it;active()}
        }
        for(node in manifest){
            active()
            val output=path(root,node.relative);val outputParent=C.parent(output);val outputName=leaf(node.relative,name)
            val folderId=if(node.relative.isEmpty())j.getLong("cloudParentId") else checkNotNull(ids[parent(node.relative)]).toLong()
            val doc=O.document(c,tree,node.id)
            check(doc.pick==node.pick(outputName)){"Selected device source changed"}
            fun folderCheck(){active();check(client.directoryIdentity(scope,outputParent)==folderId){"Destination parent changed"}}
            val file=nodeFile(c,job,node.relative);val saved=C.readRecord(file)
            if(saved!=null)check(saved.getString("relative")==node.relative&&saved.getString("sourceId")==node.id&&
                saved.getString("target")==output&&saved.getLong("parentId")==folderId&&saved.getString("sha")==node.sha){"Copy node receipt changed"}
            val row=saved?:JSONObject().put("relative",node.relative).put("sourceId",node.id)
                .put("target",output).put("parentId",folderId).put("sha",node.sha)
            folderCheck()
            val id=if(node.folder){
                val created=if(saved==null){
                    check(C.locate(c,client,scope,output,stop)==null){"Destination folder exists"}
                    C.writeRecord(file,row.put("state","CREATE_INTENT"));folderCheck()
                    val returned=client.createDirectorySelected(scope,outputParent,folderId,outputName)
                    C.writeRecord(file,row.put("state","BOUND").put("id",returned));returned
                }else{check(row.has("id")){"Unconfirmed folder creation; no unbound object will be adopted"};row.getLong("id")}
                val at=C.locate(c,client,scope,output,stop)
                check(at!=null&&at.folder&&at.id==created&&client.directoryIdentity(scope,output)==created){"Recorded cloud folder changed"}
                created
            }else{
                val uri=O.uri(tree,node.id)
                if(node.bytes==0L){
                    val empty=(c.contentResolver.openInputStream(uri)?:error("Empty original unavailable")).use{digest(it,null,0L,active)}
                    check(empty.second==node.sha){"Empty source changed"}
                }
                C.publishCopyFile(c,client,account,scope,output,folderId,job,node.relative,node.bytes,node.sha,uri,
                    outputPaths,file,row,saved!=null,stop,active,::upload)
            }
            ids[node.relative]=id.toString()
        }
        val at=C.locate(c,client,scope,root,stop)?:error("Copied tree unavailable")
        check(sameContent(manifest,captureCloud(client,scope,at,stop),ids,false)){"Copied cloud hierarchy or bytes differ"}
        val folders=linkedMapOf(C.parent(root) to j.getLong("cloudParentId"))
        manifest.filter{it.folder}.forEach{folders[path(root,it.relative)]=checkNotNull(ids[it.relative]).toLong()}
        for((folder,id) in folders){
            active();check(client.directoryIdentity(scope,folder)==id){"Copied directory changed"}
            var page=1
            while(true){active();if(client.refreshDirectoryPage(folder,page).length()<FgTeraboxClient.pageSize())break
                check(page<Int.MAX_VALUE);page++}
            check(client.directoryIdentity(scope,folder)==id){"Copied directory changed"}
        }
        return at.id.toString()
    }
    private fun openCloud(client:FgTeraboxClient,scope:String,source:String,node:Node,active:()->Unit):InputStream{
        active()
        if(node.bytes==0L){client.verifyEmptyOriginal(scope,source,node.id.toLong());return ByteArrayInputStream(byteArrayOf())}
        val revision=FgCloudRevision.Selection(source,node.id.toLong(),node.bytes,node.modified)
        revision.requireDetails(client.fileDetails(source))
        return client.openRangeStream(source,0L,node.bytes,revision)
    }
    private fun toDevice(c:Context,j:JSONObject,tree:Uri,client:FgTeraboxClient,
                         manifest:List<Node>,stop:AtomicBoolean,active:()->Unit):String{
        val job=j.getString("id");val scope=j.getString("scope");val root=j.getString("cloudPath");val name=j.getString("name")
        val destParent=j.getString("deviceParent");val ids=linkedMapOf<String,String>()
        fun exact(parent:String,name:String,id:String,mime:String):NexusDeviceOrganization.Doc{
            active();val list=O.children(c,tree,parent)
            val same=list.filter{C.fold(it.pick.name)==C.fold(name)}
            val at=same.singleOrNull()?.takeIf{it.pick.id==id&&it.pick.name==name&&it.pick.mime==mime}
                ?:error("Recorded device output changed")
            check(O.document(c,tree,id).pick==at.pick){"Recorded device output metadata changed"}
            return at
        }
        for(node in manifest){
            active()
            val parent=if(node.relative.isEmpty())destParent else checkNotNull(ids[parent(node.relative)])
            val outputName=leaf(node.relative,name);check(O.validName(outputName))
            val file=nodeFile(c,job,node.relative);val saved=C.readRecord(file)
            val row=saved?:JSONObject().put("relative",node.relative).put("sourceId",node.id).put("parent",parent)
                .put("name",outputName).put("sha",node.sha)
            if(saved!=null)check(row.getString("relative")==node.relative&&row.getString("sourceId")==node.id&&
                row.getString("parent")==parent&&row.getString("name")==outputName&&row.getString("sha")==node.sha){"Device copy receipt changed"}
            val id=if(saved==null){
                check(O.children(c,tree,parent).none{C.fold(it.pick.name)==C.fold(outputName)}){"Destination already exists"}
                C.writeRecord(file,row.put("state","CREATE_INTENT"));active()
                check(O.children(c,tree,parent).none{C.fold(it.pick.name)==C.fold(outputName)}){"Destination changed before creation"}
                val created=DocumentsContract.createDocument(c.contentResolver,O.uri(tree,parent),node.mime,outputName)
                check(created!=null&&created.authority==tree.authority){"Provider did not return an exact document identity"}
                val returned=DocumentsContract.getDocumentId(created)
                C.writeRecord(file,row.put("id",returned).put("state","BOUND"));returned
            }else{check(row.has("id")){"Unconfirmed document creation; inspect destination before retrying"};row.getString("id")}
            check(id !in ids.values){"Repeated destination document identity"}
            val at=exact(parent,outputName,id,node.mime);ids[node.relative]=id
            if(node.folder)continue
            val source=path(root,node.relative)
            fun prefix():Pair<Long,Boolean>{
                val before=exact(parent,outputName,id,node.mime).pick
                val result=openCloud(client,scope,source,node,active).use{input->
                    (c.contentResolver.openInputStream(O.uri(tree,id))?:error("Destination readback unavailable")).use{out->
                        NexusDeviceTreeCopy.prefixEqual(input,out,active)
                    }
                }
                check(exact(parent,outputName,id,node.mime).pick==before){"Destination changed during readback"}
                return result
            }
            val (length,complete)=prefix()
            check(length<=node.bytes){"Destination exceeds recorded original"}
            if(!complete){
                check(row.getString("state")!="VERIFIED"){"Previously verified output changed"}
                check(at.flags and DocumentsContract.Document.FLAG_SUPPORTS_WRITE!=0){"Destination provider does not allow writing the created file"}
                C.writeRecord(file,row.put("state","WRITING"));active()
                check(exact(parent,outputName,id,node.mime).pick==at.pick){"Destination changed before writing"}
                openCloud(client,scope,source,node,active).use{input->
                    (c.contentResolver.openOutputStream(O.uri(tree,id),"rwt")?:error("Destination output unavailable")).use{out->
                        val proof=digest(input,out,node.bytes,active)
                        check(proof.second==node.sha){"Source bytes changed during transfer"};out.flush()
                    }
                }
            }
            val before=exact(parent,outputName,id,node.mime).pick
            val actual=(c.contentResolver.openInputStream(O.uri(tree,id))?:error("Destination readback unavailable")).use{
                digest(it,null,node.bytes,active)
            }
            check(actual.second==node.sha&&exact(parent,outputName,id,node.mime).pick==before){"Copied file failed independent readback"}
            C.writeRecord(file,row.put("state","VERIFIED").put("readbackAt",System.currentTimeMillis()))
        }
        val rootId=checkNotNull(ids[""])
        val at=exact(destParent,name,rootId,manifest.first().mime)
        check(sameContent(manifest,captureDevice(c,tree,at,active),ids,true)){"Complete device hierarchy or bytes differ"}
        return rootId
    }
}

/** A picker page is navigation evidence only. A single page, even a
 * folder-free one, cannot certify an entire tree or authorize a write. */
internal data class NexusCloudPickerPage(val folders:List<Pair<String,Long>>,val full:Boolean,val missing:Boolean=false){
    companion object{
        fun read(parent:String,rows:JSONArray,pageSize:Int):NexusCloudPickerPage{
            require(pageSize>0&&rows.length()<=pageSize)
            val paths=hashSetOf<String>()
            val ids=hashSetOf<Long>()
            val folders=mutableListOf<Pair<String,Long>>()
            for(i in 0 until rows.length()){
                val row=rows.getJSONObject(i)
                val path=row.getString("path")
                val kind=row.get("isdir").toString()
                val id=checkNotNull(row.get("fs_id").toString().toLongOrNull())
                check(kind in setOf("0","1")&&id>0&&ids.add(id)&&paths.add(path)&&
                    NexusCloudOperations.target(parent,row.getString("server_filename"))==path)
                if(kind=="1")folders.add(path to id)
            }
            return NexusCloudPickerPage(folders,rows.length()==pageSize)
        }
        /** A successful create call alone is not a destination choice.
         * Reuse only the correlation from the verified organization journal. */
        fun created(scope:String,parent:String,parentId:Long,name:String,receipt:JSONObject):Pair<String,Long>{
            require(if(parent=="/")parentId==0L else parentId>0L)
            val target=NexusCloudOperations.target(parent,name)
            val id=checkNotNull(receipt.get("resultId").toString().toLongOrNull())
            check(receipt.getString("kind")=="CREATE_FOLDER"&&receipt.getString("state")=="COMPLETED"&&
                receipt.getString("scope")==scope&&receipt.getString("source")==parent&&
                receipt.get("destinationId").toString().toLongOrNull()==parentId&&receipt.getString("target")==target&&
                id>0&&id!=parentId&&receipt.getLong("verifiedAt")>0)
            return target to id
        }
    }
}

/** Real destination browsing and durable resume controls in the existing
 * Library organization menus. Account credentials remain in NduSettings. */
internal object NexusMixedStorageActions {
    private val worker=Executors.newSingleThreadExecutor()
    private fun <T> task(a:Activity,label:String,action:(AtomicBoolean)->T,done:(T)->Unit,
                         changed:()->Unit={},retryChoice:(()->Unit)?=null,
                         retryMessage:String="Reconnect the account or reopen the folder. Without a connection, only saved folder listings can be used."){
        val stop=AtomicBoolean(false)
        val dialog=AlertDialog.Builder(a).setTitle(label).setMessage("Checking the selected source and destination")
            .setCancelable(false).setNegativeButton("Stop",null).show()
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener{stop.set(true);dialog.setMessage("Stopping; known partial outputs and receipts are retained")}
        worker.execute{
            val result=runCatching{action(stop)}
            a.runOnUiThread{
                if(a.isDestroyed||a.isFinishing)return@runOnUiThread
                dialog.dismiss();changed()
                if(retryChoice!=null){
                    if(stop.get())return@runOnUiThread
                    if(result.isFailure){
                        AlertDialog.Builder(a).setTitle("TeraBox destination unavailable")
                            .setMessage(retryMessage)
                            .setPositiveButton("Retry"){_,_->retryChoice()}
                            .setNegativeButton("Cancel",null).show()
                        return@runOnUiThread
                    }
                }
                result.onSuccess(done).onFailure{
                    AlertDialog.Builder(a).setTitle("Copy incomplete").setMessage(it.message?:"Storage operation unavailable")
                        .setPositiveButton("Close",null).setNeutralButton("History"){_,_->history(a,changed)}.show()
                }
            }
        }
    }
    private fun finish(a:Activity,results:List<JSONObject>,total:Int,changed:()->Unit){
        val completed=results.count{it.getString("state")=="COMPLETED"}
        AlertDialog.Builder(a).setTitle("Cross-storage copy")
            .setMessage("$completed / $total verified\n"+results.joinToString("\n"){it.getString("name")+" · "+it.getString("state")})
            .setPositiveButton("Close",null).setNeutralButton("History"){_,_->history(a,changed)}.show()
    }
    fun chooseDevice(a:Activity,picks:List<NexusCloudTreeOrganization.Pick>,changed:()->Unit){
        if(picks.isEmpty())return
        NexusDeviceOrganizationActions.chooseDestination(a,"Copy"){target->
            AlertDialog.Builder(a).setTitle("Copy ${picks.size} selected items?")
                .setMessage("Destination: "+target.label+"\n\nThe cloud originals remain intact. Each device file is independently verified.")
                .setNegativeButton("Cancel",null).setPositiveButton("Copy"){_,_->
                    task(a,"Copy to device",{stop->
                        val results=ArrayList<JSONObject>()
                        for(pick in picks){
                            if(stop.get())break
                            target.verify(a,stop,results.isEmpty())
                            val j=NexusMixedStorageCopy.fromCloud(a.applicationContext,pick,target.tree,target.id,stop)
                            results.add(j)
                            if(j.getString("state")!="COMPLETED")break
                        }
                        results
                    },{finish(a,it,picks.size,changed)},changed)
                }.show()
        }
    }
    fun chooseCloud(a:Activity,tree:Uri,parent:String,picks:List<NexusDeviceOrganization.Pick>,changed:()->Unit,
                    verifySource:()->Unit={}){
        if(picks.isEmpty())return
        chooseCloudFolder(a,includeRoot=true){scope,folder,id->
            AlertDialog.Builder(a).setTitle("Copy ${picks.size} selected items?")
            .setMessage("Destination: $folder\nDevice originals remain intact; no existing cloud file is overwritten.")
            .setNegativeButton("Cancel",null).setPositiveButton("Copy"){_,_->
                task(a,"Copy to cloud",{stop->
                    val results=ArrayList<JSONObject>()
                    for(pick in picks){if(stop.get())break
                        verifySource()
                        val j=NexusMixedStorageCopy.fromDevice(a.applicationContext,tree,parent,pick,scope,folder,id,stop);results.add(j)
                        if(j.getString("state")!="COMPLETED")break}
                    results
                },{finish(a,it,picks.size,changed)},changed)
            }.show()
        }
    }
    /** The same account-scoped picker serves cross-storage copies and
     * deliberate uploads. Outbox publication requires a positive folder ID. */
    fun chooseCloudFolder(a:Activity,includeRoot:Boolean=false,chosen:(String,String,Long)->Unit){
        if(!includeRoot&&!com.azrael.pixivdumpsync.AppPower.enabled(a)){
            NexusPhoneUploadActions.notice(a,"Nexus is off. Turn it back on before uploading.")
            return
        }
        task(a,"Choose a TeraBox account",{stop->
            val directory=NexusCloudAccess(a.applicationContext,true)
            var snapshot=directory.read()
            if(!includeRoot&&!stop.get()&&snapshot.reusableSingleBrowser()){
                NexusCloudPublication.reuseSingleBrowserForUpload(a.applicationContext,snapshot){stop.get()}
                check(!stop.get())
                snapshot=directory.read()
            }
            val choice=snapshot.uploadChoice()
            val allowed=if(choice==NexusCloudAccess.UploadChoice.CHOOSE_FOLDER)
                NduSettings.uploadAccounts(a).map{it.browserScope}.toSet() else emptySet()
            val accounts=snapshot.accounts.filter{it.scope in snapshot.available&&it.scope in allowed&&!stop.get()}
            // Never treat a failed read as zero accounts. A remembered
            // upload slot without a live mapping must go to Sources, not
            // first-time setup, even when there is only one browser.
            check(snapshot.sameDownloadSettings(directory.read()))
            val state=if(accounts.isEmpty()&&choice==NexusCloudAccess.UploadChoice.CHOOSE_FOLDER)
                NexusCloudAccess.UploadChoice.REVIEW_SOURCES else choice
            state to accounts
        },{(choice,accounts)->
            fun open(scope:String)=cloudBrowse(a,scope,listOf(FolderPage("/",0L)),includeRoot,chosen)
            if(accounts.isEmpty()){
                val first=choice==NexusCloudAccess.UploadChoice.CONNECT_FIRST
                val dialog=AlertDialog.Builder(a).setTitle("TeraBox upload access")
                    .setMessage(if(first)"Connect TeraBox before choosing a destination. Then select the files again. Nothing was queued."
                        else "Check the saved account in Library → TeraBox account → Sources. Browsing alone cannot send files. Nothing was queued.")
                    .setNegativeButton("Close",null)
                if(a is NexusPremiumHomeActivity)dialog.setPositiveButton("Manage TeraBox"){_,_->a.manageUploadSources()}
                else if(first&&a !is com.asterion.videoflow.MainActivity){
                    dialog.setPositiveButton("Upload history"){_,_->
                        runCatching{a.startActivity(com.asterion.videoflow.MainActivity.savingHistory(a))}
                            .onFailure{NexusPhoneUploadActions.notice(a,"Open Upload history from Downloads.")}
                    }
                }
                dialog.show()
            }
            else if(accounts.size==1&&!includeRoot)open(accounts.single().scope)
            else AlertDialog.Builder(a).setTitle("Cloud destination").setItems(accounts.mapIndexed{i,account->
                val label=account.label.ifBlank{"Account"}
                val same=accounts.count{it.label.ifBlank{"Account"}==label}>1
                NexusCloudTreeActions.literal(label)+if(same)" · "+(i+1) else ""
            }.toTypedArray()){_,i->
                open(accounts[i].scope)
            }.setNegativeButton("Cancel",null).show()
        },retryChoice={chooseCloudFolder(a,includeRoot,chosen)},
            retryMessage="Couldn’t confirm your saved TeraBox settings. Retry before choosing a destination. Nothing was queued.")
    }
    private data class FolderPage(val folder:String,val id:Long,val number:Int=1)
    private data class UploadOwner(val label:String,val upload:String,val policy:Long,val power:com.azrael.pixivdumpsync.AppPower.Ticket)

    private fun createUploadFolder(a:Activity,scope:String,owner:UploadOwner,parent:FolderPage,open:(FolderPage)->Unit){
        val name=android.widget.EditText(a).apply{setSingleLine();hint="Folder name"}
        val dialog=AlertDialog.Builder(a).setTitle("Create TeraBox folder")
            .setMessage(NexusCloudTreeActions.literal(owner.label)+" · "+NexusCloudTreeActions.literal(parent.folder)+
                "\n\nThis creates an empty folder now. Files are sent only after separate review.")
            .setView(name).setPositiveButton("Create",null).setNegativeButton("Cancel",null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
            val entered=name.text.toString()
            if(!NexusPhoneUpload.legalName(entered)||runCatching{
                val target=NexusCloudOperations.target(parent.folder,entered)
                check(NduSettings.validateDirectory(target)==target)
            }.isFailure){
                name.error="Choose a valid folder name without slashes or hidden controls."
                return@setOnClickListener
            }
            dialog.dismiss()
            task(a,"Create TeraBox folder",{stop->
                // Never replay an ambiguous create. The existing journal
                // owns the request, exact returned ID and independent readback.
                runCatching{
                    val c=a.applicationContext
                    val account=NduSettings.uploadAccounts(c).single{it.browserScope==scope&&it.scope==owner.upload}
                    fun allowed()=!stop.get()&&!a.isFinishing&&!a.isDestroyed&&!Thread.currentThread().isInterrupted&&
                        com.azrael.pixivdumpsync.AppPower.current(c,owner.power)&&NduSettings.policyEpoch(c)==owner.policy&&
                        NduSettings.stillAuthorized(c,account)
                    check(allowed()&&!NexusPhoneUpload.offline(c))
                    check(FgTeraboxClient.forScope(c,scope).sameAuthorizedSession(scope,account.token))
                    val receipt=NexusCloudTreeOrganization.createFolder(c,scope,parent.folder,entered,stop,parent.id,::allowed)
                    check(allowed())
                    val (target,id)=NexusCloudPickerPage.created(scope,parent.folder,parent.id,entered,receipt)
                    FolderPage(target,id)
                }.getOrNull()
            },{result->
                if(result!=null)open(result)
                else AlertDialog.Builder(a).setTitle("Folder not confirmed")
                    .setMessage("No upload was queued. Check Organization history and refresh the parent before trying again.")
                    .setPositiveButton("Organization history"){_,_->NexusCloudTreeActions.history(a){}}
                    .setNegativeButton("Close",null).show()
            })
        }
    }

    private fun cloudBrowse(a:Activity,scope:String,path:List<FolderPage>,
                            includeRoot:Boolean,chosen:(String,String,Long)->Unit){
        val (folder,id,number)=path.last()
        task(a,"Choose cloud folder",{stop->
            val power=com.azrael.pixivdumpsync.AppPower.ticket(a)
            check(includeRoot||com.azrael.pixivdumpsync.AppPower.current(a,power))
            val account=NduSettings.uploadAccounts(a).single{it.browserScope==scope}
            val client=FgTeraboxClient.forScope(a,scope)
            val offline=!includeRoot&&NexusPhoneUpload.offline(a)
            fun active(){
                check(!stop.get()&&!Thread.currentThread().isInterrupted&&NduSettings.stillAuthorized(a,account))
                check(includeRoot||com.azrael.pixivdumpsync.AppPower.current(a,power))
                client.requireScope(scope)
            }
            active()
            val rows=if(offline)client.cachedDirectoryPage(folder,number,true) else{
                check(client.directoryIdentity(scope,folder)==id)
                active()
                client.refreshDirectoryPage(folder,number)
            }
            active()
            val page=if(rows==null){
                // A cached parent can still name this exact destination,
                // even if its own contents were never opened on this phone.
                check(offline&&number==1&&id>0)
                NexusCloudPickerPage(emptyList(),full=false,missing=true)
            }else NexusCloudPickerPage.read(folder,rows,FgTeraboxClient.pageSize())
            if(!offline)check(client.directoryIdentity(scope,folder)==id)
            active()
            val owner=if(includeRoot||offline)null else{
                val label=FgTeraboxClient.accounts(a).single{it.scope==scope}.label
                UploadOwner(label,account.scope,NduSettings.policyEpoch(a),power)
            }
            Triple(page,offline,owner)
        },{(page,offline,owner)->
            val folders=page.folders
            val select=includeRoot||id>0
            val parent=path.size>1
            fun browse(next:List<FolderPage>)=cloudBrowse(a,scope,next,includeRoot,chosen)
            fun pageAt(n:Int)=browse(path.dropLast(1)+FolderPage(folder,id,n))
            val controls=linkedMapOf<String,()->Unit>()
            if(select)controls[if(includeRoot)"Copy here" else "Use this folder"]={chosen(scope,folder,id)}
            if(owner!=null)controls["Create folder"]={
                createUploadFolder(a,scope,owner,path.last()){created->browse(path+created)}
            }
            if(parent)controls["Parent folder"]={browse(path.dropLast(1))}
            if(number>1)controls["Previous page"]={pageAt(number-1)}
            if(page.full&&number<100000)controls["Next page"]={pageAt(number+1)}
            val labels=controls.keys.toList()+folders.map{"Folder · "+NexusCloudTreeActions.literal(it.first.substringAfterLast('/'))}
            val title=buildString{
                append(if(folder=="/")"Account folders" else NexusCloudTreeActions.literal(folder.substringAfterLast('/')))
                if(offline)append(" · No connection")
                if(number>1||page.full)append(" · Page ").append(number)
                if(page.missing)append(" · Contents not cached")
                else if(folders.isEmpty()&&labels.isNotEmpty())append(" · No folders on this page")
                if(page.full&&number==100000)append(" · Listing incomplete")
            }
            if(labels.isEmpty()){
                AlertDialog.Builder(a).setMessage(if(offline)"No saved folders on this page. Reconnect TeraBox to choose a destination."
                    else "Create a folder in TeraBox first, then choose it as the destination.")
                    .setPositiveButton("Close",null).show()
            }else AlertDialog.Builder(a).setTitle(title).setItems(labels.toTypedArray()){_,i->
                if(i<controls.size)controls.values.elementAt(i).invoke()
                else{
                    val next=folders[i-controls.size]
                    browse(path+FolderPage(next.first,next.second))
                }
            }.setNegativeButton("Cancel",null).show()
        },retryChoice={cloudBrowse(a,scope,path,includeRoot,chosen)})
    }
    fun history(a:Activity,changed:()->Unit){
        task(a,"Cross-storage history",{_->NexusMixedStorageCopy.history(a.applicationContext)},{rows->
            if(rows.isEmpty())AlertDialog.Builder(a).setMessage("No recorded cross-storage copies.").setPositiveButton("Close",null).show()
            else AlertDialog.Builder(a).setTitle("Cross-storage history").setItems(rows.map{
                it.getString("name")+" · "+it.getString("state").lowercase()
            }.toTypedArray()){_,i->
                val j=rows[i];val state=j.getString("state")
                val detail=AlertDialog.Builder(a).setTitle("Copy receipt")
                    .setMessage((if(j.getString("kind")=="DEVICE_TO_CLOUD")"Device → cloud" else "Cloud → device")+"\n"+
                        j.getString("cloudPath")+"\n"+state+"\n"+j.optString("error")).setPositiveButton("Close",null)
                if(state!="COMPLETED")detail.setNeutralButton("Resume"){_,_->
                    task(a,"Resume copy",{stop->NexusMixedStorageCopy.resume(a.applicationContext,j.getString("id"),stop)},
                        {finish(a,listOf(it),1,changed)},changed)
                }
                detail.show()
            }.setNegativeButton("Close",null).show()
        })
    }
}
