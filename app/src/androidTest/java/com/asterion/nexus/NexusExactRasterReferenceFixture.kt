package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.system.Os
import com.azrael.pixivdumpsync.AcquisitionRecoverySimulation
import java.io.File

/** Real app-private custody probe; disposable bytes, no provider or native job. */
internal object NexusExactRasterReferenceFixture {
    fun verify(base:Context){
        val c=AcquisitionRecoverySimulation.IsolatedContext(base)
        try{
            val sha=NexusCorpusProtocol.digest("owner-approved fixture")
            val bytes=NexusCorpusProtocol.utf8("owner-approved fixture")
            val expected=bytes.size.toLong()
            fun status(size:Long=expected,signal:CancellationSignal=CancellationSignal())=
                NexusRasterSurvey.originalStatus(c,sha,size,signal)
            check(status()==NexusRasterSurvey.OriginalStatus.ABSENT)
            val path=File(c.noBackupFilesDir,"nexus-raster-v1/$sha.source")
            path.writeBytes(bytes)
            check(status()==NexusRasterSurvey.OriginalStatus.EXACT)
            check(status(expected+1)==NexusRasterSurvey.OriginalStatus.UNCERTAIN)
            path.writeBytes(bytes.copyOf().also{it[0]=(it[0].toInt() xor 1).toByte()})
            check(status()==NexusRasterSurvey.OriginalStatus.DAMAGED)
            path.writeBytes(byteArrayOf())
            check(status()==NexusRasterSurvey.OriginalStatus.DAMAGED)
            check(path.delete())
            check(path.mkdir())
            check(status()==NexusRasterSurvey.OriginalStatus.UNCERTAIN)
            check(path.delete())
            val other=File(c.noBackupFilesDir,"other").apply{writeBytes(bytes)}
            Os.symlink(other.path,path.path)
            check(status()==NexusRasterSurvey.OriginalStatus.UNCERTAIN)
            check(path.delete()&&other.readBytes().contentEquals(bytes))
            val canceled=CancellationSignal().apply{cancel()}
            check(runCatching{status(signal=canceled)}.exceptionOrNull() is OperationCanceledException)
        }finally{c.dispose()}
    }
}
