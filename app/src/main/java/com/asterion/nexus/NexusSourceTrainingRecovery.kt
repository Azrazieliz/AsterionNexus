package com.asterion.nexus

import android.content.Context

/** WorkManager enqueue and the signed local permission are independent disk
 * transactions. Recover opted-in schedules once per exact connection epoch
 * in this process, including after reauthentication of the same account. */
internal object NexusSourceTrainingRecovery{
    private val recovered=mutableMapOf<String,String>()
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
