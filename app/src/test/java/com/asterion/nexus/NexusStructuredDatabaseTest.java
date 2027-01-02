package com.asterion.nexus;

import java.io.StringReader;
import java.nio.charset.CharacterCodingException;
import org.junit.Test;
import static org.junit.Assert.*;

public class NexusStructuredDatabaseTest {
    @Test public void oversizedStoredTextNeverSplitsSupplementarySourceCharacters()throws Exception {
        String exact="A𠮷B🙂C".repeat(50000);StringReader input=new StringReader(exact);char[] buffer=new char[3];StringBuilder recovered=new StringBuilder();
        for(int n;(n=NexusStructuredDatabase.readTextChunk(input,buffer,()->false))>=0;){
            assertTrue(n>0);assertFalse(Character.isHighSurrogate(buffer[n-1]));assertFalse(Character.isLowSurrogate(buffer[0]));recovered.append(buffer,0,n);
        }
        assertEquals(exact,recovered.toString());
    }
    @Test public void malformedAndInterruptedStorageAreNotSilentlyChanged()throws Exception {
        try{NexusStructuredDatabase.readTextChunk(new StringReader("\uD840"),new char[2],()->false);fail();}catch(CharacterCodingException expected){}
        try{NexusStructuredDatabase.readTextChunk(new StringReader("word"),new char[3],()->true);fail();}catch(java.io.InterruptedIOException expected){}
    }
}
