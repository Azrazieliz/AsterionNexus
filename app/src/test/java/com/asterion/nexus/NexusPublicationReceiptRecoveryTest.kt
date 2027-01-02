package com.asterion.nexus

import java.io.IOException
import java.io.InterruptedIOException
import org.junit.Assert.*
import org.junit.Test

class NexusPublicationReceiptRecoveryTest {
    private data class Location(val objectId:Long,val path:String)
    @Test fun exactReadDoesNotProbeOrMutateAnyOtherLocation(){
        val old=Location(7,"/old")
        var probes=0
        val verified=NexusPublicationReceiptRecovery.read(old,{}, {it},{probes++;null},{a,b->a!=b})
        assertEquals(old,verified);assertEquals(0,probes)
    }
    @Test fun interruptedReadResumesOnlyAtAnIndependentlyReboundExactLocation(){
        val old=Location(7,"/old")
        val moved=Location(7,"/new")
        val reads=mutableListOf<Location>()
        val verified=NexusPublicationReceiptRecovery.read(old,{}, {p->
            reads+=p
            if(p==old)throw IOException("Selected path no longer readable")
            check(p.objectId==old.objectId)
            p
        },{moved},{a,b->a.objectId==b.objectId&&a.path!=b.path})
        assertEquals(moved,verified);assertEquals(listOf(old,moved),reads)
        for(candidate in listOf(null,old,Location(8,"/new"))){
            reads.clear()
            try{NexusPublicationReceiptRecovery.read(old,{}, {p->reads+=p;throw IOException("Not verified")},
                {candidate},{a,b->a.objectId==b.objectId&&a.path!=b.path});fail("Accepted ambiguous/no exact relocation")}
            catch(_:IOException){}
            assertEquals(listOf(old),reads)
        }
    }
    @Test fun routeRevocationOrCancellationCannotBecomeAnotherProviderRead(){
        val old=Location(7,"/old");var rebinds=0;var guards=0
        try{
            NexusPublicationReceiptRecovery.read(old,{if(++guards>1)throw IOException("Route lost")},
                {throw IOException("Read failed")},{rebinds++;Location(7,"/new")},{a,b->a!=b})
            fail("Expected route loss")
        }catch(e:IOException){assertEquals("Route lost",e.message)}
        assertEquals(0,rebinds)
        try{
            NexusPublicationReceiptRecovery.read(old,{}, {throw InterruptedIOException("cancelled")},
                {rebinds++;Location(7,"/new")},{a,b->a!=b})
            fail("Expected cancellation")
        }catch(e:InterruptedIOException){assertEquals("cancelled",e.message)}
        assertEquals(0,rebinds)
    }
}
