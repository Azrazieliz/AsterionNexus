package com.asterion.nexus

import android.app.Instrumentation
import android.content.ContentValues
import android.content.pm.ApplicationInfo
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.compose.ui.unit.IntSize
import com.azrael.pixivdumpsync.R
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/** Exercises the actual Library repair and original-open path on disposable
 * local test data. No provider, production grant, model or inference. */
class NexusSelectedRecoveryFixture:Instrumentation(){
    private lateinit var args:Bundle

    override fun onCreate(arguments:Bundle?){
        super.onCreate(arguments)
        args=Bundle(arguments?:Bundle())
        start()
    }
    private fun status(message:String){
        sendStatus(0,Bundle().apply{putString(REPORT_KEY_STREAMRESULT,"AST_SIM: $message\n")})
    }
    override fun onStart(){
        super.onStart()
        try{
            verify()
            val pass="NEXUS_OFFLINE_EXACT_LOCAL_IMAGE_RECOVERY_PASS"
            status(pass)
            finish(0,Bundle().apply{putString("result",pass)})
        }catch(problem:Throwable){
            status("EXACT_LOCAL_IMAGE_RECOVERY_FAIL "+problem.javaClass.simpleName)
            finish(-1,Bundle().apply{putString("error",problem.stackTraceToString().take(2000))})
        }
    }

    private fun verify(){
        val c=targetContext
        require(args.keySet().filter{it.startsWith("nexus_")}.toSet()==setOf("nexus_expected_revision") &&
            c.packageName=="com.asterion.nexus.testphone1111" &&
            context.packageName==c.packageName+".test" &&
            c.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE!=0 &&
            Build.HARDWARE in setOf("ranchu","goldfish") && Build.PRODUCT.startsWith("sdk") &&
            Build.SUPPORTED_ABIS.firstOrNull()=="x86_64")
        val revision=args.getString("nexus_expected_revision").orEmpty()
        check(revision.matches(Regex("[0-9a-f]{40}"))&&c.getString(R.string.nexus_source_revision)==revision)
        val network=checkNotNull(c.getSystemService(ConnectivityManager::class.java))
        fun offline(){
            check(network.activeNetwork==null&&network.allNetworks.none{
                network.getNetworkCapabilities(it)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)!=false
            }&&Settings.Global.getInt(c.contentResolver,Settings.Global.AIRPLANE_MODE_ON,0)==1)
        }
        offline()
        val registry=NexusRegistry(c)
        require(registry.searchDevicePage("",0,1,"All").isEmpty())
        check(File(c.noBackupFilesDir,"neutral-exact-recovery-fixture.once").createNewFile())
        val image=Bitmap.createBitmap(95,39,Bitmap.Config.ARGB_8888)
        val neutral=0xff4a719c.toInt()
        val png=try{
            image.eraseColor(neutral)
            ByteArrayOutputStream().use{output->
                check(image.compress(Bitmap.CompressFormat.PNG,100,output))
                output.toByteArray()
            }
        }finally{image.recycle()}
        val sha=NexusVisualRights.hash(png)
        fun ingest(name:String,origin:String)=png.inputStream().use{
            registry.ingest(it,name,"image/png","document","device",origin,png.size.toLong(),sha)
        }
        val wanted=ingest("Neutral selected original.png","neutral:selected-recovery:exact")
        val hashOnly=NexusLibraryProvider.uriFor(c,sha)
        check(NexusSelectedLocalRecovery.select(c,hashOnly,null,null).locationId==wanted.locationId)
        val sameBytes=ingest("Neutral other registered location.png","neutral:selected-recovery:other")
        check(wanted.locationId!=sameBytes.locationId)
        check(runCatching{NexusSelectedLocalRecovery.select(c,hashOnly,null,null)}.exceptionOrNull() is IOException)
        val receipt=NexusLibraryProvider.uriForLocalReceipt(c,wanted)
        val registeredKey=wanted.registeredSelectionKey()
        val selected=NexusSelectedLocalRecovery.select(c,receipt,null,registeredKey)
        check(selected.locationId==wanted.locationId&&selected.mime=="image/png"&&selected.length==png.size.toLong())
        check(registry.verifySelectedLocalOriginal(selected))
        check(runCatching{NexusSelectedLocalRecovery.select(c,receipt.buildUpon().appendQueryParameter("location",
            sameBytes.locationId.toString()).build(),null,registeredKey)}.exceptionOrNull() is IOException)

        // The descriptor can't open a missing physical file, but the
        // repair screen can still diagnose that exact recorded location.
        val original=registry.original(selected)
        check(original.delete())
        check(NexusSelectedLocalRecovery.select(c,receipt,null,registeredKey).locationId==wanted.locationId)
        check(!registry.verifySelectedLocalOriginal(selected))
        val wrong=png.copyOf().apply{this[lastIndex]=(this[lastIndex].toInt() xor 1).toByte()}
        check(runCatching{wrong.inputStream().use{registry.recoverSelectedLocalOriginal(selected,it){true}}}
            .exceptionOrNull() is IOException)
        check(!original.exists())

        fun afterRead(change:()->Unit)=object:ByteArrayInputStream(png){
            override fun read(b:ByteArray,off:Int,len:Int):Int{
                val count=super.read(b,off,len)
                if(count<0)change()
                return count
            }
        }
        val permission=AtomicBoolean(true)
        check(runCatching{
            afterRead{permission.set(false)}.use{
                registry.recoverSelectedLocalOriginal(selected,it,permission::get)
            }
        }.exceptionOrNull() is IOException)
        check(!original.exists())

        SQLiteDatabase.openDatabase(registry.searchDatabase().path,null,SQLiteDatabase.OPEN_READWRITE).use{db->
            fun rename(name:String){
                check(db.update("locations",ContentValues().apply{put("display_name",name)},
                    "id=? AND sha256=?",arrayOf(wanted.locationId.toString(),sha))==1)
            }
            try{
                check(runCatching{
                    afterRead{rename("Neutral changed location name.png")}.use{
                        registry.recoverSelectedLocalOriginal(selected,it){true}
                    }
                }.exceptionOrNull() is IOException)
                check(!original.exists()&&registry.findLocation(sameBytes.locationId,sha)!=null)
                check(runCatching{NexusSelectedLocalRecovery.select(c,receipt,null,registeredKey)}
                    .exceptionOrNull() is IOException)
            }finally{rename(wanted.displayName)}
        }
        status("EXACT_LOCAL_RECOVERY_WRONG_BYTES_REVOKED_GRANT_AND_ROW_CHANGE_REFUSED")

        // Authenticated replacement uses the live registered original store,
        // followed by a normal content-provider reader and native image open.
        val result=png.inputStream().use{registry.recoverSelectedLocalOriginal(selected,it){true}}
        check(!result.alreadyVerified&&result.retainedDamage==null&&registry.verifySelectedLocalOriginal(selected))
        val bytes=checkNotNull(c.contentResolver.openInputStream(receipt)).use{it.readBytes()}
        check(bytes.contentEquals(png))
        val decoded=checkNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size))
        try{check(decoded.width==95&&decoded.height==39&&decoded.getPixel(47,19)==neutral)}finally{decoded.recycle()}
        NexusOriginalImage.decode(c,receipt,IntSize(128,128)).use{opened->
            check(opened.width==95&&opened.height==39)
        }
        // Repeat with damage at the same path to prove the predecessor is
        // retained; the original then opens from this same canonical URI.
        original.writeBytes(wrong)
        val recovered=png.inputStream().use{registry.recoverSelectedLocalOriginal(selected,it){true}}
        check(recovered.retainedDamage?.readBytes()?.contentEquals(wrong)==true)
        check(registry.verifySelectedLocalOriginal(selected))
        check(NexusSelectedLocalRecovery.select(c,receipt,null,registeredKey).locationId==wanted.locationId)
        offline()
        status("EXACT_LOCAL_RECOVERY_RESTORED_AND_NATIVE_OPEN_VERIFIED")
    }
}
