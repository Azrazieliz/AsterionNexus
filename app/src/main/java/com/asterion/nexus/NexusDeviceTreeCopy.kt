package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.AtomicFile
import java.io.File
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject

/**
 * Exact owner-selected SAF copy across connected roots or providers.
 * The original tree is never mutated. Every destination node is journal-bound
 * before writing. A lost create response is never treated as permission to
 * adopt an unrelated object or to replay the request. Partial known files can
 * resume only after their entire retained prefix matches the exact source.
 */
internal object NexusDeviceTreeCopy {
    private val O=NexusDeviceOrganization
    private fun nodeKey(id:String)=NexusCorpusProtocol.hex(
        java.security.MessageDigest.getInstance("SHA-256").digest(id.toByteArray(Charsets.UTF_8)))
    internal fun prefixEqual(source:InputStream,output:InputStream,checkpoint:()->Unit):Pair<Long,Boolean>{
        val actual=ByteArray(128*1024);val expected=ByteArray(actual.size)
        var count=0L
        while(true){
            checkpoint()
            val n=output.read(actual)
            if(n<0)return count to (source.read()==-1)
            check(n>0){"Destination stream made no progress"}
            var received=0
            while(received<n){
                checkpoint()
                val next=source.read(expected,received,n-received)
                check(next>0){"Destination contains more bytes than the original"}
                received+=next
            }
            for(i in 0 until n)check(actual[i]==expected[i]){"Retained destination bytes do not match the selected original"}
            count=Math.addExact(count,n.toLong())
        }
    }
    internal fun distinctTrees(sourceAuthority:String?,destinationAuthority:String?,sourceIds:Set<String>,destinationIds:Set<String>)=
        sourceAuthority!=destinationAuthority||sourceIds.intersect(destinationIds).isEmpty()
    private fun checkpoint(c:Context,source:Uri,dest:Uri,stop:AtomicBoolean){
        O.checkpoint(stop);O.readAccess(c,source)
        check(O.hasWrite(c,dest)){"Destination permission is unavailable"}
    }
    private fun read(file:AtomicFile):JSONObject?{
        if(!file.baseFile.exists()&&!File(file.baseFile.path+".bak").exists())return null
        return JSONObject(file.readFully().toString(Charsets.UTF_8))
    }
    private fun write(file:AtomicFile,value:JSONObject){
        val out=file.startWrite()
        try{out.write(value.toString().toByteArray(Charsets.UTF_8));file.finishWrite(out)}
        catch(e:Exception){file.failWrite(out);throw e}
    }
    internal fun recordedIdentities(c:Context,id:String):Pair<Set<String>,Set<String>>{
        require(UUID.fromString(id).toString()==id)
        val directory=File(c.filesDir,"device-copy/"+id)
        if(!directory.exists())return emptySet<String>() to emptySet()
        val files=directory.listFiles()?:error("Copy node history unavailable")
        val sources=linkedSetOf<String>();val outputs=linkedSetOf<String>()
        files.map{it.name.removeSuffix(".bak")}.filter{it.matches(Regex("[0-9a-f]{64}\\.json"))}
            .distinct().forEach{name->
                val j=read(AtomicFile(File(directory,name)))?:error("Copy node record unavailable")
                sources.add(j.getJSONObject("source").getString("id"))
                j.optString("id").takeIf{it.isNotBlank()}?.let{outputs.add(it)}
                j.optString("parent").takeIf{it.isNotBlank()}?.let{outputs.add(it)}
            }
        return sources to outputs
    }
    private fun pickJson(p:NexusDeviceOrganization.Pick)=JSONObject().put("id",p.id).put("name",p.name).put("mime",p.mime)
        .put("size",p.size).put("modified",p.modified)
    private fun pick(j:JSONObject)=NexusDeviceOrganization.Pick(j.getString("id"),j.getString("name"),j.getString("mime"),j.getLong("size"),j.getLong("modified"))
    private fun output(c:Context,tree:Uri,parent:String,name:String,id:String,mime:String):NexusDeviceOrganization.Doc{
        val list=O.children(c,tree,parent)
        val row=list.singleOrNull{it.pick.id==id&&it.pick.name==name&&it.pick.mime==mime}
            ?:error("Recorded destination document changed")
        check(!O.collision(name,list.map{it.pick},id)){"Destination contains ambiguous names"}
        check(O.document(c,tree,id).pick==row.pick){"Destination metadata changed"}
        return row
    }
    fun begin(c:Context,source:Uri,parent:String,original:NexusDeviceOrganization.Doc,dest:Uri,to:String,stop:AtomicBoolean):JSONObject{
        checkpoint(c,source,dest,stop)
        val proof=O.proof(c,source,original,stop)
        check(!O.pendingConflicts(c,source,proof.ids+parent)&&!O.pendingConflicts(c,dest,setOf(to))&&
            !NexusMixedStorageCopy.deviceConflicts(c,source,proof.ids+parent)&&
            !NexusMixedStorageCopy.deviceConflicts(c,dest,setOf(to))){"Reconcile the affected copy first"}
        check(source.authority!=dest.authority||to !in proof.ids){"Cannot copy a folder into itself"}
        check(!O.collision(original.pick.name,O.children(c,dest,to).map{it.pick})){"A document with this name already exists"}
        val j=JSONObject().put("id",UUID.randomUUID().toString()).put("kind","STREAM_COPY")
            .put("state","PENDING").put("created",System.currentTimeMillis())
            .put("tree",source.toString()).put("destinationTree",dest.toString())
            .put("from",parent).put("to",to).put("originalId",original.pick.id)
            .put("oldName",original.pick.name).put("newName",original.pick.name)
            .put("sourcePick",pickJson(original.pick)).put("proof",proof.hash)
            .put("sourceIds",org.json.JSONArray(proof.ids.sorted()))
        O.write(c,j)
        return resume(c,j,stop)
    }
    fun resume(c:Context,j:JSONObject,stop:AtomicBoolean):JSONObject{
        check(j.getString("kind")=="STREAM_COPY"&&j.getString("state") in setOf("PENDING","RETURNED","UNCERTAIN"))
        val source=Uri.parse(j.getString("tree"));val dest=Uri.parse(j.getString("destinationTree"))
        val id=j.getString("id");require(UUID.fromString(id).toString()==id)
        val directory=File(c.filesDir,"device-copy/"+id).canonicalFile
        check(directory.isDirectory||directory.mkdirs()||directory.isDirectory)
        RandomAccessFile(File(directory,"copy.lock"),"rw").use{handle->
            handle.channel.lock().use{
                try{
                    checkpoint(c,source,dest,stop)
                    val original=O.exact(c,source,j.getString("from"),pick(j.getJSONObject("sourcePick")))
                    val verified=O.proof(c,source,original,stop)
                    check(verified.hash==j.getString("proof")){"Original changed since the copy was recorded"}
                    val to=j.getString("to")
                    val recorded=recordedIdentities(c,id)
                    val sourceIdsForAdmission=verified.ids+j.getString("from")
                    val outputIdsForAdmission=recorded.second+to
                    check(!O.pendingConflicts(c,source,sourceIdsForAdmission,id)&&
                        !O.pendingConflicts(c,dest,outputIdsForAdmission,id)&&
                        !NexusMixedStorageCopy.deviceConflicts(c,source,sourceIdsForAdmission)&&
                        !NexusMixedStorageCopy.deviceConflicts(c,dest,outputIdsForAdmission)){"Reconcile the other affected copy first"}
                    if(!j.has("sourceIds")){j.put("sourceIds",org.json.JSONArray(verified.ids.sorted()));O.write(c,j)}
                    check(source.authority!=dest.authority||to !in verified.ids){"Cannot copy a folder into itself"}
                    val stack=java.util.ArrayDeque<Pair<NexusDeviceOrganization.Doc,String>>()
                    stack.add(original to to)
                    val sourceIds=HashSet<String>();val destIds=HashSet<String>()
                    val expected=HashMap<String,MutableSet<String>>()
                    var rootId:String?=null
                    while(stack.isNotEmpty()){
                        checkpoint(c,source,dest,stop)
                        val (doc,parent)=stack.removeLast()
                        check(sourceIds.add(doc.pick.id)&&doc.pick.id in verified.ids){"Source hierarchy changed"}
                        check(O.document(c,source,doc.pick.id).pick==doc.pick){"Source document changed"}
                        require(O.validName(doc.pick.name))
                        val record=AtomicFile(File(directory,nodeKey(doc.pick.id)+".json"))
                        val retained=read(record)
                        val row=if(retained==null){
                            check(!O.collision(doc.pick.name,O.children(c,dest,parent).map{it.pick})){"A destination document already exists"}
                            val intent=JSONObject().put("source",pickJson(doc.pick)).put("parent",parent).put("state","CREATE_INTENT")
                            write(record,intent)
                            checkpoint(c,source,dest,stop)
                            check(!O.collision(doc.pick.name,O.children(c,dest,parent).map{it.pick})){"Destination changed before creation"}
                            val created=DocumentsContract.createDocument(c.contentResolver,O.uri(dest,parent),doc.pick.mime,doc.pick.name)
                            check(created!=null&&created.authority==dest.authority){"Provider did not return a confirmed output identity"}
                            intent.put("id",DocumentsContract.getDocumentId(created)).put("state","BOUND")
                            write(record,intent);intent
                        }else{
                            check(pick(retained.getJSONObject("source"))==doc.pick&&retained.getString("parent")==parent){"Copy node binding changed"}
                            check(retained.has("id")){"Unconfirmed create request. Inspect the destination; Nexus will not replay or adopt an unbound document."}
                            retained
                        }
                        val outId=row.getString("id")
                        check(destIds.add(outId)&&distinctTrees(source.authority,dest.authority,verified.ids,setOf(outId))){"Destination aliases the original"}
                        val created=output(c,dest,parent,doc.pick.name,outId,doc.pick.mime)
                        expected.getOrPut(parent){linkedSetOf()}.add(outId)
                        if(rootId==null){
                            rootId=outId;j.put("returnedId",outId).put("state","RETURNED");O.write(c,j)
                        }
                        if(doc.folder){
                            expected.getOrPut(outId){linkedSetOf()}
                            val kids=O.readChildren(c,source,doc.pick.id)
                            check(kids.map{it.pick.name.lowercase(java.util.Locale.ROOT)}.distinct().size==kids.size){"Source folder contains colliding names"}
                            kids.asReversed().forEach{stack.add(it to outId)}
                        }else{
                            var comparedOutput:NexusDeviceOrganization.Pick?=null
                            fun compare():Pair<Long,Boolean>{
                                checkpoint(c,source,dest,stop)
                                val before=output(c,dest,parent,doc.pick.name,outId,doc.pick.mime).pick
                                val result=(c.contentResolver.openInputStream(O.uri(source,doc.pick.id))?:error("Original bytes unavailable")).use{input->
                                    (c.contentResolver.openInputStream(O.uri(dest,outId))?:error("Copy readback unavailable")).use{copy->
                                        prefixEqual(input,copy){checkpoint(c,source,dest,stop)}
                                    }
                                }
                                check(O.document(c,source,doc.pick.id).pick==doc.pick&&output(c,dest,parent,doc.pick.name,outId,doc.pick.mime).pick==before){"Document changed during comparison"}
                                comparedOutput=before
                                return result
                            }
                            val (prefix,complete)=compare()
                            if(!complete){
                                check(row.getString("state")!="VERIFIED"){"Previously verified output changed"}
                                check(created.flags and DocumentsContract.Document.FLAG_SUPPORTS_WRITE!=0){"Provider does not allow writing the new file"}
                                row.put("state","WRITING");write(record,row)
                                checkpoint(c,source,dest,stop)
                                check(output(c,dest,parent,doc.pick.name,outId,doc.pick.mime).pick==comparedOutput){"Copy destination changed before writing"}
                                (c.contentResolver.openInputStream(O.uri(source,doc.pick.id))?:error("Original bytes unavailable")).use{input->
                                    (c.contentResolver.openOutputStream(O.uri(dest,outId),"rwt")?:error("Copy output unavailable")).use{out->
                                        val buffer=ByteArray(256*1024);var count=0L
                                        while(true){
                                            checkpoint(c,source,dest,stop)
                                            val n=input.read(buffer);if(n<0)break
                                            check(n>0){"Source stream made no progress"}
                                            out.write(buffer,0,n);count=Math.addExact(count,n.toLong())
                                        }
                                        check(count>=prefix&&(doc.pick.size<0||count==doc.pick.size)){"Source extent changed"}
                                        out.flush()
                                    }
                                }
                            }
                            val final=compare()
                            check(final.second&&(doc.pick.size<0||final.first==doc.pick.size)){"Complete copy readback failed"}
                            row.put("state","VERIFIED");write(record,row)
                        }
                    }
                    check(sourceIds==verified.ids){"Source hierarchy changed"}
                    // The destination parent may contain unrelated siblings;
                    // only the new copied subtree must match exactly.
                    for((parent,ids) in expected)if(parent!=to)
                        check(O.children(c,dest,parent).map{it.pick.id}.toSet()==ids){"Copied hierarchy contains unexpected documents"}
                    val root=output(c,dest,to,original.pick.name,checkNotNull(rootId),original.pick.mime)
                    val copied=O.proof(c,dest,root,stop)
                    check(copied.hash==verified.hash&&copied.ids==destIds&&
                        distinctTrees(source.authority,dest.authority,verified.ids,copied.ids)){"Complete copied tree did not match the original"}
                    check(O.proof(c,source,O.exact(c,source,j.getString("from"),original.pick),stop)==verified){"Original changed during copying"}
                    checkpoint(c,source,dest,stop)
                    j.put("state","COMPLETED").put("returnedId",root.pick.id);j.remove("error");O.write(c,j)
                    runCatching{NexusLibraryInventoryJob.scheduleContinuation(c)}
                    return j
                }catch(e:Exception){
                    j.put("state","UNCERTAIN").put("error",if(e is InterruptedIOException)"Copy interrupted; exact completed and partial outputs retained" else e.message?:"Copy incomplete")
                    O.write(c,j)
                    throw IllegalStateException("Copy incomplete. Open device organization history to resume the recorded copy; no originals were removed.",e)
                }
            }
        }
    }
}
