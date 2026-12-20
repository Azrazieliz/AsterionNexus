package com.asterion.nexus;

import java.io.IOException;
import org.junit.Test;
import static org.junit.Assert.*;

public class NexusGeneratedAudioBindingTest {
    private static String fill(char value){return String.valueOf(value).repeat(64);}
    private static NexusGeneratedAudioBinding sound(String file,char producer,char revision,char sha,long bytes){
        return new NexusGeneratedAudioBinding("E05","44d0d06a-1502-4027-9624-f8ab21505b43/"+file,
            fill(producer),fill(revision),fill(sha),bytes);
    }

    @Test public void exactSameTakeReadmitsTheSavedSession()throws Exception{
        var original=sound("output-0.wav",'a','b','c',120);
        var reloaded=sound("output-0.wav",'a','b','c',120);
        assertEquals(original.admit(null),reloaded.admit(original.admit(null)));
    }

    @Test public void siblingOrChangedReceiptCannotInheritPausedOffset()throws Exception{
        String restored=sound("output-0.wav",'a','b','c',120).admit(null);
        for(var changed:new NexusGeneratedAudioBinding[] {
            sound("output-1.wav",'a','b','c',120), sound("output-0.wav",'f','b','c',120),
            sound("output-0.wav",'a','f','c',120), sound("output-0.wav",'a','b','f',120),
            sound("output-0.wav",'a','b','c',121)}) {
            assertThrows(IOException.class,()->changed.admit(restored));
            assertNotEquals(restored,changed.admit(null));
        }
    }
}
