package com.azrael.pixivdumpsync

import org.json.JSONObject

/** Only the organic ordinal, never a provider-supplied request URL.
 * The parent receipt already binds query, category and logical page. */
data class SearchIndexStep(val first:Long,val next:Long?,val incomplete:Boolean=false){
    init{
        require(first>0L)
        require(next==null||(!incomplete&&next>first&&next-first<=50L))
    }
    val finished get()=next==null&&!incomplete
}

/** Separate broad-index position per area even when several areas are
 * searched concurrently. A retry of an older incomplete page must never
 * rewrite the selection of a later one. */
class SearchIndexCursor(private val prior:Map<String,SearchIndexStep> = emptyMap(),
                        private val retry:Map<String,SearchIndexStep> = emptyMap()){
    fun first(id:String,page:Int):Long?{
        require(page>=0)
        val selected=if(page==0)1L else{
            val previous=checkNotNull(prior[id]){"No earlier index position. Retry the preceding page or run a fresh search."}
            check(!previous.incomplete){"Earlier index position incomplete. Retry the preceding page."}
            previous.next
        }
        val replay=retry[id]
        check(replay==null||selected==replay.first||selected==null&&replay==prior[id]){
            "The public index changed. Run a fresh search."
        }
        check(selected==null||selected in (page+1L)..(page*50L+1L)){"Invalid public index position"}
        return selected
    }

    fun after(observed:List<SearchRoutePage>):Map<String,SearchIndexStep>{
        // A terminal route is carried forward as a position, not counted
        // as a new response. A failed retry keeps its earlier observation.
        val positions=prior.filterValues{it.finished}.toMutableMap()
        positions.putAll(retry)
        for(route in observed)route.index?.let{positions[route.id]=it}
        return positions
    }

    companion object{
        internal const val FIELD="organic_positions"
        internal fun encode(positions:Map<String,SearchIndexStep>)=JSONObject().apply{
            for((id,step)in positions)put(id,JSONObject().put("first",step.first)
                .put("next",step.next?:JSONObject.NULL).put("incomplete",step.incomplete))
        }
        internal fun decode(data:JSONObject?):Map<String,SearchIndexStep>{
            if(data==null)return emptyMap()
            return data.keys().asSequence().associateWith{id->
                val row=data.getJSONObject(id)
                check(row.has("next"))
                SearchIndexStep(row.getLong("first"),if(row.isNull("next"))null else row.getLong("next"),
                    row.getBoolean("incomplete"))
            }
        }
    }
}
