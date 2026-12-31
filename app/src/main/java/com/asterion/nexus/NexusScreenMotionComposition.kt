package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Reconcile a signed absolute screen law with a learned picture sequence.
 * The selected authored still is already a pose; its motion must not be
 * applied again to its exact key. Between two authored keys retain the
 * residual of the observed law relative to the endpoint interpolation.
 * Outside the final key retain relative movement, not an absolute offset.
 * Unobserved cells never create an invented source sample. This is measured
 * screen-space composition, not a semantic body or depth model. */
internal object NexusScreenMotionComposition {
    const val SCHEMA="e04.key-relative-screen-composition/1"

    fun anchors(shot:E04Shot,first:Int,total:Int,generatedClosure:Boolean):List<Int>{
        if(generatedClosure)return listOf(0,total-1)
        return (shot.originalKeys.map{it.frame}+shot.drawings.map{it.frame}+
            listOfNotNull(0.takeIf{shot.keyIn!=null},(shot.frames-1).takeIf{shot.keyOut!=null}))
            .distinct().sorted().map{Math.addExact(first,it)}
    }

    /** Source field pages are read independently. The interpolation baseline
     * is applied only to actual available source cells, not a new whole-film
     * array. Exact keys, including loop closure, emit zero extra motion. */
    class Cursor(private val fields:List<NexusResponsiveMotion.Field>,private val anchors:List<Int>){
        private var cachedInsertion=-1
        private var baseline:List<Pair<Array<DoubleArray?>?,Array<DoubleArray?>?>> = emptyList()
        fun displacements(frame:Int):JSONArray{
        val hit=anchors.binarySearch(frame)
        if(hit>=0)return JSONArray(List(16){JSONObject.NULL})
        val insertion=-hit-1
        val before=anchors.getOrNull(insertion-1);val after=anchors.getOrNull(insertion)
        // The signed field can be backed by a page reader. Cache only the
        // bracketing anchor rows, never seek to a distant anchor every frame.
        if(insertion!=cachedInsertion){
            baseline=fields.map{law->before?.let{law.positions[it]} to after?.let{law.positions[it]}}
            cachedInsertion=insertion
        }
        val rows=fields.mapIndexed{i,law->Triple(law.positions[frame],baseline[i].first,baseline[i].second)}
        return JSONArray().apply{
            for(k in 0 until 16){
                var x=0.0;var y=0.0;var observed=false
                for((current,opening,closing) in rows){
                    val value=current[k]?:continue
                    val a=opening?.get(k);val z=closing?.get(k)
                    val blend=if(a!=null&&z!=null)(frame-checkNotNull(before)).toDouble()/(checkNotNull(after)-checkNotNull(before))else 0.0
                    fun reference(axis:Int):Double=if(a!=null&&z!=null)a[axis]+blend*(z[axis]-a[axis])else a?.get(axis)?:z?.get(axis)?:0.0
                    x+=value[0]-reference(0);y+=value[1]-reference(1);observed=true
                }
                put(if(observed)JSONArray(listOf(x,y))else JSONObject.NULL)
            }
        }
    }
    }
}
