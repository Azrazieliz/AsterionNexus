package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.math.abs

class NexusAnimationRemapTest{
    private fun tree(vararg parents:Int):ByteArray{
        val out=ByteBuffer.allocate(parents.size*38).order(ByteOrder.LITTLE_ENDIAN)
        val rest=DoubleArray(parents.size)
        for((j,parent) in parents.withIndex()){
            val delta=(j+1)*0.25
            rest[j]=delta+rest.getOrElse(parent){0.0}
            out.putShort((parent+1).toShort()).putDouble(delta).putDouble(0.0).putDouble(0.0)
            out.putFloat(-rest[j].toFloat()).putFloat(0f).putFloat(0f)
        }
        return out.array()
    }
    private val from=E04PivotTree.read(tree(-1,0,0,2),4)
    private val to=E04PivotTree.read(tree(-1,0,1,0,1),5)
    private val a=E04Rig(4,"a".repeat(64)).set(0,0,listOf(10.0,0.0,1.0))
        .set(1,2,listOf(42.0,10.0,16.0))
        .set(2,5,listOf(25.0,720.0,-70.0)).set(3,2,listOf(-52.0,42.0,240.0))
        .set(3,8,listOf(34.0,-125.0,705.0))
    private val b=E04Rig(5,"b".repeat(64)).set(3,1,listOf(3.0,5.0,4.0))
    private val pairs=mapOf(0 to 0,2 to 1,3 to 4)
    @Test fun appliesEveryMappedSampleInTheChosenBasisOnly(){
        for(smooth in listOf(true,false))for(axis in E04Basis.values()){
            val donor=a.copy(smooth=smooth)
            val original=b.copy(smooth=smooth)
            val next=E04PivotMap(pairs,axis).apply(from,to,donor,original,12)
            assertEquals(1,original.keys.size)
            assertTrue(next.matches(b))
            assertEquals(5,next.keys.size)
            assertEquals(1,axis.x*axis.y*axis.z)
            for(t in 0 until 12){
                assertEquals(original.at(3,t),next.at(3,t))
                assertEquals(original.at(2,t),next.at(2,t))
                for((i,j) in pairs){
                    val desired=axis.turn(donor.at(i,t))
                    val actual=next.at(j,t)
                    assertTrue((0..2).all{abs(desired[it]-actual[it])<1e-8})
                }
            }
        }
    }
    @Test fun rejectsOrdinalGuessingOverwritesAndWrongInverseBinds(){
        fun bad(map:Map<Int,Int>,frames:Int=12,target:E04Rig=b)=
            assertTrue(runCatching{E04PivotMap(map,E04Basis.SAME).apply(from,to,a,target,frames)}.isFailure)
        bad(mapOf(3 to 4))
        bad(mapOf(0 to 0,3 to 4))
        bad(mapOf(0 to 0,2 to 4))
        bad(mapOf(0 to 0,2 to 1,1 to 1))
        bad(mapOf(0 to 0,2 to 3))
        bad(pairs,8)
        bad(pairs,target=b.copy(smooth=false))
        val damaged=tree(-1,0)
        ByteBuffer.wrap(damaged).order(ByteOrder.LITTLE_ENDIAN).putFloat(38+26,-99f)
        assertTrue(runCatching{E04PivotTree.read(damaged,2)}.isFailure)
        assertTrue(runCatching{E04PivotTree.read(tree(-1,1),2)}.isFailure)
    }
    @Test fun privateOriginSurvivesReopenAndIsNotAControlInput(){
        val h="c".repeat(64)
        val mesh=E04Surface(UUID.randomUUID().toString(),"output-0.glb",80L,h,
            UUID.randomUUID().toString(),h,h,skin=b,motionMap=h)
        val shot=E04Shot(instruction="Rotate the top branch",surface=mesh)
        val take=E04Take("one",name="study",shots=listOf(shot))
        assertEquals(take,E04Take.read(take.json()))
        assertFalse(mesh.json(true).has("motionMap"))
        assertFalse(mesh.copy(motionMap=null).json().has("motionMap"))
        assertTrue(runCatching{take.copy(brief=h).check()}.isFailure)
        assertTrue(runCatching{mesh.copy(skin=null)}.isFailure)
    }
}
