package com.azrael.pixivdumpsync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.util.AtomicFile
import org.json.JSONObject
import org.libtorrent4j.Priority
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.swig.torrent_flags_t
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.nio.channels.OverlappingFileLockException
import java.util.UUID
import kotlin.concurrent.thread

/** Private native torrent transport. Two separate Android processes each
 * own one native session and network binding. No JNI call is made from the
 * agent/UI process. Data/selection leases are exact infohash scoped. */
internal object TorrentV11Transport {
    private val hash=Regex("[0-9a-f]{40,64}")
    private val tokenPattern=Regex("[0-9a-f-]{36}")
    private fun magnetHashes(magnet:String):Set<String>?=runCatching{
        require(magnet.length in 30..4096&&magnet.none{it.code<32})
        val uri=java.net.URI(magnet);require(uri.scheme.equals("magnet",true)&&uri.rawFragment==null&&uri.rawAuthority==null)
        val raw=uri.rawSchemeSpecificPart;require(raw.startsWith("?"))
        val hashes=linkedMapOf<Int,String>()
        for(parameter in raw.drop(1).split('&')){
            val p=parameter.split('=',limit=2);if(!p[0].equals("xt",true))continue
            require(p.size==2);val type=java.net.URLDecoder.decode(p[1],"UTF-8")
            val value=when{
                type.startsWith("urn:btih:",true)->checkNotNull(TorrentMetadataBridge.normalizedHexInfoHash("magnet:?xt="+type))
                type.startsWith("urn:btmh:1220",true)->type.substring(13).lowercase(java.util.Locale.ROOT).also{require(it.matches(Regex("[0-9a-f]{64}")))}
                else->error("Unknown magnet exact-topic authority")
            }
            require(hashes.put(value.length,value)==null){"Repeated magnet authority"}
        };require(hashes.isNotEmpty());hashes.values.toSet()
    }.getOrNull()
    fun magnetIdentity(magnet:String):String?=magnetHashes(magnet)?.maxByOrNull{it.length}
    private fun requireMagnet(manifest:BencodedTorrentManifest.Manifest,magnet:String){
        require(checkNotNull(magnetHashes(magnet)).all(manifest::matches)){"Peer metadata does not match every selected magnet authority"}
    }
    private fun nativeAuthority(native:TorrentInfo,manifest:BencodedTorrentManifest.Manifest){
        require(native.isValid()&&native.hasV1()==(manifest.v1!=null)&&native.hasV2()==(manifest.v2!=null))
        val hashes=native.swig().info_hashes()
        require(manifest.v1==null||hashes.getV1().to_hex()==manifest.v1){"Native v1 info hash differs"}
        require(manifest.v2==null||hashes.getV2().to_hex()==manifest.v2){"Native full BEP52 info hash differs"}
    }
    private data class NativeMember(val index:Int,val path:String)
    /** Native BEP52 may expose alignment pad rows, and rootless storage
     * may prepend the single advisory torrent name. Neither changes the
     * selected logical file identity. Require a consistent exact roster
     * before allowing the library's native piece scheduler to start. */
    private fun nativeMember(native:TorrentInfo,manifest:BencodedTorrentManifest.Manifest,selected:Int):NativeMember{
        nativeAuthority(native,manifest);val files=native.files()
        if(manifest.v2==null){
            require(native.numFiles()==manifest.files.size&&manifest.files.indices.all{i->manifest.files[i].path==files.filePath(i)&&manifest.files[i].size==files.fileSize(i)&&manifest.files[i].padding==files.padFileAt(i)})
            return NativeMember(selected,files.filePath(selected))
        }
        val real=manifest.files.indices.filter{!manifest.files[it].padding}
        val nativeRows=(0 until native.numFiles()).filterNot{files.padFileAt(it)}
        require(real.size==nativeRows.size&&selected in real)
        fun matches(prefix:String)=real.zip(nativeRows).all{(i,j)->files.filePath(j)==prefix+manifest.files[i].path&&files.fileSize(j)==manifest.files[i].size}
        require(matches("")||manifest.v1==null&&matches(manifest.name+"/")){"Native BEP52 member roster differs"}
        val index=nativeRows[real.indexOf(selected)];return NativeMember(index,files.filePath(index))
    }
    /** Native protocol locator only: short SHA keys never authenticate
     * the torrent. The complete raw-info hash pair is verified on arrival. */
    private fun magnetHandle(session:org.libtorrent4j.SessionManager,magnet:String,folder:File,
        stop:()->Boolean,heartbeat:()->Unit,hold:(org.libtorrent4j.TorrentHandle)->Unit):Pair<org.libtorrent4j.TorrentHandle,TorrentInfo>{
        val expected=checkNotNull(magnetIdentity(magnet));val key=org.libtorrent4j.Sha1Hash.parseHex(expected.take(40))
        // Do not honor embedded select-only ordinals: selection belongs
        // to the current exact V11 member after native metadata comparison.
        val uri=java.net.URI(magnet);val params=uri.rawSchemeSpecificPart.removePrefix("?").split('&').filterNot{
            java.net.URLDecoder.decode(it.substringBefore('='),"UTF-8").equals("so",true)}
        val metadataOnly="magnet:?"+params.joinToString("&")
        val flags=org.libtorrent4j.TorrentFlags.DEFAULT_DONT_DOWNLOAD.or_(org.libtorrent4j.TorrentFlags.UPLOAD_MODE)
        session.download(metadataOnly,folder,flags)
        if(session.isPaused)session.resume()
        val deadline=android.os.SystemClock.elapsedRealtime()+100_000L
        var assigned:org.libtorrent4j.TorrentHandle?=null
        while(android.os.SystemClock.elapsedRealtime()<deadline){
            active(stop);heartbeat()
            val handle=assigned?:session.find(key)
            if(handle!=null&&handle.isValid()){
                if(assigned==null){assigned=handle;hold(handle);handle.unsetFlags(org.libtorrent4j.TorrentFlags.AUTO_MANAGED);handle.resume()}
                val native=handle.torrentFile()
                if(native!=null&&native.isValid())return handle to native
            }
            Thread.sleep(500L)
        };throw IOException("No reachable peers supplied exact magnet info")
    }
    private fun rawNativeInfo(native:TorrentInfo,stop:()->Boolean):Pair<ByteArray,BencodedTorrentManifest.Manifest>{
        val span=native.swig().get_info_section();val n=span.size();require(n>=27L&&TorrentDescriptorBudget.allows(n))
        val bytes=ByteArray(n.toInt());for(i in bytes.indices){if(i%4096==0)active(stop);bytes[i]=span.at(i.toLong())}
        val parsed=BencodedTorrentManifest.parseNativeMagnetInfo(bytes);nativeAuthority(native,parsed);return bytes to parsed
    }
    private fun rawInfo(c:Context,sha:String)=File(root(c),sha+".magnet-info").also{require(sha.length==64&&hash.matches(sha)&&it.canonicalFile==it)}
    fun metadataAvailable(c:Context,sha:String)=descriptor(c,sha).isFile||rawInfo(c,sha).isFile
    private data class RetainedMetadata(val bytes:ByteArray,val manifest:BencodedTorrentManifest.Manifest)
    private fun retainedMetadata(c:Context,sha:String,magnet:String?):RetainedMetadata{
        val file=descriptor(c,sha);val raw=!file.isFile
        val bytes=TorrentDescriptorBudget.read(if(raw)rawInfo(c,sha)else file);require(TorrentRelease.digest(bytes)==sha)
        val parsed=if(raw)BencodedTorrentManifest.parseNativeMagnetInfo(bytes)else BencodedTorrentManifest.parse(bytes)
        if(raw)requireMagnet(parsed,checkNotNull(magnet));return RetainedMetadata(bytes,parsed)
    }
    fun manifest(c:Context,sha:String,magnet:String?=null)=retainedMetadata(c,sha,magnet).manifest
    private fun indexMetadata(c:Context,sha:String,manifest:BencodedTorrentManifest.Manifest){
        for(identity in listOfNotNull(manifest.v1,manifest.v2)){
            val index=File(root(c),"metadata-"+identity+".json")
            com.asterion.nexus.NexusPublicationLock.withObjectLock(c.filesDir,"torrent-metadata",identity,{Thread.currentThread().isInterrupted}){
                val previous=read(index)
                // Prefer an existing genuine full descriptor over raw-only
                // info. Never downgrade an already verified layer authority.
                if(!manifest.completeDescriptor&&previous!=null&&descriptor(c,previous.getString("descriptor")).isFile)return@withObjectLock
                write(index,JSONObject().put("descriptor",sha).put("infoDigest",manifest.infoSha256).put("completeDescriptor",manifest.completeDescriptor))
            }
        }
    }
    private fun retainRawNativeInfo(c:Context,bytes:ByteArray,manifest:BencodedTorrentManifest.Manifest):String{
        require(!manifest.completeDescriptor&&manifest.v2!=null);val sha=TorrentRelease.digest(bytes);require(sha==manifest.v2)
        val file=rawInfo(c,sha)
        com.asterion.nexus.NexusPublicationLock.withObjectLock(c.filesDir,"torrent-native-info",sha,{Thread.currentThread().isInterrupted}){
            if(!file.isFile){val atomic=AtomicFile(file);val out=atomic.startWrite();try{out.write(bytes);atomic.finishWrite(out)}catch(t:Throwable){atomic.failWrite(out);throw t}}
            require(TorrentRelease.digest(TorrentDescriptorBudget.read(file))==sha)
        };indexMetadata(c,sha,manifest);return sha
    }
    fun root(c:Context)=File(c.noBackupFilesDir,"nexus-download-v11-torrents").also{
        require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))
    }
    fun descriptor(c:Context,sha:String)=File(root(c),sha+".torrent").also{require(sha.length==64&&hash.matches(sha)&&it.canonicalFile==it)}
    fun data(c:Context,info:String)=File(root(c),"data/"+info).also{require(info.length==64&&hash.matches(info)&&it.canonicalFile==it)}
    fun proof(c:Context,info:String,index:Int)=File(root(c),"proofs/"+info+"-"+index+".json").also{require(info.length==64&&hash.matches(info)&&index>=0&&it.canonicalFile==it)}
    private fun control(c:Context,token:String,suffix:String)=File(root(c),"requests/"+token+suffix).also{require(tokenPattern.matches(token)&&it.canonicalFile==it)}
    fun read(file:File):JSONObject?=if(file.isFile)JSONObject(file.readText())else null
    fun write(file:File,value:JSONObject){
        require(file.canonicalFile==file);val parent=checkNotNull(file.parentFile)
        require(parent.isDirectory||parent.mkdirs()||parent.isDirectory)
        val atomic=AtomicFile(file);val out=atomic.startWrite()
        try{out.write(value.toString().toByteArray());atomic.finishWrite(out)}catch(t:Throwable){atomic.failWrite(out);throw t}
    }
    fun retainDescriptor(c:Context,bytes:ByteArray,updateIndex:Boolean=true):Pair<String,BencodedTorrentManifest.Manifest>{
        val parsed=BencodedTorrentManifest.parse(bytes);val sha=TorrentRelease.digest(bytes)
        val file=descriptor(c,sha)
        com.asterion.nexus.NexusPublicationLock.withObjectLock(c.filesDir,"torrent-descriptor",sha,{Thread.currentThread().isInterrupted}){
            if(!file.isFile){
                val atomic=AtomicFile(file);val out=atomic.startWrite()
                try{out.write(bytes);atomic.finishWrite(out)}catch(t:Throwable){atomic.failWrite(out);throw t}
            }
            require(TorrentRelease.digest(TorrentDescriptorBudget.read(file))==sha)
        }
        if(updateIndex)indexMetadata(c,sha,parsed)
        return sha to parsed
    }
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Torrent request paused")}
    private fun tryLease(file:RandomAccessFile)=try{file.channel.tryLock()}catch(_:OverlappingFileLockException){null}
    private fun <T> withLane(c:Context,stop:()->Boolean,task:(Int)->T):T{
        while(true){
            active(stop)
            for(slot in 0..1)RandomAccessFile(File(root(c),"lane-$slot.lock"),"rw").use{file->
                val lock=tryLease(file)
                if(lock!=null)lock.use{return task(slot)}
            }
            Thread.sleep(200)
        }
    }
    private fun request(c:Context,body:JSONObject,stop:()->Boolean):JSONObject = withLane(c,stop){slot->
        val network=com.asterion.videoflow.NetworkRoute.androidNetwork(c)
        com.asterion.nexus.NexusControlRouteObservation.requireTorrent(c,network)
        val epoch=com.asterion.videoflow.NetworkRoute.ownerEpoch(c,network)
        val token=UUID.randomUUID().toString()
        val request=control(c,token,".json");val state=control(c,token,".state");val cancelled=control(c,token,".cancelled")
        write(request,body.put("token",token).put("routeHandle",network.networkHandle).put("routeEpoch",epoch))
        val service=if(slot==0)TorrentV11PrimaryService::class.java else TorrentV11SecondaryService::class.java
        try{
            checkNotNull(c.startForegroundService(Intent(c,service).putExtra("token",token))){"Android did not admit native torrent transfer"}
            val started=android.os.SystemClock.elapsedRealtime()
            while(true){
                active(stop)
                com.asterion.videoflow.NetworkRoute.requireBoundNetwork(c,network,epoch)
                com.asterion.nexus.NexusControlRouteObservation.requireTorrent(c,network)
                val row=read(state)
                if(row!=null){
                    require(row.getString("token")==token)
                    when(row.getString("state")){
                        "complete"->return@withLane row
                        "failed"->{
                            val route=com.asterion.nexus.NexusDownloadRequirement.entries.firstOrNull{
                                it.name==row.optString("routeRequirement")&&it in setOf(com.asterion.nexus.NexusDownloadRequirement.ROUTE,
                                    com.asterion.nexus.NexusDownloadRequirement.ROUTE_CHANGED,com.asterion.nexus.NexusDownloadRequirement.TORRENT_ROUTE)
                            }
                            if(route!=null)throw com.asterion.nexus.NexusDownloadBlocked(route)
                            throw IOException(row.optString("error","Native torrent request failed"))
                        }
                    }
                    val age=System.currentTimeMillis()-row.getLong("updated")
                    val tolerance=if(body.optString("operation")=="metadata")150_000L else 60_000L
                    if(age>tolerance)throw IOException("Isolated torrent worker interrupted; original pieces retained")
                }else if(android.os.SystemClock.elapsedRealtime()-started>30_000L)throw IOException("Native torrent worker unavailable")
                Thread.sleep(500)
            }
            @Suppress("UNREACHABLE_CODE") error("unreachable")
        }finally{
            // A cancellation names only this request. A future selection
            // has a different token and can safely reuse its pieces.
            val done=read(state)?.optString("state") in setOf("complete","failed")
            if(!done)write(cancelled,JSONObject().put("token",token))
            if(done){request.delete();state.delete();cancelled.delete()}
        }
    }
    fun resolveMagnet(c:Context,magnet:String,stop:()->Boolean):Pair<String,BencodedTorrentManifest.Manifest>{
        val info=magnetIdentity(magnet)?:error("Unsupported magnet identity")
        // A digest-bound locator avoids rescanning every flat descriptor.
        val known=read(File(root(c),"metadata-"+info+".json"))
        if(known!=null){
            active(stop)
            val sha=known.getString("descriptor")
            if(metadataAvailable(c,sha)){
                val parsed=retainedMetadata(c,sha,magnet).manifest
                require(parsed.infoSha256==known.getString("infoDigest"));requireMagnet(parsed,magnet)
                return sha to parsed
            }
        }
        val row=request(c,JSONObject().put("operation","metadata").put("magnet",magnet).put("infohash",info),stop)
        val sha=row.getString("descriptor")
        val parsed=retainedMetadata(c,sha,magnet).manifest;requireMagnet(parsed,magnet)
        return sha to parsed
    }

    private fun verified(c:Context,manifest:BencodedTorrentManifest.Manifest,index:Int,member:BencodedTorrentManifest.Entry,stop:()->Boolean):File?{
        val info=manifest.infoHashHex;val digest=manifest.infoSha256
        val row=read(proof(c,digest,index))?:return null
        if(row.optString("infohash")!=info||row.optString("infoDigest")!=digest||row.optInt("index")!=index||row.optString("path")!=member.path||row.optLong("bytes")!=member.size||
            !row.optBoolean("pieceVerified")||!row.optBoolean("seedingStopped"))return null
        if(member.piecesRoot!=null&&row.optString("bep52Root")!=member.piecesRoot)return null
        val nativePath=row.optString("nativePath",member.path)
        if(nativePath!=member.path&&(manifest.v1!=null||nativePath!=manifest.name+"/"+member.path))return null
        val directory=data(c,digest);val declared=File(directory,nativePath);val file=declared.canonicalFile
        if(file!=declared||!file.path.startsWith(directory.path+File.separator)||!file.isFile||file.length()!=member.size)return null
        return file.takeIf{TorrentRelease.digest(it){active(stop)}==row.getString("sha256")}
    }
    fun retrieve(c:Context,sha:String,info:String,index:Int,stop:()->Boolean,legacyJob:String?=null,magnet:String?=null):File{
        val retained=retainedMetadata(c,sha,magnet)
        val manifest=retained.manifest
        require(manifest.infoHashHex==info&&index in manifest.files.indices&&manifest.files[index].size>0L&&!manifest.files[index].padding)
        val member=manifest.files[index]
        verified(c,manifest,index,member,stop)?.let{return it}
        val network=com.asterion.videoflow.NetworkRoute.androidNetwork(c)
        try{com.asterion.nexus.NexusControlRouteObservation.requireTorrent(c,network)}
        catch(blocked:com.asterion.nexus.NexusDownloadBlocked){
            if(blocked.requirement!=com.asterion.nexus.NexusDownloadRequirement.TORRENT_ROUTE)throw blocked
            // A TCP-only route cannot carry native peer traffic. A complete
            // descriptor with independent member piece authority can still
            // deliver the exact selected original via its HTTPS web seed.
            val authority=BencodedTorrentManifest.webSeedAuthority(retained.bytes,manifest,index)?:throw blocked
            return withLane(c,stop){
                RandomAccessFile(File(root(c),manifest.infoSha256+".worker"),"rw").use{lockFile->
                    val lock=tryLease(lockFile)?:throw IOException("Torrent remains active")
                    lock.use{
                        verified(c,manifest,index,member,stop)?.let{return@withLane it}
                        val folder=data(c,manifest.infoSha256);require(folder.isDirectory||folder.mkdirs()||folder.isDirectory)
                        val target=File(folder,member.path);require(target.canonicalFile==target&&target.path.startsWith(folder.path+File.separator))
                        val parent=checkNotNull(target.parentFile);require(parent.isDirectory||parent.mkdirs()||parent.isDirectory)
                        val stage=File(root(c),"web-seed/"+manifest.infoSha256+"-$index.part")
                        val witness=TorrentWebSeedTransfer.witnessFile(stage)
                        if(!authority.complete(target,witness){active(stop)}){
                            TorrentHttpsWebSeed.retrieve(c,authority,stage,stop)
                            active(stop)
                            java.nio.file.Files.move(stage.toPath(),target.toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE,java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                        }
                        // Recovery after a crash between atomic replacement
                        // and the proof commit independently checks every
                        // piece of the exact destination instead of refetching.
                        val digest=if(member.piecesRoot!=null)BencodedTorrentManifest.verifyFile(target,member){active(stop)} else TorrentRelease.digest(target){active(stop)}
                        val review=TorrentQuarantineGate.preliminaryReview(target,member.path)
                        write(proof(c,manifest.infoSha256,index),JSONObject().put("infohash",info).put("infoDigest",manifest.infoSha256).put("descriptor",sha).put("index",index)
                            .put("path",member.path).put("nativePath",member.path).put("bep52Root",member.piecesRoot?:JSONObject.NULL).put("bytes",member.size).put("sha256",digest)
                            .put("pieceVerified",true).put("seedingStopped",true).put("transport","https-web-seed").put("review",review).put("malwareCleared",false))
                        val verifiedFile=verified(c,manifest,index,member,stop)?:throw IOException("HTTPS web seed member proof unavailable")
                        // A recovered exact target may have left its older
                        // staging file or an interrupted witness temporary.
                        // Retire only these disposable private files after
                        // the verified survivor receipt has committed.
                        stage.delete();witness.delete()
                        File(witness.parentFile,witness.name+".tmp").delete()
                        verifiedFile
                    }
                }
            }
        }
        // No unrelated selected or already owned member is downloaded.
        val body=JSONObject().put("operation","transfer").put("descriptor",sha).put("infohash",info).put("infoDigest",manifest.infoSha256).put("index",index)
        if(legacyJob!=null)body.put("legacyTorrentJob",legacyJob)
        if(!manifest.completeDescriptor)body.put("magnet",checkNotNull(magnet))
        request(c,body,stop)
        return verified(c,manifest,index,member,stop)?:throw IOException("Native selected member proof unavailable")
    }

    /** Copy only the previously selected exact member into an empty V11
     * staging location, on explicit retrieval rather than upgrade. Native
     * piece checking remains the authority; this makes no verification
     * receipt. Old bytes remain intact even after a failed copy. */
    private fun seedRetainedMember(c:Context,id:String,sha:String,index:Int,member:BencodedTorrentManifest.Entry,target:File,folder:File,stop:()->Boolean){
        if(!id.matches(Regex("[0-9a-f]{24}"))||sha.take(24)!=id||target.exists()||
            TorrentTransfers.isMarkedCancelled(c,id))return
        try{
            TorrentWorkLease.run(c,id){seedRetainedMemberLocked(c,id,sha,index,member,target,folder,stop)}
        }catch(e:InterruptedIOException){throw e}
        catch(_:Exception){/* A busy or unavailable legacy source remains untouched. */}
    }
    private fun seedRetainedMemberLocked(c:Context,id:String,sha:String,index:Int,member:BencodedTorrentManifest.Entry,target:File,folder:File,stop:()->Boolean){
        active(stop)
        val selection=TorrentDeferredSelection.read(id,c.getSharedPreferences("torrent_transfers",Context.MODE_PRIVATE).all,deferred=false)?:return
        if(index !in selection.indices.split(',').map{it.toInt()})return
        val descriptor=File(c.filesDir,"torrent-jobs/$id.torrent")
        if(!descriptor.isFile||(descriptor.length()<33L||!TorrentDescriptorBudget.allows(descriptor.length()))||TorrentRelease.digest(TorrentDescriptorBudget.read(descriptor))!=sha)return
        val storage=c.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS)?:c.filesDir
        val root=File(storage,"torrent-data").canonicalFile
        val oldRoot=File(root,id).canonicalFile
        if(!oldRoot.path.startsWith(root.path+File.separator))return
        val old=File(oldRoot,member.path).canonicalFile
        if(!old.path.startsWith(oldRoot.path+File.separator)||!old.isFile)return
        val length=old.length();val modified=old.lastModified()
        // Do not inflate a sparse legacy partial or duplicate a large file
        // without the actual workspace to finish its selected member.
        val allocated=runCatching{android.system.Os.stat(old.path).st_blocks*512L}.getOrDefault(0L)
        if(length<=0L||length>member.size||allocated<length||folder.usableSpace<member.size)return
        val parent=checkNotNull(target.parentFile);require(parent.isDirectory||parent.mkdirs()||parent.isDirectory)
        val stage=File(parent,".legacy-import-"+UUID.randomUUID()).canonicalFile
        require(stage.parentFile==parent.canonicalFile)
        try{
            old.inputStream().use{input->stage.outputStream().use{output->
                val buffer=ByteArray(128*1024);var copied=0L
                while(true){active(stop);val n=input.read(buffer);if(n<0)break;require(n>0);copied=Math.addExact(copied,n.toLong());require(copied<=length);output.write(buffer,0,n)}
                require(copied==length);output.fd.sync()
            }}
            active(stop)
            if(old.length()!=length||old.lastModified()!=modified||TorrentTransfers.isMarkedCancelled(c,id)||target.exists())return
            require(stage.renameTo(target))
        }catch(e:InterruptedIOException){throw e}
        catch(_:Exception){/* Ordinary acquisition still owns verification/recovery. */}
        finally{if(stage.exists())stage.delete()}
    }

    fun progress(c:Context,info:String):List<JSONObject>{
        if(!hash.matches(info)||info.length !in setOf(40,64))return emptyList()
        return File(root(c),"requests").listFiles().orEmpty().filter{it.name.endsWith(".state")}.mapNotNull{runCatching{read(it)}.getOrNull()}
            .filter{it.optString("infohash")==info}
    }

    /** Caller owns a durable all-output completion decision. The data
     * lease excludes any concurrent reader or native transfer while
     * deleting this descriptor's temporary originals. */
    fun publishedDigest(c:Context,digest:String,index:Int,path:String,bytes:Long,bep52Root:String?=null):String?{
        val proof=read(proof(c,digest,index))?:return null
        return proof.optString("sha256").takeIf{it.matches(Regex("[0-9a-f]{64}"))&&proof.optBoolean("published")&&
            proof.optBoolean("pieceVerified")&&proof.optBoolean("seedingStopped")&&proof.optString("infoDigest")==digest&&
            proof.optInt("index")==index&&proof.optString("path")==path&&proof.optLong("bytes")==bytes&&
            (bep52Root==null||proof.optString("bep52Root")==bep52Root)}
    }
    fun cleanup(c:Context,sha:String,digest:String,publishedIndices:Set<Int>,removeDescriptor:Boolean){
        require(sha.length==64&&digest.length==64&&hash.matches(sha)&&hash.matches(digest))
        RandomAccessFile(File(root(c),digest+".worker"),"rw").use{file->
            val lock=tryLease(file)?:throw IOException("Torrent remains active")
            lock.use{
                val directory=data(c,digest)
                // A selected original may have been satisfied by a prior
                // remote receipt rather than native transfer. In that case
                // there is no local verified proof to retire. Never treat
                // another member's piece data as disposable on that basis.
                val delivered=publishedIndices.mapNotNull{index->
                    val entry=proof(c,digest,index);val row=read(entry)?:return@mapNotNull null
                    require(row.getString("infoDigest")==digest&&row.getInt("index")==index&&row.getBoolean("pieceVerified")&&row.getBoolean("seedingStopped"))
                    entry to row
                }
                // Publish exact durable member evidence before deleting bytes.
                delivered.forEach{(entry,row)->write(entry,row.put("published",true))}
                delivered.forEach{(_,row)->
                    val stage=File(root(c),"web-seed/"+digest+"-${row.getInt("index")}.part")
                    if(stage.isFile)require(stage.delete()){"Unable to release published web seed staging"}
                    val path=row.optString("nativePath",row.getString("path"));val original=File(directory,path)
                    require(original.canonicalFile==original&&original.path.startsWith(directory.path+File.separator))
                    if(original.isFile)require(original.delete()){"Unable to release published torrent original"}
                }
                // Partial selection and alternative destinations can still
                // need this exact descriptor, shared pieces and other proofs.
                // Only a complete inventory can retire the remainder.
                if(removeDescriptor){
                    val full=descriptor(c,sha).takeIf{it.isFile}?.let{BencodedTorrentManifest.parse(TorrentDescriptorBudget.read(it))}
                    val raw=rawInfo(c,sha).takeIf{it.isFile}?.let{BencodedTorrentManifest.parseNativeMagnetInfo(TorrentDescriptorBudget.read(it))}
                    val manifest=full?:raw
                    val complete=manifest!=null&&manifest.infoSha256==digest&&manifest.files.indices.all{i->
                        val member=manifest.files[i];member.padding||member.size==0L||i in publishedIndices||
                            publishedDigest(c,digest,i,member.path,member.size,member.piecesRoot)!=null
                    }
                    if(complete){
                        if(directory.exists())require(directory.deleteRecursively())
                        descriptor(c,sha).delete();rawInfo(c,sha).delete()
                    }
                }
            }
        }
    }

    fun perform(c:Context,token:String,serviceStop:()->Boolean):JSONObject{
        val body=checkNotNull(read(control(c,token,".json")));require(body.getString("token")==token)
        val info=body.getString("infohash");require(info.length in setOf(40,64)&&hash.matches(info))
        val state=control(c,token,".state");val cancelled=control(c,token,".cancelled")
        fun stop()=serviceStop()||cancelled.exists()||Thread.currentThread().isInterrupted
        fun beat(stage:String,bytes:Long=0,wanted:Long=0,peers:Int=0,rate:Long=0){
            write(state,JSONObject().put("token",token).put("infohash",info).put("state",stage).put("updated",System.currentTimeMillis())
                .put("verifiedBytes",bytes).put("wantedBytes",wanted).put("peers",peers).put("rate",rate))
        }
        beat("starting")
        val gate=TorrentSafetyGate.begin(c)
        require(gate.allowed){gate.reason}
        var handle:org.libtorrent4j.TorrentHandle?=null
        var shutdownAttempted=false
        fun shutdown(){
            // Retain the per-info lease through actual JNI shutdown. A
            // paused handle alone is not proof native piece writes ended.
            if(shutdownAttempted)return
            shutdownAttempted=true
            runCatching{handle?.pause()}
            TorrentTransfers.stopSessionWhenIdle()
            TorrentSafetyGate.finished(c)
        }
        try{
            val session=TorrentTransfers.session(c,body.getLong("routeHandle"),body.getString("routeEpoch"))
            return if(body.getString("operation")=="metadata"){
                beat("metadata");active(::stop)
                val magnet=body.getString("magnet");require(magnetIdentity(magnet)==info)
                val nativeMetadataFolder=File(root(c),"metadata-stage-"+token).also{require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))}
                try{
                    // Upstream fetchMagnet serializes a complete .torrent;
                    // v2 metadata can legitimately lack outer piece layers.
                    // For a v2 magnet use the native upload-only handle and
                    // exact raw info directly, preserving the distinction.
                    val complete=if(info.length==40)session.fetchMagnet(magnet,100,nativeMetadataFolder)?.let{bytes->
                        try{BencodedTorrentManifest.parse(bytes).also{requireMagnet(it,magnet)};bytes}catch(_:Exception){null}
                    }else null
                    TorrentTransfers.checkRoute(c);active(::stop)
                    val sha=if(complete!=null)retainDescriptor(c,complete).first else {
                        val (_,native)=magnetHandle(session,magnet,nativeMetadataFolder,::stop,{TorrentTransfers.checkRoute(c);beat("metadata")}){handle=it}
                        val (raw,manifest)=rawNativeInfo(native,::stop);requireMagnet(manifest,magnet);retainRawNativeInfo(c,raw,manifest)
                    }
                    JSONObject().put("descriptor",sha)
                }finally{shutdown();nativeMetadataFolder.deleteRecursively()}
            }else{
                require(body.getString("operation")=="transfer")
                val sha=body.getString("descriptor");val magnet=body.optString("magnet").takeIf{it.isNotBlank()}
                val retained=retainedMetadata(c,sha,magnet);val bytes=retained.bytes;val manifest=retained.manifest
                require(manifest.infoHashHex==info&&manifest.infoSha256==body.getString("infoDigest"))
                val infoDigest=manifest.infoSha256
                val selected=body.getInt("index");val member=manifest.files[selected]
                require(member.size>0L&&!member.padding)
                RandomAccessFile(File(root(c),infoDigest+".worker"),"rw").use{lease->
                    var lock=tryLease(lease)
                    while(lock==null){active(::stop);beat("waiting-shared-pieces",wanted=member.size);Thread.sleep(500);lock=tryLease(lease)}
                    checkNotNull(lock).use{
                        try{
                        // Another lane may have verified this exact member
                        // while waiting. Reuse it rather than starting JNI
                        // traffic again.
                        verified(c,manifest,selected,member,::stop)?.let{return@use JSONObject()}
                        val folder=data(c,infoDigest);require(folder.isDirectory||folder.mkdirs()||folder.isDirectory)
                        val attached=if(manifest.completeDescriptor)null else magnetHandle(session,checkNotNull(magnet),folder,::stop,
                            {TorrentTransfers.checkRoute(c);beat("metadata",wanted=member.size)}){handle=it}
                        val native=attached?.second?:TorrentInfo(bytes)
                        if(attached!=null){val (raw,observed)=rawNativeInfo(native,::stop)
                            require(TorrentRelease.digest(raw)==sha&&observed==manifest){"Live native magnet info changed"};requireMagnet(observed,checkNotNull(magnet))}
                        val mapped=nativeMember(native,manifest,selected)
                        val nativeFiles=native.files()
                        for(i in 0 until native.numFiles())if(!nativeFiles.padFileAt(i)){
                            val declared=File(folder,nativeFiles.filePath(i));require(declared.canonicalFile==declared&&declared.path.startsWith(folder.path+File.separator)){"Native torrent destination has an unresolved path alias"}
                        }
                        val file=File(folder,mapped.path)
                        body.optString("legacyTorrentJob").takeIf{it.isNotBlank()&&manifest.v1!=null}?.let{
                            seedRetainedMember(c,it,sha,selected,member,file,folder,::stop)
                        }
                        val allocated=if(file.isFile)runCatching{android.system.Os.stat(file.path).st_blocks*512L}.getOrDefault(0L)else 0L
                        require(folder.usableSpace>=member.size-allocated.coerceIn(0L,member.size)){"Insufficient private working space; existing pieces preserved"}
                        val priorities=Array(native.numFiles()){if(it==mapped.index)Priority.DEFAULT else Priority.IGNORE}
                        if(attached==null)session.download(native,folder,null,priorities,null,torrent_flags_t())
                        // This API's lookup uses a short protocol key. It is
                        // only a locator: recheck the complete native hash
                        // pair and actual selected-file mapping on the handle.
                        val lookup=native.infoHashes().getBest()
                        var found=attached?.first?:session.find(lookup);var attempts=0
                        while(found==null&&attempts++<100){active(::stop);TorrentTransfers.checkRoute(c);Thread.sleep(300);found=session.find(lookup)}
                        val torrent=checkNotNull(found);require(torrent.isValid());handle=torrent
                        require(nativeMember(checkNotNull(torrent.torrentFile()),manifest,selected)==mapped)
                        if(attached!=null){
                            // Remain upload-only until native priorities
                            // actually match the exact selected member.
                            val requested=org.libtorrent4j.swig.byte_vector();priorities.forEach{requested.add(it.swig().toByte())}
                            torrent.swig().prioritize_files_ex(requested)
                            val deadline=android.os.SystemClock.elapsedRealtime()+30_000L
                            while(true){active(::stop);TorrentTransfers.checkRoute(c)
                                val live=torrent.swig().get_file_priorities_ex()
                                if(live.size==priorities.size&&priorities.indices.all{live.get(it)==priorities[it].swig().toByte()})break
                                require(android.os.SystemClock.elapsedRealtime()<deadline){"Native selected member priority did not settle"};beat("checking",wanted=member.size);Thread.sleep(250L)
                            }
                            torrent.unsetFlags(org.libtorrent4j.TorrentFlags.UPLOAD_MODE.or_(org.libtorrent4j.TorrentFlags.STOP_WHEN_READY))
                        }
                        if(session.isPaused)session.resume();torrent.resume()
                        var clock=TorrentPeerDiagnostics.ProgressClock(0L,android.os.SystemClock.elapsedRealtime())
                        while(true){
                            active(::stop);TorrentTransfers.checkRoute(c)
                            val admission=TorrentSafetyGate.assess(c);if(!admission.allowed)throw IOException(admission.reason)
                            val status=torrent.status(true);val checking=status.state().toString().contains("checking",true)
                            val now=android.os.SystemClock.elapsedRealtime();val verified=status.totalWantedDone().coerceAtLeast(0L)
                            clock=clock.observe(now,verified,checking)
                            val peers=status.numPeers().coerceAtLeast(0);val seeds=status.numSeeds().coerceIn(0,peers)
                            beat(if(checking)"checking" else "transferring",verified,status.totalWanted().coerceAtLeast(0L),peers,status.downloadPayloadRate().toLong().coerceAtLeast(0L))
                            if(status.isFinished()&&!checking&&(attached==null||status.totalWanted()>=member.size&&verified>=member.size)){torrent.pause();session.pause();break}
                            if(!checking&&TorrentPeerDiagnostics.shouldReannounce(clock.idle(now),seeds,clock.reannounced)){
                                torrent.forceReannounce(0,-1);clock=clock.copy(reannounced=true)
                            }
                            if(!checking&&clock.idle(now)>=(if(peers==0)300_000L else 420_000L))throw IOException("Torrent stalled; verified pieces retained for retry")
                            Thread.sleep(2000)
                        }
                        require(file.isFile&&file.length()==member.size)
                        beat("verifying",wanted=member.size)
                        val review=TorrentQuarantineGate.preliminaryReview(file,member.path)
                        var last=android.os.SystemClock.elapsedRealtime()
                        val heartbeat={active(::stop);val now=android.os.SystemClock.elapsedRealtime()
                            if(now-last>=2000){beat("verifying",wanted=member.size);last=now}}
                        val digest=if(member.piecesRoot!=null)BencodedTorrentManifest.verifyFile(file,member,heartbeat)
                            else TorrentRelease.digest(file,heartbeat)
                        require(file.length()==member.size)
                        write(proof(c,infoDigest,selected),JSONObject().put("infohash",info).put("infoDigest",infoDigest).put("descriptor",sha).put("index",selected)
                            .put("path",member.path).put("nativePath",mapped.path).put("bep52Root",member.piecesRoot?:JSONObject.NULL).put("bytes",member.size).put("sha256",digest).put("pieceVerified",true).put("seedingStopped",true)
                            .put("review",review).put("malwareCleared",false))
                        JSONObject()
                        }finally{shutdown()}
                    }
                }
            }
        }finally{shutdown()}
    }

    fun terminal(c:Context,token:String,result:JSONObject?,error:Throwable?){
        val body=read(control(c,token,".json"))?:return
        val row=result?:JSONObject().put("error",error?.message?:error?.javaClass?.simpleName?:"Native transfer interrupted")
        if(error!=null)com.asterion.nexus.NexusDownloadRecovery.requirement(error)?.let{requirement->
            if(requirement in setOf(com.asterion.nexus.NexusDownloadRequirement.ROUTE,
                com.asterion.nexus.NexusDownloadRequirement.ROUTE_CHANGED,com.asterion.nexus.NexusDownloadRequirement.TORRENT_ROUTE))
                row.put("routeRequirement",requirement.name)
        }
        row.put("token",token).put("infohash",body.getString("infohash")).put("state",if(error==null)"complete"else "failed").put("updated",System.currentTimeMillis())
        write(control(c,token,".state"),row)
        // The requesting lane already departed on cancellation. Its
        // ephemeral control messages are no longer useful.
        val cancelled=control(c,token,".cancelled")
        if(cancelled.isFile){
            control(c,token,".json").delete();control(c,token,".state").delete();cancelled.delete()
        }
    }
}

abstract class TorrentV11Service:Service(){
    private var worker:Thread?=null
    private var current:String?=null
    @Volatile private var stopping=false
    private var latest=0
    override fun onBind(intent:Intent?):IBinder?=null
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int{
        latest=startId;val token=intent?.getStringExtra("token")?:return START_NOT_STICKY
        val manager=checkNotNull(getSystemService(NotificationManager::class.java))
        manager.createNotificationChannel(NotificationChannel("nexus_torrent_v11","Nexus torrent acquisition",NotificationManager.IMPORTANCE_LOW))
        val notice=Notification.Builder(this,"nexus_torrent_v11").setContentTitle("Nexus · Torrents")
            .setContentText("Verifying and acquiring selected originals").setSmallIcon(android.R.drawable.stat_sys_download)
            .setVisibility(Notification.VISIBILITY_PRIVATE).setOnlyAlertOnce(true).build()
        try{startForeground(if(this is TorrentV11PrimaryService)56824 else 56825,notice)}
        catch(e:Exception){TorrentV11Transport.terminal(this,token,null,e);if(worker==null)stopSelfResult(startId);return START_NOT_STICKY}
        if(worker!=null){
            if(current!=token)TorrentV11Transport.terminal(this,token,null,IOException("Isolated torrent lane is finishing its previous request"))
            return START_NOT_STICKY
        }
        current=token;stopping=false
        worker=thread(start=false,name="nexus-v11-torrent-$token"){
            var error:Throwable?=null;var result:JSONObject?=null
            try{result=TorrentV11Transport.perform(applicationContext,token){stopping}}
            catch(t:Throwable){if(t is VirtualMachineError||t is ThreadDeath)throw t;error=t}
            finally{
                TorrentV11Transport.terminal(applicationContext,token,result,error)
                android.os.Handler(mainLooper).post{
                    worker=null;current=null;stopForeground(STOP_FOREGROUND_REMOVE);stopSelfResult(latest)
                }
            }
        }.also{it.start()}
        return START_NOT_STICKY
    }
    override fun onTimeout(startId:Int,fServiceType:Int){stopping=true;worker?.interrupt();stopSelfResult(startId)}
    override fun onDestroy(){stopping=true;worker?.interrupt();super.onDestroy()}
}
class TorrentV11PrimaryService:TorrentV11Service()
class TorrentV11SecondaryService:TorrentV11Service()
