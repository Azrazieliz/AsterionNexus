package com.azrael.pixivdumpsync

import android.app.Instrumentation
import android.content.ContentValues
import java.util.UUID

/** Real Android SQLite coverage; synthetic catalog rows only, no provider or owner media. */
internal object NexusDiscoverySimulation {
    fun run(instrumentation:Instrumentation,status:(String)->Unit){
        val context=instrumentation.targetContext
        val marker="NEXUS_TEST_DISCOVERY_"+UUID.randomUUID().toString()
        val source="https://example.test/"+marker
        SourceIndexDb(context).use{index->
            val db=index.writableDatabase
            try{
                db.beginTransaction()
                try{
                    // This used to occupy three empty recommendation pages after
                    // the UI discarded native entries *after* SQL LIMIT/OFFSET.
                    repeat(320){n->
                        val row=ContentValues().apply{
                            put("url",source+"/native-"+n);put("source",source)
                            put("title","雪花 illustration "+n);put("area",marker)
                            put("kind","image");put("discovered_at",1000L+n)
                        }
                        check(db.insertOrThrow("entries",null,row)>0)
                    }
                    db.setTransactionSuccessful()
                }finally{db.endTransaction()}
                val expected=IndexedItem(source+"/external","雪花 selected work",null,source,
                    marker,"image",1L,false,discoveryQuery="雪花",creators=listOf("雪花"))
                val second=expected.copy(url=source+"/second",title="雪花 alternate",discoveredAt=0L)
                check(index.upsertDiscovery(listOf(expected,second))==2)
                val through=index.titleCandidateEnd()
                val terms=listOf("雪花" to 36)
                val page=index.discoveryRows(listOf(marker),through,1000L,null,1,terms)
                check(page.size==1&&page.single().item.url==expected.url){
                    "Native rows hid an eligible discovery result before paging"
                }
                val first=page.single()
                // A typical owner pages without consuming anything. Both
                // CASE scores and a literal zero must advance numerically.
                for(preferences in listOf(terms,emptyList())){
                    val cursor=index.discoveryRows(listOf(marker),through,1000L,null,1,preferences).single().position
                    val remaining=index.discoveryRows(listOf(marker),through,1000L,cursor,10,preferences)
                    check(remaining.single().item.url==second.url){"Untouched suggestion repeated at the page boundary"}
                    check(index.discoveryRows(listOf(marker),through,1000L,remaining.single().position,10,preferences).isEmpty())
                }
                // Remove the first display row while its consumer holds the
                // cursor and insert a higher-ranked row in the newer catalogue.
                db.update("entries",ContentValues().apply{put("queued",1)},"url=?",arrayOf(expected.url))
                check(index.upsertDiscovery(listOf(expected.copy(url=source+"/later",discoveredAt=1001L)))==1)
                val continued=index.discoveryRows(listOf(marker),through,1000L,first.position,10,terms)
                check(continued.single().item.url==second.url){"Rebased offset skipped a surviving discovery row"}
                check(index.discoveryRows(listOf(marker),through,1000L,continued.single().position,10,terms).isEmpty())
                check(AsterionContentSuggestions.relevance(listOf("雪花"),first.item.title).first>0)
                check(first.item.creators==expected.creators)
                // A legacy card whose title is a path outranks the matching clean
                // card on poster availability, but its exact row is not admissible.
                val base="https://"+UUID.randomUUID()+".invalid/edition"
                val valid=expected.copy(url=base+"?utm_source=b",source=base,
                    title="Aurora edition",discoveryQuery="Aurora",creators=emptyList())
                val invalid=valid.copy(url=base+"?utm_source=a",title="/Aurora edition",
                    preview=base+".png")
                try{
                    check(index.upsertDiscovery(listOf(invalid,valid))==2)
                    val selected=AsterionContentSuggestions.discoveryPage(context,marker,"Aurora",null,localOnly=true)
                    check(selected.picks.single().url==valid.url){"An inadmissible alias hid the eligible suggestion"}
                }finally{db.delete("entries","source=? AND area=? AND url IN (?,?)",arrayOf(base,marker,valid.url,invalid.url))}
                // A fresh user need not start a recurring watch to see
                // real unqueued matches from an enabled exact publisher.
                index.add(source,"Synthetic publisher",marker)
                val local=source+"/native-1"
                fun selection()=index.discoveryRows(listOf(marker),through,Long.MAX_VALUE,
                    null,1,terms,includeConnected=true,selected=local).singleOrNull()?.item
                check(selection()?.url==local)
                check(index.discoveryRows(listOf(marker),through,Long.MAX_VALUE,
                    null,1,terms,selected=local).isEmpty())
                db.update("sources",ContentValues().apply{put("enabled",0)},"url=?",arrayOf(source))
                check(selection()==null)
                db.update("sources",ContentValues().apply{put("enabled",1)},"url=?",arrayOf(source))
                db.update("entries",ContentValues().apply{put("queued",1)},"url=?",arrayOf(local))
                check(selection()==null)
                val outside="https://public-result.test/$marker.epub"
                val hit=AsterionSearchHub.Found(marker,outside,"Synthetic",kind="epub")
                check(index.keepForSuggestions(marker,mapOf(4 to sequenceOf(hit)))==1)
                check(index.watches(marker).isEmpty())
                check(index.keepForSuggestions(marker,mapOf(4 to sequenceOf(hit)))==0)
                val saved=index.discoveryRows(listOf("BOOKS"),Long.MAX_VALUE,Long.MAX_VALUE,
                    null,1,emptyList(),selected=outside).single().item
                check(saved.url==outside&&saved.discoveryQuery==marker&&!saved.queued)
                status("DISCOVERY_CATALOGUE_OK eligible rows before paging / short CJK creator retained")
            }finally{
                // Remove only synthetic rows inserted by this run.
                db.delete("entries","source=? AND area=?",arrayOf(source,marker))
                db.delete("sources","url=? AND area=?",arrayOf(source,marker))
                db.delete("entries","url=? AND discovery_query=?",
                    arrayOf("https://public-result.test/$marker.epub",marker))
            }
        }
    }
}
