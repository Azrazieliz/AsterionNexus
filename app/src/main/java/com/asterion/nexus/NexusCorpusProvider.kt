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
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgTeraboxClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.FileNotFoundException
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicInteger

/** Owner-configured, signer-bound native partner authority. The existing
 * .library selected-original v1 provider remains untouched. */
class NexusCorpusProvider:ContentProvider(){
    private val P=NexusCorpusProtocol
    private fun app()=requireNotNull(context).applicationContext
    private fun readExact(fd:ParcelFileDescriptor,data:ByteArray,count:Int,offset:Long,check:()->Unit):Int{
        return NexusOriginalRange.readFully(offset,count,data.size,check){start,length,position->
            var result:Int
            while(true){
                check()
                try{result=Os.pread(fd.fileDescriptor,data,start,length,position);break}
                catch(e:ErrnoException){if(e.errno!=OsConstants.EINTR)throw e}
            }
            result
        }
    }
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
                val payload=NexusCorpusOperations.dispatch(app(),operation,p,body,budget)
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
    private data class OpenGrant(val lease:NexusCorpusSnapshots.Lease,val source:NexusCorpusSnapshots.Source,
                                 val expires:Long,val purpose:String,val uid:Int,var evidenceGeneration:Long,
                                 val observed:NexusObservedCloudRead.Witness?)
    private fun resolve(uri:Uri,uid:Int):OpenGrant{
        val c=app();val path=uri.pathSegments
        P.require(uri.scheme=="content"&&uri.authority==c.packageName+".corpus"&&uri.query==null&&uri.fragment==null&&
            path.size in setOf(6,8)&&path[0]=="original"&&P.uuid.matches(path[1]),"PERMISSION","Invalid original grant URI")
        val p=caller(uid);val l=NexusCorpusSnapshots.currentLease(c,p,path[1])
        val ordinal=path[2].toLongOrNull()?:throw NexusCorpusProtocol.Denied("SCHEMA","Invalid original ordinal")
        val expires=path[4].toLongOrNull()?:throw NexusCorpusProtocol.Denied("SCHEMA","Invalid original expiry")
        val observed=if(path.size==8){
            P.require(p.pkg==c.packageName&&path[3]=="library_read","PERMISSION","Embedded observed Library read required")
            NexusObservedCloudRead.Witness(path[5],path[6])
        }else null
        P.require(ordinal>=0&&expires>System.currentTimeMillis()&&expires<=l.pin.getLong("expiresAtEpochMs")&&
            path[3] in P.purposes(l.pin.getJSONArray("purposes"))&&l.scope.allowsPurpose(path[3])&&
            P.equalSecret(path.last(),NexusCorpusOperations.token(l,ordinal,path[3],expires,observed)),"PERMISSION","Original grant expired or altered")
        val source=NexusCorpusSnapshots.sourceAt(c,l,ordinal)
        if(observed!=null)P.require(source.kind=="terabox","PERMISSION","Expected the verified TeraBox original")
        val generation=NexusCorpusEvidence.generation()
        NexusCorpusEvidence.checkPinned(c,source.asset)
        return OpenGrant(l,source,expires,path[3],uid,generation,observed)
    }
    private fun live(g:OpenGrant):NexusCorpusSnapshots.Lease{
        val current=caller(g.uid)
        val generation=NexusCorpusEvidence.generation()
        if(g.evidenceGeneration!=generation){
            NexusCorpusEvidence.checkPinned(app(),g.source.asset)
            g.evidenceGeneration=generation
        }
        return NexusCorpusSnapshots.live(app(),current,g.lease.pin.getString("id"),g.lease.pin.getString("grant"),g.expires)
    }
    private fun checkLocal(g:OpenGrant):NexusRegistry.Item{
        val c=app();val registry=NexusRegistry(c)
        val sha=g.source.asset.getString("originalSha256")
        val item=registry.corpusFindLocation(g.source.locationId,sha)
        P.require(item!=null&&item.sourceKind!="cloud-verified"&&item.length==g.source.asset.getLong("originalBytes")&&
            item.mime==g.source.asset.getString("mime")&&item.sourceKind==g.source.asset.getJSONObject("metadata").getString("sourceKind")&&
            NexusRegisteredSource.revision(item.locationId,item.sha256,item.length)==g.source.asset.getString("assetRevision"),
            "STALE","Registered local original changed")
        val scope=live(g).scope
        registry.corpusReadDatabase().use{helper->
            val allowed=if(scope.kind=="registry-all")helper.rawQuery(
                "SELECT 1 FROM locations WHERE id=? AND sha256=? AND source_kind<>'cloud-verified' AND NOT EXISTS(SELECT 1 FROM publication_staging WHERE sha256=?)",
                arrayOf(g.source.locationId.toString(),sha,sha)).use{it.moveToFirst()}
            else helper.rawQuery("SELECT 1 FROM collection_members m JOIN locations l ON l.sha256=m.sha256 "+
                "WHERE m.collection_id=? AND m.sha256=? AND l.id=? AND l.source_kind<>'cloud-verified' "+
                (if(NexusCollectionRevision.hasSelectedLocation(helper))"AND (m.selected_location IS NULL OR m.selected_location=l.id) " else "")+
                "AND NOT EXISTS(SELECT 1 FROM publication_staging WHERE sha256=?)",
                arrayOf(scope.root,sha,g.source.locationId.toString(),sha)).use{it.moveToFirst()}
            P.require(allowed,"REVOKED","Original no longer belongs to the authorized collection")
        }
        return item!!
    }
    private fun checkDevice(g:OpenGrant){
        val c=app();val s=g.source;val scope=live(g).scope
        P.require(scope.kind=="device-tree"&&scope.root==s.account,"PERMISSION","Device original is outside approved source")
        val modified=s.asset.getJSONObject("metadata").getLong("sourceModifiedEpochMs")
        val exact=NexusRegistry(c).corpusReadDatabase().use{h->
            h.rawQuery("SELECT 1 FROM device_content_proofs WHERE tree_uri=? AND document_id=? AND sha256=? AND bytes=? AND modified=?",
                arrayOf(s.account,s.path,s.asset.getString("originalSha256"),s.asset.getLong("originalBytes").toString(),modified.toString())).use{it.moveToFirst()}
        }
        P.require(exact,"STALE","Device verification receipt changed")
        val actual=NexusCorpusDevice.stat(c,s.account,s.path)
        P.require(actual.bytes==s.asset.getLong("originalBytes")&&actual.modified==modified&&actual.mime==s.asset.getString("mime"),
            "STALE","Device original revision changed")
    }
    private fun checkCloudBinding(g:OpenGrant,signal:CancellationSignal?):FgTeraboxClient{
        signal?.throwIfCanceled()
        val c=app();val source=g.source;val lease=live(g);val scope=lease.scope
        g.observed?.let{NexusCorpusInventory.requireExactCloudRead(c,lease,source,it)}
        P.require(scope.kind=="terabox"&&scope.account==source.account&&P.inside(scope.root,source.path),
            "PERMISSION","Remote original is outside approved provider root")
        val actualProof=NexusObservedLibrary.retainedCloudProof(c,source.account,source.fsId,source.path,
            source.asset.getLong("originalBytes"),source.md5)
        P.require(actualProof==source.asset.getString("originalSha256"),"STALE","Registered provider proof changed")
        return FgTeraboxClient.forScope(c,source.account).also{it.requireScope(source.account)}
    }
    private fun checkCloudRevision(g:OpenGrant,client:FgTeraboxClient,signal:CancellationSignal?,
                                   pinned:FgCloudRevision.Selection?=null):FgCloudRevision.Selection?{
        val source=g.source
        signal?.throwIfCanceled()
        val observed=g.observed?.let{NexusCorpusInventory.requireExactCloudRead(app(),live(g),source,it)}
        P.require(pinned==null||observed==null||observed.suffix()==pinned.suffix(),
            "STALE","The admitted cloud original clock changed")
        val details=NexusCloudOperations.exactFileDetails(client,source.account,source.path)
        val selected=NexusCloudObservation.retainedRevision(source.path,source.fsId,
            source.asset.getLong("originalBytes"),source.md5,details,observed?:pinned)
        checkCloudBinding(g,signal)
        return selected
    }
    override fun openFile(uri:Uri,mode:String):ParcelFileDescriptor=openFile(uri,mode,null)
    override fun openFile(uri:Uri,mode:String,signal:CancellationSignal?):ParcelFileDescriptor{
        val uid=Binder.getCallingUid()
        var local:ParcelFileDescriptor?=null
        var cacheHandle:NexusVerifiedOriginalCache.Handle?=null
        val released=java.util.concurrent.atomic.AtomicBoolean(false)
        var permit=false
        fun returnPermit(){if(released.compareAndSet(false,true))readSlots.release()}
        val identity=Binder.clearCallingIdentity()
        try{
            P.require(mode=="r","PERMISSION","Original descriptor is read-only")
            if(uri.pathSegments.firstOrNull() in setOf("observed","live"))return openObserved(uri,uid,signal)
            val grant=resolve(uri,uid)
            if(grant.source.kind !in setOf("terabox","device-tree")){
                val item=checkLocal(grant)
                return openRegisteredSource(item,signal){checkLocal(grant)}
            }
            P.require(readSlots.tryAcquire(),"RESOURCE","Concurrent original read limit reached")
            permit=true
            signal?.throwIfCanceled()
            val extent=grant.source.asset.getLong("originalBytes")
            val cloud=grant.source.kind=="terabox"
            val device=grant.source.kind=="device-tree"
            val cloudRevision=if(cloud)
                checkCloudRevision(grant,checkCloudBinding(grant,signal),signal) else null
            if(cloud){
                val sha=grant.source.asset.getString("originalSha256")
                // Reuse already-present exact bytes after the actual remote
                // source binding has been checked. The native reader still
                // independently verifies the complete SHA and extent.
                val registry=NexusRegistry(app())
                local=registry.corpusLocalContent(sha,extent)?.let{
                    ParcelFileDescriptor.open(it,ParcelFileDescriptor.MODE_READ_ONLY)
                }?:NexusVerifiedOriginalCache.open(app(),sha,extent){signal?.throwIfCanceled()}?.also{cacheHandle=it}?.descriptor
            }else{
                checkDevice(grant)
                local=NexusCorpusDevice.open(app(),grant.source.account,grant.source.path,extent,
                    grant.source.asset.getJSONObject("metadata").getLong("sourceModifiedEpochMs"),grant.source.asset.getString("mime"),signal)
            }
            val retained=local
            P.require(!cloud||retained!=null||cloudRevision!=null,"UNAVAILABLE","TeraBox original revision clock unavailable")
            val stat=retained?.let{Os.fstat(it.fileDescriptor)}
            val seekable=retained!=null&&stat!=null&&OsConstants.S_ISREG(stat.st_mode)&&
                runCatching{Os.lseek(retained.fileDescriptor,0,OsConstants.SEEK_SET);true}.getOrDefault(false)
            if(retained!=null&&!seekable){
                P.require(device,"INTEGRITY","Cached cloud original is not a regular file")
                val pipe=sequentialOriginal(grant,retained,extent,signal,::returnPermit)
                local=null;permit=false;return pipe
            }
            if(stat!=null)P.require(stat.st_size==extent,"STALE","Original extent changed")
            fun checkInode(){
                val initial=checkNotNull(stat)
                val now=Os.fstat(checkNotNull(retained).fileDescriptor)
                P.require(now.st_dev==initial.st_dev&&now.st_ino==initial.st_ino&&now.st_size==initial.st_size&&
                    now.st_mtime==initial.st_mtime&&now.st_ctime==initial.st_ctime,"STALE","Original inode changed during read")
            }
            val storage=app().getSystemService(StorageManager::class.java)
            val window=if(cloud && retained==null)NexusOriginalRange.SnapshotWindow(extent,2*1024*1024) else null
            val callback=object:ProxyFileDescriptorCallback(){
                @Synchronized override fun onGetSize():Long{
                    return try{
                        if(window!=null)window.guarded{checkCloudBinding(grant,signal)}
                        else if(cloud)checkCloudBinding(grant,signal) else live(grant)
                        if(retained!=null)checkInode()
                        extent
                    }catch(_:Exception){throw ErrnoException("Corpus lease",OsConstants.EACCES)}
                }
                @Synchronized override fun onRead(offset:Long,size:Int,data:ByteArray):Int{
                    try{
                        if(window!=null){
                            val selected=checkNotNull(cloudRevision)
                            return window.read(offset,size,data,active={checkCloudBinding(grant,signal)},end={
                                checkCloudRevision(grant,checkCloudBinding(grant,signal),signal,selected)
                            }){position,fetch->
                                val client=checkCloudBinding(grant,signal)
                                NexusCloudObservation.readRetainedRange(selected,position,fetch,
                                    {checkCloudRevision(grant,client,signal,it)},client::readRange)
                            }
                        }
                        signal?.throwIfCanceled()
                        if(cloud)checkCloudBinding(grant,signal) else live(grant)
                        P.require(offset>=0&&size>=0&&size<=data.size,"SCHEMA","Invalid read range")
                        if(size==0||offset>=extent)return 0
                        val n=minOf(size.toLong(),extent-offset).toInt()
                        if(device)checkDevice(grant)
                        checkInode()
                        val count=readExact(checkNotNull(retained),data,n,offset){
                            signal?.throwIfCanceled();live(grant);checkInode()
                        }
                        if(device)checkDevice(grant)
                        else if(offset+n==extent)
                            checkCloudRevision(grant,checkCloudBinding(grant,signal),signal,cloudRevision)
                        checkInode()
                        if(cloud)checkCloudBinding(grant,signal) else live(grant)
                        return count
                    }catch(_:Exception){throw ErrnoException("Nexus original unavailable or revoked",OsConstants.EIO)}
                }
                @Synchronized override fun onRelease(){
                    window?.clear()
                    try{if(cacheHandle!=null)cacheHandle?.close()else retained?.close()}finally{returnPermit()}
                }
            }
            val opened=storage.openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY,callback,handler())
            local=null;permit=false;return opened
        }catch(e:Exception){
            runCatching{if(cacheHandle!=null)cacheHandle?.close()else local?.close()}
            if(permit)returnPermit()
            throw FileNotFoundException(if(e is NexusCorpusProtocol.Denied)e.code+": "+e.safeReason else "Original unavailable")
        }finally{Binder.restoreCallingIdentity(identity)}
    }
    private fun sequentialOriginal(grant:OpenGrant,source:ParcelFileDescriptor,extent:Long,
                                   signal:CancellationSignal?,release:()->Unit):ParcelFileDescriptor=
        NexusSequentialSource.open(sequenceWorkers,source,extent,grant.source.asset.getString("originalSha256"),signal,
            {live(grant);Unit},{checkDevice(grant)},release)

    /** Ordinary SAF access does not hash, stage, or demand an extent.
     * Retain live grants through the same bounded range/pipe infrastructure
     * used for selected evidence, without asserting a verified digest. */
    private fun openObservedDevice(original:NexusCorpusInventory.Observed,source:NexusObservedLibrary.Live,
                                   signal:CancellationSignal?,resolveCurrent:()->NexusCorpusInventory.Observed):ParcelFileDescriptor{
        val c=app()
        P.require(readSlots.tryAcquire(),"RESOURCE","Concurrent original read limit reached; retry after release")
        val released=java.util.concurrent.atomic.AtomicBoolean(false)
        fun release(){if(released.compareAndSet(false,true))readSlots.release()}
        var opened:ParcelFileDescriptor?=null
        fun revision(){
            signal?.throwIfCanceled()
            val actual=NexusObservedLibrary.check(c,resolveCurrent())
            P.require(actual.uri==source.uri&&actual.bytes==source.bytes,"STALE","Device original changed")
        }
        try{
            revision()
            val fd=NexusObservedLibrary.openDevice(c,original,signal)
            opened=fd
            val stat=Os.fstat(fd.fileDescriptor)
            val extent=source.bytes
            val seekable=extent>=0&&OsConstants.S_ISREG(stat.st_mode)&&
                runCatching{Os.lseek(fd.fileDescriptor,0,OsConstants.SEEK_SET);true}.getOrDefault(false)
            if(!seekable){
                val pipe=NexusSequentialSource.open(sequenceWorkers,fd,extent,null,signal,{resolveCurrent();Unit},::revision,::release)
                opened=null
                return pipe
            }
            P.require(stat.st_size==extent,"STALE","Device original extent changed")
            fun inode(){
                val current=Os.fstat(fd.fileDescriptor)
                P.require(current.st_dev==stat.st_dev&&current.st_ino==stat.st_ino&&current.st_size==stat.st_size&&
                    current.st_mtime==stat.st_mtime&&current.st_ctime==stat.st_ctime,"STALE","Device original inode changed")
            }
            val callback=object:ProxyFileDescriptorCallback(){
                override fun onGetSize():Long=try{revision();inode();extent}
                    catch(_:Exception){throw ErrnoException("Original unavailable",OsConstants.EACCES)}
                @Synchronized override fun onRead(offset:Long,size:Int,data:ByteArray):Int{
                    try{
                        revision();inode()
                        P.require(offset>=0&&size>=0&&size<=data.size,"SCHEMA","Invalid device original range")
                        if(offset>=extent||size==0)return 0
                        val count=minOf(size.toLong(),extent-offset).toInt()
                        val done=readExact(fd,data,count,offset){
                            signal?.throwIfCanceled();resolveCurrent();inode()
                        }
                        inode();revision();return done
                    }catch(_:Exception){throw ErrnoException("Device original unavailable or revoked",OsConstants.EIO)}
                }
                @Synchronized override fun onRelease(){try{fd.close()}finally{release()}}
            }
            val proxy=c.getSystemService(StorageManager::class.java).openProxyFileDescriptor(
                ParcelFileDescriptor.MODE_READ_ONLY,callback,handler())
            opened=null
            return proxy
        }catch(e:Exception){try{opened?.close()}finally{release()};throw e}
    }
    private fun openObserved(uri:Uri,uid:Int,signal:CancellationSignal?):ParcelFileDescriptor{
        val c=app();val p=caller(uid)
        val direct=uri.pathSegments.first()=="live"
        if(direct)NexusLiveLibrary.registeredForRead(c,p,uri)?.let{item->
            return openRegisteredObserved(uri,uid,item,signal)
        }
        fun resolveCurrent():NexusCorpusInventory.Observed=if(direct)NexusLiveLibrary.resolveProvider(c,caller(uid),uri)
            else NexusCorpusInventory.resolveOriginal(c,caller(uid),uri)
        val original=resolveCurrent()
        if(original.scope.kind=="registry-all"){
            val item=NexusCorpusInventory.registered(c,original.entry)
            return openRegisteredSource(item,signal){
                // Validate the exact observed inventory on every read.
                val current=resolveCurrent()
                P.require(current.scope.kind=="registry-all","STALE","Registered inventory source changed")
                NexusCorpusInventory.registered(c,current.entry)
            }
        }
        val source=NexusObservedLibrary.check(c,original)
        if(source.cloud==null)return openObservedDevice(original,source,signal,::resolveCurrent)
        P.require(source.bytes>=0,"UNAVAILABLE","Cloud original length unavailable")
        val revision=source.cloudRevision
            ?:throw NexusCorpusProtocol.Denied("UNAVAILABLE","TeraBox original revision clock unavailable")
        P.require(readSlots.tryAcquire(),"RESOURCE","Concurrent original read limit reached; retry after release")
        val released=java.util.concurrent.atomic.AtomicBoolean(false)
        fun release(){if(released.compareAndSet(false,true))readSlots.release()}
        fun check():NexusObservedLibrary.Live{
            signal?.throwIfCanceled()
            val current=resolveCurrent()
            val actual=NexusObservedLibrary.check(c,current)
            P.require(actual.uri==source.uri&&actual.bytes==source.bytes&&actual.cloud!=null,
                "STALE","Cloud original changed")
            return actual
        }
        var retained:ParcelFileDescriptor?=null
        var cache:NexusVerifiedOriginalCache.Handle?=null
        fun closeRetained(){
            try{if(cache!=null)cache?.close()else retained?.close()}
            finally{cache=null;retained=null}
        }
        try{
            // The verification pass may already have the exact bytes in the
            // original store or disposable verification cache. Never retrieve
            // them again merely because this is an ordinary Library opening.
            // A missing proof/cache is not a read permission failure.
            val sha=NexusObservedLibrary.retainedCloudDigest(c,original,source)
            if(sha!=null){
                try{
                    retained=NexusRegistry(c).corpusLocalContent(sha,source.bytes)?.let{
                        ParcelFileDescriptor.open(it,ParcelFileDescriptor.MODE_READ_ONLY)
                    }?:NexusVerifiedOriginalCache.open(c,sha,source.bytes){signal?.throwIfCanceled()}?.also{cache=it}?.descriptor
                }catch(_:java.io.IOException){closeRetained()}
            }
            val fd=retained
            val stat=fd?.let{Os.fstat(it.fileDescriptor)}
            if(stat!=null)P.require(OsConstants.S_ISREG(stat.st_mode)&&stat.st_size==source.bytes,
                "STALE","Retained original extent changed")
            fun inode(){
                val initial=checkNotNull(stat)
                val now=Os.fstat(checkNotNull(fd).fileDescriptor)
                P.require(now.st_dev==initial.st_dev&&now.st_ino==initial.st_ino&&now.st_size==initial.st_size&&
                    now.st_mtime==initial.st_mtime&&now.st_ctime==initial.st_ctime,
                    "STALE","Retained original changed during read")
            }
            val callback=object:ProxyFileDescriptorCallback(){
                private var offsetAt=-1L
                private var block:ByteArray?=null
                override fun onGetSize():Long{
                    return try{check();if(fd!=null)inode();source.bytes}
                    catch(_:Exception){throw ErrnoException("Original unavailable",OsConstants.EACCES)}
                }
                @Synchronized override fun onRead(offset:Long,size:Int,data:ByteArray):Int{
                    try{
                        signal?.throwIfCanceled()
                        // Recheck the provider pin even on a cached range hit.
                        // A remembered byte block is not a new source grant.
                        var live=check()
                        P.require(offset>=0&&size>=0&&size<=data.size,"SCHEMA","Invalid original range")
                        if(offset>=source.bytes||size==0)return 0
                        val n=minOf(size.toLong(),source.bytes-offset).toInt()
                        if(fd!=null){
                            inode()
                            val count=readExact(fd,data,n,offset){
                                signal?.throwIfCanceled();resolveCurrent();inode()
                            }
                            inode();check();return count
                        }
                        var done=0
                        while(done<n){
                            val position=offset+done
                            if(block==null||position<offsetAt||position>=offsetAt+block!!.size){
                                val fetch=minOf(2L*1024*1024,source.bytes-position).toInt()
                                val bytes=checkNotNull(live.cloud).readRange(revision.path,position,fetch,revision.size,revision)
                                P.require(bytes.size==fetch,"INTEGRITY","Original range incomplete")
                                live=check();offsetAt=position;block=bytes
                            }
                            val start=(position-offsetAt).toInt()
                            val count=minOf(n-done,block!!.size-start)
                            System.arraycopy(block!!,start,data,done,count);done+=count
                        }
                        resolveCurrent()
                        return done
                    }catch(_:Exception){throw ErrnoException("Observed original unavailable",OsConstants.EIO)}
                }
                @Synchronized override fun onRelease(){block=null;try{closeRetained()}finally{release()}}
            }
            return c.getSystemService(StorageManager::class.java).openProxyFileDescriptor(
                ParcelFileDescriptor.MODE_READ_ONLY,callback,handler())
        }catch(e:Exception){try{closeRetained()}finally{release()};throw e}
    }
    /** A registered content source is not an ordinary Library provider
     * re-open: use the corpus read-only registry and enforce the original
     * locator/lease throughout streaming, without full-file hashing. */
    private fun openRegisteredObserved(uri:Uri,uid:Int,item:NexusRegistry.Item,signal:CancellationSignal?):ParcelFileDescriptor{
        val c=app()
        val registry=NexusRegistry(c)
        fun checkItem():NexusRegistry.Item{
            signal?.throwIfCanceled()
            val current=NexusLiveLibrary.registeredForRead(c,caller(uid),uri)
            P.require(current!=null&&current.locationId==item.locationId&&current.sha256==item.sha256&&
                current.length==item.length&&current.mime==item.mime&&current.sourceKind==item.sourceKind,"STALE","Registered original changed")
            return current!!
        }
        return openRegisteredSource(item,signal,::checkItem)
    }
    private fun openRegisteredSource(item:NexusRegistry.Item,signal:CancellationSignal?,checkItem:()->NexusRegistry.Item):ParcelFileDescriptor{
        val c=app()
        val registry=NexusRegistry(c)
        checkItem()
        P.require(item.length>=0,"INTEGRITY","Registered original extent unavailable")
        P.require(readSlots.tryAcquire(),"RESOURCE","Concurrent original read limit reached; retry after release")
        val released=java.util.concurrent.atomic.AtomicBoolean(false)
        var local:ParcelFileDescriptor?=null
        fun release(){if(released.compareAndSet(false,true))readSlots.release()}
        try{
            if(registry.localPresent(item))local=ParcelFileDescriptor.open(registry.original(item),ParcelFileDescriptor.MODE_READ_ONLY)
            val fd=local
            val stat=fd?.let{Os.fstat(it.fileDescriptor)}
            if(stat!=null)P.require(OsConstants.S_ISREG(stat.st_mode)&&stat.st_size==item.length,
                "STALE","Registered original extent changed")
            val remote=if(fd==null)registry.corpusEvictedLocation(item)
                ?:throw NexusCorpusProtocol.Denied("UNAVAILABLE","Exact cloud backing is unavailable") else null
            fun checkRemoteBinding():FgTeraboxClient{
                val expected=checkNotNull(remote)
                val current=registry.corpusEvictedLocation(checkItem())
                P.require(current!=null&&current.account==expected.account&&current.fsId==expected.fsId&&
                    current.path==expected.path&&current.length==expected.length&&current.md5==expected.md5&&
                    current.sha256==item.sha256,"STALE","Recorded cloud backing changed")
                val client=FgTeraboxClient.forScope(c,expected.account)
                client.requireScope(expected.account)
                return client
            }
            fun checkRemote(client:FgTeraboxClient,
                            pinned:FgCloudRevision.Selection?=null):FgCloudRevision.Selection{
                signal?.throwIfCanceled()
                val expected=checkNotNull(remote)
                val actual=NexusCloudOperations.exactFileDetails(client,expected.account,expected.path)
                val revision=NexusCloudObservation.retainedRevision(expected.path,expected.fsId,
                    expected.length,expected.md5,actual,pinned)
                    ?:throw NexusCorpusProtocol.Denied("UNAVAILABLE","TeraBox original revision clock unavailable")
                signal?.throwIfCanceled()
                checkRemoteBinding()
                client.requireScope(expected.account)
                return revision
            }
            // An eviction receipt binds the already approved Library
            // original, not an arbitrary current path download. Keep its
            // first live clock for every fetch on this descriptor.
            val remoteRevision=remote?.let{checkRemote(checkRemoteBinding())}
            fun checkInode(){
                val before=checkNotNull(stat)
                val now=Os.fstat(checkNotNull(fd).fileDescriptor)
                P.require(now.st_dev==before.st_dev&&now.st_ino==before.st_ino&&
                    now.st_size==before.st_size&&now.st_mtime==before.st_mtime&&now.st_ctime==before.st_ctime,
                    "STALE","Registered original changed during read")
            }
            val callback=object:ProxyFileDescriptorCallback(){
                private var offsetAt=-1L
                private var block:ByteArray?=null
                override fun onGetSize():Long{
                    return try{
                        if(remote!=null)checkRemoteBinding() else{checkItem();checkInode()}
                        item.length
                    }catch(_:Exception){throw ErrnoException("Original unavailable",OsConstants.EACCES)}
                }
                @Synchronized override fun onRead(offset:Long,size:Int,data:ByteArray):Int{
                    try{
                        checkItem()
                        P.require(offset>=0&&size>=0&&size<=data.size,"SCHEMA","Invalid original range")
                        if(offset>=item.length||size==0)return 0
                        val n=minOf(size.toLong(),item.length-offset).toInt()
                        if(fd!=null){
                            checkInode()
                            val count=readExact(fd,data,n,offset){
                                signal?.throwIfCanceled();checkItem();checkInode()
                            }
                            checkInode();checkItem();return count
                        }
                        // A cached byte range is not a surviving grant.
                        // Recheck the retained source and connected account
                        // even when a network fetch is unnecessary.
                        checkRemoteBinding()
                        var done=0
                        val selected=checkNotNull(remoteRevision)
                        while(done<n){
                            val position=offset+done
                            if(block==null||position<offsetAt||position>=offsetAt+block!!.size){
                                val client=checkRemoteBinding()
                                val fetch=minOf(2L*1024*1024,item.length-position).toInt()
                                val bytes=NexusCloudObservation.readRetainedRange(selected,position,fetch,
                                    {checkRemote(client,it)},client::readRange)
                                offsetAt=position;block=bytes
                            }
                            val start=(position-offsetAt).toInt()
                            val count=minOf(n-done,block!!.size-start)
                            System.arraycopy(block!!,start,data,done,count);done+=count
                        }
                        checkRemoteBinding();return done
                    }catch(_:Exception){
                        // Once a block check has failed, an earlier cache hit
                        // must not conceal the failed source boundary.
                        block=null;offsetAt=-1L
                        throw ErrnoException("Registered original unavailable or revoked",OsConstants.EIO)
                    }
                }
                @Synchronized override fun onRelease(){block=null;try{fd?.close()}finally{release()}}
            }
            val opened=c.getSystemService(StorageManager::class.java).openProxyFileDescriptor(
                ParcelFileDescriptor.MODE_READ_ONLY,callback,handler())
            local=null
            return opened
        }catch(e:Exception){try{local?.close()}finally{release()};throw e}
    }
    private fun resolveAsCaller(uri:Uri):OpenGrant{
        val uid=Binder.getCallingUid();val identity=Binder.clearCallingIdentity()
        try{return resolve(uri,uid)}finally{Binder.restoreCallingIdentity(identity)}
    }
    private fun assetAsCaller(uri:Uri):JSONObject{
        if(uri.pathSegments.firstOrNull() !in setOf("observed","live"))return resolveAsCaller(uri).source.asset
        val uid=Binder.getCallingUid();val identity=Binder.clearCallingIdentity()
        try{
            val c=app();val p=caller(uid);val direct=uri.pathSegments.first()=="live"
            if(direct)NexusLiveLibrary.registeredForRead(c,p,uri)?.let{item->
                return JSONObject().put("mime",item.mime).put("originalBytes",item.length)
                    .put("metadata",JSONObject().put("displayName",item.displayName))
            }
            val selected=if(direct)NexusLiveLibrary.resolveProvider(c,p,uri)else NexusCorpusInventory.resolveOriginal(c,p,uri)
            if(selected.scope.kind=="registry-all")NexusCorpusInventory.registered(c,selected.entry)
            val row=NexusCorpusInventory.asset(selected.entry,selected.scope)
            return row.put("metadata",JSONObject().put("displayName",row.getString("displayName")))
        }finally{Binder.restoreCallingIdentity(identity)}
    }
    override fun getType(uri:Uri):String=assetAsCaller(uri).getString("mime")
    override fun query(uri:Uri,projection:Array<out String>?,selection:String?,selectionArgs:Array<out String>?,sortOrder:String?):Cursor{
        P.require(selection==null&&selectionArgs==null&&sortOrder==null,"SCHEMA","Only exact original metadata can be queried")
        val asset=assetAsCaller(uri)
        val columns=projection?.toList()?.toTypedArray()?:arrayOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE,"mime_type")
        P.require(columns.size in 1..3&&columns.all{it in setOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE,"mime_type")},
            "SCHEMA","Unsupported original projection")
        val cursor=MatrixCursor(columns,1)
        cursor.addRow(columns.map{when(it){
            OpenableColumns.DISPLAY_NAME->asset.getJSONObject("metadata").getString("displayName")
            OpenableColumns.SIZE->if(asset.isNull("originalBytes"))null else asset.getLong("originalBytes")
            else->asset.getString("mime")
        }}.toTypedArray())
        return cursor
    }
    override fun insert(uri:Uri,values:ContentValues?):Uri?=throw UnsupportedOperationException("Read-only corpus descriptors")
    override fun update(uri:Uri,values:ContentValues?,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException("Read-only corpus descriptors")
    override fun delete(uri:Uri,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException("Read-only corpus descriptors")
    companion object{
        private val readSlots=Semaphore(3,true)
        private val sequenceWorkers=java.util.concurrent.Executors.newFixedThreadPool(3)
        private val next=AtomicInteger()
        private val handlers by lazy{
            Array(3){index->HandlerThread("NexusCorpusRead"+index).let{it.start();Handler(it.looper)}}
        }
        private fun handler()=handlers[Math.floorMod(next.getAndIncrement(),handlers.size)]
    }
}
