package com.asterion.nexus

import kotlinx.serialization.json.*
import kotlin.math.sqrt

/** Acquisition scheduling for exact full Creator lessons. Learn which typed
 * construction mechanisms have already been exposed in signed acquisitions;
 * prefer evidence containing as-yet uncovered mechanism combinations. Names,
 * narrative literals, node IDs and mere serialized size contribute nothing.
 * Exposure is not evidence that the learned mechanism actually generalizes. */
internal object NexusCreatorLessonDiversity {
    data class Lesson<T>(val lesson:T,val pin:String,val mechanics:Set<String>)

    /** Traverse the existing typed-tree representation. Features are shared
     * across domains when the same actual executable law is present. The
     * graph is never amended; exact original source bytes are still enrolled. */
    fun mechanics(tree:JsonObject):Set<String>{
        val nodes=tree.getValue("nodes").jsonArray
        require(tree.getValue("root").jsonPrimitive.int==0&&nodes.isNotEmpty())
        val features=mutableSetOf<String>()
        val visited=BooleanArray(nodes.size)
        data class Edge(val id:Int,val parentKey:String,val key:String,val parentOp:String?)
        val stack=ArrayDeque<Edge>();stack.add(Edge(0,"","root",null))
        fun kind(id:Int):String=nodes[id].jsonObject.getValue("kind").jsonPrimitive.content
        fun entry(row:JsonObject,name:String):Int?=row["entries"]?.jsonArray?.firstOrNull{
            it.jsonObject.getValue("key").jsonPrimitive.content==name
        }?.jsonObject?.getValue("value")?.jsonPrimitive?.int
        fun str(id:Int?):String?=id?.let{nodes[it].jsonObject["value"]?.jsonPrimitive?.contentOrNull}
        while(stack.isNotEmpty()){
            val edge=stack.removeLast();val id=edge.id
            require(id in nodes.indices&&!visited[id]);visited[id]=true
            val row=nodes[id].jsonObject
            require(row.getValue("id").jsonPrimitive.int==id)
            val type=kind(id)
            val op=if(type=="object")str(entry(row,"op"))else null
            val operator=if(op!=null)str(entry(row,"operator"))else null
            val code=operator?.let{"$op:$it"}?:op
            // Use local typed role transitions rather than full paths: the
            // same predicate affordance can transfer between K01 and K03.
            features+="role:${edge.parentKey}/${edge.key}:$type"
            if(code!=null){
                features+="law:$code"
                if(edge.parentOp!=null)features+="law-chain:${edge.parentOp}/$code"
            }
            when(type){
                "object"->{
                    for(item in row.getValue("entries").jsonArray){
                        val child=item.jsonObject;val key=child.getValue("key").jsonPrimitive.content
                        val childId=child.getValue("value").jsonPrimitive.int
                        require(childId>id&&childId in nodes.indices)
                        stack.add(Edge(childId,edge.key,key,code?:edge.parentOp))
                    }
                }
                "array"-> {
                    val children=row.getValue("items").jsonArray
                    // Single vs multiple child composition is meaningful;
                    // exact list length is not a new concept by itself.
                    features+="array:${edge.key}:"+when(children.size){0->"empty";1->"singleton";else->"composition"}
                    for(child in children){val childId=child.jsonPrimitive.int;require(childId>id&&childId in nodes.indices)
                        stack.add(Edge(childId,edge.key,"[]",code?:edge.parentOp))}
                }
                "integer","number"->{
                    val value=row.getValue("value").jsonPrimitive.double
                    require(value.isFinite())
                    features+="number:${edge.key}:"+when{value<0->"negative";value==0.0->"zero";value==1.0->"unit";else->"positive"}
                }
                "boolean"->features+="boolean:${edge.key}:${row.getValue("value").jsonPrimitive.boolean}"
                "string","null"->Unit
                else->error("Unknown typed Creator node")
            }
        }
        require(visited.all{it})
        return features
    }

    /** Select entirely within unsealed lessons of the requested specialist.
     * Fresh exact source roots always outrank replay. Mechanism frequency
     * discounts repeated structures without favoring larger documents.
     * Digest-based ordering supplies deterministic tie-breaking/resumption. */
    fun <T> choose(rows:List<Lesson<T>>,exposed:Set<String>,background:List<Lesson<T>> = emptyList(),tie:(String)->String):T{
        require(rows.isNotEmpty()&&rows.all{it.mechanics.isNotEmpty()})
        val prior=(rows+background).filter{it.pin in exposed}.distinctBy{it.pin}
        val counts=mutableMapOf<String,Int>()
        for(lesson in prior)for(feature in lesson.mechanics)counts[feature]=(counts[feature]?:0)+1
        val eligible=rows.filterNot{it.pin in exposed}.ifEmpty{rows}
        fun information(lesson:Lesson<T>)=lesson.mechanics.map{feature->
            val support=counts[feature]?:0
            1/sqrt(1.0+support)
        }.average()
        return eligible.maxWith(compareBy<Lesson<T>>{information(it)}.thenBy{tie(it.pin)}).lesson
    }
}
