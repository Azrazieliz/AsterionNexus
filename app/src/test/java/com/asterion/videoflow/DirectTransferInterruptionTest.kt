package com.asterion.videoflow

import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.CancellationException
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectTransferInterruptionTest {
    @Test fun resumesOnlyBoundedTransportInterruptions() {
        for (error in listOf(SocketTimeoutException(), ConnectException(), NoRouteToHostException(),
                DirectTransferInterruption.IncompleteBody())) {
            assertTrue(DirectTransferInterruption.canResume(IOException(error),0))
            assertTrue(DirectTransferInterruption.canResume(error,2))
            assertFalse(DirectTransferInterruption.canResume(error,3))
        }
    }

    @Test fun preservesTerminalFailures() {
        val timeout=SocketTimeoutException()
        for (error in listOf(SecurityException(timeout), IllegalStateException(timeout),
                SSLHandshakeException("Untrusted certificate").apply{initCause(timeout)},
                CancellationException(), EOFException(), UnknownHostException(), IOException("HTTP 429"))) {
            assertFalse(DirectTransferInterruption.canResume(error,0))
        }
        var nested:Exception=timeout
        repeat(8){nested=IOException(nested)}
        assertFalse(DirectTransferInterruption.canResume(nested,0))
    }
}
