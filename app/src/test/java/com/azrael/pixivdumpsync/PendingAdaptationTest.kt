package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class PendingAdaptationTest {
    private val saved=IndexedSource("https://catalog.invalid/a","Fixture","BOOKS",false,null,0,
        "Adaptation pending",0,AdaptiveProviderActions.PENDING)
    private fun label(site:IndexedSource,running:Boolean=false,enabled:Boolean=true)=
        PendingAdaptation.label(site,running,enabled,AdaptiveProviderActions::statusLabel)

    @Test fun noWorkerMeansNoPermanentProgressOrImpliedSuccess(){
        assertEquals("Not running · Retry adaptation",label(saved))
        for(phase in listOf("Checking saved provider procedure","Saving verified download procedure",
            "Testing publisher media","Discovering publisher structure")){
            val site=saved.copy(error=phase)
            assertEquals("Indexing interrupted · Retry adaptation",label(site))
            assertEquals("Adapting · $phase",label(site,running=true))
            assertTrue(label(site,running=true,enabled=false).contains("paused"))
        }
    }

    @Test fun durableStopWinsOverAnOlderLease(){
        val stopped=saved.copy(historyEpoch=2L,error=PendingAdaptation.STOPPED)
        assertTrue(PendingAdaptation.stopped(stopped))
        assertEquals("Adaptation stopped · Retry to resume",label(stopped,running=true))
        assertFalse(PendingAdaptation.stopped(stopped.copy(adapter=AdaptiveProviderActions.ADAPTER)))
        assertFalse(PendingAdaptation.stopped(saved))
    }

    @Test fun savedFailuresRemainActionableWithoutLeakingAddresses(){
        val failure=saved.copy(error="No verified originals: https://example.invalid/?token=value")
        assertTrue(label(failure).startsWith("No verified originals"))
        assertFalse(label(failure).contains("token"))
        assertFalse(label(failure).contains("example.invalid"))
        assertTrue(label(failure.copy(error="session verification required")).contains("session"))
    }
}
