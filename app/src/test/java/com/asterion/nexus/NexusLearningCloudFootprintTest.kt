package com.asterion.nexus

import org.junit.Assert.assertEquals
import org.junit.Test

class NexusLearningCloudFootprintTest {
    @Test fun sharedActiveBlocksAreCountedOnceAndUnknownProviderChangesStayUnclassified(){
        val a=NexusLearningCloudFootprint.Accumulator(1,900)
        fun ref(name:String,bytes:Long,id:Long,mtime:Long)=NexusLearningCloudFootprint.Reference(
            "/Asterion Learning/$name",bytes,NexusLearningCloudFootprint.Pin(id,mtime))
        a.retain(ref("shared",256,1,100),true)
        a.retain(ref("shared",256,1,100),false)
        a.retain(ref("shared",256,1,100),true)
        a.retain(ref("old",256,2,100),false)
        a.retain(ref("changed",128,3,100),true)
        a.retain(NexusLearningCloudFootprint.Reference("/Asterion Learning/missing",64,null),true)
        a.observe("/Asterion Learning/shared",256,false,1,100)
        a.observe("/Asterion Learning/old",256,false,2,100)
        a.observe("/Asterion Learning/changed",128,false,4,100)
        a.observe("/Asterion Learning/unknown",10,false,5,100)
        a.observe("/Asterion Learning/nested",0,true,6,100)
        val result=a.finish()
        assertEquals(650L,result.present)
        assertEquals(448L,result.required)
        assertEquals(256L,result.activeVerified)
        assertEquals(256L,result.supersededOnly)
        assertEquals(138L,result.unclassified)
        assertEquals(1L,result.unknownFolders)
        assertEquals(1,result.uncoveredEditions)
        assertEquals(900L,result.uncoveredLogical)
    }
}
