package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusSearchOrderTest {
    @Test fun orderedCloudFolderOnlyFetchesTheSourceWhoseUnseenRowsMightEnterTheRequestedPage(){
        fun page(scope:String,count:Int)=NexusSearchOrder.cloudStream(scope,scope,
            (0 until count).map{v(scope+it.toString().padStart(3,'0'))},true,false,false)
        val first=prefix(listOf(page("a",96),page("z",96)),96)
        assertEquals(96,first.rows.size);assertTrue(first.more);assertTrue(first.hungry.isEmpty())
        val waiting=prefix(listOf(page("a",96),page("z",96)),192)
        assertEquals(first.rows,waiting.rows);assertEquals(setOf(0),waiting.hungry)
        val next=prefix(listOf(page("a",192),page("z",96)),192)
        assertEquals(192,next.rows.size);assertTrue(next.hungry.isEmpty())
    }
    private fun v(name:String,tie:String=name,size:Long=1,modified:Long=0,folder:Boolean=false)=
        NexusSearchOrder.Value(name,size,modified,folder,tie)
    private fun prefix(streams:List<NexusSearchOrder.Stream<NexusSearchOrder.Value>>,limit:Int=64)=
        NexusSearchOrder.prefix("Name A–Z",streams,limit){it}
    @Test fun scannerWarningDoesNotRemoveAuthorizedPartialCloudRowsOrTheirCursor(){
        val cached=(1..29).map{v("item-"+it.toString().padStart(2,'0'))}
        val indexed=NexusSearchOrder.cloudStream("primary","primary",cached,true,false,false)
        val merged=prefix(listOf(indexed,NexusSearchOrder.Stream(listOf(v("z")),false)))
        assertEquals(cached,merged.rows)
        assertEquals(setOf(0),merged.hungry)
        assertTrue(merged.more)
        val exhausted=NexusSearchOrder.cloudStream("primary","primary",cached,false,false,false)
        assertEquals(cached+v("z"),prefix(listOf(exhausted,NexusSearchOrder.Stream(listOf(v("z")),false))).rows)
    }
    @Test fun partialCloudResultsCanNeverBroadenAcrossAccountsOrStaleRevisions(){
        val cached=listOf(v("private"))
        for(observed in listOf<String?>("other",null,"")){
            val stream=NexusSearchOrder.cloudStream("primary",observed,cached,true,false,false)
            assertTrue(stream.rows.isEmpty());assertFalse(stream.more)
        }
        val changed=NexusSearchOrder.cloudStream("primary","primary",cached,true,false,true)
        assertTrue(changed.rows.isEmpty());assertFalse(changed.more)
        val unbound=NexusSearchOrder.cloudStream("","",cached,true,false,false)
        assertTrue(unbound.rows.isEmpty());assertFalse(unbound.more)
    }
    @Test fun initialCloudReadBlocksPrematureOrderButFailedReadDoesNotBlockOtherSources(){
        val loaded=NexusSearchOrder.Stream(listOf(v("local")),false)
        val waiting=NexusSearchOrder.cloudStream("primary",null,emptyList<NexusSearchOrder.Value>(),false,true,false)
        assertEquals(setOf(1),prefix(listOf(loaded,waiting)).hungry)
        val failed=NexusSearchOrder.cloudStream("primary",null,emptyList<NexusSearchOrder.Value>(),false,false,false)
        assertEquals(listOf(v("local")),prefix(listOf(loaded,failed)).rows)
    }
    @Test fun unseenSourcePageCannotBePlacedAfterAnotherSourcesLoadedResults(){
        val first=prefix(listOf(NexusSearchOrder.Stream(listOf(v("m")),true),NexusSearchOrder.Stream(listOf(v("z")),false)))
        assertEquals(listOf("m"),first.rows.map{it.name});assertEquals(setOf(0),first.hungry)
        val next=prefix(listOf(NexusSearchOrder.Stream(listOf(v("m"),v("n")),false),NexusSearchOrder.Stream(listOf(v("z")),false)))
        assertEquals(listOf("m","n","z"),next.rows.map{it.name});assertFalse(next.more)
    }
    @Test fun anUnqueriedSourceHasNoAssumedMinimum(){
        val first=prefix(listOf(NexusSearchOrder.Stream(listOf(v("a")),false),NexusSearchOrder.Stream(emptyList(),true)))
        assertTrue(first.rows.isEmpty());assertEquals(setOf(1),first.hungry)
    }
    @Test fun demandStopsLoadingAtTheRequestedPrefix(){
        val first=prefix(listOf(NexusSearchOrder.Stream(listOf(v("a")),true),NexusSearchOrder.Stream(listOf(v("z")),true)),1)
        assertEquals(listOf("a"),first.rows.map{it.name});assertTrue(first.hungry.isEmpty());assertTrue(first.more)
    }
    @Test fun fileSizesKeepZeroAndUnknownSeparateAndCompareWithoutOverflow(){
        val rows=listOf(v("unknown",size=-1),v("zero",size=0),v("large",size=Long.MAX_VALUE),v("small",size=1))
        val sorted=rows.sortedWith{a,b->NexusSearchOrder.compare("Largest first",a,b)}
        assertEquals(listOf("large","small","zero","unknown"),sorted.map{it.name})
    }
    @Test fun sqliteNoCaseAndBinaryRulesDoNotApplyUnicodeLowercasing(){
        // SQLite NOCASE folds ASCII only; UTF-8 BINARY orders scalar values,
        // including supplementary characters after the BMP private-use range.
        val rows=listOf(v("\uD83D\uDE00"),v("\uE000"),v("α"),v("Α"),v("same","b"),v("Same","a"))
        val sorted=rows.sortedWith{a,b->NexusSearchOrder.compare("Name A–Z",a,b)}
        assertEquals(listOf("Same","same","Α","α","\uE000","\uD83D\uDE00"),sorted.map{it.name})
    }
    @Test fun changedSourceOrderIsRejectedBeforeItsNextRowIsExposed(){
        assertTrue(runCatching{prefix(listOf(NexusSearchOrder.Stream(listOf(v("z"),v("a")),false)))}.isFailure)
    }
    @Test fun unknownDatesAreLastAndFoldersRetainTheirContextualPriority(){
        val rows=listOf(v("unknown",modified=0),v("old",modified=1),v("new",modified=Long.MAX_VALUE),v("folder",folder=true))
        assertEquals(listOf("folder","new","old","unknown"),rows.sortedWith{a,b->NexusSearchOrder.compare("Newest first",a,b)}.map{it.name})
    }
    @Test fun aLargeRequestedViewAllocatesOnlyItsActualLoadedRows(){
        val result=prefix(listOf(NexusSearchOrder.Stream(listOf(v("a"),v("b")),false)),Int.MAX_VALUE)
        assertEquals(listOf("a","b"),result.rows.map{it.name});assertFalse(result.more)
    }
}
