package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.security.MessageDigest

class NexusNeutralVisualDatasetTest {
    private fun root():File=listOf(File("src/main/assets/asterion/neutral-visual"),File("app/src/main/assets/asterion/neutral-visual"))
        .first{it.isDirectory}
    private fun sources()=NexusNeutralVisualDataset.parse(File(root(),"manifest.json").readBytes())
    @Test fun exactPublicOriginalsReopenFromSequenceOfVerifiedShards(){
        val all=sources();assertEquals(9,all.size)
        assertEquals(5,all.filter{it.profile=="E01"}.map{it.familyGroup()}.toSet().size)
        assertEquals(4,all.filter{it.profile=="E02"}.map{it.familyGroup()}.toSet().size)
        assertTrue(all.all{it.license in setOf("PDM-1.0","CC0-1.0")})
        for(item in all){
            val digest=MessageDigest.getInstance("SHA-256");var size=0L
            NexusNeutralVisualDataset.ExactParts(item,{File(root(),it.file).inputStream()},{ }).use{input->
                val buffer=ByteArray(17417)
                while(true){val n=input.read(buffer);if(n<0)break;digest.update(buffer,0,n);size+=n}
                assertTrue(input.verified())
            }
            assertEquals(item.bytes,size);assertEquals(item.sha,NexusCorpusProtocol.hex(digest.digest()))
        }
    }
    @Test fun corruptShardAndChangedPublicManifestNeverBecomeVerifiedOriginals(){
        val item=sources().first()
        val raw=File(root(),"manifest.json").readBytes().also{it[5]=(it[5].toInt() xor 1).toByte()}
        try{NexusNeutralVisualDataset.parse(raw);fail("Changed source manifest accepted")}catch(_:IllegalArgumentException){}
        NexusNeutralVisualDataset.ExactParts(item,{part->File(root(),part.file).readBytes().also{it[0]=(it[0].toInt() xor 1).toByte()}.inputStream()},{ }).use{input->
            try{input.readBytes();fail("Changed public shard accepted")}catch(_:IllegalArgumentException){}
            assertFalse(input.verified())
        }
    }
}
