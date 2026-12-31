package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusGameInstallAdmissionTest {
    private val sha="a".repeat(64)
    private val member=NexusDownloadV11Contract.Member("apk","https://fixture.invalid/game.apk",
        "game.apk","application/vnd.android.package-archive",100L,sha)
    private val work=NexusDownloadV11Contract.Work("game","source","Games","Title","identity","edition",
        listOf(member),true)
    private val receipt=NexusDownloadV11Contract.Receipt("account","/Games/Title/game.apk",1L,100L,sha,"checksum")

    @Test fun directCompleteStandaloneApkOnly(){
        assertEquals(member,NexusGameInstall.standaloneMember(work))
        assertNull(NexusGameInstall.standaloneMember(work.copy(module="Audio")))
        assertNull(NexusGameInstall.standaloneMember(work.copy(module="Torrents")))
        val routed=member.copy(destinationModule="Games")
        assertEquals(routed,NexusGameInstall.standaloneMember(work.copy(module="Torrents",members=listOf(routed))))
        assertNull(NexusGameInstall.standaloneMember(work.copy(completeInventory=false)))
        assertNull(NexusGameInstall.standaloneMember(work.copy(members=listOf(member,member.copy(id="split")))))
        assertNull(NexusGameInstall.standaloneMember(work.copy(members=listOf(member.copy(name="game.xapk")))))
        assertNull(NexusGameInstall.standaloneMember(work.copy(members=listOf(member.copy(destinationModule="3D Assets")))))
    }

    @Test fun exactCurrentAccountReceiptAndBytesOnly(){
        assertTrue(NexusGameInstall.exact(member,receipt,"account"))
        assertFalse(NexusGameInstall.exact(member,receipt,"other"))
        assertFalse(NexusGameInstall.exact(member,receipt.copy(bytes=101L),"account"))
        assertFalse(NexusGameInstall.exact(member,receipt.copy(sha256="b".repeat(64)),"account"))
        assertFalse(NexusGameInstall.exact(member,receipt.copy(path="/Games/Title/package.zip"),"account"))
    }
}
