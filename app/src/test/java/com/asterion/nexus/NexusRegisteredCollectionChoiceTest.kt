package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusRegisteredCollectionChoiceTest {
    private fun item(id:Long=2,name:String="Original",mime:String="image/jpeg",source:String="document",
                     account:String="device",length:Long=1200,sha:String="a".repeat(64))=
        NexusRegistry.Item(id,sha,name,mime,source,account,length)
    @Test fun anEqualHashIsNotPermissionToSubstituteAnotherLocation(){
        val choice=item()
        assertTrue(NexusRegistry.sameDeviceChoice(choice,item()))
        assertEquals(choice.registeredSelectionKey(),item().registeredSelectionKey())
        assertTrue(choice.registeredSelectionKey().startsWith("registered:2:2:"))
        assertFalse(choice.registeredSelectionKey().contains("Original"))
        for(changed in listOf(item(id=3),item(name="Other"),item(mime="image/png"),item(length=1201),
            item(source="other"),item(account="another"),item(sha="b".repeat(64)))){
            assertFalse(NexusRegistry.sameDeviceChoice(choice,changed))
            assertNotEquals(choice.registeredSelectionKey(),changed.registeredSelectionKey())
        }
        assertNotEquals(item(name="ab",mime="c").registeredSelectionKey(),item(name="a",mime="bc").registeredSelectionKey())
        val remote=item(source="cloud-verified")
        assertFalse(NexusRegistry.sameDeviceChoice(remote,remote))
        assertFalse(NexusRegistry.sameDeviceChoice(item(id=0),item(id=0)))
    }
    @Test fun exactLookupCannotFallBackToAnOldOrUnscopedKey(){
        for(id in listOf(1L,92L,Long.MAX_VALUE))
            assertEquals(id,NexusRegistry.Item.selectionLocation(item(id=id).registeredSelectionKey()))
        for(key in listOf("2:"+"a".repeat(64),item(id=0).registeredSelectionKey(),
            "registered:2:01:"+"a".repeat(64),"registered:2:2:"+"z".repeat(64),
            item().registeredSelectionKey().dropLast(1))){
            assertTrue(runCatching{NexusRegistry.Item.selectionLocation(key)}.isFailure)
        }
    }
}
