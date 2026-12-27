package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.util.AtomicFile
import com.azrael.pixivdumpsync.NduBoundUpload
import com.azrael.pixivdumpsync.NduSettings
import com.azrael.pixivdumpsync.NduTeraboxClient
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgTeraboxClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/** Shared exact-byte cloud blocks of retained learned packages. No complete
 * archive copy, dense materialization, or additional source permissions are
 * needed for publication. Existing verified blocks can be reused between
 * editions or profiles only within the same explicitly selected account.
 * A model is still restored as an exact signed package, never as a blend of
 * apparently similar parameters. */
internal object NexusLearningCloudShards {
    private val p=NexusCorpusProtocol
    private const val schema="nexus.retained-learning-cloud-shards/1"
    private const val pageSchema="nexus.learning-cloud-immutable-page/1"
    private const val planSchema="nexus.learning-cloud-page-plan/1"
    private const val blockBytes=256L shl 20
    private const val wireRoom=8 shl 20
    internal const val threshold=1L shl 30
    private const val folder="/Asterion Learning"

    private data class Block(val offset:Long,val bytes:Long,val sha:String,val md5:String){
        fun row()=JSONObject().put("offset",offset).put("bytes",bytes).put("sha256",sha).put("md5",md5)
        val name get()="nexus-$sha-page.bin"
        val path get()="$folder/$name"
    }
    /** A finite view of exact original bytes; upload scratch is the
     * provider's normal small transfer part, not another model file. */
    private fun range(file:File,offset:Long,bytes:Long):InputStream{
        require(offset>=0&&bytes>0&&offset<=file.length()-bytes)
        val source=FileInputStream(file)
        try{source.channel.position(offset)}catch(e:Exception){source.close();throw e}
        return object:InputStream(){
            var left=bytes
            override fun read():Int{
                if(left==0L)return -1
                return source.read().also{if(it>=0)left--}
            }
            override fun read(b:ByteArray,off:Int,len:Int):Int{
                if(len==0)return 0
                if(left==0L)return -1
                return source.read(b,off,minOf(len.toLong(),left).toInt()).also{if(it>0)left-=it}
            }
            override fun close()=source.close()
        }
    }
    private fun blocks(row:JSONObject,pin:NexusPrivateReviewSource.Binding):List<Block>{
        require(row.getString("sha256")==pin.sha&&row.getLong("bytes")==pin.bytes&&row.getLong("blockBytes")==blockBytes)
        val array=row.getJSONArray("blocks");var offset=0L
        val result=(0 until array.length()).map{i->
            val v=array.getJSONObject(i);val bytes=v.getLong("bytes")
            require(v.getLong("offset")==offset&&bytes==minOf(blockBytes,pin.bytes-offset)&&bytes>0)
            val sha=v.getString("sha256");val md5=v.getString("md5")
            require(p.sha.matches(sha)&&md5.matches(Regex("[0-9a-f]{32}")))
            Block(offset,bytes,sha,md5).also{offset=Math.addExact(offset,bytes)}
        }
        require(offset==pin.bytes&&result.isNotEmpty());return result
    }
    private fun scan(file:File,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal):List<Block>{
        val result=ArrayList<Block>();val whole=MessageDigest.getInstance("SHA-256")
        val buffer=ByteArray(128*1024);var offset=0L
        file.inputStream().buffered().use{input->
            while(offset<pin.bytes){
                val size=minOf(blockBytes,pin.bytes-offset);var left=size
                val sha=MessageDigest.getInstance("SHA-256");val md5=MessageDigest.getInstance("MD5")
                while(left>0){
                    signal.throwIfCanceled()
                    val n=input.read(buffer,0,minOf(left,buffer.size.toLong()).toInt())
                    require(n>0){"Retained model changed during shared block preparation"}
                    sha.update(buffer,0,n);md5.update(buffer,0,n);whole.update(buffer,0,n);left-=n
                }
                result.add(Block(offset,size,p.hex(sha.digest()),p.hex(md5.digest())))
                offset+=size
            }
            require(input.read()==-1&&p.hex(whole.digest())==pin.sha){"Retained model no longer matches its accepted package"}
        }
        return result
    }
    private fun plan(file:AtomicFile,local:File,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal):List<Block>{
        NexusPhoneReview.load(file,wireRoom.toLong()+512L,true)?.let{
            require(it.getString("schema")==planSchema);return blocks(it,pin)
        }
        val roster=scan(local,pin,signal)
        val row=JSONObject().put("schema",planSchema).put("sha256",pin.sha).put("bytes",pin.bytes)
            .put("blockBytes",blockBytes).put("blocks",JSONArray(roster.map(Block::row)))
        NexusPhoneReview.save(file,row,wireRoom)
        return roster
    }
    private fun pageFile(root:File,scope:String,block:Block):AtomicFile{
        require(p.uuid.matches(scope))
        return AtomicFile(File(root,"page-$scope-${block.sha}.json").also{require(it.canonicalFile==it)})
    }
    private fun revision(row:JSONObject,scope:String,folderId:Long,block:Block):FgCloudRevision.Selection{
        require(row.getString("schema")==pageSchema&&row.getString("browser")==scope&&
            row.getLong("folderId")==folderId&&row.getString("sha256")==block.sha&&
            row.getString("md5")==block.md5&&row.getLong("bytes")==block.bytes&&
            row.getString("path")==block.path&&row.getLong("verifiedAt")>0)
        return FgCloudRevision.Selection(block.path,row.getLong("objectId"),block.bytes,row.getLong("modified"),block.md5)
    }
    private fun details(client:FgTeraboxClient,block:Block):FgCloudRevision.Selection{
        val d=client.selectedFileDetails(block.path)
        val revision=FgCloudRevision.Selection(block.path,FgCloudRevision.number(d,"fs_id",-1L),block.bytes,
            FgCloudRevision.fromProviderSeconds(FgCloudRevision.number(d,"server_mtime",-1L)),block.md5)
        revision.requireDetails(d);return revision
    }
    private fun copy(client:FgTeraboxClient,revision:FgCloudRevision.Selection,block:Block,signal:CancellationSignal,
                     out:OutputStream?=null,whole:MessageDigest?=null){
        val sha=MessageDigest.getInstance("SHA-256");val md5=MessageDigest.getInstance("MD5");val buffer=ByteArray(128*1024)
        var left=block.bytes
        client.openRangeStream(block.path,0,block.bytes,revision).use{input->
            while(left>0){
                signal.throwIfCanceled()
                val n=input.read(buffer,0,minOf(left,buffer.size.toLong()).toInt());require(n>0)
                sha.update(buffer,0,n);md5.update(buffer,0,n);whole?.update(buffer,0,n);out?.write(buffer,0,n);left-=n
            }
            require(input.read()==-1)
        }
        require(p.hex(sha.digest())==block.sha&&p.hex(md5.digest())==block.md5){"Shared cloud block failed exact original readback"}
        revision.requireDetails(client.selectedFileDetails(block.path))
    }

    fun matches(row:JSONObject,pin:NexusPrivateReviewSource.Binding):Boolean=
        row.optString("schema")==schema&&row.optString("profile")==pin.profile&&
            row.optString("namespace")==pin.namespace&&row.optString("revision")==pin.revision&&
            row.optString("sha256")==pin.sha&&row.optLong("bytes")==pin.bytes&&
            row.optLong("verifiedAt")>0&&p.uuid.matches(row.optString("browser"))&&row.optLong("folderId")>0&&
            row.optString("verification")=="ordered-shared-exact-blocks"
    fun footprintReferences(root:File,row:JSONObject,pin:NexusPrivateReviewSource.Binding):List<NexusLearningCloudFootprint.Reference>{
        require(matches(row,pin))
        val scope=row.getString("browser");val folderId=row.getLong("folderId")
        return blocks(row,pin).distinctBy{it.sha}.map{block->
            val exact=runCatching{NexusPhoneReview.load(pageFile(root,scope,block),32L shl 10)?.let{
                revision(it,scope,folderId,block)
            }}.getOrNull()
            NexusLearningCloudFootprint.Reference(block.path,block.bytes,exact?.let{NexusLearningCloudFootprint.Pin(it.objectId,it.modified)})
        }
    }

    fun verifyManifest(root:File,row:JSONObject,pin:NexusPrivateReviewSource.Binding,client:FgTeraboxClient,
                       active:()->Unit){
        require(matches(row,pin));val scope=row.getString("browser");val folderId=row.getLong("folderId")
        // Do not reread bytes previously verified and pinned to the same
        // provider revision. Each retained receipt is independently signed.
        for(block in blocks(row,pin).distinctBy{it.sha}){
            active();val proof=NexusPhoneReview.load(pageFile(root,scope,block),32L shl 10)?:error("Cloud page receipt unavailable")
            revision(proof,scope,folderId,block).requireDetails(client.selectedFileDetails(block.path))
        }
    }

    fun backup(c:Context,root:File,receipt:AtomicFile,pin:NexusPrivateReviewSource.Binding,local:File,
               client:FgTeraboxClient,account:NduSettings.UploadAccount,folderId:Long,signal:CancellationSignal,
               stop:AtomicBoolean,active:()->Unit){
        val scope=account.browserScope
        val planFile=AtomicFile(File(receipt.baseFile.path+".blocks").also{require(it.canonicalFile==it)})
        val roster=plan(planFile,local,pin,signal)
        var uploader:NduTeraboxClient?=null
        for(block in roster.distinctBy{it.sha}){
            active()
            val saved=pageFile(root,scope,block)
            val prior=NexusPhoneReview.load(saved,32L shl 10)
            if(prior!=null){
                revision(prior,scope,folderId,block).requireDetails(client.selectedFileDetails(block.path))
                continue
            }
            // The exact full package scan bound each block to the accepted
            // SHA. The provider plan is independently checked again using
            // only this bounded view, not the preceding model prefix.
            val partPlan=range(local,block.offset,block.bytes).use{
                NduBoundUpload.scan(it,block.bytes,NduTeraboxClient.chunkSizeFor(block.bytes),
                    {signal.throwIfCanceled();stop.get()},block.sha)
            }
            require(partPlan.md5==block.md5)
            active()
            val target=uploader?:NduTeraboxClient(account.token,account.host).also{it.connect();uploader=it}
            val accepted=target.uploadPinned(c,Uri.EMPTY,block.name,folder,account.scope,partPlan,
                {signal.throwIfCanceled();stop.get()},{_,_->},destinationCheck=active,
                openPrivate={signal.throwIfCanceled();range(local,block.offset,block.bytes)})
            val exact=details(client,block)
            require(accepted.path==block.path&&accepted.size==block.bytes&&accepted.fsId==exact.objectId&&accepted.hashVerified)
            copy(client,exact,block,signal);active()
            NexusPhoneReview.save(saved,JSONObject().put("schema",pageSchema).put("browser",scope)
                .put("folderId",folderId).put("path",block.path).put("bytes",block.bytes)
                .put("sha256",block.sha).put("md5",block.md5).put("objectId",exact.objectId)
                .put("modified",exact.modified).put("verifiedAt",System.currentTimeMillis()),16 shl 10)
        }
        active()
        val manifest=JSONObject().put("schema",schema).put("profile",pin.profile).put("namespace",pin.namespace)
            .put("revision",pin.revision).put("sha256",pin.sha).put("bytes",pin.bytes)
            .put("blockBytes",blockBytes).put("blocks",JSONArray(roster.map(Block::row)))
            .put("browser",scope).put("upload",account.scope).put("folderId",folderId)
            .put("verification","ordered-shared-exact-blocks").put("verifiedAt",System.currentTimeMillis())
        NexusPhoneReview.save(receipt,manifest,wireRoom)
        planFile.delete()
    }
    /** Read the exact shared blocks in accepted logical order. A missing or
     * changed block cannot silently substitute a lower-quality edition. */
    fun restore(root:File,row:JSONObject,pin:NexusPrivateReviewSource.Binding,client:FgTeraboxClient,
                signal:CancellationSignal,out:OutputStream,spendable:(Long)->Unit){
        require(matches(row,pin));val scope=row.getString("browser");val folderId=row.getLong("folderId")
        val whole=MessageDigest.getInstance("SHA-256")
        for(block in blocks(row,pin)){
            signal.throwIfCanceled();spendable(pin.bytes-block.offset);client.requireScope(scope)
            require(client.directoryIdentity(scope,folder)==folderId)
            val page=pageFile(root,scope,block)
            val saved=NexusPhoneReview.load(page,32L shl 10)
            val exact=if(saved!=null)revision(saved,scope,folderId,block)else details(client,block)
            exact.requireDetails(client.selectedFileDetails(block.path))
            copy(client,exact,block,signal,out,whole)
            // A recovered, operator-signed ordered manifest establishes
            // the exact expected block digest. When a local page receipt
            // was lost, actual full byte verification can reconstruct it.
            if(saved==null){
                client.requireScope(scope);require(client.directoryIdentity(scope,folder)==folderId)
                NexusPhoneReview.save(page,JSONObject().put("schema",pageSchema).put("browser",scope)
                    .put("folderId",folderId).put("path",block.path).put("bytes",block.bytes)
                    .put("sha256",block.sha).put("md5",block.md5).put("objectId",exact.objectId)
                    .put("modified",exact.modified).put("verifiedAt",System.currentTimeMillis()),16 shl 10)
            }
        }
        require(p.hex(whole.digest())==pin.sha){"Shared blocks did not reconstruct the accepted model"}
    }
}
