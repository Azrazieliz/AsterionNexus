package com.asterion.nexus

import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject

/** Wider 2D observations. Unmarked queries and cells remain unknown;
 * depth/variance are never requested or manufactured from an illustration. */
internal object NexusRecognitionWideDrawing {
    const val SIDE=32
    const val QUERIES=8
    // Region classifier has three visible classes; its final logit is
    // reserved for independently observed absence, not another object.
    val classes=listOf("Subject","Subject part","Object")
    val questions=listOf("Region search brief" to 128,"Observation question" to 128,"Observed answer" to 127,
        "Conditional question" to 64,"Condition" to 64,"Answer under this condition" to 127,
        "Correction question" to 64,"Prior answer" to 64,"Corrected answer" to 127)
    data class Region(val cells:List<Int> = List(SIDE*SIDE){-1},val point:Int?=null,val category:Int?=null,val known:Boolean?=null){
        val used get()=cells.any{it!=-1}||point!=null||category!=null||known!=null
        fun mark(index:Int,tool:NexusRecognitionDrawing.Tool):Region{
            require(index in cells.indices)
            val value=when(tool){NexusRecognitionDrawing.Tool.REGION,NexusRecognitionDrawing.Tool.POINT->1
                NexusRecognitionDrawing.Tool.OUTSIDE->0;NexusRecognitionDrawing.Tool.CLEAR->-1}
            return copy(cells=cells.toMutableList().apply{set(index,value)},
                point=when{tool==NexusRecognitionDrawing.Tool.POINT->index;point==index&&value!=1->null;else->point})
        }
        fun box():List<Double>{
            val inside=cells.indices.filter{cells[it]==1}
            if(inside.isEmpty())return emptyList()
            return listOf(inside.minOf{it%SIDE}/SIDE.toDouble(),inside.minOf{it/SIDE}/SIDE.toDouble(),
                (inside.maxOf{it%SIDE}+1)/SIDE.toDouble(),(inside.maxOf{it/SIDE}+1)/SIDE.toDouble())
        }
    }
    data class Draft(val regions:List<Region> = List(QUERIES){Region()},val text:List<String> = List(questions.size){""},val completeCoverage:Boolean=false)
    fun encode(source:String,draft:Draft):String{
        require(NexusCorpusProtocol.sha.matches(source)&&draft.regions.size==QUERIES&&draft.text.size==questions.size)
        val r=draft.regions
        require(r.any{it.used}){"Mark at least one visible region."}
        r.forEachIndexed{i,v->
            require(v.cells.size==SIDE*SIDE&&v.cells.all{it in -1..1})
            if(v.used){
                require(1 in v.cells&&0 in v.cells&&v.point!=null&&v.point in v.cells.indices&&v.cells[checkNotNull(v.point)]==1&&
                    v.category!=null&&v.category in classes.indices&&v.known!=null){"Region ${i+1}: mark inside/outside, a visible point, a region type and knownness."}
            }
        }
        val points=r.mapNotNull{it.point};require(points.size==points.distinct().size){"Mark a distinct point for each observed region."}
        val t=draft.text
        for((i,field) in t.withIndex()){
            val (label,limit)=questions[i];val raw=NexusCorpusProtocol.utf8(field)
            require(field.isNotBlank()&&raw.size<=limit&&String(raw,Charsets.UTF_8)==field&&field.none{it.isISOControl()}){"Check $label."}
        }
        require(t[1]!=t[2]&&t[5] !in listOf(t[3],t[4])&&t[8] !in listOf(t[6],t[7])){"Answers must differ from the questions and prior answers."}
        val valid=r.map{if(it.used)1 else 0}
        val known=r.map{if(it.known==true)1 else 0}
        // Only the owner's explicit complete coverage can teach no-object
        // slots. Otherwise unmarked queries remain ignored, not negatives.
        val knownValid=r.map{if(it.used||draft.completeCoverage)1 else 0}
        val maskValidity=r.flatMap{v->if(!v.used&&draft.completeCoverage)List(SIDE*SIDE){1}else v.cells.map{if(it==-1)0 else 1}}
        val positions=r.flatMap{v->v.point?.let{listOf((it%SIDE+.5)/SIDE,(it/SIDE+.5)/SIDE,0.0,0.0)}?:List(4){0.0}}
        val cells=r.flatMap{it.cells}
        val perception=JSONObject().put("brief",t[0])
            .put("masks",JSONArray(cells.map{if(it==1)1 else 0})).put("mask_valid",JSONArray(maskValidity))
            .put("classes",JSONArray(r.map{it.category?:if(draft.completeCoverage)3 else -100})).put("knownness",JSONArray(known)).put("knownness_valid",JSONArray(knownValid))
            .put("boxes",JSONArray(r.flatMap{if(it.used)it.box()else List(4){0.0}}))
            .put("boxes_valid",JSONArray(valid.flatMap{v->List(4){v}}))
            .put("positions",JSONArray(positions)).put("positions_valid",JSONArray(valid.flatMap{v->listOf(v,v,0,0)}))
            .put("visibility",JSONArray(valid.flatMap{v->listOf(v,0)})).put("visibility_valid",JSONArray(valid.flatMap{v->listOf(v,0)}))
        val construction=JSONObject().put("labels",JSONArray(r.indices.map{it.toString()})).put("valid",JSONArray(valid))
            .put("adjacency",JSONArray(r.indices.flatMap{i->r.indices.map{j->if(i==j&&r[i].used)1 else 0}}))
            .put("fields",JSONArray(r.indices.flatMap{i->(if(r[i].used)r[i].box()else List(4){0.0})+List(4){0.0}+known[i].toDouble()+List(7){0.0}}))
        fun answer(question:Int,response:Int)=JSONObject().put("brief",t[question]).put("response",t[response])
        val body=JSONObject().put("schema","nexus.initial-recognition-observations/2").put("source",source)
            .put("perception",perception).put("construction",construction).put("native-observation",answer(1,2))
            .put("native-conditioning",answer(3,5).put("condition",t[4])).put("observation-correction",answer(6,8).put("prior",t[7]))
        return Json.parseToJsonElement(body.toString()).toString().also{NexusRecognitionIntake.observations(source,NexusCorpusProtocol.utf8(it))}
    }
}
