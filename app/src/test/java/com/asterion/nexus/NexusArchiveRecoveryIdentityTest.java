package com.asterion.nexus;
import org.junit.Test;
import static org.junit.Assert.*;
public class NexusArchiveRecoveryIdentityTest {
    @Test public void preservesExactHistoricalMemberIdentity(){
        String sha="a".repeat(64);
        assertEquals("nexus-zip-extraction-v1:"+sha+":one/chapter.png",
            NexusArchiveRecovery.memberIdentity(sha,"one/chapter.png"));
        assertNotEquals(NexusArchiveRecovery.memberIdentity(sha,"one/chapter.png"),
            NexusArchiveRecovery.memberIdentity(sha,"two/chapter.png"));
    }
}
