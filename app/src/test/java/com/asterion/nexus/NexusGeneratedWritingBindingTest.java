package com.asterion.nexus;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import org.junit.Test;
import static org.junit.Assert.*;

public class NexusGeneratedWritingBindingTest {
    private static final String SHA="2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824";
    private static final String ID="44d0d06a-1502-4027-9624-f8ab21505b43";
    private static NexusGeneratedWritingBinding binding(String file,String revision,String sha,long bytes){
        return new NexusGeneratedWritingBinding(ID+"/"+file,"b".repeat(64),revision,sha,bytes);
    }

    @Test public void reopenAndRotateUseOnlyTheSelectedOutputsViewport()throws Exception{
        var original=binding("output-0.txt","a".repeat(64),SHA,5);
        var reopened=binding("output-0.txt","a".repeat(64),SHA,5);
        var sibling=binding("output-1.txt","a".repeat(64),SHA,5);
        var revision=binding("output-0.txt","d".repeat(64),SHA,5);
        var overwrite=binding("output-0.txt","a".repeat(64),"e".repeat(64),5);
        var saved=new HashMap<String,Integer>();
        saved.put(original.identity(),3);
        assertEquals(Integer.valueOf(3),saved.get(reopened.identity()));
        assertNull(saved.get(sibling.identity()));
        assertNull(saved.get(revision.identity()));
        assertNull(saved.get(overwrite.identity()));
        var gate=new NexusReaderRevisionGate();
        gate.admit(reopened.identity(),original.identity(),original.identity());
        gate.verify(reopened::identity);
        assertThrows(IOException.class,()->gate.verify(overwrite::identity));
        assertTrue(gate.replaced());
    }

    @Test public void onlyExactRetainedBytesCanBeDisplayed()throws Exception{
        var original=binding("output-0.txt","a".repeat(64),SHA,5);
        original.verifyBody("hello".getBytes(StandardCharsets.UTF_8));
        assertThrows(IOException.class,()->original.verifyBody("world".getBytes(StandardCharsets.UTF_8)));
        assertThrows(IOException.class,()->original.verifyBody("hell".getBytes(StandardCharsets.UTF_8)));
    }
}
