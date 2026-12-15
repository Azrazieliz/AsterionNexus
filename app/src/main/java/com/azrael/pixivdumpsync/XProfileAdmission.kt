package com.azrael.pixivdumpsync

import android.app.Activity
import android.content.Context

/** Save only a verified numeric identity, not a syntactically valid handle.
 * The existing public profile reader does not require an X sign-in or use
 * any retained Following observation as transfer authority. */
internal object XProfileAdmission {
    fun save(context:Context,address:String,live:Boolean,history:Boolean):String{
        val app=context.applicationContext
        val profile=requireNotNull(XProfileUrlPolicy.parse(address)){"Choose a complete X profile"}
        check(AppPower.enabled(app)){"Resume downloads before checking public profiles"}
        val observed=try{XPhotoEngine.observeProfile(profile.handle)}catch(e:Exception){
            throw IllegalStateException("Could not confirm this public X profile. Check the handle and try again.",e)
        }
        check(AppPower.enabled(app)&&!Thread.currentThread().isInterrupted){"Profile check interrupted"}
        val source=XPhotoQueue(app).use{it.retainVerifiedProfile(profile,observed,live,history)}
        runCatching{CreatorNames.remember(app,"@"+observed.handle,"X",true)}
        if(live||history){
            XPhotoScheduler.ensure(app)
            XPhotoEngine.startSelectedProfile(app,source,history,live)
        }
        return source
    }

    /** Only used by buttons which explicitly name both operations. */
    fun followAndBackfill(a:Activity,address:String,report:(String)->Unit,refresh:()->Unit){
        val selected=XProfileUrlPolicy.parse(address)
        if(selected==null){report("Enter a public X handle or profile link");return}
        report("Checking @"+selected.handle)
        kotlin.concurrent.thread(name="nexus-x-profile-admission"){
            val result=runCatching{save(a.applicationContext,selected.canonical,true,true)}
            a.runOnUiThread{
                if(a.isFinishing||a.isDestroyed)return@runOnUiThread
                report(if(result.isSuccess)"Following @"+selected.handle+" · history requested"
                    else "Could not confirm the X watch. Check the profile and activity before retrying.")
                refresh()
            }
        }
    }
}
