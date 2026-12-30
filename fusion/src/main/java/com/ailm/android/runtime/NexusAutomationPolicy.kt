package com.ailm.android.runtime

import android.content.Context

/** Owner's single durable Automation policy. This is intentionally separate
 * from application-wide power, Download, Astra and manual viewer actions.
 * All functional switches are true by default, and disabling the master
 * does not erase any independent choice, work cursor or retained proof. */
object NexusAutomationPolicy {
    enum class Feature { RECOGNITION, ORGANIZATION, DUPLICATES, JUNK, LOW_RATING }
    data class State(val master:Boolean,val enabledFeatures:Set<Feature>){
        fun selected(feature:Feature)=feature in enabledFeatures
        fun permits(feature:Feature)=master&&selected(feature)
    }
    private val lock=Any()
    @Volatile private var wake:((Context,Feature?)->Unit)?=null
    private fun prefs(c:Context)=c.applicationContext.getSharedPreferences("nexus_automation_policy_v1",Context.MODE_PRIVATE)
    private fun key(feature:Feature)="feature_"+feature.name.lowercase(java.util.Locale.ROOT)
    internal fun readPersisted(read:(String)->Boolean):State=
        State(read("master"),Feature.entries.filterTo(linkedSetOf()){read(key(it))})
    internal fun changePersisted(read:(String)->Boolean,write:(String,Boolean)->Boolean,feature:Feature?,value:Boolean):Boolean{
        val k=feature?.let(::key)?:"master"
        if(read(k)==value)return false
        check(write(k,value)){"Automation control was not saved"}
        return true
    }
    fun state(c:Context):State=synchronized(lock){
        val saved=prefs(c)
        readPersisted{saved.getBoolean(it,true)}
    }
    fun masterEnabled(c:Context)=synchronized(lock){prefs(c).getBoolean("master",true)}
    fun enabled(c:Context,feature:Feature)=synchronized(lock){
        val saved=prefs(c)
        saved.getBoolean("master",true)&&saved.getBoolean(key(feature),true)
    }
    /** The host wakes only the relevant existing producers after a durable
     * enable. Disabling uses the same policy at their mutation/inference
     * fences, not a cancellation of unrelated application operations. */
    fun installWake(onEnabled:(Context,Feature?)->Unit){wake=onEnabled}
    fun setMaster(c:Context,value:Boolean):State=change(c,null,value)
    fun setFeature(c:Context,feature:Feature,value:Boolean):State=change(c,feature,value)
    private fun change(c:Context,feature:Feature?,value:Boolean):State{
        val app=c.applicationContext
        val changed=synchronized(lock){
            val saved=prefs(app)
            changePersisted({saved.getBoolean(it,true)},{key,value->saved.edit().putBoolean(key,value).commit()},feature,value)
        }
        if(changed&&value&&masterEnabled(app))runCatching{wake?.invoke(app,feature)}
        return state(app)
    }
}
