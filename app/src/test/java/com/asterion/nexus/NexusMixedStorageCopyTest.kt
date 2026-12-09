package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusMixedStorageCopyTest {
    private val sha="a".repeat(64)
    private fun item(path:String,id:String,hash:String=sha)=
        NexusMixedStorageCopy.Node(path,id,"application/octet-stream",3L,42L,3L,hash)
    private fun folder(id:String)=NexusMixedStorageCopy.Node("",id,"vnd.android.document/directory",0L,0L,0L,"")
    @Test fun exactCrossStorageTreeRequiresEveryPathAndReturnedIdentity(){
        val source=listOf(folder("source"),item("file","source-file"))
        val result=listOf(folder("dest"),item("file","dest-file"))
        val ids=mapOf("" to "dest","file" to "dest-file")
        assertTrue(NexusMixedStorageCopy.sameContent(source,result,ids,true))
        assertFalse(NexusMixedStorageCopy.sameContent(source,result.dropLast(1),ids,true))
        assertFalse(NexusMixedStorageCopy.sameContent(source,result,ids+("file" to "unexpected"),true))
        assertFalse(NexusMixedStorageCopy.sameContent(source,listOf(result.first(),item("file","dest-file","b".repeat(64))),ids,true))
    }
    @Test fun providerMimeNormalizationCannotSilentlyChangeDeviceOutput(){
        val source=listOf(item("","source"))
        val result=listOf(item("","dest").copy(mime="text/plain"))
        assertFalse(NexusMixedStorageCopy.sameContent(source,result,mapOf("" to "dest"),true))
        assertTrue(NexusMixedStorageCopy.sameContent(source,result,mapOf("" to "dest"),false))
    }
}
