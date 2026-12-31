package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusVideoMainAudioCorrespondenceTest {
    @Test fun slightIndependentPcmEncodingErrorsAndDistinctWaveforms() {
        val a=ShortArray(2048){i->((i%97)*45-2160).toShort()}
        val b=ShortArray(a.size){i->(a[i]+(if(i%2==0)1 else -1)).toShort()}
        assertNotNull(NexusVideoDecodedAudioCorrespondence.relativeError(a,b,2))
        val wrong=ShortArray(a.size){i->if(i%2==0)a[i] else (-a[i]).toShort()}
        assertNull(NexusVideoDecodedAudioCorrespondence.relativeError(a,wrong,2))
        val silent=ShortArray(2048);val inserted=ShortArray(2048){if(it%2==0)100 else 0}
        assertNull(NexusVideoDecodedAudioCorrespondence.relativeError(silent,inserted,2))
    }
}
