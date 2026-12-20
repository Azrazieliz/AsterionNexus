package com.asterion.nexus

import java.io.File
import java.io.RandomAccessFile

/** The exact selected interleaved stereo PCM16 span of a verified timed movie.
 * Container headers, neighbouring shots and any sink padding are not audio. */
internal class NexusAnimationPreviewPcm(absolute:Long,val frames:Long,trackStart:Long,trackFrames:Long) {
    companion object{
        private const val STRIDE=4L
        fun milliseconds(frames:Long,fps:Int,roundEnd:Boolean=false):Long{
            require(frames>=0&&fps>0)
            return Math.addExact(Math.multiplyExact(frames,1000L),if(roundEnd)fps-1L else 0L)/fps
        }
    }

    private val offset=Math.addExact(trackStart,Math.multiplyExact(absolute,STRIDE))
    val bytes=Math.multiplyExact(frames,STRIDE)
    private val trackEnd=Math.addExact(trackStart,Math.multiplyExact(trackFrames,STRIDE))

    init{
        require(trackStart>=36&&trackFrames in 1..0xffff_ffffL&&
            absolute in 0 until trackFrames&&frames in 1..(trackFrames-absolute))
    }

    /** Streaming cannot start below the device's start buffer. Queue a short
     * cut as one static buffer, using precisely its own frame count. */
    fun staticBytes(bufferFrames:Int):Int?{
        require(bufferFrames>0)
        return if(frames<=bufferFrames)Math.toIntExact(bytes) else null
    }

    fun open(file:File,written:Long=0L):RandomAccessFile{
        require(written in 0..bytes&&written%STRIDE==0L)
        val reader=RandomAccessFile(file,"r")
        try{
            require(reader.length()>=trackEnd){"The verified soundtrack is incomplete."}
            reader.seek(Math.addExact(offset,written))
            return reader
        }catch(e:Throwable){reader.close();throw e}
    }
}
