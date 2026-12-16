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
        for(changed in listOf(item(id=3),item(name="Other"),item(mime="image/png"),item(length=1201),
            item(source="other"),item(account="another"),item(sha="b".repeat(64)))){
            assertFalse(NexusRegistry.sameDeviceChoice(choice,changed))
        }
        val remote=item(source="cloud-verified")
        assertFalse(NexusRegistry.sameDeviceChoice(remote,remote))
        assertFalse(NexusRegistry.sameDeviceChoice(item(id=0),item(id=0)))
    }
}
