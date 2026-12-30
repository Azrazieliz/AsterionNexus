package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.AtomicFile
import android.widget.EditText
import org.json.JSONObject
import java.io.File
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Owner-selected SAF organization. A provider mutation is never automatically
 * repeated following an ambiguous response. Copy never removes the source. */
internal object NexusDeviceOrganization {
    data class Pick(val id:String,val name:String,val mime:String,val size:Long,val modified:Long)
    data class Doc(val pick:Pick,val flags:Int){
        val folder get()=pick.mime==Document.MIME_TYPE_DIR
    }
    /** Exact directory-listing witness, not a persisted access grant. */
    data class RetainedDocument(val tree:Uri,val parent:String,val pick:Pick,val epoch:String){
        fun matches(document:Uri)=document==NexusDeviceOrganization.uri(tree,pick.id)
    }
    fun canDelete(doc:Doc)=!doc.folder&&doc.pick.size>=0&&doc.pick.modified>0&&
        doc.flags and Document.FLAG_SUPPORTS_DELETE!=0

    internal data class Proof(val hash:String,val ids:Set<String>)
    private val fields=arrayOf(Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,
        Document.COLUMN_MIME_TYPE,Document.COLUMN_SIZE,Document.COLUMN_LAST_MODIFIED,Document.COLUMN_FLAGS)

    fun validName(name:String)=name.isNotBlank()&&name!="."&&name!=".."&&
        name.none{it=='/'||it=='\\'||it.isISOControl()}
    fun collision(name:String,others:List<Pick>,except:String?=null)=others.any{
        it.id!=except&&it.name.equals(name,ignoreCase=true)
    }
    fun hasRead(c:Context,tree:Uri)=tree.authority!=com.openlocal.office.core.FgTeraboxDocumentsProvider.AUTHORITY&&
        tree in NexusSourceRegistry(c).roots()&&c.contentResolver.persistedUriPermissions.any{it.uri==tree&&it.isReadPermission}
    fun hasWrite(c:Context,tree:Uri)=hasRead(c,tree)&&
        c.contentResolver.persistedUriPermissions.any{it.uri==tree&&it.isReadPermission&&it.isWritePermission}
    internal fun readAccess(c:Context,tree:Uri){check(hasRead(c,tree)){"Read access to the selected source is unavailable"}}
    private fun access(c:Context,tree:Uri){check(hasWrite(c,tree)){"Organization permission is not available for this folder"}}
    fun treeFor(c:Context,document:Uri):Uri?{
        if(!DocumentsContract.isTreeUri(document))return null
        val id=runCatching{DocumentsContract.getTreeDocumentId(document)}.getOrNull()?:return null
        return NexusSourceRegistry(c).roots().firstOrNull{
            it.authority==document.authority&&DocumentsContract.getTreeDocumentId(it)==id&&hasRead(c,it)
        }
    }
    fun locate(c:Context,tree:Uri,document:Uri):Pair<String,Pick>{
        readAccess(c,tree)
        val id=DocumentsContract.getDocumentId(document)
        val guidance="Open this file’s connected device folder in Library, then select the file and choose File actions."
        val path=try{DocumentsContract.findDocumentPath(c.contentResolver,uri(tree,id))?.path}
            catch(_:UnsupportedOperationException){null}
            catch(_:IllegalArgumentException){null}
            catch(_:java.io.FileNotFoundException){null}
        check(path!=null&&path.size>=2&&path.first()==DocumentsContract.getTreeDocumentId(tree)&&path.last()==id){
            guidance
        }
        val parent=path[path.lastIndex-1]
        return parent to (readChildren(c,tree,parent).singleOrNull{it.pick.id==id}
            ?:error("Selected item is no longer available")).pick
    }
    internal fun uri(tree:Uri,id:String)=DocumentsContract.buildDocumentUriUsingTree(tree,id)
    internal fun checkpoint(cancel:AtomicBoolean){
        if(cancel.get()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Operation cancelled")
    }
    private fun rows(c:Context,uri:Uri,only:Set<String>?=null,cancel:AtomicBoolean?=null):List<Doc>{
        val out=ArrayList<Doc>()
        c.contentResolver.query(uri,fields,null,null,null)?.use{cur->
            check(!cur.extras.getBoolean(DocumentsContract.EXTRA_LOADING,false)){"Provider has not finished listing documents"}
            check(cur.extras.getString(DocumentsContract.EXTRA_ERROR).isNullOrBlank()){"Provider reported a folder read error"}
            val cols=fields.map{cur.getColumnIndexOrThrow(it)}
            val seen=HashSet<String>()
            while(cur.moveToNext()){
                cancel?.let(::checkpoint)
                val id=cur.getString(cols[0])?:error("Missing document identity")
                if(only!=null&&id !in only)continue
                check(seen.add(id)){"Ambiguous document identity"}
                out.add(Doc(Pick(id,cur.getString(cols[1])?:error("Missing name"),
                    cur.getString(cols[2])?:error("Missing type"),
                    if(cur.isNull(cols[3]))-1 else cur.getLong(cols[3]),
                    if(cur.isNull(cols[4]))0 else cur.getLong(cols[4])),
                    cur.getInt(cols[5])))
            }
        }?:error("Document provider unavailable")
        return out
    }
    /** Keep only the selected rows. A partial response, changed revision or
     * duplicate selected document cannot supply an organization menu. */
    internal fun selectedDocs(c:Context,tree:Uri,parent:String,picks:List<Pick>,stop:AtomicBoolean):List<Doc>{
        checkpoint(stop)
        val ids=picks.map{it.id}.toSet()
        check(ids.isNotEmpty()&&ids.size==picks.size){"Selected documents are ambiguous"}
        check(document(c,tree,parent).folder){"Selected location is not a folder"}
        val found=rows(c,DocumentsContract.buildChildDocumentsUriUsingTree(tree,parent),ids,stop)
            .associateBy{it.pick.id}
        return picks.map{pick->
            val row=found[pick.id]?:error("A selected original is no longer in this folder. Refresh and select again.")
            check(row.pick==pick){"A selected original changed. Refresh and select again."}
            row
        }
    }
    fun children(c:Context,tree:Uri,parent:String):List<Doc>{
        access(c,tree)
        return readChildren(c,tree,parent)
    }
    internal fun document(c:Context,tree:Uri,id:String):Doc{
        readAccess(c,tree)
        return rows(c,uri(tree,id)).single().also{
            check(it.pick.id==id){"The provider returned a different document. Reopen this folder."}
        }
    }
    internal fun readChildren(c:Context,tree:Uri,parent:String):List<Doc>{
        readAccess(c,tree)
        check(document(c,tree,parent).folder){"Selected location is not a folder"}
        return rows(c,DocumentsContract.buildChildDocumentsUriUsingTree(tree,parent))
    }
    internal fun exact(c:Context,tree:Uri,parent:String,pick:Pick):Doc{
        val doc=readChildren(c,tree,parent).singleOrNull{it.pick.id==pick.id}
            ?:error("Selected item is no longer in its original folder")
        check(doc.pick==pick){"Selected item changed; select it again"}
        return doc
    }
    internal fun proof(c:Context,tree:Uri,root:Doc,cancel:AtomicBoolean):Proof{
        readAccess(c,tree)
        val digest=MessageDigest.getInstance("SHA-256")
        fun token(value:String){
            val bytes=value.toByteArray(Charsets.UTF_8)
            digest.update(ByteBuffer.allocate(4).putInt(bytes.size).array());digest.update(bytes)
        }
        val stack=java.util.ArrayDeque<Pair<Doc,String>>()
        val seen=HashSet<String>()
        stack.add(root to "")
        val buffer=ByteArray(128*1024)
        while(stack.isNotEmpty()){
            checkpoint(cancel);readAccess(c,tree)
            val (doc,path)=stack.removeLast()
            check(seen.add(doc.pick.id)){"Repeated or cyclic document identity"}
            token(path);token(doc.pick.mime)
            val before=rows(c,uri(tree,doc.pick.id)).single()
            check(before.pick==doc.pick){"Document changed during verification"}
            if(doc.folder){
                val kids=readChildren(c,tree,doc.pick.id).sortedBy{it.pick.name}
                check(kids.map{it.pick.name}.distinct().size==kids.size){"Ambiguous folder contents"}
                token(kids.size.toString())
                kids.asReversed().forEach{child->
                    check(validName(child.pick.name)){"Unsupported document name"}
                    stack.add(child to (if(path.isEmpty())child.pick.name else path+"/"+child.pick.name))
                }
            }else{
                val content=MessageDigest.getInstance("SHA-256")
                var bytes=0L
                c.contentResolver.openInputStream(uri(tree,doc.pick.id))?.use{input->
                    while(true){
                        checkpoint(cancel);readAccess(c,tree)
                        val n=input.read(buffer);if(n<0)break
                        check(n>0){"Source stream made no progress"}
                        content.update(buffer,0,n);bytes=Math.addExact(bytes,n.toLong())
                    }
                }?:error("Original bytes unavailable")
                check(doc.pick.size<0||bytes==doc.pick.size){"Document extent changed"}
                token(bytes.toString());token(content.digest().joinToString(""){"%02x".format(it)})
            }
            check(rows(c,uri(tree,doc.pick.id)).single().pick==before.pick){"Document changed during verification"}
        }
        return Proof(digest.digest().joinToString(""){"%02x".format(it)},seen)
    }
    private fun directory(c:Context)=File(c.filesDir,"device-organization").apply{check(isDirectory||mkdirs())}
    internal fun write(c:Context,j:JSONObject){
        val file=AtomicFile(File(directory(c),j.getString("id")+".json"))
        val out=file.startWrite()
        try{out.write(j.toString().toByteArray(Charsets.UTF_8));file.finishWrite(out)}
        catch(e:Exception){file.failWrite(out);throw e}
    }
    private fun read(c:Context,id:String):JSONObject{
        require(UUID.fromString(id).toString()==id)
        return JSONObject(AtomicFile(File(directory(c),id+".json")).readFully().toString(Charsets.UTF_8))
    }
    @Synchronized fun history(c:Context,tree:Uri):List<JSONObject>{
        readAccess(c,tree)
        return directory(c).listFiles().orEmpty().filter{it.name.endsWith(".json")}.map{
            read(c,it.name.removeSuffix(".json"))
        }.filter{it.getString("tree")==tree.toString()||it.optString("destinationTree")==tree.toString()}.sortedByDescending{it.getLong("created")}
    }
    /** Operation admission considers all grants to this provider, not only
     * the tree URI currently open in the UI. Retained document identities
     * also protect descendant files in a pending whole-tree copy or move. */
    internal fun pendingConflicts(c:Context,tree:Uri,ids:Set<String>,except:String?=null):Boolean{
        val files=directory(c).listFiles()?:error("Device operation history unavailable")
        return files.mapNotNull{f->
            val id=f.name.removeSuffix(".bak").removeSuffix(".json")
            id.takeIf{(f.name.endsWith(".json")||f.name.endsWith(".json.bak"))&&
                runCatching{UUID.fromString(id).toString()==id}.getOrDefault(false)}
        }.distinct().any{id->
            if(id==except)return@any false
            val j=read(c,id)
            if(j.getString("state") !in setOf("PENDING","RETURNED","UNCERTAIN"))return@any false
            val source=Uri.parse(j.getString("tree"))
            val destination=Uri.parse(j.optString("destinationTree",source.toString()))
            val sourceIds=linkedSetOf(j.optString("from"),j.optString("originalId"))
            val destinationIds=linkedSetOf(j.optString("to"),j.optString("returnedId"))
            j.optJSONArray("sourceIds")?.let{a->for(i in 0 until a.length())sourceIds.add(a.getString(i))}
            if(j.optString("kind")=="STREAM_COPY"){
                val recorded=NexusDeviceTreeCopy.recordedIdentities(c,id)
                sourceIds.addAll(recorded.first);destinationIds.addAll(recorded.second)
            }
            (source.authority==tree.authority&&sourceIds.any{it.isNotBlank()&&it in ids})||
                (destination.authority==tree.authority&&destinationIds.any{it.isNotBlank()&&it in ids})
        }
    }
    private fun findAfter(c:Context,tree:Uri,j:JSONObject,cancel:AtomicBoolean):Doc?{
        val oldParent=j.getString("from");val newParent=j.getString("to")
        val oldId=j.getString("originalId");val oldName=j.getString("oldName")
        val newName=j.getString("newName")
        val destination=children(c,tree,newParent)
        val candidate=destination.singleOrNull{it.pick.name==newName}?:return null
        val expected=j.optString("returnedId",oldId)
        if(candidate.pick.id!=expected)return null
        val original=children(c,tree,oldParent)
        if(original.any{it.pick.id==oldId&&it.pick.name==oldName})return null
        if(collision(newName,destination.map{it.pick},candidate.pick.id))return null
        if(proof(c,tree,candidate,cancel).hash!=j.getString("proof"))return null
        if(children(c,tree,newParent).none{it.pick==candidate.pick})return null
        if(children(c,tree,oldParent).any{it.pick.id==oldId&&it.pick.name==oldName})return null
        return candidate
    }
    @Synchronized fun perform(c:Context,tree:Uri,from:String,pick:Pick,to:String,name:String,
        cancel:AtomicBoolean,undoOf:String?=null,expectedProof:String?=null):JSONObject{
        access(c,tree);checkpoint(cancel)
        require(validName(name)){"Enter a valid document name"}
        check(!pendingConflicts(c,tree,setOf(from,to,pick.id))){"Reconcile the affected operation in device move history first"}
        val doc=exact(c,tree,from,pick)
        check(!NexusMixedStorageCopy.deviceConflicts(c,tree,setOf(from,to,pick.id))){"Reconcile the affected cross-storage copy first"}
        val moving=from!=to
        require(moving||name!=pick.name){"No change requested"}
        require(!moving||name==pick.name){"Move and rename are separate operations"}
        val flag=if(moving)Document.FLAG_SUPPORTS_MOVE else Document.FLAG_SUPPORTS_RENAME
        check(doc.flags and flag!=0){"The provider does not support this operation"}
        check(!collision(name,children(c,tree,to).map{it.pick},if(moving)null else pick.id)){"A document with this name already exists"}
        val verified=proof(c,tree,doc,cancel)
        check(expectedProof==null||verified.hash==expectedProof){"Item contents changed; undo unavailable"}
        check(!NexusMixedStorageCopy.deviceConflicts(c,tree,verified.ids+setOf(from,to))){"Reconcile the affected cross-storage copy first"}
        check(!pendingConflicts(c,tree,verified.ids+setOf(from,to))){"Reconcile the affected device operation first"}
        check(!moving||to !in verified.ids){"Cannot move a folder inside itself"}
        exact(c,tree,from,pick)
        check(!collision(name,children(c,tree,to).map{it.pick},if(moving)null else pick.id)){"Destination changed"}
        checkpoint(cancel);access(c,tree)
        val j=JSONObject().put("id",UUID.randomUUID().toString()).put("tree",tree.toString())
            .put("created",System.currentTimeMillis()).put("state","PENDING")
            .put("from",from).put("to",to).put("originalId",pick.id).put("oldName",pick.name)
            .put("newName",name).put("proof",verified.hash).put("sourceIds",org.json.JSONArray(verified.ids.sorted()))
        if(undoOf!=null)j.put("undoOf",undoOf)
        write(c,j)
        try{
            val result=if(moving)DocumentsContract.moveDocument(c.contentResolver,uri(tree,pick.id),
                uri(tree,from),uri(tree,to)) else DocumentsContract.renameDocument(c.contentResolver,uri(tree,pick.id),name)
            check(result!=null&&result.authority==tree.authority){"Provider did not return a confirmed document"}
            j.put("returnedId",DocumentsContract.getDocumentId(result)).put("state","RETURNED");write(c,j)
            val after=findAfter(c,tree,j,cancel)?:error("Provider outcome needs reconciliation")
            j.put("returnedId",after.pick.id).put("state","COMPLETED");write(c,j)
            if(undoOf!=null){val original=read(c,undoOf);original.put("state","UNDONE");write(c,original)}
            return j
        }catch(e:Exception){
            if(j.optString("state")!="COMPLETED"){
                j.put("state","UNCERTAIN").put("error",e.message?:"Provider operation unconfirmed")
                runCatching{write(c,j)}
            }
            throw IllegalStateException("Operation receipt retained. Review move history before retrying.",e)
        }
    }
    /** Copy and folder creation have different postconditions from a move.
     * Their receipts never authorize removing or renaming the original. */
    private fun pending(c:Context,tree:Uri,from:String,to:String,id:String){
        check(!NexusMixedStorageCopy.deviceConflicts(c,tree,setOf(from,to,id))){"Reconcile the affected cross-storage copy first"}
        check(!pendingConflicts(c,tree,setOf(from,to,id))){"Reconcile the affected operation in device organization history first"}
    }
    private fun created(c:Context,tree:Uri,j:JSONObject,cancel:AtomicBoolean):Doc?{
        checkpoint(cancel)
        val returned=j.optString("returnedId")
        if(returned.isEmpty())return null
        val list=children(c,tree,j.getString("to"))
        val dest=list.singleOrNull{it.pick.id==returned&&it.pick.name==j.getString("newName")}?:return null
        if(collision(dest.pick.name,list.map{it.pick},returned))return null
        if(j.getString("kind")=="CREATE_FOLDER"){
            if(!dest.folder||children(c,tree,returned).isNotEmpty())return null
        }else{
            val source=children(c,tree,j.getString("from")).singleOrNull{
                it.pick.id==j.getString("originalId")&&it.pick.name==j.getString("oldName")
            }?:return null
            val original=proof(c,tree,source,cancel)
            val copied=proof(c,tree,dest,cancel)
            if(original.hash!=j.getString("proof")||copied.hash!=original.hash||
                original.ids.intersect(copied.ids).isNotEmpty())return null
            if(proof(c,tree,source,cancel)!=original)return null
        }
        if(children(c,tree,j.getString("to")).none{it.pick==dest.pick})return null
        return dest
    }
    private fun finishCreated(c:Context,tree:Uri,j:JSONObject,cancel:AtomicBoolean):JSONObject{
        val dest=created(c,tree,j,cancel)?:error("The exact provider result needs reconciliation")
        j.put("returnedId",dest.pick.id).put("state","COMPLETED");j.remove("error");write(c,j)
        return j
    }
    private fun submitted(c:Context,tree:Uri,j:JSONObject,cancel:AtomicBoolean,op:()->Uri?):JSONObject{
        write(c,j)
        try{
            val result=op()
            check(result!=null&&result.authority==tree.authority){"Provider did not return a confirmed document"}
            j.put("returnedId",DocumentsContract.getDocumentId(result)).put("state","RETURNED");write(c,j)
            return finishCreated(c,tree,j,cancel)
        }catch(e:Exception){
            j.put("state","UNCERTAIN").put("error",e.message?:"Provider operation unconfirmed")
            runCatching{write(c,j)}
            throw IllegalStateException("Operation receipt retained. Review organization history before retrying.",e)
        }
    }
    @Synchronized fun copy(c:Context,tree:Uri,from:String,pick:Pick,to:String,cancel:AtomicBoolean,
        destinationTree:Uri=tree):JSONObject{
        readAccess(c,tree);access(c,destinationTree);checkpoint(cancel)
        require((tree.authority!=destinationTree.authority||from!=to)&&validName(pick.name)){"Choose a different destination folder"}
        pending(c,tree,from,to,pick.id)
        if(destinationTree!=tree)pending(c,destinationTree,from,to,pick.id)
        val original=exact(c,tree,from,pick)
        if(destinationTree!=tree||!hasWrite(c,tree)||original.flags and Document.FLAG_SUPPORTS_COPY==0)
            return NexusDeviceTreeCopy.begin(c,tree,from,original,destinationTree,to,cancel)
        // Do not fall back after a native request: an ambiguous provider
        // response must be reconciled, never followed by another copy.
        check(!collision(pick.name,children(c,tree,to).map{it.pick})){"A document with this name already exists"}
        val verified=proof(c,tree,original,cancel)
        check(!pendingConflicts(c,tree,verified.ids+setOf(from,to))&&
            !NexusMixedStorageCopy.deviceConflicts(c,tree,verified.ids+setOf(from,to))){"Reconcile the affected copy first"}
        check(to !in verified.ids){"Cannot copy a folder inside itself"}
        exact(c,tree,from,pick)
        check(!collision(pick.name,children(c,tree,to).map{it.pick})){"Destination changed"}
        checkpoint(cancel);access(c,tree)
        val j=JSONObject().put("id",UUID.randomUUID().toString()).put("tree",tree.toString())
            .put("created",System.currentTimeMillis()).put("state","PENDING").put("kind","COPY")
            .put("from",from).put("to",to).put("originalId",pick.id).put("oldName",pick.name)
            .put("newName",pick.name).put("proof",verified.hash).put("sourceIds",org.json.JSONArray(verified.ids.sorted()))
        return submitted(c,tree,j,cancel){
            DocumentsContract.copyDocument(c.contentResolver,uri(tree,pick.id),uri(tree,to))
        }
    }
    @Synchronized fun createFolder(c:Context,tree:Uri,parent:String,name:String,cancel:AtomicBoolean):JSONObject{
        access(c,tree);checkpoint(cancel);require(validName(name)){"Enter a valid folder name"}
        pending(c,tree,parent,parent,parent)
        val destination=rows(c,uri(tree,parent)).single()
        check(destination.folder&&destination.flags and Document.FLAG_DIR_SUPPORTS_CREATE!=0){"Provider does not allow creating folders here"}
        check(!collision(name,children(c,tree,parent).map{it.pick})){"A document with this name already exists"}
        checkpoint(cancel);access(c,tree)
        val j=JSONObject().put("id",UUID.randomUUID().toString()).put("tree",tree.toString())
            .put("created",System.currentTimeMillis()).put("state","PENDING").put("kind","CREATE_FOLDER")
            .put("from",parent).put("to",parent).put("originalId",parent).put("oldName","")
            .put("newName",name)
        return submitted(c,tree,j,cancel){
            DocumentsContract.createDocument(c.contentResolver,uri(tree,parent),Document.MIME_TYPE_DIR,name)
        }
    }
    /** Delete only an explicitly selected, writable, non-directory original.
     * A lost provider response is journaled and is never automatically replayed.
     * Ratings, collections, other locations and immutable catalogue records are untouched. */
    @Synchronized fun deleteSelected(c:Context,tree:Uri,parent:String,picks:List<Pick>,cancel:AtomicBoolean):Int{
        access(c,tree);checkpoint(cancel)
        require(picks.isNotEmpty()&&picks.map{it.id}.distinct().size==picks.size)
        val admitted=picks.map{pick->
            val doc=exact(c,tree,parent,pick)
            check(canDelete(doc)){
                "The provider does not expose a stable deletable file identity"
            }
            pending(c,tree,parent,parent,pick.id)
            pick to proof(c,tree,doc,cancel)
        }
        var completed=0
        for((pick,verified) in admitted){
            checkpoint(cancel);access(c,tree);pending(c,tree,parent,parent,pick.id)
            val doc=exact(c,tree,parent,pick)
            check(!doc.folder&&doc.flags and Document.FLAG_SUPPORTS_DELETE!=0&&proof(c,tree,doc,cancel)==verified){
                "The selected original changed; deletion was not submitted"
            }
            exact(c,tree,parent,pick);checkpoint(cancel);access(c,tree)
            val j=JSONObject().put("id",UUID.randomUUID().toString()).put("tree",tree.toString())
                .put("created",System.currentTimeMillis()).put("state","PENDING").put("kind","DELETE")
                .put("from",parent).put("to",parent).put("originalId",pick.id).put("oldName",pick.name)
                .put("newName","Deleted original").put("proof",verified.hash)
                .put("sourceIds",org.json.JSONArray(verified.ids.sorted()))
            write(c,j)
            try{
                check(DocumentsContract.deleteDocument(c.contentResolver,uri(tree,pick.id))){"Provider did not confirm deletion"}
                j.put("deleteAccepted",true).put("state","RETURNED");write(c,j)
                check(readChildren(c,tree,parent).none{it.pick.id==pick.id}){"Provider still lists the selected original"}
                j.put("state","COMPLETED");write(c,j)
                completed++
            }catch(e:Exception){
                j.put("state","UNCERTAIN").put("error",e.message?:"Provider deletion unconfirmed")
                runCatching{write(c,j)}
                throw IllegalStateException("$completed original(s) verified deleted; one outcome needs reconciliation. No further deletion submitted.",e)
            }
        }
        return completed
    }
    @Synchronized fun reconcile(c:Context,tree:Uri,id:String,cancel:AtomicBoolean):JSONObject{
        readAccess(c,tree)
        val j=read(c,id)
        check(j.getString("tree")==tree.toString()||j.optString("destinationTree")==tree.toString())
        check(j.getString("state") in setOf("PENDING","RETURNED","UNCERTAIN"))
        if(j.optString("kind")=="STREAM_COPY")return NexusDeviceTreeCopy.resume(c,j,cancel)
        access(c,tree)
        if(j.optString("kind")=="DELETE"){
            checkpoint(cancel)
            val original=readChildren(c,tree,j.getString("from")).singleOrNull{it.pick.id==j.getString("originalId")}
            if(original==null)j.put("state",if(j.optBoolean("deleteAccepted"))"COMPLETED" else "ABSENT_UNCONFIRMED")
            else if(!j.optBoolean("deleteAccepted")&&proof(c,tree,original,cancel).hash==j.getString("proof"))j.put("state","NOT_APPLIED")
            else error("Deletion outcome remains uncertain. No request was repeated.")
            write(c,j);return j
        }
        if(j.optString("kind") in setOf("COPY","CREATE_FOLDER")){
            // A missing returned identity is not evidence that a provider
            // request did not execute. Never replay a lost create/copy request.
            return finishCreated(c,tree,j,cancel)
        }
        val after=findAfter(c,tree,j,cancel)
        if(after!=null){
            j.put("state","COMPLETED").put("returnedId",after.pick.id);write(c,j)
            if(j.has("undoOf")){val original=read(c,j.getString("undoOf"));original.put("state","UNDONE");write(c,original)}
            return j
        }
        val source=children(c,tree,j.getString("from")).singleOrNull{
            it.pick.id==j.getString("originalId")&&it.pick.name==j.getString("oldName")
        }
        if(source!=null&&children(c,tree,j.getString("to")).none{it.pick.name==j.getString("newName")}&&
            proof(c,tree,source,cancel).hash==j.getString("proof")){
            j.put("state","NOT_APPLIED");write(c,j)
        }else error("Outcome remains uncertain. No further changes made.")
        return j
    }
    @Synchronized fun undo(c:Context,tree:Uri,id:String,cancel:AtomicBoolean):JSONObject{
        access(c,tree)
        val j=read(c,id)
        check(j.getString("tree")==tree.toString()&&j.getString("state")=="COMPLETED"&&!j.has("undoOf")&&!j.has("kind"))
        val reversal=history(c,tree).firstOrNull{it.optString("undoOf")==id&&it.getString("state")=="COMPLETED"}
        if(reversal!=null){
            j.put("state","UNDONE");write(c,j);return reversal
        }
        val current=children(c,tree,j.getString("to")).singleOrNull{
            it.pick.id==j.getString("returnedId")&&it.pick.name==j.getString("newName")
        }?:error("Moved item no longer matches the receipt")
        return perform(c,tree,j.getString("to"),current.pick,j.getString("from"),j.getString("oldName"),
            cancel,id,j.getString("proof"))
    }
}

/** Explicit selection/confirmation. Scanning and provider I/O run off main. */
internal object NexusDeviceOrganizationActions{
    private val worker=Executors.newSingleThreadExecutor()
    private fun <T> task(a:Activity,label:String,work:(AtomicBoolean)->T,refresh:(()->Unit)?=null,
                         retryRead:(()->Unit)?=null,done:(T)->Unit){
        val cancel=AtomicBoolean(false)
        val dialog=AlertDialog.Builder(a).setTitle(label).setMessage("Checking the selected documents. No overwrite or delete fallback.")
            .setCancelable(false).setNegativeButton("Cancel",null).create()
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener{button->
            cancel.set(true)
            button.isEnabled=false
            dialog.setMessage("Stopping after the current provider operation. Completed changes are kept.")
        }
        worker.execute{
            val result=runCatching{work(cancel)}
            a.runOnUiThread{
                if(a.isDestroyed||a.isFinishing)return@runOnUiThread
                dialog.dismiss()
                refresh?.invoke()
                if(cancel.get()){
                    if(refresh!=null)AlertDialog.Builder(a).setTitle("Stopped")
                        .setMessage("Check the folder and organization history before repeating an operation.")
                        .setPositiveButton("Close",null).show()
                    return@runOnUiThread
                }
                result.onSuccess(done).onFailure{
                    if(retryRead!=null){
                        AlertDialog.Builder(a).setTitle("Destination unavailable")
                            .setMessage("Check folder access and storage. No copy or move was requested.")
                            .setPositiveButton("Retry"){_,_->retryRead()}.setNegativeButton("Cancel",null).show()
                        return@runOnUiThread
                    }
                    AlertDialog.Builder(a).setTitle("Organization not completed")
                        .setMessage(it.message?:"Provider operation unavailable").setPositiveButton("OK",null).show()
                }
            }
        }
    }
    fun showDocument(a:Activity,tree:Uri,document:Uri,changed:()->Unit,allowSpecialistActions:Boolean=false){
        task(a,"Locate original",{_->
            val epoch=checkNotNull(NexusSourceRegistry(a).connections()[tree]){"Reconnect the selected folder."}
            val (parent,pick)=NexusDeviceOrganization.locate(a,tree,document)
            NexusDeviceOrganization.RetainedDocument(tree,parent,pick,epoch)
        }){selected->show(a,selected.tree,selected.parent,listOf(selected.pick),expectedEpoch=selected.epoch,changed=changed,allowSpecialistActions=allowSpecialistActions)}
    }
    fun show(a:Activity,tree:Uri,parent:String,picks:List<NexusDeviceOrganization.Pick>,
             expectedEpoch:String?=null,refresh:()->Unit={},allowSpecialistActions:Boolean=false,changed:()->Unit){
        if(picks.isEmpty())return
        // Every offered action reflects a live exact document and the
        // existing provider/grant capabilities. The mutation path still
        // independently verifies the same selection and destination.
        task(a,"Check selected folder",{stop->
            val epoch=checkNotNull(NexusSourceRegistry(a).connections()[tree]){"Reconnect the selected folder."}
            check(expectedEpoch==null||epoch==expectedEpoch){"The selected folder changed. Select the originals again."}
            val docs=NexusDeviceOrganization.selectedDocs(a,tree,parent,picks,stop)
            val writable=NexusDeviceOrganization.hasWrite(a,tree)
            check(NexusSourceRegistry(a).connections()[tree]==epoch){"The selected folder changed. Select the originals again."}
            Triple(epoch,writable,docs)
        }){(epoch,writable,docs)->
            fun current(){
                check(NexusSourceRegistry(a).connections()[tree]==epoch){
                    "The selected folder connection changed. Select the originals again."
                }
            }
            val edits=buildList{
                if(writable){
                    if(allowSpecialistActions&&docs.size==1&&docs.single().flags and Document.FLAG_SUPPORTS_RENAME!=0)add("Rename")
                    if(docs.all{it.flags and Document.FLAG_SUPPORTS_MOVE!=0})add("Move to folder")
                    if(docs.all(NexusDeviceOrganization::canDelete))add("Delete selected originals")
                }
            }
            val options=(edits+listOf("Copy to folder")+(if(allowSpecialistActions)listOf("Copy to cloud")else emptyList())).toTypedArray()
            val name=if(picks.size==1)NexusDeviceRootLabel.literal(picks.single().name) else picks.size.toString()+" selected"
            val hint=when{
                !writable->"\nCopy only · enable organization access in the connected device folder"
                edits.isEmpty()->"\nThis provider reports copy only for the current selection"
                else->""
            }
            AlertDialog.Builder(a).setTitle(name+hint).setItems(options){_,which->
                if(allowSpecialistActions&&options[which]=="Rename"){
                    val pick=picks.single();val name=EditText(a).apply{setSingleLine();setText(pick.name)}
                    AlertDialog.Builder(a).setTitle("Rename selected original").setView(name).setNegativeButton("Cancel",null)
                        .setPositiveButton("Rename"){_,_->
                            val next=name.text.toString()
                            task(a,"Renaming",{cancel->current();NexusDeviceOrganization.perform(a,tree,parent,pick,parent,next,cancel)},refresh){changed()}
                        }.show()
                }else if(options[which]=="Delete selected originals"){
                    val names=picks.take(8).joinToString("\n"){NexusDeviceRootLabel.literal(it.name)}+
                        (if(picks.size>8)"\n…and "+(picks.size-8)+" more" else "")
                    AlertDialog.Builder(a).setTitle("Permanently delete "+picks.size+" selected original(s)?")
                        .setMessage(NexusDeviceRootLabel.of(tree).full+"\n\n"+names+"\n\nOnly these exact files in this connected device folder will be submitted for deletion. This cannot be undone. Ratings and other originals are retained.")
                        .setNegativeButton("Cancel",null).setPositiveButton("Delete"){_,_->
                            task(a,"Deleting selected originals",{cancel->
                                current()
                                NexusDeviceOrganization.deleteSelected(a,tree,parent,picks,cancel)
                            },refresh){count->
                                changed()
                                AlertDialog.Builder(a).setTitle("Deletion verified")
                                    .setMessage("$count selected original(s) removed from the provider. Other locations were not changed.")
                                    .setPositiveButton("Close",null).show()
                            }
                        }.show()
                }else if(options[which]=="Copy to cloud")NexusMixedStorageActions.chooseCloud(a,tree,parent,picks,refresh,verifySource=::current)
                else {
                    val copy=options[which]=="Copy to folder"
                    val verb=if(copy)"Copy" else "Move"
                    val within=if(copy)null else NexusDeviceDestination(tree,epoch)
                    chooseDestination(a,verb,within){target->
                        val message=if(copy)"The original remains in place. Each copy is independently verified and recorded. A failure stops the remaining operations." else "Each item is verified and recorded separately. A failure stops the remaining moves. Review history to undo completed operations."
                        AlertDialog.Builder(a).setTitle("$verb "+picks.size+" selected originals?")
                            .setMessage("Destination: "+target.label+"\n\n"+message)
                            .setNegativeButton("Cancel",null).setPositiveButton(verb){_,_->
                                task(a,"$verb selected documents",{cancel->
                                    for((index,pick) in picks.withIndex()){
                                        target.verify(a,cancel,index==0)
                                        current()
                                        if(copy)NexusDeviceOrganization.copy(a,tree,parent,pick,target.id,cancel,target.tree)
                                        else NexusDeviceOrganization.perform(a,tree,parent,pick,target.id,pick.name,cancel)
                                    }
                                },refresh){changed()}
                            }.show()
                    }
                }
            }.setNegativeButton("Cancel",null).show()
        }
    }
    private fun choices(a:Activity,title:String,rows:List<String>,select:(Int)->Unit){
        val density=a.resources.displayMetrics.density
        val adapter=object:android.widget.ArrayAdapter<String>(a,android.R.layout.simple_list_item_1,rows){
            override fun getView(position:Int,convertView:android.view.View?,parent:android.view.ViewGroup):android.view.View{
                // Stock AlertDialog rows force a fixed height, hiding the
                // parent/storage line on the only screen where it matters.
                val row=super.getView(position,convertView,parent) as android.widget.TextView
                row.layoutParams?.height=android.view.ViewGroup.LayoutParams.WRAP_CONTENT
                row.setSingleLine(false)
                row.setPaddingRelative((20*density).toInt(),(12*density).toInt(),(20*density).toInt(),(12*density).toInt())
                row.minHeight=(48*density).toInt()
                return row
            }
        }
        AlertDialog.Builder(a).setTitle(title).setAdapter(adapter){_,i->select(i)}.setNegativeButton("Cancel",null).show()
    }

    /** Move stays within its exact tree. Both kinds of copy can choose any
     * connected writable device folder; never infer one from its leaf name. */
    fun chooseDestination(a:Activity,verb:String,within:NexusDeviceDestination?=null,chosen:(NexusDeviceDestination)->Unit){
        if(within!=null){browse(a,verb,within,false,chosen);return}
        task(a,"Choose connected destination",{_->NexusDeviceDestination.writable(a)}){roots->
            if(roots.isEmpty())AlertDialog.Builder(a).setTitle("No writable destination")
                .setMessage("Enable organization access for a connected destination folder in Library.")
                .setPositiveButton("Close",null).show()
            else choices(a,"$verb to connected folder",roots.map{it.label}){which->
                browse(a,verb,roots[which],true,chosen)
            }
        }
    }
    private fun browse(a:Activity,verb:String,target:NexusDeviceDestination,otherRoots:Boolean,chosen:(NexusDeviceDestination)->Unit){
        task(a,"Choose device folder",{stop->target.folders(a,stop)},retryRead={
            browse(a,verb,target,otherRoots,chosen)
        }){(current,folders)->
            val canGoUp=current.path.isNotEmpty()||otherRoots
            val rows=buildList{
                add("$verb here\n"+current.label)
                if(canGoUp)add(if(current.path.isEmpty())"Choose another connected folder" else "Parent folder")
                folders.forEach{add("Folder · "+it.label)}
            }
            choices(a,"Destination folder",rows){which->
                when{
                    which==0->chosen(current)
                    canGoUp&&which==1->if(current.path.isEmpty())chooseDestination(a,verb,null,chosen)
                        else browse(a,verb,current.copy(path=current.path.dropLast(1)),otherRoots,chosen)
                    else->browse(a,verb,current.copy(path=current.path+folders[which-if(canGoUp)2 else 1]),otherRoots,chosen)
                }
            }
        }
    }
    fun createFolder(a:Activity,tree:Uri,parent:String,changed:()->Unit){
        val name=EditText(a).apply{setSingleLine();hint="Folder name"}
        AlertDialog.Builder(a).setTitle("Create device folder").setView(name).setNegativeButton("Cancel",null)
            .setPositiveButton("Create"){_,_->
                val entered=name.text.toString()
                task(a,"Create folder",{cancel->NexusDeviceOrganization.createFolder(a,tree,parent,entered,cancel)},changed){}
            }.show()
    }
    fun history(a:Activity,tree:Uri,changed:()->Unit){
        task(a,"Device organization history",{_->NexusDeviceOrganization.history(a,tree)}){items->
            if(items.isEmpty()){
                AlertDialog.Builder(a).setTitle("Device organization history").setMessage("No recorded operations for this folder.")
                    .setPositiveButton("Close",null).show()
                return@task
            }
            AlertDialog.Builder(a).setTitle("Device organization history")
                .setItems(items.map{it.getString("oldName")+" → "+it.getString("newName")+" · "+it.getString("state")}.toTypedArray()){_,i->
                    val j=items[i];val state=j.getString("state")
                    val action=when{
                        state=="COMPLETED"&&!j.has("undoOf")&&!j.has("kind")->"Undo"
                        state in setOf("PENDING","RETURNED","UNCERTAIN")->if(j.optString("kind")=="STREAM_COPY")"Resume copy" else "Reconcile"
                        else->null
                    }
                    val description=j.getString("oldName")+" → "+j.getString("newName")+
                        "\nStatus: "+state.lowercase().replace('_',' ')+
                        "\nRecorded: "+java.text.DateFormat.getDateTimeInstance().format(java.util.Date(j.getLong("created")))+
                        (when(j.optString("kind")){
                            "COPY","STREAM_COPY"->"\nCopy; original retained"+(if(j.has("destinationTree"))"\nDestination: "+j.getString("destinationTree") else "")
                            "CREATE_FOLDER"->"\nCreate folder"
                            "DELETE"->"\nExplicit deletion of one selected original; no undo or automatic replay."
                            else->if(j.optString("from")!=j.optString("to"))"\nMove between device folders" else "\nRename in original folder"
                        })+
                        (if(j.has("error"))"\nProvider response: "+j.getString("error") else "")
                    val details=AlertDialog.Builder(a).setTitle("Operation details").setMessage(description).setNegativeButton("Close",null)
                    if(action!=null)details.setPositiveButton(action){_,_->
                        task(a,action,{cancel->
                            if(action=="Undo")NexusDeviceOrganization.undo(a,tree,j.getString("id"),cancel)
                            else NexusDeviceOrganization.reconcile(a,tree,j.getString("id"),cancel)
                        },changed){}
                    }
                    details.show()
                }.setNegativeButton("Close",null).show()
        }
    }
}
