package com.azrael.pixivdumpsync

import com.asterion.nexus.NexusWebsiteOpen
import org.junit.Assert.*
import org.junit.Test

class AdaptivePanelPageTest {
    private val first=IndexedSource("https://example.org/a","Site","BOOKS",true,null,0L,
        null,10,AdaptiveProviderActions.ADAPTER,moduleArea="VIDEOS")
    private val second=first.copy(url="https://example.org/b")
    private val requested=NexusWebsiteOpen.key(second.url)
    private val modules=setOf("VIDEOS")

    @Test fun exactFocusBeatsEarlierSelectionAndKeepsRecipePageAndTerm(){
        val included=listOf(first,second)
        val all=included+first.copy(url="https://example.org/c",moduleArea="BOOKS")+
            first.copy(url="https://example.org/d",adapter="native")
        val item=IndexedItem(second.url+"/book","One",null,second.url,"BOOKS","provider_file",0L,false)
        val result=AdaptivePanelPage.read(all,modules,requested,first.url,
            mapOf(first.url to 5,second.url to 3),mapOf(first.url to "A",second.url to "100%")){source,offset,term->
            assertEquals(second,source)
            assertEquals("BOOKS",source.area)
            assertEquals(72,offset)
            assertEquals("100%",term)
            listOf(item)
        }
        assertEquals(included,result.sources)
        assertEquals(second,result.site)
        assertEquals(listOf(item),result.rows)
        assertEquals(3,result.page)
        assertEquals("100%",result.query)
    }

    @Test fun absentOrPendingReceiptNeverOpensAnotherWebsite(){
        val pending=second.copy(adapter=AdaptiveProviderActions.PENDING)
        fun page(sites:List<IndexedSource>,key:String?,url:String?)=
            AdaptivePanelPage.read(sites,modules,key,url,emptyMap(),emptyMap()){_,_,_->
                error("Must not query the first registration or a pending recipe")
            }
        assertNull(page(listOf(first),requested,first.url).site)
        assertNull(page(listOf(first),null,second.url).site)
        assertNull(page(emptyList(),null,null).site)
        val cursor=page(listOf(first,pending),requested,null)
        assertEquals(pending,cursor.site)
        assertTrue(cursor.rows.isEmpty())
    }

    @Test fun retryKeepsExactRequestAndDoesNotConvertFailureToEmpty(){
        var attempts=0
        fun read()=AdaptivePanelPage.read(listOf(first,second),modules,null,second.url,
            mapOf(second.url to 2),mapOf(second.url to "a_b")){site,offset,term->
            assertEquals(second,site)
            assertEquals(48,offset)
            assertEquals("a_b",term)
            if(++attempts==1)throw IllegalStateException("Local read failed")
            emptyList()
        }
        assertTrue(runCatching{read()}.exceptionOrNull() is IllegalStateException)
        assertEquals(second,read().site)
        assertEquals(2,attempts)
    }
}
