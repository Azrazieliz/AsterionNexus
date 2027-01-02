package com.asterion.nexus

import android.content.Context

/** WorkManager enqueue and the signed local permission are independent disk
 * transactions. Recover opted-in schedules once per exact connection epoch
 * in this process, including after reauthentication of the same account. */
internal object NexusSourceTrainingRecovery{
    private val recovered=mutableMapOf<String,String>()
    /** Ordinary autonomy can prepare independent already-approved source
     * courses, but must never manufacture source consent or revive a
     * deliberately disabled/paused profile. Each scheduler owns its exact
     * connection epoch and durable state. */
    fun adoptApprovedDefaults(c:Context):Boolean{
        if(!NexusInitiativePower.intensiveReady(c))return false
        val exact=NexusLibraryNativeTraining.exactSource("",NexusCorpusConsent.scopes(c,NexusPartnerBridge.embeddedOwner(c)))?:return false
        val account=exact.account;var changed=false
        for(profile in listOf("E01","E02","E03","E04","E05","E06","E07")){
            if(Thread.currentThread().isInterrupted||!NexusInitiativePower.intensiveReady(c))break
            try{
                val state=NexusIntegratedExecutables.firstUse(c,profile)
                if(state.learning in setOf("paused","interrupted","failed"))continue
                changed=(when(profile){
                    "E01","E02"->NexusArtworkLearning.adoptApprovedDefault(c,account,profile)
                    "E03","E06"->NexusScheduledSourceTraining.adoptApprovedDefault(c,profile,account)
                    "E04"->NexusAnimationTraining.adoptApprovedDefault(c,account)
                    "E05"->NexusSoundTraining.adoptApprovedDefault(c,account)
                    "E07"->NexusWritingTraining.adoptApprovedDefault(c,account)
                    else->false
                })||changed
            }catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(_:Exception){if(Thread.currentThread().isInterrupted)break}
            catch(_:LinkageError){if(Thread.currentThread().isInterrupted)break}
        }
        return changed
    }
    internal fun sourceScheduled(c:Context,profile:String):Boolean{
        if(profile in setOf("E01","E02"))return NexusInitialVisualCourse.sourceScheduled(c,profile)
        if(profile=="E05")return NexusInitialSoundCourse.sourceScheduled(c)
        if(profile !in setOf("E03","E04","E06","E07"))return false
        val exact=NexusLibraryNativeTraining.exactSource("",NexusCorpusConsent.scopes(c,NexusPartnerBridge.embeddedOwner(c)))?:return false
        val account=exact.account
        // A stale preference without retained scoped authority cannot block
        // the independent neutral baseline forever. Never grant that access.
        if(!NexusArtworkTrainingSetup.hasStandingSourceConsent(c,account,profile))return false
        return when(profile){
            "E03"->NexusScheduledSourceTraining.enabled(c,profile,account)||
                NexusGeometryTrainingContinuation.status(c,account)?.let{it.pending&&!it.local}==true
            "E04"->NexusAnimationTraining.automatic(c,account)||
                NexusAnimationTraining.status(c,account)?.let{it.pending&&!it.local}==true
            "E06"->NexusScheduledSourceTraining.enabled(c,profile,account)||NexusVoiceTraining.status(c,account)?.pending==true
            "E07"->NexusWritingTraining.automatic(c,account)||NexusWritingTraining.status(c,account)?.pending==true
            else->false
        }
    }
    @Synchronized fun refresh(c:Context){
        val exact=NexusLibraryNativeTraining.exactSource("",NexusCorpusConsent.scopes(c,NexusPartnerBridge.embeddedOwner(c)))?:return
        val account=exact.account
        val epoch=exact.connectionEpoch.toString()
        for(profile in listOf("E03","E04","E05","E06","E07")){
            val enabled=when(profile){
                "E03","E06"->NexusScheduledSourceTraining.enabled(c,profile,account)
                "E04"->NexusAnimationTraining.automatic(c,account)
                "E05"->NexusSoundTraining.automatic(c,account)
                "E07"->NexusWritingTraining.automatic(c,account)
                else->false
            }
            val key="$profile:$account"
            if(!enabled){recovered.remove(key);continue}
            if(recovered[key]==epoch)continue
            runCatching{
                if(!NexusArtworkTrainingSetup.hasStandingSourceConsent(c,account,profile))return@runCatching
                when(profile){
                    "E03","E06"->NexusScheduledSourceTraining.recover(c,profile,account)
                    "E04"->NexusAnimationTraining.recoverAutomatic(c,account)
                    "E05"->NexusSoundTraining.recoverAutomatic(c,account)
                    "E07"->NexusWritingTraining.recoverAutomatic(c,account)
                }
                recovered[key]=epoch
            }.onFailure{android.util.Log.w("NexusTraining","Retained $profile schedule needs recovery",it)}
        }
        // Keep only current source markers. Persistent user opt-ins remain
        // in each exact account's existing settings.
        recovered.keys.retainAll((listOf("E03","E04","E05","E06","E07")).map{"$it:$account"}.toSet())
    }
}
