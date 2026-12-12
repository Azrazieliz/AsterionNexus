package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusAstraRevisionTest {
    @Test fun exactWorkspaceKeysSeparateSpecialistModeAndProject(){
        assertNotEquals(NexusAstraRecents.workspaceKey("Art","anime",""),NexusAstraRecents.workspaceKey("Art","realistic",""))
        assertNotEquals(NexusAstraRecents.workspaceKey("Art","temporal",""),NexusAstraRecents.workspaceKey("Foundry","animation",""))
        assertNotEquals(NexusAstraRecents.workspaceKey("Writer","writing","a"),NexusAstraRecents.workspaceKey("Writer","writing","b"))
    }
    @Test fun landingScreenNeverMixesProjectsOrEquivalentSpecialistProfiles(){
        val k=NexusAstraRecents.workspaceKey("Art","temporal","p")
        fun allowed(specialist:String,mode:String,project:String,profile:String)=
            NexusAstraRecents.sameWorkspace(k,specialist,mode,project,profile)
        assertTrue(allowed("Art","temporal","p","E04"))
        assertFalse(allowed("Foundry","animation","p","E04"))
        assertFalse(allowed("Art","temporal","","E04"))
        assertFalse(allowed("Art","temporal","q","E04"))
        assertFalse(allowed("Art","temporal","p","E01"))
    }
    @Test fun retainedProfilesCannotBeReinterpretedByAnUnrelatedWorkspace(){
        assertTrue(NexusAstraRecents.validProfile("Art","anime","E01"))
        assertTrue(NexusAstraRecents.validProfile("Sound","voice","E06"))
        assertTrue(NexusAstraRecents.validProfile("Foundry","animation","E04"))
        assertFalse(NexusAstraRecents.validProfile("Foundry","animation","E03"))
        assertFalse(NexusAstraRecents.validProfile("Unrecognized","anime","E01"))
        assertFalse(NexusAstraRecents.validProfile("Sound","writing","E07"))
    }
    @Test fun projectHistorySeparatesNativeRevisionsAndCooperatingWorkspaces(){
        fun key(revision:String,project:String="p",specialist:String="Art",mode:String="anime")=
            NexusAstraRecents.historyKey("content://native/file",specialist,mode,project,"namespace",revision)
        val a="a".repeat(64);val b="b".repeat(64)
        assertEquals(key(a),key(a))
        assertNotEquals(key(a),key(b))
        assertNotEquals(key(a),key(a,project="q"))
        assertNotEquals(key(a),key(a,mode="realistic"))
        assertNotEquals(key(a),key(a,specialist="Sound",mode="voice"))
    }
    @Test fun projectHistorySearchCanLocateCooperatingSpecialistsAndExactRevisions(){
        val fields=arrayOf("Sound","voice","character narrator","E06","a".repeat(64))
        assertTrue(NexusAstraRecents.matchesProjectQuery("sound narrator",*fields))
        assertTrue(NexusAstraRecents.matchesProjectQuery("E06 aaaaaaaa",*fields))
        assertTrue(NexusAstraRecents.matchesProjectQuery(" ",*fields))
        assertFalse(NexusAstraRecents.matchesProjectQuery("Art narrator",*fields))
        assertFalse(NexusAstraRecents.matchesProjectQuery("bbbbbbbb",*fields))
    }
    @Test fun nativeProductionJournalKeepsIndependentHistoryAndSeparatesProjects(){
        val revision="a".repeat(64)
        val a="12345678-1234-1234-1234-123456789abc"
        val b="12345678-1234-1234-1234-123456789abd"
        assertEquals("asterion-native-tasks/$revision/journal.sqlite",NexusNativeTaskOptions.journalRelativePath(revision))
        assertEquals("asterion-native-project-tasks/$a/$revision/journal.sqlite",NexusNativeTaskOptions.journalRelativePath(revision,a))
        assertNotEquals(NexusNativeTaskOptions.journalRelativePath(revision,a),NexusNativeTaskOptions.journalRelativePath(revision,b))
        assertTrue(runCatching{NexusNativeTaskOptions.journalRelativePath(revision,"../other")}.isFailure)
        assertTrue(runCatching{NexusNativeTaskOptions.journalRelativePath("latest",a)}.isFailure)
    }
    @Test fun exactPublicOpeningSettingsDoNotLeakAcrossProjectContexts(){
        val source="content://provider/document/receiver";val revision="a".repeat(64)
        val deps=listOf("content://provider/document/knowledge")
        val key=NexusNativeOpeningSettings.openingKey(source,revision,deps)
        assertEquals(key,NexusNativeOpeningSettings.openingKey(source,revision,deps))
        assertNotEquals(key,NexusNativeOpeningSettings.openingKey(source,revision,deps,"project"))
        assertNotEquals(key,NexusNativeOpeningSettings.openingKey(source,revision,emptyList()))
    }
    @Test fun onlyExactNativeRevisionIdentifiersAreRetained(){
        assertTrue(NexusAstraRecents.validRevision("a".repeat(64)))
        assertFalse(NexusAstraRecents.validRevision(null))
        assertFalse(NexusAstraRecents.validRevision(""))
        assertFalse(NexusAstraRecents.validRevision("a".repeat(63)))
        assertFalse(NexusAstraRecents.validRevision("latest"))
    }
}
