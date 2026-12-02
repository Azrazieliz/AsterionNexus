package com.asterion.nexus

import android.app.Instrumentation
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Real Android filesystem interruption/recovery and simultaneous admission. */
object NexusArtworkStorageSimulation {
    fun run(instrumentation:Instrumentation,status:(String)->Unit){
        val root=File(instrumentation.targetContext.cacheDir,"staging-acceptance-"+UUID.randomUUID())
        check(root.mkdirs())
        val key=NexusOriginalStore.sourceKey("source/account")
        val source=byteArrayOf(1,2,3,4,5,6,7,8)
        val broken=object:InputStream(){
            var position=0
            override fun read():Int {if(position==4)throw IOException("fixture interruption");return source[position++].toInt()}
            override fun read(buffer:ByteArray,offset:Int,length:Int):Int {
                if(position==4)throw IOException("fixture interruption")
                val count=minOf(length,4-position);source.copyInto(buffer,offset,position,position+count);position+=count;return count
            }
        }
        check(runCatching{NexusOriginalStore.ingestRecoverable(broken,root,-1,null,key,8)}.isFailure)
        check(NexusOriginalStore.retainedIntakeBytes(root,key)==4L)
        check(NexusOriginalStore.additionalStagingUsage(root,emptySet()).contentEquals(longArrayOf(1,4)))
        val result=NexusOriginalStore.ingestRecoverable(source.inputStream(),root,8,null,key,4)
        check(NexusOriginalStore.matches(result.file,8,result.sha256))
        val offline=object:InputStream(){override fun read():Int=error("A READY intake must not redownload")}
        check(NexusOriginalStore.ingestRecoverable(offline,root,8,result.sha256,key,0).sha256==result.sha256)
        val peers=Executors.newFixedThreadPool(2)
        val start=CountDownLatch(1)
        try{
            val receipts=(1..2).map{n->peers.submit<Boolean>{
                start.await()
                NexusPublicationLock.withLock(root){
                    val usage=NexusOriginalStore.additionalStagingUsage(root,emptySet())
                    if(usage[0]>=2||usage[1]>=12)false
                    else{
                        NexusOriginalStore.ingestRecoverable(ByteArrayInputStream(byteArrayOf(n.toByte(),8,7,6)),root,4,null,
                            NexusOriginalStore.sourceKey("peer-"+n),12-usage[1]);true
                    }
                }
            }}
            start.countDown()
            check(receipts.count{it.get(5,TimeUnit.SECONDS)}==1)
            check(NexusOriginalStore.additionalStagingUsage(root,emptySet()).contentEquals(longArrayOf(2,12)))
        }finally{peers.shutdownNow()}
        // This directory contains only this test's named fixtures.
        check(root.deleteRecursively())
        status("ARTWORK_STAGING_RECOVERY_OK interrupted unknown stream, retained prefix, READY recovery and simultaneous byte/item limits")
    }
}
