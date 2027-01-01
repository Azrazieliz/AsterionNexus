package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID

class NexusNavigationSnapshotStoreTest{
    @get:Rule val folder=TemporaryFolder()
    @Test fun deepStateSurvivesProcessStoreRecreationAndSeparateTaskWrites(){
        val privateRoot=folder.newFolder()
        val a=UUID.randomUUID().toString()
        val b=UUID.randomUUID().toString()
        val long=(0 until 500).joinToString("\n"){"folder/$it/星"}
        val store=NexusNavigationSnapshotStore(privateRoot)
        val aDigest=store.write(a,long)!!
        val bDigest=store.write(b,"other task")!!
        val reopened=NexusNavigationSnapshotStore(privateRoot)
        assertEquals(long,reopened.read(a,aDigest))
        assertEquals("other task",reopened.read(b,bDigest))
        assertNull(reopened.read(a,bDigest))
        assertNull(reopened.read(b,aDigest))
        val revised=reopened.write(a,"revision")!!
        assertNull(reopened.read(a,aDigest))
        assertEquals("revision",reopened.read(a,revised))
        reopened.remove(a)
        assertNull(reopened.read(a,revised))
        assertEquals("other task",reopened.read(b,bDigest))
    }
    @Test fun corruptionAndInvalidSlotFailClosed(){
        val root=folder.newFolder()
        val store=NexusNavigationSnapshotStore(root)
        val slot=UUID.randomUUID().toString()
        val digest=store.write(slot,"original")!!
        File(root,slot).writeText("tampering")
        assertNull(store.read(slot,digest))
        assertNull(store.write("../outside","bad"))
        assertNull(store.read("../outside",digest))
        assertNull(store.read(slot,"bad"))
        assertFalse(File(root.parentFile,"outside").exists())
    }
}
