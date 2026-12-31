package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONArray
import org.json.JSONObject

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
    @Test fun exactPublisherSplitRosterMustIncludeEveryRequiredApk(){
        val base=member.copy(id="base",name="base.apk",relativePath="base.apk")
        val split=member.copy(id="split",name="feature.apk",relativePath="feature.apk",sha256="b".repeat(64))
        fun dep()=JSONObject().put("scope","package").put("memberId",split.id)
            .put("requiredRelativePath",true).put("sha256",split.sha256)
        fun facts(d:JSONObject)=JSONObject().put("dependencyDeclarationsResolved",true)
            .put("resolvedDependencies",JSONArray().put(d)).toString()
        val packageWork=work.copy(members=listOf(split,base),metadata=facts(dep()))
        assertEquals(listOf(base,split),NexusGameInstall.packageRoster(packageWork))
        assertNull(NexusGameInstall.packageRoster(packageWork.copy(metadata="{}")))
        assertNull(NexusGameInstall.packageRoster(packageWork.copy(metadata=facts(dep().put("optional",true)))))
        assertNull(NexusGameInstall.packageRoster(packageWork.copy(metadata=facts(dep().put("sha256","c".repeat(64))))))
        assertNull(NexusGameInstall.packageRoster(packageWork.copy(members=listOf(split,base,member.copy(id="obb",name="payload.obb",sha256="c".repeat(64))))))
        assertNull(NexusGameInstall.packageRoster(packageWork.copy(members=listOf(split,base,member.copy(id="alternate",name="another.apk",sha256="c".repeat(64))))))
        assertNull(NexusGameInstall.packageRoster(packageWork.copy(members=listOf(split,base.copy(name="unknown.apk")))))
    }
    @Test fun installationPinChangesWhenAnySplitReceiptChanges(){
        val base=NexusGameInstall.Part("base",receipt)
        val split=NexusGameInstall.Part("split",receipt.copy(remoteId=2L,sha256="b".repeat(64)))
        val original=NexusGameInstall.Admission("game",listOf(base,split))
        val changed=NexusGameInstall.Admission("game",listOf(base,split.copy(receipt=split.receipt.copy(remoteId=3L))))
        assertNotEquals(original.rosterSha,changed.rosterSha)
    }

}
