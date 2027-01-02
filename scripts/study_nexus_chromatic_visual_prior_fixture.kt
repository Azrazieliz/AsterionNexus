@file:JvmName("NexusChromaticVisualPriorStudy")
package com.asterion.nexus

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

fun main(args:Array<String>){
    val root=File(args[0]);val manifest=JSONArray(File(root,"manifest.json").readText())
    fun bytes(row:JSONObject)=File(root,row.getString("file")).readBytes().also{
        require(NexusCorpusProtocol.hex(MessageDigest.getInstance("SHA-256").digest(it))==row.getString("sha256"))
    }
    for(profile in listOf("E01","E02")){
        val rows=(0 until manifest.length()).map(manifest::getJSONObject).filter{it.getString("profile")==profile}
        val fit=rows.filter{it.getString("role")=="construction"}
        val incumbent=mutableListOf<NexusLearnedVisualPrior.Stats>();val challenger=mutableListOf<NexusLearnedVisualPrior.ChromaticStats>()
        for(row in fit){
            val a=NexusLearnedVisualPrior.Stats();val b=NexusLearnedVisualPrior.ChromaticStats()
            val images=row.getJSONArray("images")
            for(i in 0 until images.length()){
                val image=images.getJSONObject(i);val data=bytes(image);val w=image.getInt("w");val h=image.getInt("h")
                a.add(NexusLearnedVisualPrior.observe(data,w,h,4));b.add(NexusLearnedVisualPrior.observeChromatic(data,w,h,4))
            }
            incumbent.add(a);challenger.add(b)
        }
        val former=checkNotNull(NexusLearnedVisualPrior.fit(incumbent))
        val next=checkNotNull(NexusLearnedVisualPrior.fitChromatic(challenger))
        val reopened=NexusLearnedVisualPrior.ChromaticModel.open(next.wire())
        val result=JSONArray();var every=true
        for(row in rows.filter{it.getString("role")!="construction"}){
            val values=linkedMapOf<String,NexusLearnedVisualPrior.Observation>();val all=NexusLearnedVisualPrior.Observation()
            val images=row.getJSONArray("images")
            for(i in 0 until images.length()){
                val image=images.getJSONObject(i);val e=NexusLearnedVisualPrior.evaluateChromatic(bytes(image),image.getInt("w"),image.getInt("h"),former,reopened)
                all.add(e);values.getOrPut(image.getString("scale")){NexusLearnedVisualPrior.Observation()}.add(e)
            }
            val pass=NexusLearnedVisualPrior.qualifiedScales(all,values);every=every&&pass
            result.put(JSONObject().put("family",row.getString("family")).put("role",row.getString("role")).put("qualified",pass)
                .put("all",all.wire()).put("scales",JSONObject(values.mapValues{it.value.wire()})))
        }
        println(JSONObject().put("profile",profile).put("constructionFamilies",JSONArray(fit.map{it.getString("family")}))
            .put("baselineModel",former.wire()).put("challengerModel",next.wire()).put("allIndependentFamiliesAndScalesQualified",every).put("held",result))
    }
}
