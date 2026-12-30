package com.azrael.pixivdumpsync
import org.junit.Assert.*
import org.junit.Test
class TorrentNativeBatteryGateTest {
    @Test fun batteryAdmissionUsesSystemPressureNotFixedPercent(){
        assertTrue(TorrentSafetyGate.batterySafeForNative(false,false))
        assertTrue(TorrentSafetyGate.batterySafeForNative(false,true))
        assertFalse(TorrentSafetyGate.batterySafeForNative(true,false))
        assertTrue(TorrentSafetyGate.batterySafeForNative(true,true))
    }
    @Test fun repeatedRebootRecoveryBacksOffWithoutPermanentHold(){
        assertTrue(TorrentSafetyGate.recoveryDelayMs(2)>TorrentSafetyGate.recoveryDelayMs(1))
        assertTrue(TorrentSafetyGate.recoveryDelayMs(30)<Long.MAX_VALUE)
    }
}
