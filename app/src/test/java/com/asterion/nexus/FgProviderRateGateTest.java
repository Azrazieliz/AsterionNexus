package com.asterion.nexus;

import com.openlocal.office.core.FgProviderRateGate;
import org.junit.Test;
import static org.junit.Assert.*;

public class FgProviderRateGateTest {
    @Test public void honorsNumericAndDateRetryAfterWithoutReducingFallback(){
        assertEquals(120000L,FgProviderRateGate.retryDelayMillis("120",0L,1));
        assertEquals(60000L,FgProviderRateGate.retryDelayMillis("Thu, 01 Jan 1970 00:01:00 GMT",0L,1));
        assertEquals(30000L,FgProviderRateGate.retryDelayMillis("bad",0L,1));
        assertEquals(120000L,FgProviderRateGate.retryDelayMillis("1",0L,3));
    }
    @Test public void consecutiveThrottlesIncreaseSpacingAndFallback(){
        assertEquals(350L,FgProviderRateGate.spacingMillis(0));
        assertEquals(700L,FgProviderRateGate.spacingMillis(1));
        assertEquals(5600L,FgProviderRateGate.spacingMillis(30));
        assertEquals(900000L,FgProviderRateGate.fallbackMillis(30));
    }
}
