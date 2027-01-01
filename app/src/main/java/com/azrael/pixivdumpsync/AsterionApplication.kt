package com.azrael.pixivdumpsync

import android.app.Application
import android.os.Build
import android.util.Log
import android.webkit.WebView

/**
 * Android P+ requires every process using WebView to own a separate data
 * directory. Both VideoFlow agents are isolated processes; their provider
 * browser fallback must not compete with the main application's WebView.
 */
class AsterionApplication:Application() {
    // Drop decoded preview references under Android memory pressure. Never
    // recycle a bitmap still displayed by Compose, or remove disk originals.
    override fun onTrimMemory(level:Int){
        super.onTrimMemory(level)
        if(level>=android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW){
            com.openlocal.office.core.FgDerivedPreviewCache.clearMemory()
            com.asterion.nexus.NexusCreatorTraining.clearParentCapacityCache()
        }
    }
    override fun onLowMemory(){
        super.onLowMemory()
        com.openlocal.office.core.FgDerivedPreviewCache.clearMemory()
        com.asterion.nexus.NexusCreatorTraining.clearParentCapacityCache()
    }
    override fun onCreate() {
        super.onCreate()
        // Install authenticated route admission before starting any acquisition worker.
        com.asterion.nexus.NexusControlRouteObservation.install()
        // The private model renderer process receives only shared in-memory
        // admitted geometry. Never start Library agents or provider sessions.
        if(Application.getProcessName()==packageName+":model_preview")return
        CrashDiagnostics.install(this)
        if(Application.getProcessName()==packageName){
            com.ailm.android.runtime.NexusAutomationPolicy.installWake{context,feature->
                if(com.azrael.pixivdumpsync.AppPower.enabled(context)){
                    // Wake only the already existing Automation producers.
                    // Manual Astra and Download jobs have no dependency on
                    // these controls.
                    runCatching{com.ailm.android.workers.LibraryAutomationWorker.requestLibraryDiscovery(context)}
                    if(feature==null||feature==com.ailm.android.runtime.NexusAutomationPolicy.Feature.ORGANIZATION)
                        runCatching{com.asterion.nexus.NexusOrganizationJob.requestContinuation(context)}
                    if(feature==null||feature==com.ailm.android.runtime.NexusAutomationPolicy.Feature.LOW_RATING)
                        runCatching{com.asterion.nexus.NexusInitiativeWorker.nudge(context,"rating-removal")}
                }
            }
            com.asterion.nexus.NexusCloudPublication.restoreAsync(this)
            com.asterion.nexus.NexusDownloadV11Migration.restoreAsync(this)
            com.asterion.nexus.NexusBackgroundLearningDemand.install(this)
            com.asterion.nexus.NexusInitiativeWorker.install(this)
            AcquisitionSchedules.observeStops(this)
            // A service/provider process start is not a foreground reopen.
            // Restore a lost Android wake once, only after an Activity resumes.
            registerActivityLifecycleCallbacks(object:Application.ActivityLifecycleCallbacks{
                override fun onActivityResumed(activity:android.app.Activity){
                    if(activity.isFinishing||activity.isDestroyed)return
                    unregisterActivityLifecycleCallbacks(this)
                    kotlin.concurrent.thread(name="nexus-upload-wake-recovery",isDaemon=true){
                        runCatching{NduCloudScheduler.restorePhoneWake(applicationContext)}
                            .onFailure{Log.w("NduUpload","Foreground upload wake recovery deferred")}
                    }
                }
                override fun onActivityCreated(activity:android.app.Activity,state:android.os.Bundle?)=Unit
                override fun onActivityStarted(activity:android.app.Activity)=Unit
                override fun onActivityPaused(activity:android.app.Activity)=Unit
                override fun onActivityStopped(activity:android.app.Activity)=Unit
                override fun onActivitySaveInstanceState(activity:android.app.Activity,state:android.os.Bundle)=Unit
                override fun onActivityDestroyed(activity:android.app.Activity)=Unit
            })
            val handler=android.os.Handler(android.os.Looper.getMainLooper())
            // Provider pages can commit faster than the preview debounce.
            // Core gets one wake per window, measured from its first commit;
            // subsequent commits cannot postpone that wake indefinitely.
            var coreWakePending=false // Owned only by the observer's main Handler.
            val coreWake=Runnable{
                coreWakePending=false
                runCatching{com.ailm.android.workers.LibraryAutomationWorker.requestLibraryDiscovery(applicationContext)}
                    .onFailure{Log.w("AsterionAutomation","Catalogue wake deferred",it)}
            }
            var previewWakePending=false
            val wake=Runnable{
                previewWakePending=false
                runCatching{com.asterion.nexus.NexusPreviewPreparation.onCatalogueChanged(applicationContext)}
                    .onFailure{Log.w("NexusPreview","Catalogue wake deferred",it)}
                runCatching{com.asterion.nexus.NexusOrganizationJob.schedule(applicationContext,immediate=true)}
                    .onFailure{Log.w("NexusOrganization","Catalogue wake deferred",it)}
            }
            val observer=object:android.database.ContentObserver(handler){
                override fun onChange(selfChange:Boolean){
                    if(!coreWakePending)coreWakePending=handler.postDelayed(coreWake,500L)
                    if(!previewWakePending)previewWakePending=handler.postDelayed(wake,500L)
                }
            }
            runCatching{contentResolver.registerContentObserver(
                android.net.Uri.parse("content://"+packageName+".download-events/library-index"),false,observer)}
            // The retained native host record and WorkManager DB cannot commit
            // together. Recover exact outstanding activations without blocking
            // launch or restoring an owner's paused/completed jobs.
            kotlin.concurrent.thread(name="nexus-native-continuation-recovery",isDaemon=true){
                runCatching{com.asterion.nexus.NexusEpisodeRetirementScheduler.recover(applicationContext)}
                    .onFailure{Log.w("NexusEpisode","Certified episode retirement recovery deferred")}
                runCatching{com.asterion.nexus.NexusVerifiedOriginalCache.clearLegacy(applicationContext)}
                    .onFailure{Log.w("NexusStorage","Disposable original cache cleanup deferred")}
                runCatching{com.asterion.nexus.NexusArtworkJobs.recover(applicationContext)}
                runCatching{com.asterion.nexus.NexusAnimationStudioJobs.recover(applicationContext)}
                    .onFailure{Log.w("NexusAnimation","Animation job recovery deferred",it)}
                runCatching{com.asterion.nexus.NexusGeometryJobs.recover(applicationContext)}
                    .onFailure{Log.w("NexusArtwork","Artwork job recovery deferred",it)}
                runCatching{com.asterion.nexus.NexusArtworkLearning.recover(applicationContext)}
                runCatching{com.asterion.nexus.NexusArtworkLearning.recover(applicationContext,"E02")}
                    .onFailure{Log.w("NexusArtwork","Library learning recovery deferred",it)}
                runCatching{com.asterion.nexus.NexusSourceTrainingRecovery.refresh(applicationContext)}
                    .onFailure{Log.w("NexusTraining","Source schedule recovery deferred",it)}
                runCatching{com.asterion.nexus.NexusIntegratedExecutables.recover(applicationContext)}
                    .onFailure{Log.w("NexusExecutables","Integrated state recovery deferred",it)}
                runCatching{com.asterion.nexus.NexusCreatorJobs.recover(applicationContext)}
                    .onFailure{Log.w("NexusCreator","Creator recovery deferred")}
                runCatching{com.asterion.nexus.NexusKnowledgeStudyQueue.recover(applicationContext)}
                    .onFailure{Log.w("NexusKnowledge","Knowledge learning recovery deferred",it)}
                runCatching{com.asterion.nexus.NexusSelfTraining.recover(applicationContext)}
                    .onFailure{Log.w("NexusTraining","Local laboratory recovery deferred",it)}
                runCatching{com.asterion.nexus.NexusK07IntakeQueue.wake(applicationContext)}
                    .onFailure{Log.w("NexusK07","Character registration scheduling deferred",it)}
                runCatching{com.asterion.nexus.NexusNativeAcquisitionJobs.recover(applicationContext)}
                    .onSuccess{failures->failures.forEach{Log.w("NexusNativeJobs",it)}}
                    .onFailure{Log.w("NexusNativeJobs","Continuation scheduling recovery deferred",it)}
                runCatching{com.asterion.nexus.NexusReferenceInbox.changed(applicationContext)}
                    .onFailure{Log.w("NexusReferenceInbox","Reference notification recovery deferred",it)}
                runCatching{com.asterion.nexus.NexusResearchReviewNotice.changed(applicationContext)}
                    .onFailure{Log.w("NexusNativeResearch","Research review notification recovery deferred",it)}
                runCatching{com.asterion.nexus.NexusReviewWorker.recover(applicationContext)}
                    .onSuccess{profiles->if(profiles.isNotEmpty())Log.w("NexusReview","Some sealed continuation checks were deferred")}
                    .onFailure{Log.w("NexusReview","Sealed continuation recovery deferred")}
                runCatching{com.asterion.nexus.NexusImprovementWorker.recover(applicationContext)}
                    .onSuccess{profiles->if(profiles.isNotEmpty())Log.w("NexusImprovement","Some signed continuation checks were deferred")}
                    .onFailure{Log.w("NexusImprovement","Signed campaign recovery deferred",it)}
                runCatching{com.asterion.nexus.NexusNativePreparation.recover(applicationContext)}
                    .onSuccess{failures->failures.forEach{Log.w("NexusNativeJobs",it)}}
                    .onFailure{Log.w("NexusNativeJobs","Evidence preparation recovery deferred",it)}
            }
            // Warm presentation metadata concurrently with the first real
            // library query, not behind a second gallery loading screen.
            kotlin.concurrent.thread(name="nexus-gallery-geometry",isDaemon=true){
                runCatching{com.asterion.nexus.NexusGalleryRows.restore(applicationContext)}
                runCatching{com.asterion.nexus.NexusPreviewPreparation.configure(applicationContext)}
                    .onFailure{Log.w("NexusPreview","Retained preview preparation recovery deferred",it)}

            }
            kotlin.concurrent.thread(name="nexus-executables-initialization",isDaemon=true){
                runCatching{com.asterion.nexus.NexusIntegratedResults.recover(applicationContext)}
                    .onFailure{Log.w("NexusExecutables","Generated content recovery deferred",it)}
                runCatching{com.asterion.nexus.NexusSoundLibrary.recover(applicationContext)}
                runCatching{com.asterion.nexus.NexusWritingLibrary.recover(applicationContext)}
                    .onFailure{Log.w("NexusExecutables","Sound Library delivery recovery deferred",it)}
                for(profile in com.asterion.nexus.NexusIntegratedExecutables.profiles){
                    runCatching{com.asterion.nexus.NexusIntegratedExecutables.reconcile(applicationContext,profile,
                        android.os.CancellationSignal(),allowCampaignBudget=false)}
                        .onFailure{Log.w("NexusExecutables","State initialization deferred for "+profile,it)}
                }
            }
        }
        com.asterion.nexus.NexusCoreAnalysisSelection.install(this)
        if(Build.VERSION.SDK_INT<28||Application.getProcessName()==packageName)
            com.asterion.nexus.NexusCoreRecognitionReadiness.request(this)
        com.asterion.nexus.NexusArtworkOrganization.install(this)
        com.asterion.nexus.NexusArtworkCatalogBridge.install(this)
        if(Build.VERSION.SDK_INT>=28) {
            val process=Application.getProcessName()
            if(process!=packageName) {
                val suffix=process.substringAfter(':',process)
                    .replace(Regex("[^a-zA-Z0-9_-]"),"_").take(80)
                runCatching { WebView.setDataDirectorySuffix(suffix) }
                    .onFailure { Log.e("AsterionWebView",
                        "Could not isolate provider browser data in "+process,it) }
            }
        }
    }
}
