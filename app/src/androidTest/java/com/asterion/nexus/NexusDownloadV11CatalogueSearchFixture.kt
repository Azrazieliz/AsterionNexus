package com.asterion.nexus

import android.content.Context
import com.asterion.nexus.NexusDownloadV11Contract.Member
import com.asterion.nexus.NexusDownloadV11Contract.Page
import com.asterion.nexus.NexusDownloadV11Contract.Scope
import com.asterion.nexus.NexusDownloadV11Contract.Source
import com.asterion.nexus.NexusDownloadV11Contract.Work
import org.json.JSONArray
import org.json.JSONObject

/** Synthetic media-only publisher results in the actual disposable SQLite
 * store. No DNS, account, network or live creator media is accessed. */
internal object NexusDownloadV11CatalogueSearchFixture {
    fun verify(context:Context){
        val first=Source("catalogue-relevance-fixture-a","https://publisher-a.example/","Publisher A","Artworks")
        val second=Source("catalogue-relevance-fixture-b","https://publisher-b.example/","Publisher B","Artworks")
        val query="marmaladestar"
        fun work(source:Source,id:String,title:String,facts:JSONObject=JSONObject(),complete:Boolean=true,kind:String="original")=Work(
            id,source.id,source.module,title,"fixture-identity:$id","fixture-edition",
            listOf(Member("original",source.url+"original/$id.png","$id.png","image/png")),
            complete,facts.put("workUrl",source.url+"work/$id").toString(),kind)
        val alias=JSONObject().put("creator","マーマレード★スター")
            .put("searchIdentityAliases",JSONArray().put(JSONArray(listOf("マーマレード★スター","Marmalade☆Star"))))
        val translated=work(first,"catalogue-fixture-translated","星の風景",alias)
        val local=work(first,"catalogue-fixture-local","Marmaladestar illustration")
        val unrelated=work(first,"catalogue-fixture-unrelated","Marmaladestars compressor parts")
        val preview=work(first,"catalogue-fixture-preview","Marmaladestar preview",kind="preview")
        val incomplete=work(first,"catalogue-fixture-incomplete","Marmaladestar unresolved inventory",complete=false)
        val other=work(second,"catalogue-fixture-other","Marmaladestar landscape")
        check(NexusDownloadSearchRelevance.qualifiedWork(query,translated.title,JSONObject(translated.metadata),translated.members.map{it.url}))
        check(!NexusDownloadSearchRelevance.qualifiedWork(query,unrelated.title,JSONObject(unrelated.metadata),unrelated.members.map{it.url}))
        NexusDownloadV11Store(context).use{db->
            db.putSource(first);db.putSource(second)
            val position=checkNotNull(db.beginRegisteredPosition(first,Scope.SEARCH,query,false))
            db.recordPage(first,Scope.SEARCH,query,Page(listOf(translated,unrelated,preview,incomplete),null,true),
                position.generation,qualifiedSearchWorkIds=setOf(translated.id))
            // Independently indexed positive local match must survive even
            // without a separate provider search membership for this term.
            db.putWork(local);db.putWork(other)
            val expected=setOf(translated.id,local.id)
            val scoped=db.searchWorks("Artworks",first.id,query,100).mapTo(hashSetOf()){it.id}
            check(scoped==expected){"Scoped catalogue admitted unrelated/incomplete/preview work: $scoped"}
            check(db.searchWorks("Artworks",second.id,query,100).map{it.id}==listOf(other.id))
            check(db.searchWorks("Artworks",null,query,100).mapTo(hashSetOf()){it.id}==expected+other.id)
            var cursor:NexusDownloadV11Store.CatalogueCursor?=null
            val visited=linkedSetOf<String>()
            do{
                val page=db.catalogueSlice("Artworks",first.id,query,true,cursor,1)
                for(row in page.rows)check(visited.add(row.id))
                cursor=page.next
            }while(cursor!=null)
            check(visited==expected)
        }
    }
}
