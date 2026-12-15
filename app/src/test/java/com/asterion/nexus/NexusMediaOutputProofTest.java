package com.asterion.nexus;

import java.io.File;
import java.nio.file.Files;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class NexusMediaOutputProofTest {
    @Rule public TemporaryFolder folder=new TemporaryFolder();
    @Test public void proofBindsCompleteExtentAndChangedTail()throws Exception{
        File file=folder.newFile().getCanonicalFile();
        Files.write(file.toPath(),new byte[]{1,2,3,4});
        var proof=NexusMediaOutputProof.capture(file,()->false);
        var retained=NexusMediaOutputProof.bind(new JSONObject().put("state","BYTES_COMPLETE"),proof);
        assertEquals(proof,NexusMediaOutputProof.read(retained));
        NexusMediaOutputProof.requireExact(file,proof,()->false);
        Files.write(file.toPath(),new byte[]{1,2,3,5});
        try{NexusMediaOutputProof.requireExact(file,proof,()->false);fail("Changed tail accepted");}
        catch(java.io.IOException expected){}
        try{NexusMediaOutputProof.read(new JSONObject().put("output_sha256",proof.sha256()));fail("Legacy receipt accepted");}
        catch(IllegalArgumentException expected){}
    }
    @Test public void packetAndTranscodeRecoveryUseOnlyTheirVerifiedPrivateStage()throws Exception{
        File library=folder.newFolder("nexus-library").getCanonicalFile();
        for(boolean edit:new boolean[]{false,true}){
            String key="a".repeat(64);
            String project=edit?"video-edl-v2:"+key:"assembly-v2:Title:"+key+","+"b".repeat(64);
            File stage=NexusOriginalStore.videoCandidate(library,project,edit);
            assertEquals(edit?key+".partial.mp4":NexusOriginalStore.sourceKey(project)+".complete.mp4",stage.getName());
            assertEquals(edit?"nexus-video-projects":"nexus-assemblies",stage.getParentFile().getName());
            assertTrue(stage.getParentFile().mkdirs());
            Files.write(stage.toPath(),new byte[]{1,2,3,(byte)(edit?4:5)});
            var proof=NexusMediaOutputProof.capture(stage,()->false);
            assertThrows(java.io.IOException.class,()->NexusOriginalStore.adoptVideo(library,project,
                !edit,proof.bytes(),proof.sha256(),()->false));
            assertThrows(java.io.IOException.class,()->NexusOriginalStore.adoptVideo(library,project,
                edit,proof.bytes(),"0".repeat(64),()->false));
            assertThrows(java.io.InterruptedIOException.class,()->NexusOriginalStore.adoptVideo(library,
                project,edit,proof.bytes(),proof.sha256(),()->true));
            assertTrue(stage.isFile());
            var moved=NexusOriginalStore.adoptVideo(library,project,edit,proof.bytes(),proof.sha256(),()->false);
            assertTrue(moved.created);
            assertFalse(stage.exists());
            // Model a stop just after move and before the Registry transaction.
            var again=NexusOriginalStore.adoptVideo(library,project,edit,proof.bytes(),proof.sha256(),()->false);
            assertFalse(again.created);
            assertEquals(moved.file,again.file);
            NexusMediaOutputProof.requireExact(again.file,proof,()->false);
            Files.write(again.file.toPath(),new byte[]{9,9,9,9});
            assertThrows(java.io.IOException.class,()->NexusOriginalStore.adoptVideo(library,project,
                edit,proof.bytes(),proof.sha256(),()->false));
        }
    }
}
