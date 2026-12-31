package com.asterion.nexus

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import com.openlocal.office.core.FgPermanentStorage
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** An install is an explicit device action, not an acquisition, production
 * operation, or permission to replace any cloud work. Only a current,
 * independently verified APK or publisher-declared exact base+required
 * split roster is eligible. Bundles and ambiguous variants must not be
 * renamed into APKs or partly installed. */
internal object NexusGameInstall {
    data class Part(val member:String,val receipt:NexusDownloadV11Contract.Receipt)
    data class Admission(val id:String,val parts:List<Part>){
        init{require(parts.isNotEmpty()&&parts.map{it.member}.distinct().size==parts.size)}
        val receipt get()=parts.first().receipt
        val rosterSha:String get()=NexusCorpusProtocol.digest(JSONArray(parts.map{p->
            JSONArray().put(p.member).put(p.receipt.account).put(p.receipt.remoteId)
                .put(p.receipt.path).put(p.receipt.sha256).put(p.receipt.bytes).put(p.receipt.checksum)
        }).toString())
    }
    private const val APK="application/vnd.android.package-archive"
    private val stageBusy=AtomicBoolean(false)

    internal fun standaloneMember(work:NexusDownloadV11Contract.Work):NexusDownloadV11Contract.Member? =
        work.members.singleOrNull()?.takeIf{
            work.completeInventory&&
                (work.module=="Games"&&(it.destinationModule==null||it.destinationModule=="Games")||
                    work.module=="Torrents"&&it.destinationModule=="Games")&&
                it.name.endsWith(".apk",true)&&
                it.mime.lowercase(java.util.Locale.ROOT) in setOf(APK,"application/octet-stream","application/zip","application/x-zip-compressed")
        }

    /** No filename/ABI selection heuristic: the publisher's already
     * resolved exact package dependencies must coincide with all non-base
     * APKs in the complete selected roster. A mixed descriptor, duplicate,
     * alternative variant, unbound dependency or OBB cannot qualify. */
    internal fun packageRoster(work:NexusDownloadV11Contract.Work):List<NexusDownloadV11Contract.Member>?{
        standaloneMember(work)?.let{return listOf(it)}
        if(work.module!="Games"||!work.completeInventory||work.members.size<2)return null
        val fact=runCatching{JSONObject(work.metadata)}.getOrNull()?:return null
        if(!fact.optBoolean("dependencyDeclarationsResolved"))return null
        val members=work.members
        if(members.any{m->
                m.destinationModule!=null&&m.destinationModule!="Games"||
                !m.name.endsWith(".apk",true)||!m.relativePath.endsWith(".apk",true)||
                m.mime.lowercase(java.util.Locale.ROOT) !in setOf(APK,"application/octet-stream","application/zip","application/x-zip-compressed")||
                m.sha256?.matches(Regex("[0-9a-f]{64}"))!=true||m.bytes?.let{it>0}!=true
            })return null
        if(members.map{it.id}.distinct().size!=members.size||
            members.map{it.sha256}.distinct().size!=members.size||
            members.map{it.name.lowercase(java.util.Locale.ROOT)}.distinct().size!=members.size)return null
        val base=members.singleOrNull{m->m.name.equals("base.apk",true)&&
            m.relativePath.substringAfterLast('/').equals("base.apk",true)}?:return null
        val splits=members.filter{it.id!=base.id}.associateBy{it.id}
        val deps=fact.optJSONArray("resolvedDependencies")?:return null
        if(deps.length()!=splits.size)return null
        val observed=hashSetOf<String>()
        for(i in 0 until deps.length()){
            val dep=deps.optJSONObject(i)?:return null
            val member=splits[dep.optString("memberId")]?:return null
            if(dep.optString("scope")!="package"||!dep.optBoolean("requiredRelativePath")||
                dep.optBoolean("optional")||dep.optBoolean("alternative")||
                dep.has("required")&&!dep.optBoolean("required")||
                dep.optString("sha256")!=member.sha256||!observed.add(member.id))return null
        }
        if(observed!=splits.keys)return null
        return listOf(base)+splits.values.sortedBy{it.relativePath}
    }

    internal fun exact(member:NexusDownloadV11Contract.Member,receipt:NexusDownloadV11Contract.Receipt,account:String):Boolean =
        account.isNotBlank()&&receipt.account==account&&receipt.remoteId>0&&receipt.bytes>0&&
            receipt.path.endsWith(".apk",true)&&receipt.sha256.matches(Regex("[0-9a-f]{64}"))&&
            (member.bytes==null||member.bytes==receipt.bytes)&&
            (member.sha256==null||member.sha256.equals(receipt.sha256,true))

    fun admission(c:Context,id:String):Admission?{
        val account=FgPermanentStorage.current(c)?.browser.orEmpty()
        if(account.isBlank())return null
        return NexusDownloadV11Store(c).use{store->
            val work=store.work(id)?:return@use null
            val members=packageRoster(work)?:return@use null
            if(store.status(id).state!="complete")return@use null
            val parts=members.map{member->
                val receipt=store.memberReceipts(id,member.id).singleOrNull()?:return@use null
                if(!exact(member,receipt,account))return@use null
                Part(member.id,receipt)
            }
            if(parts.map{it.receipt.remoteId}.distinct().size!=parts.size)return@use null
            Admission(id,parts)
        }
    }

    private fun root(c:Context)=File(c.cacheDir,"nexus-game-install").canonicalFile.also{
        require(it.parentFile==c.cacheDir.canonicalFile)
    }

    /** Reclaim only our own abandoned temporary original, never a cloud
     * object or another module's cache. Called from ordinary Download entry
     * and installation, without disturbing an active staging operation. */
    fun cleanup(c:Context){
        if(!stageBusy.compareAndSet(false,true))return
        try{
            val dir=root(c)
            if(dir.exists())dir.deleteRecursively()
        }finally{stageBusy.set(false)}
    }

    /** Ordinary Gallery opening offers installation only after the actual
     * selected remote object has a current complete Game publication. This
     * avoids listing game package internals or silently installing an APK. */
    @JvmStatic fun offerSelected(activity:Activity,uri:Uri,title:String){
        val pending=android.app.ProgressDialog(activity).apply{
            setMessage("Checking the selected game…");setCancelable(true)
        }
        val cancelled=AtomicBoolean(false)
        pending.setOnCancelListener{cancelled.set(true)}
        pending.show()
        Thread({
            val result=runCatching{
                val app=activity.applicationContext
                val scoped=com.openlocal.office.core.FgTeraboxDocumentsProvider.scopedFile(uri)
                val cloud=com.openlocal.office.core.FgTeraboxClient.forScope(app,scoped.scope)
                cloud.requireScope(scoped.scope)
                val pin=NexusViewerOriginalPin().bind(scoped.scope,scoped.path,scoped.size,
                    com.openlocal.office.core.FgTeraboxDocumentsProvider.revisionForUri(uri),cloud.selectedFileMetadata(scoped.path))
                cloud.requireScope(scoped.scope)
                require(pin.hasChecksum){"Selected file has no verified checksum"}
                val bindings=NexusDownloadV11Store(app).use{store->
                    store.acquiredNamingBindings(pin.account,pin.revision.objectId,pin.revision.path,pin.revision.size,pin.md5)
                        .filter{it.module=="Games"}.map{it.work}.distinct()
                }
                // Refuse ambiguous publisher/install rosters. A split can
                // lead to its complete verified base+split package.
                bindings.mapNotNull{id->admission(app,id)}.filter{candidate->
                    candidate.parts.any{part->part.receipt.account==pin.account&&part.receipt.remoteId==pin.revision.objectId&&
                        part.receipt.path==pin.revision.path&&part.receipt.bytes==pin.revision.size&&part.receipt.checksum.equals(pin.md5,true)}
                }.distinctBy{it.rosterSha}.singleOrNull()
            }
            activity.runOnUiThread{
                if(activity.isDestroyed||activity.isFinishing||cancelled.get())return@runOnUiThread
                pending.dismiss()
                val choice=result.getOrNull()
                val dialog=android.app.AlertDialog.Builder(activity).setTitle(title)
                    .setMessage(if(choice==null)"No complete verified Android installation is available for this selected file. The original remains in Gallery."
                        else "Install this verified game through Android? Its Gallery files remain unchanged.")
                    .setNegativeButton("Back",null)
                if(choice!=null)dialog.setPositiveButton("Install"){_,_->open(activity,choice)}
                dialog.show()
            }
        },"nexus-gallery-game-admission").start()
    }

    fun open(c:Context,admission:Admission){
        c.startActivity(Intent(c,NexusGameInstallActivity::class.java)
            .putExtra("work",admission.id).putExtra("sha",admission.receipt.sha256)
            .putExtra("remote",admission.receipt.remoteId).putExtra("roster",admission.rosterSha).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Stage exact cloud bytes with the current account and recheck the
     * durable membership before creating and handing off a session. The
     * platform parses its archive and signing information, then owns the
     * installation verification/confirmation. No signature bypass. */
    fun prepare(c:Context,admission:Admission,stop:()->Boolean):Int{
        check(stageBusy.compareAndSet(false,true)){"Another game is being prepared"}
        var sessionId:Int?=null
        val installer=c.packageManager.packageInstaller
        var temporary:File?=null
        try{
            fun active(){if(stop())throw InterruptedException("Installation preparation stopped")}
            active()
            check(NexusGameInstall.admission(c,admission.id)==admission){"Game acquisition changed; reopen its current verified entry"}
            val dir=root(c)
            if(dir.exists())check(dir.deleteRecursively()){"Could not release previous temporary installation files"}
            check(dir.mkdirs()||dir.isDirectory)
            temporary=dir
            val total=admission.parts.fold(0L){n,p->Math.addExact(n,p.receipt.bytes)}
            require(total<=NexusPhoneBudget.spendable(dir)/2){"Not enough temporary storage to prepare this Android package"}
            // Flat staging names do not affect the publisher's original
            // paths or Android split identities (which come from manifests).
            // Preserve all actual members, never select a guessed subset.
            val apks=admission.parts.mapIndexed{index,part->
                active()
                val name=if(index==0)"base.apk" else "split-$index.apk"
                val apk=File(dir,name).canonicalFile.also{require(it.parentFile==dir)}
                NexusDownloadV11Publication.restore(c,part.receipt,apk,stop)
                active()
                require(apk.isFile&&apk.length()==part.receipt.bytes)
                check(NexusGameInstall.admission(c,admission.id)==admission){"Game receipt changed while preparing"}
                apk
            }
            @Suppress("DEPRECATION")
            val flags=PackageManager.GET_META_DATA or (if(Build.VERSION.SDK_INT>=28)
                PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES)
            @Suppress("DEPRECATION")
            // Current Android can parse a cluster. If that platform
            // cannot independently parse the complete directory, refuse
            // a split installation rather than falling back to the base.
            require(dir.listFiles()?.toSet()==apks.toSet()){"Unexpected package staging member"}
            val archive=if(apks.size==1)apks.single()else dir
            val info=checkNotNull(c.packageManager.getPackageArchiveInfo(archive.absolutePath,flags)){
                "Android could not validate the complete APK package. No partial installation was attempted."
            }
            @Suppress("DEPRECATION")
            val signed=if(Build.VERSION.SDK_INT>=28)info.signingInfo?.apkContentsSigners?.isNotEmpty()==true
                else info.signatures?.isNotEmpty()==true
            require(signed&&info.packageName.isNotBlank()&&info.packageName!=c.packageName){
                "Not a signed independent application package"
            }
            val splits=info.splitNames.orEmpty()
            require(splits.size==apks.size-1&&splits.toSet().size==splits.size&&
                (apks.size>1||info.applicationInfo?.metaData?.getBoolean("com.android.vending.splits.required",false)!=true)){
                "Android did not validate the complete unique split roster. No partial installation was attempted."
            }
            val params=PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                .apply{
                    setAppPackageName(info.packageName)
                    setSize(total)
                    if(Build.VERSION.SDK_INT>=31)setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
                }
            val id=installer.createSession(params);sessionId=id
            installer.openSession(id).use{session->
                for((index,apk) in apks.withIndex()){
                    val receipt=admission.parts[index].receipt
                    session.openWrite(apk.name,0,receipt.bytes).use{output->
                        val digest=MessageDigest.getInstance("SHA-256")
                        var count=0L
                        apk.inputStream().use{input->
                            val buffer=ByteArray(128*1024)
                            while(true){
                                active()
                                val n=input.read(buffer);if(n<0)break
                                count=Math.addExact(count,n.toLong());require(count<=receipt.bytes)
                                output.write(buffer,0,n);digest.update(buffer,0,n)
                            }
                        }
                        require(count==receipt.bytes&&digest.digest().joinToString(""){"%02x".format(it)}==receipt.sha256){
                            "APK bytes changed during staging"
                        }
                        session.fsync(output)
                    }
                }
            }
            active()
            check(NexusGameInstall.admission(c,admission.id)==admission){"Game moved, changed, or is no longer verified"}
            check(dir.deleteRecursively()){"Could not release the private temporary original"}
            temporary=null
            sessionId=null // ownership transfers to the explicit foreground installer
            return id
        }finally{
            // The session is a system-managed staging area, not another
            // persistent Nexus copy. Failures never alter TeraBox or Gallery.
            sessionId?.let{runCatching{installer.abandonSession(it)}}
            temporary?.let{runCatching{root(c).deleteRecursively()}}
            stageBusy.set(false)
        }
    }
}

/** No automatic launch or silent install. Owner opens this independently
 * from the current Games work; Android presents its own permission and
 * confirmation, and only its actual status can be called installed. */
class NexusGameInstallActivity:Activity(){
    private val stopped=AtomicBoolean(false)
    private var worker:Thread?=null
    private var session:Int?=null
    private var callback:PendingIntent?=null
    private var confirmation:Intent?=null
    private var resumed=false
    private var started=false
    private var committed=false
    private var confirmationLaunched=false
    private lateinit var message:TextView
    private lateinit var action:Button
    private lateinit var receiver:BroadcastReceiver
    private val statusAction by lazy{packageName+".game-install."+UUID.randomUUID()}
    private var registered=false

    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        val column=LinearLayout(this).apply{
            orientation=LinearLayout.VERTICAL
            val inset=(20*resources.displayMetrics.density).toInt();setPadding(inset,inset,inset,inset)
        }
        message=TextView(this).apply{text="Preparing verified Android game";textSize=16f}
        action=Button(this).apply{text="Continue to Android installer";isEnabled=false}
        val close=Button(this).apply{text="Close";setOnClickListener{finish()}}
        column.addView(message);column.addView(action);column.addView(close);setContentView(column)
        receiver=object:BroadcastReceiver(){
            override fun onReceive(context:Context,intent:Intent){
                if(intent.action!=statusAction||intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID,-1)!=session)return
                when(intent.getIntExtra(PackageInstaller.EXTRA_STATUS,PackageInstaller.STATUS_FAILURE)){
                    PackageInstaller.STATUS_PENDING_USER_ACTION->{
                        @Suppress("DEPRECATION")
                        val requested=intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                        if(requested==null){fail("Android did not supply its confirmation");return}
                        confirmation=requested
                        message.text="Android requires your confirmation."
                        action.text="Continue to Android installer";action.isEnabled=true
                        action.setOnClickListener{confirm()}
                        if(resumed)confirm()
                    }
                    PackageInstaller.STATUS_SUCCESS->{
                        session=null
                        message.text="Android reports that the game was installed."
                        action.isEnabled=false
                    }
                    else->{
                        session=null
                        fail(intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)?:"Android did not complete installation")
                    }
                }
            }
        }
        val filter=IntentFilter(statusAction)
        if(Build.VERSION.SDK_INT>=33)registerReceiver(receiver,filter,Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("DEPRECATION") registerReceiver(receiver,filter)
        registered=true
        offer()
    }
    private fun fail(text:String){message.text=text;action.isEnabled=false}
    override fun onResume(){super.onResume();resumed=true;if(!started)offer()}
    override fun onPause(){resumed=false;super.onPause()}
    private fun offer(){
        if(started||isFinishing)return
        if(Build.VERSION.SDK_INT>=26&&!packageManager.canRequestPackageInstalls()){
            message.text="Android requires permission to install from Nexus. Nothing has been installed."
            action.text="Open Android installation settings";action.isEnabled=true
            action.setOnClickListener{
                runCatching{startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+packageName)))}
                    .onFailure{fail("Android installation settings unavailable")}
            }
            return
        }
        started=true;action.isEnabled=false
        val work=intent.getStringExtra("work").orEmpty()
        val sha=intent.getStringExtra("sha").orEmpty()
        val remote=intent.getLongExtra("remote",-1L)
        val roster=intent.getStringExtra("roster").orEmpty()
        val app=applicationContext
        worker=Thread({
            try{
                val admitted=checkNotNull(NexusGameInstall.admission(app,work)){"No current verified Android APK package"}
                require(admitted.receipt.sha256==sha&&admitted.receipt.remoteId==remote&&admitted.rosterSha==roster){"The verified game changed. Reopen its current entry."}
                val prepared=NexusGameInstall.prepare(app,admitted){stopped.get()||Thread.currentThread().isInterrupted}
                runOnUiThread{
                    if(stopped.get()||isFinishing){
                        runCatching{packageManager.packageInstaller.abandonSession(prepared)}
                        return@runOnUiThread
                    }
                    session=prepared
                    try{
                        val result=Intent(statusAction).setPackage(packageName)
                        val flags=PendingIntent.FLAG_UPDATE_CURRENT or (if(Build.VERSION.SDK_INT>=31)PendingIntent.FLAG_MUTABLE else 0)
                        callback=PendingIntent.getBroadcast(this,prepared,result,flags)
                        message.text="Verified package prepared. Waiting for Android confirmation."
                        packageManager.packageInstaller.openSession(prepared).use{it.commit(checkNotNull(callback).intentSender)}
                        committed=true
                    }catch(failure:Exception){
                        runCatching{packageManager.packageInstaller.abandonSession(prepared)}
                        session=null;fail(failure.message?:"Android installer unavailable")
                    }
                }
            }catch(failure:Exception){
                runOnUiThread{if(!stopped.get()&&!isFinishing)fail(failure.message?:"Installation preparation failed")}
            }
        },"nexus-game-install").apply{isDaemon=true;start()}
    }
    private fun confirm(){
        if(!resumed||isFinishing)return
        val requested=confirmation?:return
        try{
            startActivity(requested)
            confirmationLaunched=true
            confirmation=null;action.isEnabled=false
        }catch(failure:Exception){fail(failure.message?:"Android confirmation unavailable")}
    }
    override fun onDestroy(){
        stopped.set(true);worker?.interrupt()
        if(registered)runCatching{unregisterReceiver(receiver)}
        // A launched system confirmation belongs to Android. An unlaunched
        // or uncommitted session must not remain a Nexus-private obligation.
        if(!committed||!confirmationLaunched)session?.let{runCatching{packageManager.packageInstaller.abandonSession(it)}}
        callback?.cancel()
        super.onDestroy()
    }
}
