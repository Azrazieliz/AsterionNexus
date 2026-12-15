package com.azrael.pixivdumpsync

import org.junit.Assert.assertEquals
import org.junit.Test

class CatalogPassTest {
    @Test fun delayedSearchCannotHoldUpRegistrationOrCancelAnActivePage(){
        val now=1000L
        val watch=now+6L*60*60*1000
        val registration=now+30_000L
        assertEquals(false,SourceIndex.keepScheduledWake(watch,registration,now,false))
        assertEquals(true,SourceIndex.keepScheduledWake(registration,watch,now,true))
        assertEquals(false,SourceIndex.keepScheduledWake(0L,registration,now,false))
        assertEquals(false,SourceIndex.keepScheduledWake(now-1,registration,now,true))
        val order=SavingWakeOrder()
        val running=checkNotNull(order.start(SourceIndex.CATCHUP_ID,now))
        order.offer(watch)
        order.offer(registration)
        assertEquals(null,order.start(48531,registration))
        assertEquals(registration,order.finish(running,watch))
        val next=checkNotNull(order.start(48533,registration))
        order.retire(running)
        assertEquals(false,next.stopped.get())
    }

    @Test fun noImplicitBackfillFromSyncOrPreview(){
        val retained="https://catalog.example/list?after=previous"
        assertEquals(CatalogPass(true,false),CatalogPass.plan(false,false,true,false,false,retained))
        assertEquals(CatalogPass(true,false),CatalogPass.plan(true,true,false,true,false,retained))
        assertEquals(CatalogPass(false,false),CatalogPass.plan(false,false,false,false,false,retained))
        assertEquals(CatalogPass(false,true),CatalogPass.plan(true,false,false,false,false,retained))
    }

    @Test fun combinedPassReadsTheHeadOnceAndProtectsExhaustion(){
        assertEquals(CatalogPass(false,true),CatalogPass.plan(false,false,true,true,false,null))
        assertEquals(CatalogPass(true,true),CatalogPass.plan(false,false,true,true,false,"past"))
        assertEquals(CatalogPass(true,false),CatalogPass.plan(false,false,true,true,true,null))
        assertEquals(CatalogPass(false,false),CatalogPass.plan(false,false,false,true,true,null))
    }
}
