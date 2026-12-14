package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Native evidence words address the original digest roster in its exact
 * order. Never turn an extended mask into getInt(), a truncated Long, or a
 * count inferred from a preview. An unresolved contradiction can be decisive. */
internal object NexusObservedSources {
    private const val WIDTH=24
    private const val V1="asterion.observed-associations/1"
    private const val V2="asterion.observed-associations/2"
    private val digest=Regex("[a-fA-F0-9]{64}")

    fun population(graph:JSONObject):Int{
        val roots=graph.getJSONArray("originals")
        val n=roots.length()
        require(n>0&&graph.getString("schema")==if(n<=WIDTH)V1 else V2){"Unknown written evidence format"}
        val seen=HashSet<String>()
        for(i in 0 until n){
            val id=roots.get(i)
            require(id is String&&digest.matches(id)&&seen.add(id.lowercase())){"Repeated or invalid observation"}
        }
        return n
    }

    private fun mask(raw:Any,n:Int):IntArray{
        val words=1+(n-1)/WIDTH
        if(n>WIDTH)require(raw is JSONArray&&raw.length()==words){"Incomplete observation roster"}
        return IntArray(words){i->
            val value=if(n<=WIDTH)raw else (raw as JSONArray).get(i)
            require(value is Int||value is Long){"Evidence words must be exact integers"}
            val bits=(value as Number).toLong()
            val width=minOf(WIDTH,n-i*WIDTH)
            require(bits in 0L until (1L shl width)){"Evidence points outside its source roster"}
            bits.toInt()
        }
    }

    fun opposed(row:JSONObject,n:Int,active:Boolean):Boolean{
        require(n>0)
        val support=mask(row.get("support"),n)
        val reverse=mask(row.get("opposing"),n)
        val unknown=mask(row.get("unconfirmed"),n)
        var votes=0L;var missing=0L;var contrary=false
        for(i in support.indices){
            require((support[i] and unknown[i])==0&&
                (reverse[i] and (support[i] or unknown[i]).inv())==0){"Inconsistent observation sets"}
            votes+=Integer.bitCount(support[i])
            missing+=Integer.bitCount(unknown[i])
            if(reverse[i]!=0)contrary=true
        }
        require(votes>0)
        if(active)require(votes>=3&&!contrary&&votes*4>=(votes+missing)*3){"Evidence does not support this relationship"}
        return contrary
    }
}
