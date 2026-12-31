package com.openlocal.office.core;

import org.junit.Test;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

/** Pure mathematical route fixture: no live VPN, provider, or account. */
public class FgDownloadNetworkTest {
    private static boolean covers(String... cidrs)throws Exception{
        List<byte[]> addresses=new ArrayList<>();
        List<Integer> lengths=new ArrayList<>();
        for(String cidr:cidrs){
            String[] part=cidr.split("/");
            addresses.add(InetAddress.getByName(part[0]).getAddress());
            lengths.add(Integer.parseInt(part[1]));
        }
        return FgDownloadNetwork.fullTunnelPrefixes(addresses,lengths);
    }
    @Test public void acceptsBothCompleteFamiliesAndEquivalentHalves()throws Exception{
        assertTrue(covers("0.0.0.0/0","::/0"));
        assertTrue(covers("0.0.0.0/1","128.0.0.0/1","::/1","8000::/1"));
        assertTrue(covers("0.0.0.0/2","64.0.0.0/2","128.0.0.0/1","::/0"));
    }
    @Test public void rejectsSplitTunnelAndSingleFamily()throws Exception{
        assertFalse(covers("0.0.0.0/0"));
        assertFalse(covers("::/0"));
        assertFalse(covers("0.0.0.0/1","128.0.0.0/2","::/0"));
        assertFalse(covers("0.0.0.0/0","::/1","8000::/2"));
        assertFalse(covers("192.0.2.0/24","2001:db8::/32"));
    }
}
