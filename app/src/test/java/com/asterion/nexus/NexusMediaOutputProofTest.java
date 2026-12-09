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
}
