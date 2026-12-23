package com.openlocal.office.core;

import android.system.ErrnoException;
import android.system.OsConstants;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.concurrent.CancellationException;
import javax.net.ssl.SSLException;

/** Preserve an actual transient transport failure through the seekable Android
 * descriptor. Authentication, changed revisions, wrong bytes and storage
 * errors must not be redriven as a healthy connection coming back. */
public final class FgCloudTransportFault {
    private FgCloudTransportFault() {}

    public static boolean interrupted(Throwable failure) {
        return errno(failure) != OsConstants.EIO;
    }

    static int errno(Throwable failure) {
        Throwable cause=failure;
        int transport=OsConstants.EIO;
        // A network exception can wrap an explicit permanent failure. Inspect
        // its whole bounded cause chain before reporting a recoverable errno.
        for(int i=0;i<8&&cause!=null;i++,cause=cause.getCause()) {
            if(cause instanceof CancellationException||cause instanceof SecurityException||
                cause instanceof SSLException||cause instanceof IllegalArgumentException||
                cause instanceof IllegalStateException) return OsConstants.EIO;
            if(cause instanceof SocketTimeoutException)transport=OsConstants.ETIMEDOUT;
            else if(cause instanceof ConnectException||cause instanceof UnknownHostException||
                cause instanceof NoRouteToHostException||cause instanceof FgCloudResponse.EdgeUnavailable||
                cause instanceof FgCloudResponse.IncompleteRange) {
                if(transport==OsConstants.EIO)transport=OsConstants.ENETUNREACH;
            }else if(cause instanceof ErrnoException system) {
                if(system.errno==OsConstants.ETIMEDOUT)transport=OsConstants.ETIMEDOUT;
                else if(transport==OsConstants.EIO&&(system.errno==OsConstants.ENETUNREACH||
                    system.errno==OsConstants.EHOSTUNREACH||system.errno==OsConstants.ECONNRESET||
                    system.errno==OsConstants.ECONNABORTED))transport=OsConstants.ENETUNREACH;
            }
        }
        // Uninspected cause chains are not proof that a retry is safe.
        return cause==null?transport:OsConstants.EIO;
    }
}
