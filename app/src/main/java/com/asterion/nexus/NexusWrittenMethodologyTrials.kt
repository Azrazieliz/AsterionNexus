package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Independently construct boundary and absence probes for the actual
 * authored rule, never learn from a self-asserted pass. Unsupported compound
 * predicates are reported as untested; a score is not semantic proof. */
internal object NexusWrittenMethodologyTrials {
    data class Trial(val rule:String,val expected:String,val input:JSONObject)
    data class Plan(val trials:List<Trial>,val unsupported:List<String>)
    private fun input(scope:String,path:String,value:Any?):JSONObject? {
        if(scope !in setOf("native","case")||!path.startsWith("/"))return null
        val root=JSONObject().put("native",JSONObject()).put("context",JSONObject())
        if(value==null)return root
        val keys=path.substring(1).split('/').map{it.replace("~1","/").replace("~0","~")}
        if(keys.any{it.isEmpty()||it.toIntOrNull()!=null})return null
        var at=root.getJSONObject(if(scope=="case")"context" else "native")
        keys.dropLast(1).forEach{key->val next=JSONObject();at.put(key,next);at=next}
        at.put(keys.last(),value);return root
    }
    private fun predicate(c:JSONObject):List<Pair<JSONObject,String>>? {
        val scope=c.optString("from");val path=c.optString("path")
        val expected=c.opt("value")?:return null
        val op=c.optString("op")
        if(op !in setOf("eq","ne","lt","le","gt","ge"))return null
        val values=when(expected){
            is Boolean->listOf(expected,!expected)
            is String->listOf(expected,expected+" other")
            is Int,is Long->{
                val n=(expected as Number).toLong()
                listOfNotNull(n,if(n>Long.MIN_VALUE)n-1 else null,if(n<Long.MAX_VALUE)n+1 else null)
            }
            else->return null
        }
        fun test(v:Any):Boolean?{
            if(v is Number&&expected is Number){
                val cmp=v.toLong().compareTo(expected.toLong())
                return when(op){"eq"->cmp==0;"ne"->cmp!=0;"lt"->cmp<0;"le"->cmp<=0;"gt"->cmp>0;else->cmp>=0}
            }
            return when(op){"eq"->v==expected;"ne"->v!=expected;else->null}
        }
        val output=mutableListOf<Pair<JSONObject,String>>()
        for(v in values){
            val result=test(v)?:return null
            val wrapped=if(c.has("unit"))JSONObject().put("unit",c.getString("unit")).put("value",v) else v
            output+=(input(scope,path,wrapped)?:return null) to if(result)"satisfied" else "not-satisfied"
        }
        output+=(input(scope,path,null)?:return null) to "insufficient-observation"
        if(c.has("unit"))output+=(input(scope,path,JSONObject().put("unit",c.getString("unit")+" other").put("value",expected))?:return null) to "insufficient-observation"
        return output
    }
    private fun cases(c:JSONObject):List<Pair<JSONObject,String>>? {
        if(c.has("not"))return cases(c.getJSONObject("not"))?.map{(v,x)->v to when(x){"satisfied"->"not-satisfied";"not-satisfied"->"satisfied";else->x}}
        val proc=c.optJSONObject("procedure")
        if(proc!=null){
            val trace=proc.getJSONObject("trace");val a=proc.getString("before");val z=proc.getString("after")
            fun value(vararg steps:String)=input(trace.getString("from"),trace.getString("path"),JSONArray(steps.toList()))
            return listOf(
                (value(a,z)?:return null) to "satisfied",
                (value(z,a)?:return null) to "not-satisfied",
                (value(a)?:return null) to "insufficient-observation",
                (value(a,a,z)?:return null) to "insufficient-observation")
        }
        return predicate(c)
    }
    fun plan(policy:JSONObject):Plan{
        val trials=mutableListOf<Trial>();val unsupported=mutableListOf<String>()
        val rules=policy.getJSONArray("rules")
        for(i in 0 until rules.length()){
            val row=rules.getJSONObject(i);val id=row.getString("id")
            val generated=if((row.optJSONArray("exceptions")?.length()?:0)>0)null else cases(row.getJSONObject("condition"))
            if(generated==null){unsupported+=id;continue}
            trials+=generated.map{(value,status)->Trial(id,status,value)}
        }
        return Plan(trials,unsupported)
    }
    fun evaluate(plan:Plan,invoke:(JSONObject)->JSONObject,checkpoint:()->Unit={}):JSONObject{
        val rows=JSONArray();var matches=0
        for(case in plan.trials){
            checkpoint()
            val out=invoke(case.input)
            require(out.getString("schema")=="asterion.written-method-evaluation/1")
            val trace=out.getJSONArray("trace")
            val matching=(0 until trace.length()).map(trace::getJSONObject).filter{it.getString("rule")==case.rule}
            require(matching.size==1)
            val actual=matching.single().getString("status")
            if(actual==case.expected)matches++
            rows.put(JSONObject().put("rule",case.rule).put("input",case.input).put("expected",case.expected)
                .put("actual",actual).put("passed",actual==case.expected))
        }
        return JSONObject().put("schema","nexus.written-methodology-trials/1").put("cases",rows)
            .put("matched",matches).put("total",plan.trials.size).put("untestedRules",JSONArray(plan.unsupported))
            .put("claimsSemanticTruth",false)
    }
}
