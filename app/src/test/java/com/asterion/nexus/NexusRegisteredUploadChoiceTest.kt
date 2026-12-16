package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusRegisteredUploadChoiceTest {
    private fun item(id:Long=1,source:String="document",account:String="device")=
        NexusRegistry.Item(id,"a".repeat(64),"Same name","image/jpeg",source,account,1000L)

    @Test fun noGenericPickerForEditionsStagedOrAccountBoundRows(){
        for(kind in listOf("document","torrent-local","device-direct"))
            assertTrue(NexusPhoneUpload.libraryCandidate(item(source=kind)))
        for(kind in listOf("nexus-translation","nexus-comic-release","downloader/phone-upload",
            "cloud-verified","downloader-direct","torrent","device-tree"))
            assertFalse(NexusPhoneUpload.libraryCandidate(item(source=kind)))
        assertFalse(NexusPhoneUpload.libraryCandidate(item(account="account")))
        assertFalse(NexusPhoneUpload.libraryCandidate(item(id=0)))
    }

    @Test fun exactLocationsRemainDistinctUntilOwnersNameReview(){
        val selected=listOf(item(11),item(1,source="cloud-verified"),item(7))
        val checked=NexusPhoneUpload.inspectPicked(selected.size,{}){index->
            selected[index].also{
                if(!NexusPhoneUpload.libraryCandidate(it))throw NexusPhoneUpload.Refused("Not local")
            }
        }
        assertEquals(listOf(11L,7L),checked.ready.map{it.locationId})
        assertEquals(mapOf(2 to "Not local"),checked.unavailable)
        assertNotEquals(checked.ready.first().registeredSelectionKey(),checked.ready.last().registeredSelectionKey())
    }
}
