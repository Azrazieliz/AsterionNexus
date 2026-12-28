package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusDownloadV11MediaEvidenceTest {
    private val video=NexusDownloadV11MediaEvidence.Track(1,"vide","video/avc","und",10_000_000,"geometry+edit-list","codec","all-video-packets",300,0,9_966_666,false)
    private val audio=NexusDownloadV11MediaEvidence.Track(2,"soun","audio/mp4a-latm","jpn",10_000_000,"audio-table","aac","all-audio-packets",469,0,9_984_000,false)
    private val subtitle=NexusDownloadV11MediaEvidence.Track(3,"sbtl","text/3gpp","eng",9_500_000,"timed-text-table","tx3g","all-cues",12,100_000,9_000_000,true)
    private fun proof(vararg t:NexusDownloadV11MediaEvidence.Track)=NexusDownloadV11MediaEvidence.Proof("source-metadata",t.toList())
    @Test fun exactOriginalWithRealAdditionalTextIsImprovement(){assertTrue(NexusDownloadV11MediaEvidence.improves(proof(video,audio),proof(video,audio,subtitle)))}
    @Test fun samplesClocksMetadataAndOldTrackRosterCannotChange(){
        val old=proof(video,audio)
        for(candidate in listOf(proof(video.copy(samples="different"),audio,subtitle),proof(video.copy(clockUs=10_000_001),audio,subtitle),
            proof(video,subtitle),proof(audio,video,subtitle),proof(video,audio,subtitle).copy(metadata="changed"),
            proof(video,audio.copy(structure="different edit"),subtitle),proof(video,audio,subtitle.copy(validEnglishText=false)),
            proof(video,audio,subtitle.copy(first=-1)),proof(video,audio,subtitle.copy(last=10_000_000))))
            assertFalse(NexusDownloadV11MediaEvidence.improves(old,candidate))
    }
    @Test fun aSecondExistingEnglishTrackDoesNotJustifyReplacingOriginal(){
        assertFalse(NexusDownloadV11MediaEvidence.improves(proof(video,audio,subtitle),proof(video,audio,subtitle,subtitle.copy(id=4))))
    }
    @Test fun exactOriginalWithSmallerContainerIsStorageImprovementOnly(){
        val original=proof(video,audio)
        assertEquals("same-publisher-exact-packets-smaller-original-container/1",NexusDownloadV11MediaEvidence.improvementKind(original,original,1000,900))
        assertNull(NexusDownloadV11MediaEvidence.improvementKind(original,original,900,1000))
        assertNull(NexusDownloadV11MediaEvidence.improvementKind(original,proof(video.copy(samples="different"),audio),1000,900))
    }
    @Test fun metadataFlagAloneCannotReplaceAnOriginal(){
        assertFalse(NexusDownloadV11MediaEvidence.improves(proof(video,audio),proof(video,audio,subtitle.copy(count=0))))
    }
}
