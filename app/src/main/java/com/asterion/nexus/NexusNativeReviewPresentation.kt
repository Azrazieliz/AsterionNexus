package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Presentation only: a missing, invalid or ambiguous native value is never
 * converted into a new confidence score or a canonical observation. */
internal object NexusNativeReviewPresentation{
    fun probability(value:Any?):Double?{
        val n=(value as? Number)?.toDouble()?:return null
        return n.takeIf{it.isFinite()&&it>=0.0&&it<=1.0}
    }
    fun label(key:String):String=key.replace(Regex("([a-z])([A-Z])"),"$1 $2")
        .replace('_',' ').replace('-',' ').replaceFirstChar{it.uppercase()}
    fun display(value:Any?):String=when{
        value==null||value==JSONObject.NULL->"Not established"
        value is JSONObject->value.length().toString()+" fields"
        value is JSONArray->value.length().toString()+" entries"
        value is Boolean->if(value)"Yes" else "No"
        else->value.toString()
    }
}
