package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class BookProviderPagingTest {
    @Test fun failedRouteRetriesItsOwnCursorWhileOtherRoutesAdvance(){
        val requests=java.util.Collections.synchronizedList(mutableListOf<Pair<String,String>>())
        val archiveFails=java.util.concurrent.atomic.AtomicBoolean(true)
        val pages=CatalogDiscovery.BookPages("Example"){route,cursor->
            requests.add(route to cursor)
            if(route=="Internet Archive"&&archiveFails.get())error("Temporary unavailable")
            val more=route=="Project Gutenberg"&&cursor=="1"
            val url="https://example.org/"+route.replace(" ","-")+"/"+cursor+".epub"
            CatalogDiscovery.BookRouteResult(listOf(CatalogHit("Example book",route,url,CatalogKind.EPUB)),
                listOf(url),if(more)"2" else if(route=="Internet Archive"&&cursor=="1")"2" else null)
        }
        val first=pages.page(0)
        assertTrue(first.hasMore);assertEquals(3,first.successful);assertEquals(1,first.failures.size)
        val second=pages.page(1)
        assertEquals(1,second.successful);assertFalse(second.hasMore)
        archiveFails.set(false)
        val retry=pages.page(0)
        assertTrue(retry.hasMore);assertTrue(retry.failures.isEmpty())
        assertEquals(4,retry.successful)
        assertEquals(1,requests.count{it==("Project Gutenberg" to "1")})
        assertEquals(2,requests.count{it==("Internet Archive" to "1")})
        assertEquals(1,pages.page(2).successful)
        assertEquals(1,requests.count{it==("Internet Archive" to "2")})
    }
    @Test fun continuationDoesNotFollowArbitraryHostOrChangeQuery(){
        assertEquals("2",CatalogDiscovery.nextBookPage("https://gutendex.com/books/?search=Example&page=2",
            "gutendex.com","/books/","search","Example",1))
        assertThrows(IllegalArgumentException::class.java){
            CatalogDiscovery.nextBookPage("https://evil.example/books/?search=Example&page=2","gutendex.com","/books/","search","Example",1)
        }
        assertThrows(IllegalArgumentException::class.java){
            CatalogDiscovery.nextBookPage("https://gutendex.com/books/?search=Different&page=2","gutendex.com","/books/","search","Example",1)
        }
    }

    @Test fun restoredBookCheckpointRetriesOnlyItsUnresolvedRoute(){
        val requests=java.util.Collections.synchronizedList(mutableListOf<Pair<String,String>>())
        val archiveFails=java.util.concurrent.atomic.AtomicBoolean(true)
        val fetch:(String,String)->CatalogDiscovery.BookRouteResult={route,cursor->
            requests.add(route to cursor)
            if(route=="Internet Archive"&&archiveFails.get())error("Temporary unavailable")
            val url="https://example.org/"+route.replace(" ","-")+"/"+cursor+".epub"
            CatalogDiscovery.BookRouteResult(listOf(CatalogHit("Example book",route,url,CatalogKind.EPUB)),
                listOf(url),if(route=="Project Gutenberg"&&cursor=="1")"2" else null)
        }
        var durable:org.json.JSONObject?=null
        val first=CatalogDiscovery.BookPages("Example",checkpoint={durable=org.json.JSONObject(it.toString())},fetch=fetch)
        assertEquals(3,first.page(0).successful)
        val saved=checkNotNull(durable)
        archiveFails.set(false)
        val restored=CatalogDiscovery.BookPages("Example",saved,fetch=fetch)
        assertEquals(4,restored.page(0).successful)
        assertEquals(1,requests.count{it==("Project Gutenberg" to "1")})
        assertEquals(2,requests.count{it==("Internet Archive" to "1")})
        assertEquals(1,restored.page(1).successful)
        assertEquals(1,requests.count{it==("Project Gutenberg" to "2")})
        assertThrows(IllegalStateException::class.java){
            CatalogDiscovery.BookPages("Different",saved,fetch=fetch)
        }
    }

}
