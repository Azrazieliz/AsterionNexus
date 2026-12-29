package com.asterion.nexus
import org.json.JSONObject
import org.junit.Test
import org.junit.Assert.*
import kotlin.math.*

class NexusDepictionIndependenceTest {
    private fun rgba(value:(Int,Int)->Int)=buildString{
        for(y in 0 until 64)for(x in 0 until 64){
            val n=value(x,y).coerceIn(0,255).toString(16).padStart(2,'0')
            append(n+n+n+"ff")
        }
    }
    private fun depiction(x:Int,y:Int)=((122+65*sin(x*.37)+45*cos(y*.28)+22*sin((x+y)*.64))).roundToInt()
    @Test fun relatedCopiesAreNotIndependentDepictions(){
        val a=NexusDepictionIndependence.signature(rgba(::depiction))
        val crop=NexusDepictionIndependence.signature(rgba{x,y->depiction(12+x/2,14+y/2)})
        val mirror=NexusDepictionIndependence.signature(rgba{x,y->depiction(63-x,y)})
        val other=NexusDepictionIndependence.signature(rgba{x,y->((130+80*cos((x-y)*.37)+35*sin(y*.66))).roundToInt()})
        assertFalse(NexusDepictionIndependence.separated(a,a))
        assertFalse(NexusDepictionIndependence.separated(a,crop))
        assertFalse(NexusDepictionIndependence.separated(a,mirror))
        assertTrue(NexusDepictionIndependence.separated(a,other))
        assertFalse(NexusDepictionIndependence.separated(a,NexusDepictionIndependence.signature(rgba{_,_->100})))
    }
    @Test fun structuredExplicitLineageAndSharedRoots(){
        fun image(root:String)=JSONObject().put("@type","ImageObject").put("mainEntityOfPage",root)
            .put("creator",JSONObject().put("@id","https://creator.example.org/artist/1"))
        val a=NexusDepictionIndependence.extract(listOf(image("https://source.example.org/work/1")))
        val b=NexusDepictionIndependence.extract(listOf(image("https://source.example.org/work/2")))
        assertNotNull(a);assertTrue(NexusDepictionIndependence.different(a,b))
        assertFalse(NexusDepictionIndependence.different(a,a))
        assertNull(NexusDepictionIndependence.extract(listOf(JSONObject().put("@type","ImageObject").put("creator","Artist"))))
        assertFalse(NexusDepictionIndependence.different(a,null))
    }
}
