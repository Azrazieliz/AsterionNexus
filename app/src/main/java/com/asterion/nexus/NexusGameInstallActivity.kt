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
import com.openlocal.office.core.FgPermanentStorage
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** An install is an explicit device action, not an acquisition, production
 * operation, or permission to replace any cloud work. Only a current,
 * independently verified, single complete APK is eligible. Bundles and
 * ambiguous split sets must not be renamed into APKs or partly installed. */
internal object NexusGameInstall {
    data class Admission(val id:String,val member:String,val receipt:NexusDownloadV11Contract.Receipt)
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
            val member=standaloneMember(work)?:return@use null
            if(store.status(id).state!="complete")return@use null
            val receipt=store.memberReceipts(id,member.id).singleOrNull()?:return@use null
            if(!exact(member,receipt,account))return@use null
            Admission(id,member.id,receipt)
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

    fun open(c:Context,admission:Admission){
        c.startActivity(Intent(c,NexusGameInstallActivity::class.java)
            .putExtra("work",admission.id).putExtra("sha",admission.receipt.sha256)
            .putExtra("remote",admission.receipt.remoteId).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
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
            val apk=File(dir,"verified.apk").canonicalFile.also{require(it.parentFile==dir)}
            temporary=apk
            require(admission.receipt.bytes<=NexusPhoneBudget.spendable(dir)/2){"Not enough temporary storage to prepare this Android package"}
            NexusDownloadV11Publication.restore(c,admission.receipt,apk,stop)
            active()
            require(apk.isFile&&apk.length()==admission.receipt.bytes)
            check(NexusGameInstall.admission(c,admission.id)==admission){"Game receipt changed while preparing"}
            @Suppress("DEPRECATION")
            val flags=PackageManager.GET_META_DATA or (if(Build.VERSION.SDK_INT>=28)
                PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES)
            @Suppress("DEPRECATION")
            val info=checkNotNull(c.packageManager.getPackageArchiveInfo(apk.absolutePath,flags)){
                "Android could not read this APK. The retained original was not changed."
            }
            @Suppress("DEPRECATION")
            val signed=if(Build.VERSION.SDK_INT>=28)info.signingInfo?.apkContentsSigners?.isNotEmpty()==true
                else info.signatures?.isNotEmpty()==true
            require(signed&&info.packageName.isNotBlank()&&info.packageName!=c.packageName){
                "Not a signed independent application package"
            }
            require(info.splitNames.isNullOrEmpty()&&info.applicationInfo?.metaData?.getBoolean("com.android.vending.splits.required",false)!=true){
                "The package requires additional APK splits. No partial installation was attempted."
            }
            val params=PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                .apply{
                    setAppPackageName(info.packageName)
                    setSize(admission.receipt.bytes)
                    if(Build.VERSION.SDK_INT>=31)setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
                }
            val id=installer.createSession(params);sessionId=id
            installer.openSession(id).use{session->
                session.openWrite("base.apk",0,admission.receipt.bytes).use{output->
                    val digest=MessageDigest.getInstance("SHA-256")
                    var count=0L
                    apk.inputStream().use{input->
                        val buffer=ByteArray(128*1024)
                        while(true){
                            active()
                            val n=input.read(buffer);if(n<0)break
                            count=Math.addExact(count,n.toLong());require(count<=admission.receipt.bytes)
                            output.write(buffer,0,n);digest.update(buffer,0,n)
                        }
                    }
                    require(count==admission.receipt.bytes&&digest.digest().joinToString(""){"%02x".format(it)}==admission.receipt.sha256){
                        "APK bytes changed during staging"
                    }
                    session.fsync(output)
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
        val app=applicationContext
        worker=Thread({
            try{
                val admitted=checkNotNull(NexusGameInstall.admission(app,work)){"No current verified standalone Android APK"}
                require(admitted.receipt.sha256==sha&&admitted.receipt.remoteId==remote){"The verified game changed. Reopen its current entry."}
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
