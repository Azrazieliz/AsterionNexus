package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusDeviceFolderLinkTest{
    private val uri="content://authority/tree/example"
    private val source=NexusDeviceFolderLink.source(uri,"first")
    private val link=NexusDeviceFolderLink(source,"root/42","旅行 🌙")

    @Test fun reconnectOrSameNameOnAnotherSourceCannotAdoptAShortcut(){
        assertNotEquals(source,NexusDeviceFolderLink.source(uri,"second"))
        assertNotEquals(source,NexusDeviceFolderLink.source(uri+"b","first"))
        assertTrue(runCatching{NexusDeviceFolderLink.source(uri,"")}.isFailure)
        assertTrue(runCatching{NexusDeviceFolderLink.source(uri,"revoked")}.isFailure)
        val trail=NexusDeviceTrail(uri,"first",listOf("root",link.id),listOf("Camera",link.name))
        assertEquals(link.key,NexusDeviceHomePins.key(trail))
        assertNotEquals(link.key,NexusDeviceHomePins.key(trail.copy(connection="new")))
        assertNotEquals(link.key,link.copy(id="root/24").key)
    }
    @Test fun exactFolderAndDisplayIdentityAreRequiredAfterHandoff(){
        assertTrue(link.matches(link.id,link.name))
        assertFalse(link.matches("other",link.name))
        assertFalse(link.matches(link.id,"Renamed"))
        assertFalse(link.matches(link.id,null))
    }
    @Test fun restoreNeverInheritsAnUnscopedOrIncompleteSearchRequest(){
        val record=link.record()
        assertNotEquals(record,link.record())
        assertEquals(link,NexusDeviceFolderLink.read(record))
        assertFalse(uri in record)
        assertFalse("first" in record)
        assertNull(NexusDeviceFolderLink.read(listOf(uri,link.id,record.last())))
        assertNull(NexusDeviceFolderLink.read(record.dropLast(1)))
        assertNull(NexusDeviceFolderLink.read(record.dropLast(1)+"invalid"))
        assertNull(NexusDeviceFolderLink.read(record.map{if(it==source)"unbound" else it}))
    }
}
