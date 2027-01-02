package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.security.MessageDigest

class NexusNeutralSoundDatasetTest{
    private fun root()=listOf(File("src/main/assets/asterion/neutral-sound"),File("app/src/main/assets/asterion/neutral-sound")).first{it.isDirectory}
    private fun sources()=NexusNeutralSoundDataset.parse(File(root(),"manifest.json").readBytes())
    @Test fun exactPublicRecordingsHaveIndependentWorksAndCompleteOriginalBytes(){
        val all=sources();assertEquals(4,all.size);assertEquals(4,all.map{it.familyGroup()}.toSet().size);assertEquals(4,all.map{it.workGroup()}.toSet().size)
        for(item in all){
            val digest=MessageDigest.getInstance("SHA-256");var size=0L
            NexusNeutralVisualDataset.ExactParts(item.transport,{File(root(),it.file).inputStream()},{ }).use{input->
                val buffer=ByteArray(17417)
                while(true){val n=input.read(buffer);if(n<0)break;digest.update(buffer,0,n);size+=n}
                assertTrue(input.verified())
            }
            assertEquals(item.bytes,size);assertEquals(item.sha,NexusCorpusProtocol.hex(digest.digest()))
            assertEquals("CC0-1.0",item.row.getString("recordingLicense"));assertTrue(item.row.getBoolean("scoreReferenceOnly"))
        }
    }
    @Test fun alteredManifestAndCorruptRecordingCannotAuthorizeLearning(){
        val raw=File(root(),"manifest.json").readBytes().also{it[5]=(it[5].toInt() xor 1).toByte()}
        try{NexusNeutralSoundDataset.parse(raw);fail("Changed source manifest accepted")}catch(_:IllegalArgumentException){}
        NexusNeutralVisualDataset.ExactParts(sources().first().transport,{part->File(root(),part.file).readBytes().also{it[0]=(it[0].toInt() xor 1).toByte()}.inputStream()},{ }).use{input->
            try{input.readBytes();fail("Changed source shard accepted")}catch(_:IllegalArgumentException){}
            assertFalse(input.verified())
        }
    }
}
