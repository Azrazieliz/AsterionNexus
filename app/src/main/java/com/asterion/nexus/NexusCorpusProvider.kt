package com.asterion.nexus

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.openlocal.office.core.FgTeraboxClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.FileNotFoundException
import java.security.MessageDigest
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicInteger

/** Owner-configured, signer-bound native partner authority. The existing
 * .library selected-original v1 provider remains untouched. */
class NexusCorpusProvider:ContentProvider(){
    private val P=NexusCorpusProtocol
    private fun app()=requireNotNull(context).applicationContext
    override fun onCreate()=context!=null
    private fun caller(uid:Int):NexusPartnerBridge.Partner=try{NexusPartnerBridge.corpusCaller(app(),uid)}
        catch(_:Exception){throw NexusCorpusProtocol.Denied("PERMISSION","Caller certificate is not locally approved")}
    private fun base(op:String,id:String)=JSONObject().put("contract",P.CONTRACT).put("operation",op).put("requestId",id)
    override fun call(method:String,arg:String?,extras:Bundle?):Bundle{
        val operation=if(method.startsWith(P.PREFIX))method.removePrefix(P.PREFIX) else ""
        var requestId=""
        var budget=P.MAX_REPLY
        val result=try{
            P.require(operation.isNotEmpty()&&arg==null&&extras!=null&&extras.getInt("protocol_version")==1,
                "UNSUPPORTED","Expected versioned native corpus request")
            val raw=extras!!.getString("request_json")?:throw NexusCorpusProtocol.Denied("SCHEMA","Missing request JSON")
            val requested=extras.getInt("maximum_reply_bytes",0)
            P.require(requested in 4096..P.MAX_REPLY&&P.utf8(raw).size<=minOf(requested,256*1024),"RESOURCE","Metadata message extent exceeded")
            budget=minOf(requested,256*1024)
            val body=JSONObject(raw)
            requestId=P.text(body,"requestId",64)
            P.require(P.uuid.matches(requestId)&&body.optString("contract")==P.CONTRACT,"SCHEMA","Invalid contract or request identifier")
            val p=caller(Binder.getCallingUid())
            val identity=Binder.clearCallingIdentity()
            try{
                val payload=dispatch(operation,p,body,budget)
                val response=base(operation,requestId).put("ok",true)
                payload.keys().forEach{response.put(it,payload.get(it))}
                P.require(P.utf8(response.toString()).size<=budget,"RESOURCE","Metadata reply exceeds admitted budget")
                response
            }finally{Binder.restoreCallingIdentity(identity)}
        }catch(e:Exception){
            base(operation,requestId).put("ok",false)
                .put("code",if(e is NexusCorpusProtocol.Denied)e.code else if(e is SecurityException)"PERMISSION" else if(e is org.json.JSONException)"SCHEMA" else "UNAVAILABLE")
                .put("reason",if(e is NexusCorpusProtocol.Denied)e.safeReason else "Nexus corpus operation could not be completed")
        }
        return Bundle().apply{putString("result_json",result.toString())}
    }
    private fun dispatch(op:String,p:NexusPartnerBridge.Partner,b:JSONObject,budget:Int):JSONObject{
        val c=app()
        fun fields(vararg names:String)=P.keys(b,setOf("contract","requestId")+names)
        fun lease()=NexusCorpusSnapshots.lease(c,p,b.getJSONObject("snapshot"))
        return when(op){
            "capabilities"->{
                fields()
                // The currently supported canonical effects are real but limited.
                // Full contract admission remains disabled until all canonical effects and semantics are implemented.
                JSONObject().put("operations",JSONArray(listOf("capabilities","collections","begin","page","taxonomy",
                    "original","renew","release","preparations","cancelPreparation","canonical","mutationStatus","inventoryBegin","inventoryStatus","inventoryPage","inventoryVerify","inventoryCancel","inventoryResume","changes")))
                    .put("canonicalOperations",JSONArray(listOf("add-tag","add-entity (existing tag family only)","update-entity (tag rename/add aliases only)")))
                    .put("canonicalMode","single-authority").put("canonicalAuthority",P.AUTHORITY)
                    .put("authorityEpoch",NexusCorpusConsent.epoch(c))
                    .put("immutableSnapshots",true).put("idempotentCanonicalTransactions",false)
                    .put("coverage","registered-verified-originals")
                    .put("maximumPageRows",P.MAX_PAGE).put("maximumReplyBytes",256*1024)
                    .put("endpoint","content://"+c.packageName+".corpus")
            }
            "collections"->{
                fields()
                JSONObject().put("collections",JSONArray(NexusCorpusConsent.scopes(c,p).map{it.publicJson()}))
            }
            "begin"->{fields("query","purposes");NexusCorpusSnapshots.begin(c,p,b)}
            "page","taxonomy"->{
                fields("snapshot","cursor","limit")
                NexusCorpusSnapshots.page(c,lease(),b,op,budget-512)
            }
            "changes"->{fields("snapshot","cursor","limit");NexusCorpusSnapshots.changes(c,lease(),b,budget-512)}
            "inventoryBegin"->{fields("collectionId","purpose","inventoryKey");NexusCorpusInventory.begin(c,p,b)}
            "inventoryStatus"->{fields("inventoryId");NexusCorpusInventory.status(c,p,P.text(b,"inventoryId",64))}
            "inventoryPage"->{fields("inventoryId","cursor","limit");NexusCorpusInventory.page(c,p,b,budget-512)}
            "inventoryVerify"->{fields("inventoryId","assetId","sourceRevision","retry");NexusCorpusInventory.verify(c,p,b)}
            "inventoryCancel"->{fields("inventoryId");NexusCorpusInventory.cancel(c,p,P.text(b,"inventoryId",64))}
            "inventoryResume"->{fields("inventoryId");NexusCorpusInventory.resume(c,p,P.text(b,"inventoryId",64))}
            "canonical"->{fields("mutation");NexusCorpusWriteback.mutate(c,p,b.getJSONObject("mutation"))}
            "mutationStatus"->{fields("idempotencyKey","canonicalAuthority","authorityEpoch","mutationDigest");NexusCorpusWriteback.status(c,p,b)}
            "renew"->{fields("snapshot");NexusCorpusSnapshots.renew(c,p,b.getJSONObject("snapshot"))}
            "release"->{fields("snapshot");NexusCorpusSnapshots.release(c,p,b.getJSONObject("snapshot"))}
            "preparations"->{fields();NexusCorpusSnapshots.preparation(c,p)}
            "cancelPreparation"->{fields("snapshotId");NexusCorpusSnapshots.cancelPreparation(c,p,P.text(b,"snapshotId",64))}
            "original"->{
                fields("snapshot","assetId","assetRevision","originalSha256","purpose")
                val l=lease();val source=NexusCorpusSnapshots.sourceById(c,l,P.text(b,"assetId",256))
                val asset=source.asset
                P.require(asset.getString("assetRevision")==P.text(b,"assetRevision",128)&&
                    asset.getString("originalSha256")==P.text(b,"originalSha256",64),
                    "STALE","Original differs from pinned revision")
                val purpose=P.text(b,"purpose",80)
                P.require(purpose in P.purposes(l.pin.getJSONArray("purposes"))&&purpose in l.scope.purposes,
                    "PERMISSION","Purpose is outside approved snapshot")
                val expires=l.pin.getLong("expiresAtEpochMs")
                val token=token(l,source.ordinal,purpose,expires)
                val uri=Uri.Builder().scheme("content").authority(c.packageName+".corpus")
                    .appendPath("original").appendPath(l.pin.getString("id")).appendPath(source.ordinal.toString())
                    .appendPath(purpose).appendPath(expires.toString()).appendPath(token).build()
                val original=JSONObject()
                for(key in listOf("assetId","assetRevision","metadataRevision","originalSha256","originalBytes","mime"))
                    original.put(key,asset.get(key))
                original.put("uri",uri.toString()).put("purpose",purpose).put("expiresAtEpochMs",expires)
                JSONObject().put("original",original)
            }
            else->throw NexusCorpusProtocol.Denied("UNSUPPORTED","Operation not implemented by Nexus")
        }
    }
    private fun token(l:NexusCorpusSnapshots.Lease,ordinal:Long,purpose:String,expires:Long)=P.signature(l.state.getString("cursorSecret"),
        l.pin.getString("id")+":"+l.pin.getString("revision")+":"+ordinal+":"+purpose+":"+expires)
    private data class OpenGrant(val lease:NexusCorpusSnapshots.Lease,val source:NexusCorpusSnapshots.Source,
                                 val expires:Long,val purpose:String,val uid:Int)
    private fun resolve(uri:Uri,uid:Int):OpenGrant{
        val c=app();val path=uri.pathSegments
        P.require(uri.scheme=="content"&&uri.authority==c.packageName+".corpus"&&uri.query==null&&uri.fragment==null&&
            path.size==6&&path[0]=="original"&&P.uuid.matches(path[1]),"PERMISSION","Invalid original grant URI")
        val p=caller(uid);val l=NexusCorpusSnapshots.currentLease(c,p,path[1])
        val ordinal=path[2].toLongOrNull()?:throw NexusCorpusProtocol.Denied("SCHEMA","Invalid original ordinal")
        val expires=path[4].toLongOrNull()?:throw NexusCorpusProtocol.Denied("SCHEMA","Invalid original expiry")
        P.require(ordinal>=0&&expires>System.currentTimeMillis()&&expires<=l.pin.getLong("expiresAtEpochMs")&&
            path[3] in P.purposes(l.pin.getJSONArray("purposes"))&&path[3] in l.scope.purposes&&
            P.equalSecret(path[5],token(l,ordinal,path[3],expires)),"PERMISSION","Original grant expired or altered")
        return OpenGrant(l,NexusCorpusSnapshots.sourceAt(c,l,ordinal),expires,path[3],uid)
    }
    private fun live(g:OpenGrant):NexusCorpusSnapshots.Lease{
        val current=caller(g.uid)
        return NexusCorpusSnapshots.live(app(),current,g.lease.pin.getString("id"),g.lease.pin.getString("grant"),g.expires)
    }
    private fun checkLocal(g:OpenGrant):NexusRegistry.Item{
        val c=app();val registry=NexusRegistry(c)
        val sha=g.source.asset.getString("originalSha256")
        val item=registry.findLocation(g.source.locationId,sha)
        P.require(item!=null&&item.sourceKind!="cloud-verified"&&item.length==g.source.asset.getLong("originalBytes")&&
            item.mime==g.source.asset.getString("mime"),"STALE","Registered local original changed")
        val scope=live(g).scope
        registry.corpusReadHelper().use{helper->
            val allowed=helper.readableDatabase.rawQuery("SELECT 1 FROM collection_members WHERE collection_id=? AND sha256=? "+
                "AND NOT EXISTS(SELECT 1 FROM publication_staging WHERE sha256=?)",arrayOf(scope.root,sha,sha)).use{it.moveToFirst()}
            P.require(allowed,"REVOKED","Original no longer belongs to the authorized collection")
        }
        return item!!
    }
    private fun checkCloud(g:OpenGrant):FgTeraboxClient{
        val c=app();val source=g.source;val scope=live(g).scope
        P.require(scope.kind=="terabox"&&scope.account==source.account&&P.inside(scope.root,source.path),
            "PERMISSION","Remote original is outside approved provider root")
        val registry=NexusRegistry(c)
        val current=registry.remote(source.account,source.fsId)
        val sha=source.asset.getString("originalSha256")
        P.require(current!=null&&current.path==source.path&&current.length==source.asset.getLong("originalBytes")&&
            current.md5==source.md5&&current.sha256==sha,"STALE","Registered provider revision changed")
        val live=NexusCloudOperations.inspect(c,source.account,source.path)
        P.require(live.fsId==source.fsId&&live.bytes==source.asset.getLong("originalBytes")&&live.md5==source.md5,
            "STALE","Live TeraBox original changed")
        return FgTeraboxClient.forScope(c,source.account).also{it.requireScope(source.account)}
    }
    override fun openFile(uri:Uri,mode:String):ParcelFileDescriptor=openFile(uri,mode,null)
    override fun openFile(uri:Uri,mode:String,signal:CancellationSignal?):ParcelFileDescriptor{
        val uid=Binder.getCallingUid()
        var local:ParcelFileDescriptor?=null
        val released=java.util.concurrent.atomic.AtomicBoolean(false)
        var permit=false
        fun returnPermit(){if(released.compareAndSet(false,true))readSlots.release()}
        val identity=Binder.clearCallingIdentity()
        try{
            P.require(mode=="r","PERMISSION","Original descriptor is read-only")
            val grant=resolve(uri,uid)
            P.require(readSlots.tryAcquire(),"RESOURCE","Concurrent original read limit reached")
            permit=true
            signal?.throwIfCanceled()
            val extent=grant.source.asset.getLong("originalBytes")
            val cloud=grant.source.kind=="terabox"
            if(cloud)checkCloud(grant) else{
                val item=checkLocal(grant)
                val opened=ParcelFileDescriptor.open(NexusRegistry(app()).original(item),ParcelFileDescriptor.MODE_READ_ONLY)
                local=opened
                // Hash the *opened inode*, not a pathname that could be
                // replaced between verification and descriptor admission.
                val md=MessageDigest.getInstance("SHA-256")
                val block=ByteArray(256*1024);var offset=0L
                while(offset<extent){
                    signal?.throwIfCanceled();live(grant)
                    val count=Os.pread(opened.fileDescriptor,block,0,minOf(block.size.toLong(),extent-offset).toInt(),offset)
                    P.require(count>0,"INTEGRITY","Local original ended early")
                    md.update(block,0,count);offset+=count
                }
                P.require(Os.pread(opened.fileDescriptor,block,0,1,extent)==0&&
                    P.hex(md.digest())==grant.source.asset.getString("originalSha256"),"INTEGRITY","Local original digest differs")
            }
            val retained=local
            val storage=app().getSystemService(StorageManager::class.java)
            val callback=object:ProxyFileDescriptorCallback(){
                private var cachedOffset=-1L
                private var cached:ByteArray?=null
                override fun onGetSize():Long{
                    return try{live(grant);extent}catch(_:Exception){throw ErrnoException("Corpus lease",OsConstants.EACCES)}
                }
                @Synchronized override fun onRead(offset:Long,size:Int,data:ByteArray):Int{
                    try{
                        signal?.throwIfCanceled();live(grant)
                        P.require(offset>=0&&size>=0&&size<=data.size,"SCHEMA","Invalid read range")
                        if(size==0||offset>=extent)return 0
                        val n=minOf(size.toLong(),extent-offset).toInt()
                        if(!cloud){
                            checkLocal(grant)
                            val count=Os.pread(retained!!.fileDescriptor,data,0,n,offset)
                            P.require(count==n,"INTEGRITY","Local original range incomplete")
                            live(grant);return count
                        }
                        var done=0
                        while(done<n){
                            val position=offset+done
                            if(cached==null||position<cachedOffset||position>=cachedOffset+cached!!.size){
                                val client=checkCloud(grant)
                                val fetch=minOf(2L*1024*1024,extent-position).toInt()
                                val bytes=client.readRange(grant.source.path,position,fetch,extent)
                                P.require(bytes.size==fetch,"INTEGRITY","Cloud original range incomplete")
                                checkCloud(grant);cachedOffset=position;cached=bytes
                            }
                            val block=cached!!
                            val start=(position-cachedOffset).toInt()
                            val count=minOf(n-done,block.size-start)
                            System.arraycopy(block,start,data,done,count);done+=count
                        }
                        live(grant);return done
                    }catch(_:Exception){throw ErrnoException("Nexus original unavailable or revoked",OsConstants.EIO)}
                }
                @Synchronized override fun onRelease(){
                    cached=null
                    try{retained?.close()}finally{returnPermit()}
                }
            }
            val opened=storage.openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY,callback,handler())
            local=null;permit=false;return opened
        }catch(e:Exception){
            runCatching{local?.close()}
            if(permit)returnPermit()
            throw FileNotFoundException(if(e is NexusCorpusProtocol.Denied)e.code+": "+e.safeReason else "Original unavailable")
        }finally{Binder.restoreCallingIdentity(identity)}
    }
    private fun resolveAsCaller(uri:Uri):OpenGrant{
        val uid=Binder.getCallingUid();val identity=Binder.clearCallingIdentity()
        try{return resolve(uri,uid)}finally{Binder.restoreCallingIdentity(identity)}
    }
    override fun getType(uri:Uri):String=resolveAsCaller(uri).source.asset.getString("mime")
    override fun query(uri:Uri,projection:Array<out String>?,selection:String?,selectionArgs:Array<out String>?,sortOrder:String?):Cursor{
        P.require(selection==null&&selectionArgs==null&&sortOrder==null,"SCHEMA","Only exact original metadata can be queried")
        val asset=resolveAsCaller(uri).source.asset
        val columns=projection?.toList()?.toTypedArray()?:arrayOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE,"mime_type")
        P.require(columns.size in 1..3&&columns.all{it in setOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE,"mime_type")},
            "SCHEMA","Unsupported original projection")
        val cursor=MatrixCursor(columns,1)
        cursor.addRow(columns.map{when(it){
            OpenableColumns.DISPLAY_NAME->asset.getJSONObject("metadata").getString("displayName")
            OpenableColumns.SIZE->asset.getLong("originalBytes")
            else->asset.getString("mime")
        }}.toTypedArray())
        return cursor
    }
    override fun insert(uri:Uri,values:ContentValues?):Uri?=throw UnsupportedOperationException("Read-only corpus descriptors")
    override fun update(uri:Uri,values:ContentValues?,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException("Read-only corpus descriptors")
    override fun delete(uri:Uri,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException("Read-only corpus descriptors")
    companion object{
        private val readSlots=Semaphore(3,true)
        private val next=AtomicInteger()
        private val handlers by lazy{
            Array(3){index->HandlerThread("NexusCorpusRead"+index).let{it.start();Handler(it.looper)}}
        }
        private fun handler()=handlers[Math.floorMod(next.getAndIncrement(),handlers.size)]
    }
}
