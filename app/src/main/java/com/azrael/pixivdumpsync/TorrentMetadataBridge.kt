package com.azrael.pixivdumpsync

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import org.libtorrent4j.TorrentInfo
import java.io.File
import java.security.MessageDigest
import java.lang.ref.WeakReference

/** All libtorrent JNI interactions, INCLUDING .torrent metadata parsing and
 * magnet retrieval, execute in the separate :torrent service process.
 * Cross-process replies contain only a small verified identifier. Descriptor
 * and file-list data travel through app-private files, not Binder payloads.
 */
internal object TorrentMetadataBridge {
    const val RECEIVER="asterion.torrent.result_receiver"
    private val idPattern=Regex("[0-9a-f]{24}")
    // Each release gets ONE native metadata resolver at a time. Repeated
    // FILES taps used to spawn duplicate 100-second peer waits without
    // producing a selectable manifest. The lease also expires if the
    // isolated torrent process dies before ResultReceiver can reply.
    private val preparing=java.util.concurrent.ConcurrentHashMap<String,Long>()
    internal fun claimRequest(key:String,now:Long):Boolean{
        require(key.isNotBlank())
        val until=now+180_000L
        while(true){
            val current=preparing.putIfAbsent(key,until)
            if(current==null)return true
            if(current>now)return false
            if(preparing.replace(key,current,until))return true
        }
    }
    internal fun releaseRequest(key:String){preparing.remove(key)}
    private fun requestKey(value:String):String{
        val parsed=normalizedHexInfoHash(value)
        if(parsed!=null)return "magnet:"+parsed
        return "metadata:"+id(value.toByteArray(Charsets.UTF_8))
    }
    private fun root(context:Context)=File(context.filesDir,"torrent-jobs").apply{mkdirs()}
    private fun id(bytes:ByteArray)=MessageDigest.getInstance("SHA-256")
        .digest(bytes).take(12).joinToString(""){"%02x".format(it)}
    /** Authenticate a locally cached .torrent against BOTH its SHA-256
     * storage ID and the magnet's v1 info hash before displaying a chooser.
     * A stale pointer must never silently cross-bind a different release.
     */
    internal fun cachedDescriptorMatchesJob(
        bytes:ByteArray,jobId:String,infoHash:String):Boolean = runCatching {
        bytes.size>=33 && TorrentDescriptorBudget.allows(bytes.size.toLong()) && idPattern.matches(jobId) &&
            id(bytes)==jobId &&
            BencodedTorrentManifest.parse(bytes).infoHashHex.equals(
                infoHash,ignoreCase=true)
    }.getOrDefault(false)

    private fun checkId(value:String):String {
        require(idPattern.matches(value)){"Invalid torrent job identifier"}
        return value
    }
    private fun callback(a:Activity,folder:String,request:String,onState:(String)->Unit):ResultReceiver {
        val activity=WeakReference(a)
        return object:ResultReceiver(Handler(Looper.getMainLooper())){
            override fun onReceiveResult(resultCode:Int,data:Bundle?){
                releaseRequest(request)
                val owner=activity.get()?:return
                if(owner.isFinishing || owner.isDestroyed)return
                if(resultCode==1){
                    runCatching{
                        showPreparedFiles(owner,
                            checkId(data?.getString("job").orEmpty()),folder,onState)
                    }.onFailure{error->
                        onState("File list unavailable: "+(error.message?:"invalid metadata"))
                        AlertDialog.Builder(owner).setTitle("Torrent metadata error")
                            .setMessage(error.message?:"Unable to read selected files")
                            .setPositiveButton("Close",null).show()
                    }
                }else{
                    onState(data?.getString("error")?:"Torrent metadata unavailable")
                    AlertDialog.Builder(owner)
                        .setTitle("Torrent metadata unavailable")
                        .setMessage(data?.getString("error")
                            ?:"The torrent engine stopped; no files were changed")
                        .setPositiveButton("Close",null).show()
                }
            }
        }
    }
    internal fun normalizedHexInfoHash(magnet:String):String? {
        val hash=CloudTorrentPolicy.infoHash(magnet)?:return null
        if(hash.length==40)return hash.lowercase(java.util.Locale.ROOT)
        if(hash.length!=32)return null
        val alphabet="ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        val bytes=java.io.ByteArrayOutputStream(20)
        var value=0
        var bits=0
        for(letter in hash){
            val digit=alphabet.indexOf(letter)
            if(digit<0)return null
            value=(value shl 5) or digit
            bits+=5
            if(bits>=8){
                bits-=8
                bytes.write((value shr bits) and 255)
                value=value and ((1 shl bits)-1)
            }
        }
        return bytes.toByteArray().takeIf{it.size==20}
            ?.joinToString(""){"%02x".format(it)}
    }
    /**
     * Metadata caches reduce risky peer/JNI metadata sessions, but are
     * UNTRUSTED. The exact SHA-1 of the raw info dictionary must match the
     * selected magnet before a file selection is offered.
     */
    private fun cachedDescriptor(context:Context,hash:String):ByteArray? {
        val urls=listOf(
            "https://torrage.info/torrent.php?h="+hash.uppercase(java.util.Locale.ROOT),
            "https://itorrents.net/torrent/"+
                hash.uppercase(java.util.Locale.ROOT)+".torrent"
        )
        for(url in urls){
            val connection=runCatching{
                com.asterion.videoflow.NetworkRoute.bindAcquisition(context,url).open(url)
            }.getOrNull()?:continue
            try{
                connection.connectTimeout=7_000
                connection.readTimeout=9_000
                connection.instanceFollowRedirects=false
                connection.setRequestProperty("Accept","application/x-bittorrent")
                connection.setRequestProperty("User-Agent","AsterionDownloader/1.3")
                if(connection.responseCode!=200)continue
                if(connection.contentLengthLong>=0&&!TorrentDescriptorBudget.allows(connection.contentLengthLong))continue
                val source=connection.inputStream
                val input=if(connection.contentEncoding.equals("gzip",true))
                    java.util.zip.GZIPInputStream(source) else source
                val output=java.io.ByteArrayOutputStream()
                input.use { stream ->
                    val block=ByteArray(16_384)
                    val deadline=android.os.SystemClock.elapsedRealtime()+15_000L
                    while(true){
                        if(Thread.currentThread().isInterrupted ||
                            android.os.SystemClock.elapsedRealtime()>=deadline)
                            throw java.io.IOException("Metadata cache read timed out")
                        val count=stream.read(block)
                        if(count<0)break
                        if(!TorrentDescriptorBudget.allows(output.size().toLong()+count))
                            throw java.io.IOException("Metadata exceeds size limit")
                        output.write(block,0,count)
                    }
                }
                val candidate=output.toByteArray()
                val manifest=BencodedTorrentManifest.parse(candidate)
                if(manifest.infoHashHex.equals(hash,true))return candidate
            }catch(_:Exception){
                // The cache is not authoritative. Continue to the next
                // HTTPS source, then use the guarded native path if necessary.
            }finally{connection.disconnect()}
        }
        return null
    }
    fun prepareMagnet(a:Activity,magnet:String,folder:String,
                      ownerReviewed:Boolean=false,onState:(String)->Unit={}) {
        if(!(magnet.startsWith("magnet:?xt=urn:btih:",true) ||
                magnet.startsWith("magnet:?xt=urn:btmh:",true))){
            onState("Invalid magnet info hash")
            Toast.makeText(a,"Invalid magnet info hash",Toast.LENGTH_LONG).show()
            return
        }
        val hash=normalizedHexInfoHash(magnet)
        val request=requestKey(magnet)
        if(!claimRequest(request,android.os.SystemClock.elapsedRealtime())){
            onState("Already retrieving this release's file list")
            Toast.makeText(a,"Already retrieving this release's file list",
                Toast.LENGTH_SHORT).show()
            return
        }
        // Reopen a previously authenticated, validated local descriptor
        // immediately. The pointer is advisory; the manifest and exact hash
        // were verified when stored, never from untrusted search poster data.
        if(hash!=null){
            val pointer=File(root(a),"cache-$hash.pointer")
            val existing=runCatching{pointer.readText().trim()}.getOrNull()
            if(existing!=null && idPattern.matches(existing)){
                val descriptor=File(root(a),"$existing.torrent")
                val manifest=File(root(a),"$existing.manifest.json")
                val validated=runCatching {
                    descriptor.isFile && manifest.isFile &&
                        cachedDescriptorMatchesJob(descriptor.readBytes(),existing,hash) &&
                        JSONObject(manifest.readText()).optString("id")==existing
                }.getOrDefault(false)
                if(validated){
                    val opened=runCatching{showPreparedFiles(a,existing,folder,onState)}
                    if(opened.isSuccess){
                        releaseRequest(request)
                        return
                    }
                }
                // Previously a corrupt/stale cached manifest returned here,
                // leaving FILES taps inert. Preserve the original files but
                // discard only the advisory pointer and retry genuine metadata.
                runCatching{pointer.delete()}
            }
        }
        onState("Retrieving verified file metadata")
        Toast.makeText(a,"Checking authenticated torrent metadata cache first",
            Toast.LENGTH_LONG).show()
        kotlin.concurrent.thread(name="asterion-torrent-https-metadata"){
            val bytes=hash?.let{cachedDescriptor(a.applicationContext,it)}
            a.runOnUiThread {
                if(a.isFinishing || a.isDestroyed){
                    releaseRequest(request)
                    return@runOnUiThread
                }
                if(bytes!=null){
                    releaseRequest(request)
                    prepareDescriptor(a,bytes,folder,onState)
                    val descriptorId=id(bytes)
                    if(hash!=null &&
                        File(root(a),"$descriptorId.manifest.json").isFile)
                        runCatching{File(root(a),"cache-$hash.pointer")
                            .writeText(descriptorId)}
                    return@runOnUiThread
                }
                val safety=TorrentSafetyGate.assess(a)
                if(!safety.allowed){
                    releaseRequest(request)
                    onState("File list unavailable · "+safety.reason)
                    val dialog=AlertDialog.Builder(a)
                        .setTitle("Torrent device-safety hold")
                        .setMessage(safety.reason+
                            "\nNo validated cached file list was available.")
                        .setNegativeButton("Keep paused",null)
                    if(TorrentSafetyGate.incidentHold(a))
                        dialog.setPositiveButton("Retry isolated torrent"){_,_->
                            val reviewed=runCatching{
                                TorrentSafetyGate.ownerReviewedRetry(a)
                            }.getOrElse{TorrentSafetyGate.Admission(
                                false,it.message?:"Cannot acknowledge incident")}
                            if(reviewed.allowed)
                                prepareMagnet(a,magnet,folder,ownerReviewed=true,onState=onState)
                            else AlertDialog.Builder(a)
                                .setTitle("Torrent remains paused")
                                .setMessage(reviewed.reason)
                                .setPositiveButton("Close",null).show()
                        }
                    dialog.show()
                    return@runOnUiThread
                }
                val intent=Intent(a,TorrentTransferService::class.java).apply{
                    action=TorrentTransferService.PREPARE_MAGNET
                    putExtra("magnet",magnet)
                    putExtra("folder",folder)
                    putExtra(TorrentTransferService.OWNER_REVIEWED_RETRY,
                        ownerReviewed)
                    putExtra(RECEIVER,callback(a,folder,request,onState))
                }
                runCatching{a.startForegroundService(intent)}
                    .onSuccess{
                        onState("Waiting for verified peer metadata")
                        Toast.makeText(a,"Waiting for peer metadata (up to 100 seconds)",
                            Toast.LENGTH_LONG).show()
                    }
                    .onFailure{
                        releaseRequest(request)
                        onState("Torrent metadata unavailable: "+(it.message?:"worker could not start"))
                        AlertDialog.Builder(a).setTitle("Torrent engine unavailable")
                            .setMessage(it.message?:"Android could not start torrent metadata")
                            .setPositiveButton("Close",null).show()
                    }
            }
        }
    }
    fun prepareDescriptor(a:Activity,bytes:ByteArray,folder:String,onState:(String)->Unit={}) {
        // Descriptor inspection is ordinary bounded bencode parsing and
        // must not start libtorrent/JNI. A previous device-wide crash during
        // a native request cannot prevent safe local file-tree inspection.
        runCatching {
            require(folder in setOf("Games","Books","Videos","Assets")){
                "Unknown torrent destination"
            }
            val hash=id(bytes)
            val manifest=File(root(a),"$hash.manifest.json")
            // A cached file chooser without its original descriptor can
            // never start an actual transfer; reconstruct both atomically.
            val descriptor=File(root(a),"$hash.torrent")
            // Never trust the presence of old files alone: a crash can leave
            // a valid descriptor beside a stale/corrupt chooser manifest.
            // In that case regenerate the index from the selected descriptor
            // rather than giving the owner a permanently broken FILES action.
            val reusable=manifest.isFile && descriptor.isFile && runCatching {
                descriptor.readBytes().contentEquals(bytes) &&
                    JSONObject(manifest.readText()).let{cached->
                        cached.optString("id")==hash &&
                            cached.optJSONArray("files")?.length()
                                ?.let{it in 1..20_000}==true
                    }
            }.getOrDefault(false)
            if(reusable && runCatching{
                showPreparedFiles(a,hash,folder,onState)
            }.isSuccess)return
            val inspected=BencodedTorrentManifest.parse(bytes)
            val names=inspected.files.map{it.path}
            if(folder=="Games")require(GameTorrentPolicy.hasGamePayload(names)){
                "This torrent contains no identifiable game files"
            }
            val payload=JSONObject().apply{
                put("id",hash)
                put("name",inspected.name)
                put("files",JSONArray().apply{
                    for(file in inspected.files)put(JSONObject().apply{
                        put("path",file.path)
                        put("size",file.size)
                    })
                })
            }.toString()
            // AtomicFile is used for both descriptor and manifest so an
            // interrupted write never exposes a half-valid file list.
            fun writeAtomic(file:File,source:ByteArray){
                val atomic=android.util.AtomicFile(file)
                val output=atomic.startWrite()
                try{
                    output.write(source)
                    atomic.finishWrite(output)
                }catch(t:Throwable){
                    atomic.failWrite(output)
                    throw t
                }
            }
            writeAtomic(File(root(a),"$hash.torrent"),bytes)
            writeAtomic(manifest,payload.toByteArray(Charsets.UTF_8))
            showPreparedFiles(a,hash,folder,onState)
        }.onFailure{
            onState("File list unavailable: "+(it.message?:"invalid metadata"))
            AlertDialog.Builder(a).setTitle("Torrent file-list error")
                .setMessage(it.message?:"Unable to inspect selected torrent")
                .setPositiveButton("Close",null).show()
        }
    }
    /** Runs only inside TorrentTransferService's :torrent process. */
    fun prepareInTorrentProcess(context:Context,action:String,
                                intent:Intent,folder:String):String {
        require(folder in setOf("Games","Books","Videos","Assets")){
            "Unknown torrent destination"
        }
        val bytes=when(action){
            TorrentTransferService.PREPARE_MAGNET->{
                val magnet=intent.getStringExtra("magnet").orEmpty()
                require(magnet.startsWith("magnet:?xt=urn:btih:",true) ||
                    magnet.startsWith("magnet:?xt=urn:btmh:",true)){
                    "Invalid magnet"
                }
                val session=TorrentTransfers.session(context)
                val result=session.fetchMagnet(magnet,100,context.cacheDir)
                TorrentTransfers.checkRoute(context)
                result?:error("No reachable peers supplied torrent metadata")
            }
            TorrentTransferService.PREPARE_DESCRIPTOR->{
                val hash=checkId(intent.getStringExtra("job").orEmpty())
                File(root(context),"$hash.torrent").readBytes().also{
                    require(id(it)==hash){"Torrent descriptor was changed"}
                }
            }
            else->error("Unknown torrent metadata request")
        }
        require(bytes.size>=33 && TorrentDescriptorBudget.allows(bytes.size.toLong())){"Invalid torrent descriptor size"}
        // Pure JVM bounded validation precedes the libtorrent JNI parser,
        // including when metadata came from magnet peers rather than an
        // already-validated user-selected .torrent. Keep unsafe paths,
        // symbolic links and v2-only descriptors out of native file lists.
        val checked=BencodedTorrentManifest.parse(bytes)
        require(checked.files.size in 1..20_000){"Invalid torrent file count"}
        if(action==TorrentTransferService.PREPARE_MAGNET){
            val requested=normalizedHexInfoHash(intent.getStringExtra("magnet").orEmpty())
                ?:error("Unsupported magnet identity; a v1 info hash is required")
            require(checked.infoHashHex.equals(requested,true)){
                "Peer metadata does not match the requested torrent"
            }
        }
        val hash=id(bytes)
        val file=File(root(context),"$hash.torrent")
        if(!file.exists())file.writeBytes(bytes)
        val info=TorrentInfo(bytes)
        require(info.isValid() && info.numFiles()==checked.files.size){
            "Native torrent file list disagreed with the bounded descriptor"
        }
        val list=info.files()
        val entries=(0 until info.numFiles()).map{i->list.filePath(i)}
        require(checked.files.indices.all{i->
            checked.files[i].path==entries[i] && checked.files[i].size==list.fileSize(i)
        }){"Native file ordering or lengths disagree with the verified descriptor"}
        if(folder=="Games")require(GameTorrentPolicy.hasGamePayload(entries)){
            "This torrent contains no identifiable game files"
        }
        val serialized=JSONObject().apply{
            put("id",hash)
            put("name",info.name())
            put("files",JSONArray().apply{
                for(i in entries.indices)put(JSONObject().apply{
                    put("path",entries[i])
                    put("size",list.fileSize(i))
                })
            })
        }
        val part=File(root(context),"$hash.manifest.part")
        try{
            part.writeText(serialized.toString())
            val target=File(root(context),"$hash.manifest.json")
            if(target.exists())check(target.delete()){
                "Cannot replace stale torrent file list"
            }
            check(part.renameTo(target)){"Cannot save torrent file list"}
        }finally{part.delete()}
        return hash
    }
    /** UI rendering is pure JSON; it never loads the native torrent library. */
    private fun showPreparedFiles(a:Activity,hash:String,folder:String,onState:(String)->Unit) {
        val file=File(root(a),"${checkId(hash)}.manifest.json")
        val obj=JSONObject(file.readText())
        require(obj.getString("id")==hash){"Torrent manifest identity mismatch"}
        val list=obj.getJSONArray("files")
        require(list.length() in 1..20000){"Invalid torrent manifest"}
        val paths=(0 until list.length()).map{list.getJSONObject(it).getString("path")}
        val descriptor=File(root(a),"$hash.torrent")
        require(descriptor.isFile && descriptor.length()>=33L && TorrentDescriptorBudget.allows(descriptor.length())){
            "Original torrent descriptor missing or invalid"
        }
        val bytes=descriptor.readBytes()
        require(id(bytes)==hash){"Torrent descriptor identity mismatch"}
        val checked=BencodedTorrentManifest.parse(bytes)
        require(checked.files.size==paths.size && checked.files.indices.all{i->
            checked.files[i].path==paths[i] &&
                checked.files[i].size==list.getJSONObject(i).getLong("size")
        }){"Cached file list disagrees with the original descriptor"}
        if(folder=="Games")require(GameTorrentPolicy.hasGamePayload(paths)){
            "This torrent contains no identifiable game files"
        }
        // The platform dialog's message panel displaced the multi-choice
        // list. Use a single recycled list with a separate live count.
        val selected=BooleanArray(paths.size){i->
            TorrentContentRisk.selectByDefault(folder,paths[i])
        }
        var ownerReviewed=false
        var submitted=false
        var waiting=false
        var uncertain=false
        var closed=false
        var closeChooser:()->Unit={}
        var freeze:(Boolean)->Unit={}
        fun startSelected(){
            if(waiting || submitted || closed)return
            if(!selected.any{it}){
                Toast.makeText(a,"Select at least one file",Toast.LENGTH_LONG).show()
                return
            }
            if(folder=="Books" && selected.indices.any{
                selected[it] && !paths[it].endsWith(".epub",true)
            }){
                Toast.makeText(a,"Books supports EPUB files",Toast.LENGTH_LONG).show()
                return
            }
            val admission=TorrentSafetyGate.assess(a)
            if(!admission.allowed){
                onState("Transfer paused · "+admission.reason)
                val dialog=AlertDialog.Builder(a)
                    .setTitle("Torrent safety hold")
                    .setMessage(admission.reason)
                    .setNegativeButton("Keep paused",null)
                if(TorrentSafetyGate.incidentHold(a))
                    dialog.setPositiveButton("Retry isolated torrent"){_,_->
                        val reviewed=runCatching{
                            TorrentSafetyGate.ownerReviewedRetry(a)
                        }.getOrElse{TorrentSafetyGate.Admission(
                            false,it.message?:"Cannot acknowledge incident")}
                        if(reviewed.allowed){
                            ownerReviewed=true
                            startSelected()
                        }else AlertDialog.Builder(a)
                            .setTitle("Torrent remains paused")
                            .setMessage(reviewed.reason)
                            .setPositiveButton("Close",null).show()
                    }
                dialog.show()
                return
            }
            val indices=selected.indices.filter{selected[it]}.joinToString(",")
            // Never overwrite an active selection or cancel marker from
            // the UI process. Save this proposal separately even when the
            // OS may refuse the worker launch. Only its digest crosses IPC.
            val choice=try{
                TorrentSelectionReceipt(hash,folder,paths.size,indices,
                    TorrentTransfers.cancellationStamp(a,hash)).also{TorrentPendingChoice.save(a,it)}
            }catch(e:Exception){
                onState("No request sent: "+(e.message?:"Could not save the selection"))
                Toast.makeText(a,"Selection not saved. Check storage and retry.",Toast.LENGTH_LONG).show()
                return
            }
            val handler=Handler(Looper.getMainLooper())
            var settled=false
            val timeout=Runnable{
                if(!settled){
                    settled=true;waiting=false;uncertain=true
                    if(!a.isDestroyed&&!a.isFinishing&&!closed){
                        freeze(false)
                        onState("Admission unconfirmed. Check Downloads before retrying.")
                        Toast.makeText(a,"No worker receipt. Check Downloads before retrying.",Toast.LENGTH_LONG).show()
                    }
                }
            }
            val receiver=object:ResultReceiver(handler){
                override fun onReceiveResult(resultCode:Int,data:Bundle?){
                    if(settled)return
                    settled=true;waiting=false;handler.removeCallbacks(timeout)
                    if(a.isFinishing||a.isDestroyed||closed)return
                    freeze(false)
                    if(resultCode==1 && choice.matches(data?.getString("job"),data?.getString("choice"))){
                        submitted=true
                        val message="${choice.chosen.size} files · "+
                            if(data?.getBoolean("deferred")==true)"queued behind current work" else "worker accepted selection"
                        onState("$message · transfer not yet verified")
                        closeChooser()
                        Toast.makeText(a,"$message. Check Downloads for verified bytes.",Toast.LENGTH_LONG).show()
                    }else{
                        uncertain=resultCode!=0
                        val reason=if(uncertain)"Worker receipt did not match. Check Downloads."
                            else data?.getString("error")?:"The selection was not admitted"
                        onState(reason)
                        AlertDialog.Builder(a).setTitle("Check file selection").setMessage(reason)
                            .setPositiveButton("Close",null).show()
                    }
                }
            }
            waiting=true;uncertain=false;freeze(true)
            onState("Waiting for the isolated worker to confirm ${choice.chosen.size} files")
            handler.postDelayed(timeout,20_000L)
            try{
                checkNotNull(a.startForegroundService(Intent(a,TorrentTransferService::class.java).apply{
                    action=TorrentTransferService.ADD
                    putExtra("job",hash)
                    putExtra("choice",choice.token())
                    putExtra(RECEIVER,receiver)
                    putExtra(TorrentTransferService.OWNER_REVIEWED_RETRY,ownerReviewed)
                })){"Torrent worker unavailable"}
            }catch(e:Exception){
                receiver.send(0,Bundle().apply{putString("error",e.message?:"Worker launch denied")})
            }
        }
        if(a.isFinishing||a.isDestroyed)return
        val body=android.widget.LinearLayout(a).apply{
            orientation=android.widget.LinearLayout.VERTICAL
            val pad=(18*resources.displayMetrics.density).toInt()
            setPadding(pad,0,pad,0)
        }
        val count=android.widget.TextView(a).apply{
            textSize=14f
            setPadding(0,8,0,8)
        }
        fun refreshCount(){
            val chosen=selected.count{it}
            val size=selected.indices.fold(0L){total,i->
                if(selected[i])Math.addExact(total,checked.files[i].size) else total
            }
            count.text="$chosen / ${paths.size} selected · "+android.text.format.Formatter.formatFileSize(a,size)
        }
        val files=android.widget.ListView(a).apply{
            choiceMode=android.widget.AbsListView.CHOICE_MODE_MULTIPLE
            dividerHeight=1
            adapter=object:android.widget.BaseAdapter(){
                override fun getCount()=paths.size
                override fun getItem(position:Int)=paths[position]
                override fun getItemId(position:Int)=position.toLong()
                override fun hasStableIds()=true
                override fun getView(position:Int,recycled:android.view.View?,parent:android.view.ViewGroup):android.view.View{
                    val row=(recycled as? android.widget.CheckedTextView)
                        ?:a.layoutInflater.inflate(android.R.layout.simple_list_item_multiple_choice,parent,false) as android.widget.CheckedTextView
                    val risk=TorrentContentRisk.reviewReason(paths[position])
                    row.text=(if(risk!=null)"Review: $risk\n" else "")+paths[position]+"\n"+
                        android.text.format.Formatter.formatFileSize(a,checked.files[position].size)
                    row.isChecked=selected[position]
                    row.maxLines=Int.MAX_VALUE
                    row.ellipsize=null
                    return row
                }
            }
            for(i in selected.indices)if(selected[i])setItemChecked(i,true)
            setOnItemClickListener{_,_,index,_->
                selected[index]=isItemChecked(index)
                refreshCount()
            }
        }
        body.addView(count,android.widget.LinearLayout.LayoutParams(-1,-2))
        val prior=runCatching{TorrentPendingChoice.read(a,hash)}.getOrNull()
            ?.takeIf{it.folder==folder && it.count==paths.size}
        val restore=prior?.let{choice->
            android.widget.Button(a).apply{
                text="Restore last choice · ${choice.chosen.size} files"
                setOnClickListener{
                    files.clearChoices();selected.fill(false)
                    choice.chosen.forEach{index->selected[index]=true;files.setItemChecked(index,true)}
                    files.invalidateViews();refreshCount()
                }
            }.also{body.addView(it,android.widget.LinearLayout.LayoutParams(-1,-2))}
        }
        // Use the available screen extent rather than a message-only dialog.
        val height=(a.resources.displayMetrics.heightPixels*.52f).toInt()
        body.addView(files,android.widget.LinearLayout.LayoutParams(-1,height))
        refreshCount()
        val chooser=AlertDialog.Builder(a)
            .setTitle(obj.optString("name").ifBlank{"Select torrent files"})
            .setView(body)
            .setPositiveButton("Download selected",null)
            .setNegativeButton("Cancel",null)
            .create()
        closeChooser={chooser.dismiss()}
        freeze={pending->
            files.isEnabled=!pending
            restore?.isEnabled=!pending
            chooser.getButton(AlertDialog.BUTTON_POSITIVE)?.apply{
                isEnabled=!pending
                text=if(pending)"Confirming…" else "Download selected"
            }
            chooser.getButton(AlertDialog.BUTTON_NEGATIVE)?.text=if(pending||uncertain)"Close" else "Cancel"
        }
        chooser.setOnShowListener{
            onState("Verified file list · ${paths.size} files")
            chooser.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{startSelected()}
        }
        chooser.setOnDismissListener{
            closed=true
            if(!submitted)onState(if(waiting||uncertain)"Selection submitted · check Downloads for admission"
                else "File selection closed · no new transfer confirmed")
        }
        chooser.show()

    }
}
