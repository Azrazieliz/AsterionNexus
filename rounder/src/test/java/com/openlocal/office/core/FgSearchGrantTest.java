package com.openlocal.office.core;

import org.junit.Test;
import static org.junit.Assert.*;

public final class FgSearchGrantTest {
    @Test public void keysRequireTheSameRootPermissionAndConnection(){
        String uri="content://example/tree/primary%3ABooks";
        String key=FgSearchGrant.key(uri,17,"first");
        assertEquals(key,FgSearchGrant.key(uri,17,"first"));
        assertTrue(key.startsWith(FgSearchGrant.prefix(uri)));
        assertNotEquals(key,FgSearchGrant.key(uri,18,"first"));
        assertNotEquals(key,FgSearchGrant.key(uri,17,"replacement"));
        assertNotEquals(key,FgSearchGrant.key(uri+"/new",17,"first"));
        assertFalse(key.contains(uri));
        assertFalse(key.contains("first"));
        assertFalse(key.startsWith(FgSearchGrant.prefix(uri+"/new")));
        try{FgSearchGrant.key(uri,-1,"first");fail("Unconfirmed persisted grant accepted");}
        catch(IllegalArgumentException expected){}
        try{FgSearchGrant.key(uri,17,null);fail("Missing epoch accepted");}
        catch(IllegalArgumentException expected){}
    }
}
