package com.asterion.nexus

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.security.MessageDigest

/** First proof of a selected cloud original, when there is no trusted SHA yet.
 * Stream ownership and post-read account/revision checks stay with the caller. */
internal object NexusCloudReadback {
    class Incomplete(val received: Long, val expected: Long) :
        EOFException("Original ended early ($received/$expected bytes). Retry verification.")
    class ChecksumMismatch(message:String="Original checksum mismatch. Retry verification.") : IOException(message)
    class Stopped : InterruptedIOException("Verification stopped")

    private fun representationFailure(failure:IOException)=
        failure is Incomplete || failure is ChecksumMismatch ||
        failure is com.openlocal.office.core.FgCloudRevision.IncompleteInitialRange ||
        failure is com.openlocal.office.core.FgCloudRevision.RepresentationMismatch

    /** Independently staged reads can attempt an exact segmented route
     * if neither whole-body route represents the selected original.
     * The segmented stream has bounded working memory, not a file-size cap.
     * Each failed attempt must discard its own partial data. No recovery on
     * authorization, revision, cancellation, or decoding failures. */
    fun <T> recoverBoundedOriginal(stop:()->Boolean,confirm:()->Unit,
                                   attempt:(complete:Boolean,parts:Boolean)->T):T {
        try {
            return retryFresh(true,stop,confirm){complete->attempt(complete,false)}
        } catch(failure:IOException) {
            if(!representationFailure(failure)&&
                !com.openlocal.office.core.FgCloudTransportFault.interrupted(failure))throw failure
            if(stop()||Thread.currentThread().isInterrupted)throw Stopped()
            confirm()
            if(stop()||Thread.currentThread().isInterrupted)throw Stopped()
            return attempt(false,true)
        }
    }

    /** Discard the failed stage and repeat at most once using an independent
     * full response. Never append to an editor sink, retry an authorization
     * failure, or switch the selection during recovery. */
    fun <T> retryFresh(allowed:Boolean,stop:()->Boolean,confirm:()->Unit,
                       attempt:(complete:Boolean)->T):T{
        fun active(){if(stop()||Thread.currentThread().isInterrupted)throw Stopped()}
        active()
        try{return attempt(false)}catch(first:IOException){
            if(!allowed||(!representationFailure(first)&&
                !com.openlocal.office.core.FgCloudTransportFault.interrupted(first)))throw first
            active()
            confirm()
            active()
            return attempt(true)
        }
    }

    /** Bound transport recovery by what has actually been exposed to the
     * caller, not by a decoder's temporary preview size. With a one-pass
     * destination only opening may retry: once consume is called its bytes
     * must never be appended to, rewound, or replayed by this helper. */
    fun <T> withExactStream(replayAfterRead:Boolean,stop:()->Boolean,confirm:()->Unit,
                            open:(complete:Boolean)->InputStream,
                            consume:(InputStream,complete:Boolean)->T):T {
        if(replayAfterRead)return retryFresh(true,stop,confirm){complete->
            open(complete).use{consume(it,complete)}
        }
        var whole=false
        val stream=retryFresh(true,stop,confirm){complete->
            whole=complete
            open(complete)
        }
        return stream.use{consume(it,whole)}
    }

    /** All staged consumers own a new private FileOutputStream, so retries
     * safely reset that stage rather than exposing or appending failed bytes. */
    fun <T> recoverStagedOriginal(destination:java.io.FileOutputStream?,stop:()->Boolean,
                                  confirm:()->Unit,attempt:(Boolean,Boolean)->T):T {
        require(destination==null||destination.channel.position()==0L&&destination.channel.size()==0L)
        return recoverBoundedOriginal(stop,confirm){complete,parts->
            if(complete||parts)destination?.channel?.let{it.truncate(0L);it.position(0L)}
            attempt(complete,parts)
        }
    }

    fun read(
        input: InputStream,
        extent: Long,
        expectedMd5: String,
        destination: OutputStream?,
        stop: () -> Boolean,
        received: (Long) -> Unit
    ): String = readSelected(input,extent,expectedMd5,destination,stop,false,received)

    /** Length-only is permitted solely for offline pinning when provider
     * metadata genuinely supplies no checksum (not a failed comparison). */
    fun readSelected(input:InputStream,extent:Long,expectedMd5:String,destination:OutputStream?,
                     stop:()->Boolean,allowMissingChecksum:Boolean,received:(Long)->Unit):String {
        require(extent>0 && (expectedMd5.matches(Regex("[0-9a-f]{32}")) ||
            allowMissingChecksum&&expectedMd5.isEmpty()))
        fun active() {
            if (Thread.currentThread().isInterrupted || stop()) throw Stopped()
        }
        val sha = MessageDigest.getInstance("SHA-256")
        val md5 = MessageDigest.getInstance("MD5")
        val buffer = ByteArray(256 * 1024)
        var count = 0L
        var emptyReads = 0
        while (true) {
            active()
            val n = try { input.read(buffer) } catch (e: EOFException) {
                active()
                if (count < extent) throw Incomplete(count, extent).also { it.initCause(e) }
                throw e
            }
            // Cancellation can arrive while a blocking read returns EOF.
            active()
            if (n < 0) break
            if (n == 0) {
                if (++emptyReads > 8) throw IOException("Cloud verification made no progress")
                continue
            }
            emptyReads = 0
            if (n > extent - count) throw com.openlocal.office.core.FgCloudRevision.RepresentationMismatch("Cloud stream exceeded selected size")
            destination?.write(buffer, 0, n)
            sha.update(buffer, 0, n)
            md5.update(buffer, 0, n)
            count += n
            received(count)
        }
        if (count != extent) throw Incomplete(count, extent)
        if (expectedMd5.isNotEmpty() && hex(md5.digest()) != expectedMd5) throw ChecksumMismatch()
        return hex(sha.digest())
    }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }
}
