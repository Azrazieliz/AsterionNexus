package com.asterion.nexus;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;
import static org.junit.Assert.*;

public class NexusMediaPublicationReserveTest {
    @Test public void lossOfSpaceStopsTheSameCopyAtItsNextWindow()throws Exception{
        byte[] bytes=new byte[5*1024*1024];
        AtomicLong free=new AtomicLong(bytes.length);
        try(var input=NexusMediaOperations.checkedPublicationInput(new ByteArrayInputStream(bytes),bytes.length,free::get)){
            assertEquals(4*1024*1024,input.read(new byte[4*1024*1024]));
            free.set(0L);
            try{input.read();fail("reserve bypassed");}
            catch(IOException expected){assertTrue(expected.getMessage().contains("storage"));}
        }
    }
    @Test public void earlyEofOrExtraBytesAreNotComplete()throws Exception{
        try(var shortInput=NexusMediaOperations.checkedPublicationInput(new ByteArrayInputStream(new byte[1]),2L,()->1024L)){
            assertEquals(1,shortInput.read(new byte[2]));
            try{shortInput.read();fail("short output accepted");}
            catch(IOException expected){assertTrue(expected.getMessage().contains("Incomplete"));}
        }
        try(var extra=NexusMediaOperations.checkedPublicationInput(new ByteArrayInputStream(new byte[3]),2L,()->1024L)){
            try{extra.read(new byte[3]);fail("extra output accepted");}
            catch(IOException expected){assertTrue(expected.getMessage().contains("changed"));}
        }
    }
}
