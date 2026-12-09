package com.asterion.nexus;
import org.junit.Test;
import static org.junit.Assert.*;
public class NexusNativeRarPolicyTest {
    @Test public void exactRar5SignatureAndLegacyRar4()throws Exception{
        byte[] v5={0x52,0x61,0x72,0x21,0x1a,0x07,0x01,0x00};
        assertEquals(5,NexusNativeRar.generation(v5,8));
        v5[6]=0;assertEquals(4,NexusNativeRar.generation(v5,7));
    }
    @Test(expected=java.io.IOException.class) public void truncatedRar5MarkerRejected()throws Exception{
        NexusNativeRar.generation(new byte[]{0x52,0x61,0x72,0x21,0x1a,0x07,0x01},7);
    }
    @Test public void totalExpansionIsBoundedWithoutOverflow(){
        assertEquals(1048576L,NexusNativeRar.expandedLimit(1,Long.MAX_VALUE));
        assertEquals(200000000L,NexusNativeRar.expandedLimit(1000000,Long.MAX_VALUE));
        assertEquals(500000L,NexusNativeRar.expandedLimit(Long.MAX_VALUE,500000));
    }
}
