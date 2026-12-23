package org.asterion.runtime;

import java.io.IOException;

/** Future independent source fixture for the actual host's admission arithmetic.
 * No document, device, transfer or test executes in the source-only phase. */
public final class HostStagingBudgetFixture {
    private HostStagingBudgetFixture(){}
    public static void verify()throws Exception{
        equal(3,HostStaging.permissible(12,9,100,10));
        equal(2,HostStaging.permissible(12,3,5,10));
        equal(1,HostStaging.permissible(12,3,99,1));
        try{HostStaging.permissible(12,12,100,10);}
        catch(IOException exhausted){return;}
        throw new AssertionError("A retained full allowance must reject another stream");
    }
    private static void equal(long expected,long actual){
        if(expected!=actual)throw new AssertionError("Expected "+expected+", actual "+actual);
    }
}
