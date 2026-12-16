package com.asterion.nexus;

import org.junit.Test;
import static org.junit.Assert.*;

public final class NexusSourceRegistryTest {
    @Test public void onlyAdmittedAndTimeBoundConnectionsCanExtendTheHistoricDirectory() {
        assertTrue(NexusSourceRegistry.admitted(31,"legacy",Long.MIN_VALUE));
        assertFalse(NexusSourceRegistry.admitted(32,"legacy",420L));
        assertFalse(NexusSourceRegistry.admitted(32,"epoch",Long.MIN_VALUE));
        assertFalse(NexusSourceRegistry.admitted(33,"revoked",420L));
        assertTrue(NexusSourceRegistry.admitted(55,"epoch",420L));
        assertFalse(NexusSourceRegistry.liveGrant("epoch",421L,420L));
    }
    @Test public void delayedWritePickerCannotAdoptAReconnectedOrRevokedTree(){
        assertTrue(NexusSourceRegistry.sameConnection("epoch-a","epoch-a"));
        assertFalse(NexusSourceRegistry.sameConnection("epoch-a","epoch-b"));
        assertFalse(NexusSourceRegistry.sameConnection("epoch-a",null));
        assertFalse(NexusSourceRegistry.sameConnection("revoked","revoked"));
        assertFalse(NexusSourceRegistry.sameConnection(null,null));
        assertFalse(NexusSourceRegistry.sameConnection("",""));
    }
    @Test public void activeLegacySourceCanBindItsObservedGrantWithoutReapproval() {
        assertTrue(NexusSourceRegistry.liveGrant("legacy",123L,Long.MIN_VALUE));
        assertFalse(NexusSourceRegistry.liveGrant("legacy",null,Long.MIN_VALUE));
    }
    @Test public void changedPersistedGrantDoesNotReviveAnOldConnection() {
        assertTrue(NexusSourceRegistry.liveGrant("epoch-a",123L,123L));
        assertFalse(NexusSourceRegistry.liveGrant("epoch-a",124L,123L));
        assertFalse(NexusSourceRegistry.liveGrant("epoch-a",null,123L));
        assertFalse(NexusSourceRegistry.liveGrant("revoked",124L,124L));
        assertTrue(NexusSourceRegistry.liveGrant("epoch-b",124L,124L));
    }
}
