package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusRetainedLibraryQueryTest{
    private val a="11111111-1111-1111-1111-111111111111"
    private val b="22222222-2222-2222-2222-222222222222"
    private fun source(id:String,count:Long,state:String="READY")=NexusRetainedLibraryQuery.Source(id,"device-tree","content://fixture/"+id,id,count,state,"capture")
    @Test fun cursorBindsPopulationAndLiteralFilter(){
        val filter=NexusRetainedLibraryQuery.Filter("100%_x","image/")
        val pin=NexusRetainedLibraryQuery.pin(filter,listOf(source(b,5),source(a,10)))
        val cursor=NexusRetainedLibraryQuery.Cursor(pin.digest,0,9)
        assertEquals(0 to 9L,NexusRetainedLibraryQuery.position(pin,cursor))
        val added=NexusRetainedLibraryQuery.pin(filter,listOf(source(a,11),source(b,5)))
        assertTrue(runCatching{NexusRetainedLibraryQuery.position(added,cursor)}.isFailure)
        val changed=NexusRetainedLibraryQuery.pin(filter.copy(name="100x"),pin.sources)
        assertTrue(runCatching{NexusRetainedLibraryQuery.position(changed,cursor)}.isFailure)
    }
    @Test fun missingSourcesStayDistinctFromEmptyObservedSource(){
        val missing=NexusRetainedLibraryQuery.Source(b,"device-tree","root","",0,"NOT_CAPTURED","")
        val pin=NexusRetainedLibraryQuery.pin(NexusRetainedLibraryQuery.Filter(),listOf(missing,source(a,0)))
        assertEquals(1,pin.covered)
        assertEquals(2,pin.sources.size)
    }
    @Test fun sourceFilterLimitsRecoveryButStillPinsEveryConnection(){
        val missing=NexusRetainedLibraryQuery.Source(b,"terabox","/","",0,"NOT_CAPTURED","","old")
        val ready=source(a,0)
        val filtered=NexusRetainedLibraryQuery.pin(NexusRetainedLibraryQuery.Filter(collection=a),listOf(ready,missing))
        assertEquals(listOf(ready),filtered.selected)
        assertTrue(filtered.incomplete.isEmpty())
        assertEquals(2,filtered.sources.size)
        assertNotEquals(filtered.digest,NexusRetainedLibraryQuery.pin(filtered.filter,
            listOf(ready,missing.copy(connectionEpoch="new"))).digest)
        val all=NexusRetainedLibraryQuery.pin(NexusRetainedLibraryQuery.Filter(),filtered.sources)
        assertEquals(listOf(missing),all.incomplete)
        assertNotEquals(filtered.emptyMessage(),all.emptyMessage())
        assertFalse(all.pending)
        assertTrue(NexusRetainedLibraryQuery.pin(all.filter,listOf(source(a,5,"SCANNING"))).pending)
    }
    @Test fun otherSourcesInTheIntegrityDigestAreNotOpenTargets(){
        val first=source(a,1);val second=source(b,1)
        val pin=NexusRetainedLibraryQuery.pin(NexusRetainedLibraryQuery.Filter(collection=a,mimePrefix="image/"),
            listOf(first,second))
        assertTrue(pin.acceptsOriginal(first,"image/png"))
        assertFalse(pin.acceptsOriginal(first,"video/mp4"))
        assertFalse(pin.acceptsOriginal(second,"image/png"))
        assertFalse(pin.acceptsOriginal(first.copy(connectionEpoch="reconnected"),"image/png"))
    }
    @Test fun uncapturedSourceReconnectionChangesThePin(){
        val missing=NexusRetainedLibraryQuery.Source(b,"device-tree","root","",0,"NOT_CAPTURED","","epoch-one")
        val pin=NexusRetainedLibraryQuery.pin(NexusRetainedLibraryQuery.Filter(),listOf(missing))
        val cursor=NexusRetainedLibraryQuery.Cursor(pin.digest,0,0)
        val renewed=NexusRetainedLibraryQuery.pin(pin.filter,listOf(missing.copy(connectionEpoch="epoch-two")))
        assertNotEquals(pin.digest,renewed.digest)
        assertTrue(runCatching{NexusRetainedLibraryQuery.position(renewed,cursor)}.isFailure)
    }
    @Test fun retainedQueryPinRoundTripsAndRejectsChangedExtent(){
        val pin=NexusRetainedLibraryQuery.pin(NexusRetainedLibraryQuery.Filter("100%_x","image/",minimumBytes=2),
            listOf(source(a,10),source(b,2).copy(connectionEpoch="epoch-two")))
        val encoded=NexusRetainedLibraryQuery.encodePin(pin)
        assertEquals(pin,NexusRetainedLibraryQuery.decodePin(encoded))
        encoded.getJSONArray("sources").getJSONObject(0).put("count",11)
        assertTrue(runCatching{NexusRetainedLibraryQuery.decodePin(encoded)}.isFailure)
        assertTrue(runCatching{NexusRetainedLibraryQuery.parseFilter(org.json.JSONObject().put("canonicalWrite",true))}.isFailure)
    }
    @Test fun exactByteRangeRejectsContradictoryBounds(){
        assertTrue(runCatching{NexusRetainedLibraryQuery.Filter(minimumBytes=10,maximumBytes=5)}.isFailure)
    }
    @Test fun oldPinsKeepTheirDigestAndExplicitSortBindsEveryContinuation(){
        val filter=NexusRetainedLibraryQuery.Filter()
        val legacy=org.json.JSONObject().put("name","").put("mimePrefix","").put("collection","")
            .put("minimumBytes",org.json.JSONObject.NULL).put("maximumBytes",org.json.JSONObject.NULL)
        assertEquals(NexusCorpusProtocol.canonical(legacy),NexusCorpusProtocol.canonical(filter.json()))
        assertEquals(filter,NexusRetainedLibraryQuery.parseFilter(legacy))
        val pin=NexusRetainedLibraryQuery.pin(filter,listOf(source(a,10),source(b,5)))
        val cursor=NexusRetainedLibraryQuery.Cursor(pin.digest,0,9)
        for(order in NexusRetainedLibraryQuery.orders.drop(1)){
            val sorted=NexusRetainedLibraryQuery.pin(filter.copy(order=order),pin.sources)
            assertNotEquals(pin.digest,sorted.digest)
            assertEquals(sorted,NexusRetainedLibraryQuery.decodePin(NexusRetainedLibraryQuery.encodePin(sorted)))
            assertTrue(runCatching{NexusRetainedLibraryQuery.position(sorted,cursor)}.isFailure)
        }
    }
}
