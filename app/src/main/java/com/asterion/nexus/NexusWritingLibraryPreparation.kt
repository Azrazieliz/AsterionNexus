package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest

/**
 * Prepare only literal continuation tensors from an exact, registered, owner
 * approved text original. Existing full Writing lessons still require the
 * four authored roles and real relation truth. This is not a training,
 * interpreter publication, production or review-enrollment entry.
 */
internal object NexusWritingLibraryPreparation {
    private val wire=NexusWholeLibraryWire
    private val p=NexusCorpusProtocol
    private val authority=NexusWritingLibraryAuthority
    private const val WINDOW=NexusWritingLibraryAuthority.PASSAGE_BYTES

    class InvalidOriginal(reason:String):IllegalArgumentException(reason)

    /** These are the existing E07 component's four previous bytes, 24
     * literal input bytes, and shifted 24 literal targets. No control label. */
    class Literal internal constructor(val offset:Long,raw:ByteArray) {
        private val owned=raw.copyOf()
        init { require(offset>=0 && owned.size==WINDOW) }
        val sha256:String get()=wire.digest(owned)
        fun emit(emit:(List<Number>,List<Number>)->Unit) {
            fun token(index:Int)=(owned[index].toInt() and 255)+8
            emit(List(28){token(it)},List(24){token(it+5)})
        }
    }

    class Prepared internal constructor(val source:NexusWholeLibraryWire.Source,private val windows:List<Literal>) {
        val windowSha256 get()=windows.map { it.sha256 }

        /** Pass through this callback only into NexusCreatorCurriculum for
         * E07 literal study. This does not enroll a signed runtime request. */
        fun emit(count:Int,consume:(List<Number>,List<Number>)->Unit) {
            require(count==windows.size)
            windows.forEach { it.emit(consume) }
        }
    }

    private fun allSame(a:StructStat,b:StructStat):Boolean =
        a.st_dev==b.st_dev&&a.st_ino==b.st_ino&&a.st_size==b.st_size&&a.st_mode==b.st_mode&&
            a.st_mtime==b.st_mtime&&a.st_ctime==b.st_ctime&&a.st_mtim.tv_nsec==b.st_mtim.tv_nsec&&
            a.st_ctim.tv_nsec==b.st_ctim.tv_nsec

    /**
     * Production is intentionally not wired until the app has a durably
     * revocable E07 owner scope, the enrolled independent evaluator can
     * supply paragraph clearance, and an exact E07 learner is available.
     * Here caller must re-open the active, authenticated owner receipt; a
     * preview or static read grant cannot be substituted.
     */
    fun prepare(c:Context,prepared:NexusWritingLibraryAuthority.PreparedAuthority,signal:CancellationSignal,
                stillApproved:()->NexusWritingLibraryAuthority.Approved):Prepared =
        NexusLessonCustody.enroll(c,signal) {
            val app=c.applicationContext
            fun checkAuthority() {
                signal.throwIfCanceled()
                val now=System.currentTimeMillis()
                val active=stillApproved()
                require(active.address==prepared.scopeSha256&&active.scope.current(now)&&now<prepared.expiresAt) {
                    "Writing Library approval or passage clearance changed."
                }
            }
            checkAuthority()
            val pin=prepared.source.pin
            require(pin.mime=="text/plain"&&pin.length>=authority.MIN_ORIGINAL_BYTES)
            val registry=NexusRegistry(app)
            val item=NexusLibraryLearningApproval.resolveExact(app,listOf(pin),signal).single()
            val original=registry.original(item)
            val fd=try { Os.open(original.path,OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC,0) }
            catch(_:android.system.ErrnoException) {
                throw NexusLibraryLearningApproval.Unavailable("The approved Writing original is no longer saved locally.")
            }
            try {
                val opened=Os.fstat(fd)
                require(OsConstants.S_ISREG(opened.st_mode)&&opened.st_size==pin.length)
                NexusPhoneBudget.ready(app,signal)
                var last=SystemClock.elapsedRealtime()
                val samples=literalWindows(pin.length,pin.sha256,prepared.windowSha256.size,check={
                    signal.throwIfCanceled()
                    if(SystemClock.elapsedRealtime()-last>=1000L) {
                        NexusPhoneBudget.ready(app,signal)
                        checkAuthority()
                        last=SystemClock.elapsedRealtime()
                    }
                }) { at,output,offset,length -> Os.pread(fd,output,offset,length,at) }
                if(samples.map { it.sha256 }!=prepared.windowSha256)
                    throw InvalidOriginal("These exact Writing passages do not match the independent clearance.")
                require(allSame(opened,Os.fstat(fd))&&allSame(opened,Os.lstat(original.path))&&
                    NexusLibraryLearningApproval.Pin.capture(
                        NexusLibraryLearningApproval.resolveExact(app,listOf(pin),signal).single())==pin)
                checkAuthority()
                Prepared(prepared.source,samples)
            } catch(_:android.system.ErrnoException) {
                throw NexusLibraryLearningApproval.Unavailable("The approved Writing original could not reopen unchanged.")
            } finally { Os.close(fd) }
        }

    /** Streaming complete strict UTF-8 and exact SHA/EOF verification, with
     * only the selected small byte windows retained. Encoded file extent
     * never drives JVM allocation. Works with a neutral bounded reader. */
    internal fun literalWindows(size:Long,expectedSha:String,count:Int,check:()->Unit,
                                readAt:(Long,ByteArray,Int,Int)->Int):List<Literal> {
        require(size>=authority.MIN_ORIGINAL_BYTES&&p.sha.matches(expectedSha)&&
            count in authority.MIN_SAMPLES..authority.MAX_SAMPLES)
        val width=size-WINDOW
        val offsets=List(count) { i ->
            if(count==1)width/2 else {
                val divisor=(count-1).toLong()
                // Exact floor(width * i / divisor), without overflow.
                (width/divisor)*i+((width%divisor)*i)/divisor
            }
        }
        val retained=List(count){ByteArray(WINDOW)}
        val copied=IntArray(count)
        val digest=MessageDigest.getInstance("SHA-256")
        val source=object:InputStream() {
            var at=0L
            var ended=false
            private val one=ByteArray(1)
            override fun read():Int =
                if(read(one,0,1)<0)-1 else one[0].toInt() and 255

            override fun read(bytes:ByteArray,off:Int,len:Int):Int {
                if(len==0)return 0
                check()
                if(at==size) {
                    if(readAt(at,bytes,off,1)!=0)
                        throw InvalidOriginal("The Writing original changed while being checked.")
                    ended=true
                    return -1
                }
                val requested=minOf(len.toLong(),size-at,64L*1024L).toInt()
                val got=readAt(at,bytes,off,requested)
                if(got !in 1..requested)
                    throw InvalidOriginal("The complete Writing original could not be read.")
                digest.update(bytes,off,got)
                val end=at+got
                for(i in offsets.indices) {
                    val start=maxOf(at,offsets[i])
                    val until=minOf(end,offsets[i]+WINDOW)
                    if(until>start) {
                        val bytesToCopy=(until-start).toInt()
                        System.arraycopy(bytes,off+(start-at).toInt(),retained[i],(start-offsets[i]).toInt(),bytesToCopy)
                        copied[i]+=bytesToCopy
                    }
                }
                at=end
                return got
            }
        }
        var nonblank=false
        try {
            InputStreamReader(source,Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)).use { text ->
                val chars=CharArray(8192)
                while(true) {
                    check()
                    val n=text.read(chars)
                    if(n<0)break
                    for(i in 0 until n) {
                        val value=chars[i]
                        if(value.isISOControl()&&!value.isWhitespace())
                            throw InvalidOriginal("This original is not supported plain text.")
                        if(!value.isWhitespace())nonblank=true
                    }
                }
            }
        } catch(_:java.nio.charset.CharacterCodingException) {
            throw InvalidOriginal("This original is not complete UTF-8 text.")
        }
        check()
        if(!nonblank||!source.ended||source.at!=size||copied.any { it!=WINDOW }||p.hex(digest.digest())!=expectedSha)
            throw InvalidOriginal("The approved Writing original could not reopen as exact plain text.")
        return retained.indices.map { Literal(offsets[it],retained[it]) }
    }
}
