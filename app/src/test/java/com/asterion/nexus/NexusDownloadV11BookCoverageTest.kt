package com.asterion.nexus

import com.asterion.nexus.NexusDownloadV11Contract.Member
import com.asterion.nexus.NexusDownloadV11Contract.Source
import com.asterion.nexus.NexusDownloadV11Contract.Work
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusDownloadV11BookCoverageTest{
    private val originalUrl="https://original.example/title"
    private val englishUrl="https://english.example/title"
    private fun claim(original:Boolean)=JSONObject().put("relation",if(original)"workTranslation"else "translationOfWork")
        .put("sourceWorkUrl",if(original)originalUrl else englishUrl).put("url",if(original)englishUrl else originalUrl)
        .put("language",if(original)"en"else "ja")
    private fun meta(original:Boolean,format:String)=JSONObject().put("workUrl",if(original)originalUrl else englishUrl)
        .put("language",if(original)"ja"else "en").put("bookKind",if(format=="written")"light-novel"else "comic")
        .put("bookEdition","edition-1").put("bookFormat",format).put("inventorySource","exact-publisher-title")
        .put("related",JSONArray().put(claim(original))).toString()
    private fun written(original:Boolean,numbers:List<Int>,sourceId:String):Work{
        val base=if(original)originalUrl else englishUrl;val name=if(original)"o"else "e"
        return Work(name,sourceId,"Books","Title",name,name,numbers.mapIndexed{i,n->
            Member(name+n,"$base/chapter-$n","$name$n.epub","application/epub+zip",method="novel-chapter",
                metadata=JSONObject().put("role","written-chapter").put("seriesUrl",base).put("number",n)
                    .put("chapterOrdinal",i+1).put("chapterTitle","Chapter $n").toString())
        },true,meta(original,"written"),"written")
    }
    @Test fun missingMiddleChapterUsesOriginalNotCompressedEnglishOrdinal(){
        val originalSource=Source("original",originalUrl,"Original","Books")
        val englishSource=Source(NexusCorpusProtocol.digest("book-english-origin\u0000"+englishUrl),englishUrl,"English","Books")
        val original=written(true,listOf(1,2,3),originalSource.id)
        val english=written(false,listOf(1,3),englishSource.id)
        val plan=checkNotNull(NexusDownloadV11BookCoverage.plan(original,english))
        assertEquals(listOf("e1","o2","e3"),plan.members.map{it.id})
        assertEquals(listOf(1,2,3),plan.members.map{JSONObject(it.metadata).getInt("chapterOrdinal")})
        assertEquals(1,plan.coverage.getInt("originalTranslationUnits"))
        val work=NexusDownloadV11BookCoverage.compose(original,originalSource,original,originalSource,english,englishSource,claim(true),plan)
        val foreign=checkNotNull(NexusDownloadV11BookCoverage.route(originalSource,work,work.members[1]))
        assertEquals(original.members,foreign.work.members)
        val donor=checkNotNull(NexusDownloadV11BookCoverage.route(originalSource,work,work.members[2]))
        assertEquals(english.members,donor.work.members)
        assertEquals(2,JSONObject(donor.member.metadata).getInt("chapterOrdinal"))
    }
    @Test fun registeredEnglishSelectionKeepsIdentityButRoutesMissingOriginal(){
        val englishSource=Source("registered-english",englishUrl,"English","Books")
        val originalSource=Source(NexusCorpusProtocol.digest("book-original-origin\u0000"+originalUrl),originalUrl,"Original","Books")
        val original=written(true,listOf(1,2,3),originalSource.id)
        val english=written(false,listOf(1,3),englishSource.id)
        val plan=checkNotNull(NexusDownloadV11BookCoverage.plan(original,english))
        val work=NexusDownloadV11BookCoverage.compose(english,englishSource,original,originalSource,english,englishSource,claim(true),plan)
        assertEquals(english.id,work.id)
        assertEquals(originalSource.id,NexusDownloadV11BookCoverage.route(englishSource,work,work.members[1])?.source?.id)
        assertEquals(englishSource.id,NexusDownloadV11BookCoverage.route(englishSource,work,work.members[2])?.source?.id)
    }
    @Test fun incompleteOriginAndUncomparableEnglishCannotCertifyEnglishCoverage(){
        val original=written(true,listOf(1,2),"o")
        val english=written(false,listOf(1,2,3),"e")
        assertNull(NexusDownloadV11BookCoverage.plan(original.copy(completeInventory=false),english))
        val plan=checkNotNull(NexusDownloadV11BookCoverage.plan(original,english))
        assertEquals(0,plan.englishUnits)
        assertFalse(plan.coverage.getBoolean("englishChapterInventoryComparable"))
        assertEquals(original.members,plan.members)
    }
    private fun illustrated(original:Boolean,counts:List<Int>):Work{
        val base=if(original)originalUrl else englishUrl;val name=if(original)"o"else "e"
        val members=counts.flatMapIndexed{ch,count->(1..count).map{p->
            val chapter=ch+1;val url="$base/chapter-$chapter"
            Member("$name-$chapter-$p","$url/$p.png","$name-$chapter-$p.png","image/png",
                metadata=JSONObject().put("role","book-page").put("chapterOrdinal",chapter).put("volumeOrdinal",1)
                    .put("pageOrdinal",p).put("chapterUrl",url).put("chapterTitle","Chapter $chapter").toString())
        }}
        return Work(name,name,"Books","Title",name,name,members,true,meta(original,"illustrated"),"illustrated")
    }
    @Test fun unequalEnglishComicPageRosterUsesCompleteSourceChapter(){
        val original=illustrated(true,listOf(2,3));val english=illustrated(false,listOf(2,2))
        val plan=checkNotNull(NexusDownloadV11BookCoverage.plan(original,english))
        assertEquals(listOf("e-1-1","e-1-2","o-2-1","o-2-2","o-2-3"),plan.members.map{it.id})
        assertEquals(1,plan.englishUnits)
        assertTrue(plan.coverage.getBoolean("englishChapterInventoryComparable"))
    }
}
