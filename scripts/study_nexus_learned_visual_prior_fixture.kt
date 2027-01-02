@file:JvmName("NexusLearnedVisualPriorStudy")

package com.asterion.nexus
import java.io.File
import org.json.JSONArray
import java.security.MessageDigest
fun main(args:Array<String>){
 val root=File(args[0]);val rows=JSONArray(File(root,"manifest.json").readText());val models=mutableMapOf<String,NexusLearnedVisualPrior.Model>()
 fun bytes(row:org.json.JSONObject)=File(root,row.getString("file")).readBytes().also{require(MessageDigest.getInstance("SHA-256").digest(it).joinToString(""){b->"%02x".format(b)}==row.getString("sha256"))}
 for(profile in listOf("E01","E02")){
   val group=(0 until rows.length()).map{rows.getJSONObject(it)}.filter{it.getString("profile")==profile}
   val construction=group.filter{it.getString("role")=="construction"}
   val stats=construction.map{row->val acc=NexusLearnedVisualPrior.Stats();val images=row.getJSONArray("images");for(i in 0 until images.length()){val img=images.getJSONObject(i);acc.add(NexusLearnedVisualPrior.observe(bytes(img),img.getInt("w"),img.getInt("h"),2))};println("fit "+row.getString("family")+" "+acc.observations);acc}
   val model=checkNotNull(NexusLearnedVisualPrior.fit(stats));val reopened=NexusLearnedVisualPrior.Model.open(model.wire());println(profile+" "+model.wire())
   for(row in group.filter{it.getString("role")!="construction"}){val acc=NexusLearnedVisualPrior.Observation();val scales=linkedMapOf<String,NexusLearnedVisualPrior.Observation>();val images=row.getJSONArray("images");for(i in 0 until images.length()){val img=images.getJSONObject(i);val value=NexusLearnedVisualPrior.evaluate(bytes(img),img.getInt("w"),img.getInt("h"),reopened);acc.add(value);scales.getOrPut(img.getString("scale")){NexusLearnedVisualPrior.Observation()}.add(value)};println(profile+" "+row.getString("role")+" "+row.getString("family")+" "+acc.wire());for((scale,value) in scales)println("    "+scale+" "+value.wire());require(NexusLearnedVisualPrior.qualifiedScales(acc,scales))}
 }
}
