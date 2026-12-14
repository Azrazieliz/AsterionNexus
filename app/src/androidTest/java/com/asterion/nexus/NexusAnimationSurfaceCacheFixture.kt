package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile

object NexusAnimationSurfaceCacheFixture {
    fun verify(context:Context) {
        val root=context.cacheDir
        val binary=ByteArray(128*1024){(it and 255).toByte()}
        val file=File.createTempFile("surface-fixture-",".cache",root)
        val state=AtomicFile(file)
        val signal=CancellationSignal()
        val scope="a".repeat(64)
        val row=JSONObject().put("camera","b".repeat(64)).put("geometry","c".repeat(64)).put("consumed",1)
            .put("total",1).put("sha256",NexusAnimationSequence.sha(binary)).put("data",NexusAnimationSequence.hex(binary))
        try{
            NexusAnimationSurfaceCache.write(state,root,scope,row,binary.size,signal)
            check(file.length()<binary.size+8192L)
            check(NexusCorpusProtocol.same(row,NexusAnimationSurfaceCache.read(state,scope,binary.size,signal)))
            check(runCatching{NexusAnimationSurfaceCache.read(state,"d".repeat(64),binary.size,signal)}.isFailure)
            RandomAccessFile(file,"rw").use{bytes->bytes.seek(bytes.length()-1);bytes.writeByte(0)}
            check(runCatching{NexusAnimationSurfaceCache.read(state,scope,binary.size,signal)}.isFailure)
        }finally{state.delete()}
    }
}
