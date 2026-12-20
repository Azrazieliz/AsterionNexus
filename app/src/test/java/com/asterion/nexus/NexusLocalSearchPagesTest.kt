package com.asterion.nexus

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class NexusLocalSearchPagesTest {
    private suspend fun await(page:NexusLocalSearchPages<*>){
        withTimeout(5_000){while(page.busy)delay(1)}
    }

    @Test fun failedMoreKeepsExactOriginalsAndRetriesItsOwnOffset()=runBlocking{
        val calls=mutableListOf<Int>()
        var fail=true
        val page=NexusLocalSearchPages(this,{"edition-1"},{it:String->it}){offset->
            calls+=offset
            when(offset){
                0->listOf("Exact book A") to 64
                64->{if(fail)throw IOException("Temporary local read");listOf("Exact book B") to null}
                else->error("unexpected offset")
            }
        }
        page.page();await(page)
        page.page();await(page)
        assertEquals(listOf("Exact book A"),page.rows)
        assertEquals(64,page.next)
        assertTrue(page.retryOnly)
        assertTrue(page.problem.isNotBlank())
        val prefix=page.orderedPage()
        assertTrue(prefix.more)
        assertEquals(page.rows,prefix.rows)
        val sorted=NexusSearchOrder.prefix("Name A–Z",
            listOf(prefix,NexusSearchOrder.Stream(listOf("Later separate original"),false)),64){
            NexusSearchOrder.Value(it,1,0,false,it)
        }
        assertEquals(listOf("Exact book A"),sorted.rows)
        assertEquals(setOf(0),sorted.hungry)
        page.page();await(page) // ordered auto-pagination can't bypass Retry
        assertEquals(listOf(0,64),calls)
        fail=false
        page.retry();await(page)
        assertEquals(listOf(0,64,64),calls)
        assertEquals(listOf("Exact book A","Exact book B"),page.rows)
        assertNull(page.next)
        assertTrue(page.problem.isBlank())
        assertFalse(page.retryOnly)
    }

    @Test fun changedSourceBeforeOrDuringFailedContinuationCannotReuseItsRows()=runBlocking{
        for(changeDuringRead in listOf(false,true)){
            var revision="first"
            val calls=mutableListOf<Int>()
            val page=NexusLocalSearchPages(this,{revision},{it:String->it}){offset->
                calls+=offset
                if(offset==64){
                    revision="replacement"
                    throw IOException("Change during local read")
                }
                (if(revision=="first")listOf("Previous exact original") else listOf("Reopened original")) to 64
            }
            page.page();await(page)
            if(!changeDuringRead)revision="replacement"
            page.page();await(page)
            assertTrue(page.rows.isEmpty())
            assertFalse(page.retryOnly)
            assertNull(page.next)
            assertTrue(page.problem.contains("Catalogue changed"))
            page.retry();await(page)
            assertEquals(if(changeDuringRead)listOf(0,64,0)else listOf(0,0),calls)
            assertEquals(listOf("Reopened original"),page.rows)
        }
    }

    @Test fun explicitRefreshIsNotAnImplicitRetryOfAnOldOffset()=runBlocking{
        val calls=mutableListOf<Int>()
        val page=NexusLocalSearchPages(this,{"edition-1"},{it:String->it}){offset->
            calls+=offset
            if(offset!=0)throw IOException("Temporary local read")
            listOf("Original A") to 64
        }
        page.page();await(page)
        page.page();await(page)
        assertTrue(page.retryOnly)
        page.refresh();await(page)
        assertEquals(listOf(0,64,0),calls)
        assertFalse(page.retryOnly)
        assertEquals(listOf("Original A"),page.rows)
    }
}
