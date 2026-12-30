package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusLibraryNativeTrainingTest {
    private val source=NexusCorpusConsent.Scope("12345678-4321-1234-5432-123456789012","fixture","a".repeat(64),
        "terabox","11111111-2222-3333-4444-555555555555","/",listOf("library_read"),true,Long.MAX_VALUE,true)
    private val other=source.copy(id="98765432-4321-1234-5432-123456789012",account="22222222-2222-3333-4444-555555555555")
    private val cap=NexusCorpusInventory.CapturePin("retained",7,11)
    private val catalogue=NexusLibraryInventory.PreparedObservation("inventory","key",listOf("image/*"),cap)
    private fun row()=JSONObject().put("id","a".repeat(64)).put("generation",8L).put("kind","creator").put("mode","advance")
        .put("state","paused").put("namespace","example-producer").put("revision","b".repeat(64))
        .put("targetNamespace","example-target").put("targetDerivative","E01").put("job","saved")
        .put("grantPin","c".repeat(64)).put("creatorGrantPin","d".repeat(64))
        .put("grantUri","content://owner/permit").put("dependencies",JSONArray().put("content://owner/parent"))
    private fun frontier(inventory:String,id:String="snapshot",count:Long=21L)=
        JSONObject().put("inventory",JSONObject().put("inventoryId",inventory)).put("snapshotId",id)
            .put("admission",JSONObject().put("revision","observed-pin").put("digest","e".repeat(64)).put("count",count))
            .put("complete",true).put("intelligenceExecuted",false)
    private fun review(data:JSONObject)=NexusLibraryNativeTraining.Review(source.account,source,catalogue,
        checkNotNull(NexusLibraryNativeTraining.job(data)),21)

    @Test fun oneAuthoritativeCloudSourceIsSelectedWithoutAccountFallback(){
        assertEquals(source,NexusLibraryNativeTraining.exactSource("",listOf(source)))
        assertNull(NexusLibraryNativeTraining.exactSource("",listOf(source,other)))
        assertNull(NexusLibraryNativeTraining.exactSource(source.account,listOf(other)))
        assertEquals(source,NexusLibraryNativeTraining.exactSource(source.account,listOf(source,other)))
        assertNull(NexusLibraryNativeTraining.exactSource(source.account,listOf(source.copy(root="/branch"))))
    }

    @Test fun nativePopulationCanExceedSixteenButMustBeTheSameExactCatalogue(){
        val first=frontier("inventory")
        assertEquals(21L,NexusLibraryNativeTraining.populationCount(JSONObject().put("images",first).put("custom",first),"inventory"))
        for(changed in listOf(frontier("other"),frontier("inventory","a-sibling-population"),
            frontier("inventory",count=22),frontier("inventory").put("intelligenceExecuted",true))){
            assertThrows(IllegalArgumentException::class.java){
                NexusLibraryNativeTraining.populationCount(JSONObject().put("images",first).put("changed",changed),"inventory")
            }
        }
    }

    @Test fun oneFrozenArtworkLibraryCanHaveThreeIndependentlyBoundSelections(){
        fun role(name:String,count:Long,deferred:Long=0):JSONObject{
            val row=frontier("inventory","snapshot-$name",count)
            row.getJSONObject("admission").put("snapshotId","snapshot-$name").put("complete",true)
                .put("artworkPartition",JSONObject().put("complete",true).put("role",name).put("plan","a".repeat(64))
                    .put("parentDigest","b".repeat(64)).put("population",100L).also{if(deferred>0)it.put("deferredCount",deferred)})
            return JSONObject().put(name,row)
        }
        val construction=role("construction",80);val development=role("development",10);val sealed=role("sealed",10)
        NexusLibraryNativeTraining.requireIndependentInventories("inventory",development,sealed,construction)
        assertThrows(IllegalArgumentException::class.java){NexusLibraryNativeTraining.requireIndependentInventories("inventory",development,role("sealed",11),construction)}
        assertThrows(IllegalArgumentException::class.java){NexusLibraryNativeTraining.requireIndependentInventories("inventory",development,development,construction)}
        val deferred=role("construction",70,10);val dev=role("development",10,10);val held=role("sealed",10,10)
        NexusLibraryNativeTraining.requireIndependentInventories("inventory",dev,held,deferred)
        assertThrows(IllegalArgumentException::class.java){NexusLibraryNativeTraining.requireIndependentInventories("inventory",dev,role("sealed",10,9),deferred)}
        assertThrows(IllegalArgumentException::class.java){NexusLibraryNativeTraining.requireIndependentInventories("inventory",dev,role("sealed",9,10),deferred)}
    }
    @Test fun holdoutsDoNotReuseConstructionOrCompetingEvaluationAdmission(){
        val D=JSONObject().put("development",frontier("dev"))
        val S=JSONObject().put("sealed",frontier("sealed"))
        NexusLibraryNativeTraining.requireIndependentInventories("inventory",D,S)
        for(wrong in listOf(JSONObject(),JSONObject().put("sealed",frontier("inventory")),JSONObject().put("sealed",frontier("dev")))){
            assertThrows(IllegalArgumentException::class.java){
                NexusLibraryNativeTraining.requireIndependentInventories("inventory",D,wrong)
            }
        }
    }

    @Test fun reviewedAuthorityDoesNotChangeAfterApprovalOrCancel(){
        val r=row()
        val review=review(r)
        NexusLibraryNativeTraining.requireReviewedIdentity(review,source,catalogue,JSONObject(r.toString()))
        for(changed in listOf(row().put("generation",9L),row().put("mode","cancel"),row().put("state","running"),
            row().put("creatorGrantPin","0".repeat(64)),row().put("dependencies",JSONArray().put("content://owner/other-parent")))){
            assertThrows(IllegalArgumentException::class.java){
                NexusLibraryNativeTraining.requireReviewedIdentity(review,source,catalogue,changed)
            }
        }
        for(changed in listOf(catalogue.copy(id="new"),catalogue.copy(capture=cap.copy(generation=8)),
            catalogue.copy(capture=cap.copy(revision=12)))){
            assertThrows(IllegalArgumentException::class.java){
                NexusLibraryNativeTraining.requireReviewedIdentity(review,source,changed,r)
            }
        }
        assertThrows(IllegalArgumentException::class.java){
            NexusLibraryNativeTraining.requireReviewedIdentity(review,other,catalogue,r)
        }
    }

    @Test fun interruptedFirstStartIsReviewableAndPinsWhetherDispatchWasAttempted(){
        for(attempted in listOf(false,true)){
            val entry=row().put("kind","acquisition").put("mode","start").put("startAttempted",attempted)
            val reviewed=review(entry)
            assertTrue(reviewed.job.start)
            NexusLibraryNativeTraining.requireReviewedIdentity(reviewed,source,catalogue,JSONObject(entry.toString()))
            for(changed in listOf(JSONObject(entry.toString()).put("startAttempted",!attempted),
                JSONObject(entry.toString()).put("mode","advance"))){
                assertThrows(IllegalArgumentException::class.java){
                    NexusLibraryNativeTraining.requireReviewedIdentity(reviewed,source,catalogue,changed)
                }
            }
        }
        assertFalse(review(row()).job.start)
        for(value in listOf(JSONObject.NULL, "false", 1)){
            assertNull(NexusLibraryNativeTraining.job(row().put("mode","start").put("startAttempted",value)))
        }
        assertNull(NexusLibraryNativeTraining.job(row().put("mode","start")))
        for(state in listOf("queued","running","cancelled","withdrawn","complete")){
            assertNull(NexusLibraryNativeTraining.job(row().put("mode","start").put("startAttempted",false).put("state",state)))
        }
        assertNull(NexusLibraryNativeTraining.job(row().put("mode","cancel").put("startAttempted",true)))
    }

    @Test fun historicalRecoveryRequiresTheExactReviewedObservationInTheSameConnection(){
        val observed=NexusCorpusInventory.RetainedObservation("inventory","key","READY",cap)
        val record=JSONObject().put("collection",source.id).put("connectionEpoch",source.connectionEpoch)
            .put("inventoryKey","key").put("reviewedInventoryId","inventory").put("reviewedCatalogue",cap.json())
        val restored=NexusLibraryNativeTraining.recoveredObservation(source,"inventory",record,observed)
        assertEquals("inventory",restored.id)
        assertEquals(cap,restored.capture)
        for(change in listOf(observed.copy(state="SCANNING"),observed.copy(key="refreshed"),observed.copy(id="other"),
            observed.copy(capture=cap.copy(generation=8)),observed.copy(capture=cap.copy(revision=12)),observed.copy(capture=null))){
            assertThrows(IllegalArgumentException::class.java){
                NexusLibraryNativeTraining.recoveredObservation(source,"inventory",record,change)
            }
        }
        for(change in listOf(JSONObject(record.toString()).put("collection",other.id),
            JSONObject(record.toString()).put("connectionEpoch","other-connection"),
            JSONObject(record.toString()).put("reviewedInventoryId","other"),
            JSONObject(record.toString()).apply{remove("reviewedCatalogue")})){
            assertThrows(IllegalArgumentException::class.java){
                NexusLibraryNativeTraining.recoveredObservation(source,"inventory",change,observed)
            }
        }
    }

    @Test fun preparationMayTargetOnlyTheReviewedIncompleteAccountObservation(){
        val observed=NexusRetainedLibraryQuery.Source(source.id,"terabox","/","",0L,"NOT_CAPTURED","",source.connectionEpoch)
        assertTrue(NexusLibraryNativeTraining.canPrepare(source,observed))
        assertTrue(NexusLibraryNativeTraining.canPrepare(source,observed.copy(inventory="saved-id",state="SCANNING")))
        assertFalse(NexusLibraryNativeTraining.canPrepare(source,observed.copy(state="READY")))
        assertFalse(NexusLibraryNativeTraining.canPrepare(source,observed.copy(collection=other.id)))
        assertFalse(NexusLibraryNativeTraining.canPrepare(source,observed.copy(connectionEpoch="repaired")))
        assertFalse(NexusLibraryNativeTraining.canPrepare(source,observed.copy(root="/Images")))
        assertFalse(NexusLibraryNativeTraining.canPrepare(source,observed.copy(kind="device-tree")))
        assertFalse(NexusLibraryNativeTraining.canPrepare(source.copy(inherited=false),observed))
    }

    @Test fun executableTrainHasRealProfilesAndDoesNotMatchADifferentDerivative(){
        val admitted=(1..9).map{"E0"+it}.toSet()
        assertEquals(admitted,NexusInitialBaselines.profiles.keys.filter(NexusExecutableTraining::supports).toSet())
        // E09 has an independent ordinary local self-training route,
        // not an arbitrary matching Library derivative.
        assertTrue(NexusExecutableTraining.supports("E09"))
        for(profile in admitted-"E09"){
            assertTrue(NexusExecutableTraining.matches(profile,profile))
            for(other in (admitted+setOf("E09","K01","")).filter{it!=profile})
                assertFalse(NexusExecutableTraining.matches(profile,other))
        }
        assertFalse(NexusExecutableTraining.matches("E09","E09"))
        assertFalse(NexusExecutableTraining.supports("e01"))
    }

    @Test fun oldBrowsingOnlyReadyIsNotTrainingAndMayRecoverOnlyItsExactAccount(){
        val legacy=NexusRetainedLibraryQuery.Source(source.id,"terabox","/","legacy-inventory",20L,
            "READY","",source.connectionEpoch)
        fun review(target:NexusRetainedLibraryQuery.Source,requested:String=source.account)=
            NexusLibraryNativeTraining.reviewListing(requested,source,null,emptyList(),emptyList(),
                NexusLibraryPreparedTraining.Available()){target}

        val waiting=review(legacy)
        assertEquals(NexusLibraryNativeTraining.Missing.CATALOGUE,waiting.missing)
        assertEquals(legacy,waiting.preparation?.target)
        assertEquals("Recover training catalogue",waiting.preparation?.label)
        assertTrue(waiting.choices.isEmpty()&&waiting.prepared.isEmpty())
        assertNull(review(legacy.copy(capture="retained capture")).preparation)
        assertNull(review(legacy.copy(inventory="")).preparation)
        assertNull(review(legacy.copy(connectionEpoch="reconnected")).preparation)
        assertNull(review(legacy.copy(collection=other.id)).preparation)
        assertNull(review(legacy,other.account).preparation)
    }

    private fun trainingObservation()=JSONObject().put("collection",source.id).put("connectionEpoch",source.connectionEpoch)
        .put("inventoryKey","key").put("reviewedInventoryId","inventory").put("reviewedCatalogue",cap.json())

    @Test fun missingReviewMayShowOnlyTheSamePreviouslyStartedAccountObservation(){
        val observed=trainingObservation()
        val native=checkNotNull(NexusLibraryNativeTraining.job(row()))
        assertTrue(NexusLibraryNativeTraining.sameSavedSource(source,native,listOf("inventory" to observed)))
        for(invalid in listOf(other to listOf("inventory" to observed),
            source to listOf("another" to observed),
            source to emptyList(),
            source to listOf("inventory" to JSONObject(observed.toString()).apply{remove("reviewedCatalogue")}))){
            assertFalse(NexusLibraryNativeTraining.sameSavedSource(invalid.first,native,invalid.second))
        }
        assertFalse(NexusLibraryNativeTraining.sameSavedSource(source,native.copy(start=true),listOf("inventory" to observed)))
    }

    @Test fun blockedProgressAndCurrentCataloguePreparationAreIndependent(){
        val paused=row().put("receipt",JSONObject().put("checkpoint",JSONObject().put("step",16)))
        val exact=review(paused)
        val saved=NexusLibraryNativeTraining.SavedRun(source.account,source,exact.job,
            NexusLibraryNativeTraining.Blocker.ORIGINAL_CATALOGUE)
        val observed=NexusRetainedLibraryQuery.Source(source.id,"terabox","/","new-inventory",0L,
            "SCANNING","new-key",source.connectionEpoch)
        val retained=trainingObservation()
        val before=paused.toString()
        val beforeCapture=retained.toString()
        fun listing(target:NexusRetainedLibraryQuery.Source,requested:String=source.account)=
            NexusLibraryNativeTraining.reviewListing(requested,source,null,emptyList(),listOf(saved),
                NexusLibraryPreparedTraining.Available()){target}

        val screen=listing(observed)
        assertEquals(NexusLibraryNativeTraining.Missing.RETAINED_REVIEW,screen.missing)
        assertSame(saved,screen.saved.single())
        assertEquals(observed,screen.preparation?.target)
        assertEquals(source,screen.preparation?.source)
        assertEquals(source.account,screen.preparation?.requested)
        assertTrue(screen.choices.isEmpty()&&screen.prepared.isEmpty())
        assertNull(listing(observed,other.account).preparation)
        assertNull(listing(observed.copy(collection=other.id)).preparation)
        assertNull(listing(observed.copy(connectionEpoch="different")).preparation)
        assertNull(listing(observed.copy(state="READY")).preparation)

        val next=NexusLibraryNativeTraining.reviewListing(source.account,source,catalogue.copy(id=observed.inventory),
            emptyList(),listOf(saved),NexusLibraryPreparedTraining.Available()){error("No preparation lookup for a READY catalogue")}
        assertNull(next.preparation)
        assertSame(saved,next.saved.single())
        assertEquals(before,paused.toString())
        assertEquals(beforeCapture,retained.toString())
        assertEquals(16,paused.getJSONObject("receipt").getJSONObject("checkpoint").getInt("step"))
        NexusLibraryNativeTraining.requireSavedIdentity(saved,saved,source,paused)
        assertEquals(cap,NexusLibraryNativeTraining.recoveredObservation(source,"inventory",retained,
            NexusCorpusInventory.RetainedObservation("inventory","key","READY",cap)).capture)
    }

    @Test fun anInvalidEarlierReviewRetainsTheExactJobAndRejectsLateNavigation(){
        val paused=row().put("receipt",JSONObject().put("checkpoint",JSONObject().put("step",16)))
        val exact=review(paused)
        val blocked=NexusLibraryNativeTraining.SavedRun(source.account,source,exact.job,
            NexusLibraryNativeTraining.Blocker.INDEPENDENT_REVIEW)
        val listing=NexusLibraryNativeTraining.Listing(emptyList(),NexusLibraryNativeTraining.Missing.RETAINED_REVIEW,
            saved=listOf(blocked))
        assertEquals(exact.job.id,listing.saved.single().job.id)
        assertThrows(IllegalArgumentException::class.java){
            NexusLibraryNativeTraining.Listing(listOf(exact),null,saved=listOf(blocked))
        }
        NexusLibraryNativeTraining.requireSavedIdentity(blocked,blocked,source,JSONObject(paused.toString()))
        for(changed in listOf(JSONObject(paused.toString()).put("generation",9L),JSONObject(paused.toString()).put("job","changed"),
            JSONObject(paused.toString()).put("mode","cancel"))){
            assertThrows(IllegalArgumentException::class.java){
                NexusLibraryNativeTraining.requireSavedIdentity(blocked,blocked,source,changed)
            }
        }
        assertThrows(IllegalArgumentException::class.java){
            NexusLibraryNativeTraining.requireSavedIdentity(blocked,blocked,source.copy(connectionEpoch="new-connection"),paused)
        }
    }

    private fun startedRow(state:String):JSONObject{
        val family="f".repeat(64)
        return row().put("kind","acquisition").put("state",state).put("family",family)
            .put("id",NexusCorpusProtocol.digest(family+":acquisition"))
            .put("preparedLibrary",NexusLibraryPreparedTraining.Binding(source.account,"f".repeat(64)).json())
            .put("receipt",JSONObject().put("protocol","asterion.native-corpus-acquisition/1")
                .put("job","saved").put("sourceNamespace","example-producer").put("sourceRevision","b".repeat(64))
                .put("targetNamespace","example-target").put("derivative","E01")
                .put("phase","complete").put("accepted",false).put("candidateReady",true))
    }

    @Test fun startedCloudRunStaysVisibleAcrossProgressAndExactSavedBoundary(){
        val queued=startedRow("queued")
        fun opened(j:JSONObject)=NexusLibraryNativeTraining.startedRun(j,source.account,source)
        val shown=checkNotNull(opened(queued))
        val running=checkNotNull(opened(startedRow("running").apply{remove("receipt")}))
        val boundary=checkNotNull(opened(startedRow("boundary")))
        assertEquals("queued",shown.state)
        assertEquals("boundary",boundary.state)
        NexusLibraryNativeTraining.requireStartedIdentity(shown,running,source)
        NexusLibraryNativeTraining.requireStartedIdentity(shown,boundary,source)
        val list=NexusLibraryNativeTraining.reviewListing(source.account,source,catalogue,
            emptyList(),emptyList(),NexusLibraryPreparedTraining.Available(),listOf(boundary)){
            error("A verified catalogue does not need preparation")
        }
        assertEquals(boundary,list.started.single())
        assertNull(list.missing)
        for(change in listOf(startedRow("running").put("generation",10L),
            startedRow("running").put("grantPin","a".repeat(64)),
            startedRow("paused"),
            startedRow("boundary").apply{remove("receipt")},
            startedRow("boundary").apply{getJSONObject("receipt").put("targetNamespace","a different target")},
            startedRow("boundary").apply{getJSONObject("receipt").put("accepted",true)},
            startedRow("running").apply{remove("preparedLibrary")})){
            assertThrows(IllegalArgumentException::class.java){
                NexusLibraryNativeTraining.requireStartedIdentity(shown,opened(change),source)
            }
        }
        assertNull(NexusLibraryNativeTraining.startedRun(queued,other.account,other))
        assertThrows(IllegalArgumentException::class.java){
            NexusLibraryNativeTraining.requireStartedIdentity(shown,boundary,source.copy(connectionEpoch="changed"))
        }
        assertEquals("queued",queued.getString("state"))
    }

    @Test fun olderSameAccountReviewRequeuesItsOwnPersistedCursorNotTheNewCatalogue(){
        val record=trainingObservation()
        val observed=NexusCorpusInventory.RetainedObservation("inventory","key","READY",cap)
        val old=NexusLibraryNativeTraining.recoveredObservation(source,"inventory",record,observed)
        val paused=row().put("receipt",JSONObject().put("job","saved")
            .put("checkpoint",JSONObject().put("step",16).put("bankRevision","original-duty-roster")))
        val exact=review(paused).copy(catalogue=old,retained=true)
        val newer=old.copy(id="fresh",capture=cap.copy(revision=12L))
        assertThrows(IllegalArgumentException::class.java){
            NexusLibraryNativeTraining.requireReviewedIdentity(exact,source,newer,paused)
        }
        NexusLibraryNativeTraining.requireReviewedIdentity(exact,source,old,JSONObject(paused.toString()))
        val queued=NexusNativeAcquisitionJobs.resumedRow(paused,1800L)
        assertEquals("paused",paused.getString("state"))
        assertEquals("queued",queued.getString("state"))
        assertEquals(exact.job.id,queued.getString("id"))
        assertEquals("saved",queued.getString("job"))
        assertEquals(9L,queued.getLong("generation"))
        assertEquals("original-duty-roster",queued.getJSONObject("receipt").getJSONObject("checkpoint").getString("bankRevision"))
        assertEquals(16,queued.getJSONObject("receipt").getJSONObject("checkpoint").getInt("step"))
    }
}
