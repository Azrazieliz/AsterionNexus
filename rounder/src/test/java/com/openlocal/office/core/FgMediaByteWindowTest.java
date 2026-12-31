package com.openlocal.office.core;

import org.junit.Test;
import java.io.IOException;
import java.util.Arrays;
import static org.junit.Assert.*;

public class FgMediaByteWindowTest {
    private static FgMediaByteWindow.Identity identity(String scope,String hash){
        return new FgMediaByteWindow.Identity(scope,71L,9_000_000_000L,hash.repeat(32));
    }
    @Test public void rereadAfterSeekRetainsOnlyActuallyReceivedBytes()throws Exception{
        var original=identity("scope-a","a");
        try(var window=new FgMediaByteWindow(3L*FgMediaByteWindow.PAGE)){
            byte[] incoming=new byte[512];
            for(int i=0;i<incoming.length;i++)incoming[i]=(byte)(i*13);
            long start=(4_000_000_000L/FgMediaByteWindow.PAGE+1)*FgMediaByteWindow.PAGE-233L;
            window.retain(original,start,incoming,0,incoming.length);
            byte[] reread=new byte[600];
            assertEquals(512,window.read(original,start,reread,4,512));
            assertArrayEquals(incoming,Arrays.copyOfRange(reread,4,516));
            // No synthesized zeros for an uncached prefix or a subsequent hole.
            assertEquals(0,window.read(original,start-1,reread,0,1));
            assertEquals(0,window.read(original,start+512,reread,0,1));
            assertEquals(0,window.read(identity("scope-b","a"),start,reread,0,1));
            assertEquals(0,window.read(identity("scope-a","b"),start,reread,0,1));
        }
    }
    @Test public void sparsePagePartsMergeButNeverBridgeUnknownBytes()throws Exception{
        var original=identity("scope","a");
        try(var window=new FgMediaByteWindow(2L*FgMediaByteWindow.PAGE)){
            byte[] result=new byte[8];
            window.retain(original,2,new byte[]{3,4},0,2);
            window.retain(original,6,new byte[]{7,8},0,2);
            assertEquals(2,window.read(original,2,result,0,result.length));
            assertEquals(0,window.read(original,4,result,0,1));
            window.retain(original,4,new byte[]{5,6},0,2);
            assertEquals(6,window.read(original,2,result,0,result.length));
            assertArrayEquals(new byte[]{3,4,5,6,7,8},Arrays.copyOf(result,6));
        }
    }
    @Test public void boundedCacheEvictsWorkingPagesNotOriginalExtent()throws Exception{
        var original=identity("scope","a");
        try(var window=new FgMediaByteWindow(2L*FgMediaByteWindow.PAGE)){
            for(int i=0;i<3;i++)window.retain(original,(long)i*FgMediaByteWindow.PAGE,new byte[]{(byte)i},0,1);
            assertEquals(2L*FgMediaByteWindow.PAGE,window.residentBytes());
            assertEquals(0,window.read(original,0,new byte[1],0,1));
            assertEquals(1,window.read(original,2L*FgMediaByteWindow.PAGE,new byte[1],0,1));
            long end=original.size()-1;
            window.retain(original,end,new byte[]{99},0,1);
            assertEquals(1,window.read(original,end,new byte[2],0,2));
        }
    }
    @Test public void contradictoryResponsesCannotMakeHybridSelectedOriginal()throws Exception{
        var first=identity("scope","a");
        var other=identity("scope","b");
        try(var window=new FgMediaByteWindow(2L*FgMediaByteWindow.PAGE)){
            window.retain(first,0,new byte[]{11,12},0,2);
            window.retain(other,0,new byte[]{33},0,1);
            try{window.retain(first,1,new byte[]{22,23},0,2);fail("Contradictory range must fail");}
            catch(IOException expected){}
            assertEquals(0,window.read(first,0,new byte[3],0,3));
            assertEquals(1,window.read(other,0,new byte[1],0,1));
            window.close();
            assertEquals(0,window.residentBytes());
        }
    }
}
