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
                check(index.upsertDiscovery(listOf(expected))==1)
                val page=index.discoveryPage(listOf(marker),0,100,listOf("雪花" to 36))
                check(page.size==1&&page.single().url==expected.url){
                    "Native rows hid an eligible discovery result before paging"
                }
                check(index.discoveryPage(listOf(marker),100,100).isEmpty())
                check(AsterionContentSuggestions.relevance(listOf("雪花"),page.single().title).first>0)
                check(page.single().creators==expected.creators)
                status("DISCOVERY_CATALOGUE_OK eligible rows before paging / short CJK creator retained")
            }finally{
                // Remove only synthetic rows inserted by this run.
                db.delete("entries","source=? AND area=?",arrayOf(source,marker))
            }
        }
    }
}
