package com.asterion.nexus

import java.io.ByteArrayInputStream
import org.junit.Assert.*
import org.junit.Test

class NexusTranslationInputTest {
    private val bytes=ByteArray(256*1024+5){(it*7).toByte()}
    private val sha=NexusAssemblyRequest.digest(bytes)
    private fun source(id:Long=1L,kind:String="cloud-verified",scope:String="one")=
        NexusRegistry.Item(id,sha,"Volume.cbz","application/vnd.comicbook+zip",kind,scope,bytes.size.toLong())

    @Test fun noPrefixOrEqualLengthSubstitutionAdmitsTheDraft(){
        fun verify(data:ByteArray,stop:()->Boolean={false})=
            ByteArrayInputStream(data).use{NexusEditionReadback.requireBytes(it,source(),stop)}
        verify(bytes)
        assertTrue(runCatching{verify(bytes.copyOf(4096))}.isFailure)
        assertTrue(runCatching{verify(bytes.copyOf(bytes.size+1))}.isFailure)
        assertTrue(runCatching{verify(bytes.clone().also{it[it.lastIndex]++})}.isFailure)
        var calls=0
        assertTrue(runCatching{verify(bytes){++calls>1}}.exceptionOrNull() is InterruptedException)
    }

    @Test fun sourceMustKeepItsIdentityEvenAcrossIdenticalContent(){
        assertTrue(NexusTranslationInput.same(source(),source()))
        assertFalse(NexusTranslationInput.same(source(),source(id=2)))
        assertFalse(NexusTranslationInput.same(source(),source(kind="local")))
        assertFalse(NexusTranslationInput.same(source(),source(scope="two")))
        assertFalse(NexusTranslationInput.same(source(id=0),source(id=0)))
    }

    @Test fun onlyAnUnstagedPrivateOriginalCanKeepAReadback(){
        val local=source(kind="local",scope="device")
        assertTrue(NexusTranslationInput.mayHold(local,true,false))
        assertFalse(NexusTranslationInput.mayHold(local,false,false))
        assertFalse(NexusTranslationInput.mayHold(local,true,true))
        assertFalse(NexusTranslationInput.mayHold(source(),true,false))
        assertFalse(NexusTranslationInput.mayHold(source(id=0,kind="local"),true,false))
    }
}
