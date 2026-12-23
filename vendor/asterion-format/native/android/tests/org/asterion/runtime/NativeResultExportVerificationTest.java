package org.asterion.runtime;

import android.test.AndroidTestCase;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

public final class NativeResultExportVerificationTest extends AndroidTestCase {
    private static final String ABC_SHA256="ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
    private ByteArrayInputStream bytes(String value){return new ByteArrayInputStream(value.getBytes(StandardCharsets.US_ASCII));}

    public void testExactReopenedBytesAndEndOfStreamRequired()throws Exception{
        NativeResultPane.verifyExportDestination(bytes("abc"),3,ABC_SHA256);
        for(String changed:new String[]{"ab","abcd","acb"}){
            try{NativeResultPane.verifyExportDestination(bytes(changed),3,ABC_SHA256);fail("Invalid destination was reported as verified");}
            catch(IOException expected){assertTrue(expected.getMessage().contains("destination"));}
        }
    }

    public void testProviderZeroLengthReadNeverStallsOrDrainsWholeDestination()throws Exception{
        InputStream stalled=new InputStream(){
            @Override public int read(){throw new AssertionError("Unexpected one-byte probe");}
            @Override public int read(byte[] out,int offset,int length){return 0;}
        };
        try{NativeResultPane.verifyExportDestination(stalled,3,ABC_SHA256);fail("Stalled provider was reported as verified");}
        catch(IOException expected){assertTrue(expected.getMessage().contains("no verification progress"));}
    }

    public void testVerifierReadsOnlyPinnedExtentAndOneTrailingOctet()throws Exception{
        final int[] providerReads={0,0};
        InputStream oversized=new InputStream(){
            @Override public int read(){providerReads[1]++;return 'd';}
            @Override public int read(byte[] out,int offset,int length){
                providerReads[0]+=length;
                assertTrue(length<=3);
                System.arraycopy("abc".getBytes(StandardCharsets.US_ASCII),0,out,offset,length);return length;
            }
        };
        try{NativeResultPane.verifyExportDestination(oversized,3,ABC_SHA256);fail("Oversized destination was reported as verified");}
        catch(IOException expected){assertTrue(expected.getMessage().contains("extent"));}
        assertEquals(3,providerReads[0]);assertEquals(1,providerReads[1]);
    }
}
