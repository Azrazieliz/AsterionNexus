package com.asterion.nexus

import android.content.Context
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException

/** Bounded session staging for verified cloud-only media; never pins or deletes originals. */
object NexusVideoInputs{
    const val LIMIT=8L*1024*1024*1024
    private var leases=0
    private fun dir(context:Context)=File(context.cacheDir,"nexus-video-inputs")
    @JvmStatic @Synchronized fun begin(context:Context){if(leases==0)dir(context).deleteRecursively();leases++}
    @JvmStatic @Synchronized fun end(context:Context){if(leases>0)leases--;if(leases==0)dir(context).deleteRecursively()}
    fun interface InputProgress{fun report(stage:String,bytes:Long)}
    @JvmStatic @JvmOverloads @Synchronized fun file(context:Context,item:NexusRegistry.Item,progress:InputProgress?=null):File{
        if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Staging cancelled")
        val registry=NexusRegistry(context)
        val hashProgress=java.util.function.LongConsumer{bytes->progress?.report("checking_bytes",bytes)}
        if(registry.localPresent(item)&&!registry.isPublicationStaging(item.sha256)){
            val original=registry.original(item)
            check(NexusOriginalStore.matches(original,item.length,item.sha256,hashProgress)){"Local original failed verification"}
            return original
        }
        check(leases>0){"Cloud media requires an active editor session"}
        require(item.length in 1..LIMIT&&item.sha256.matches(Regex("[0-9a-f]{64}"))){"Cloud video exceeds temporary staging limit"}
        val folder=dir(context);check(folder.isDirectory||folder.mkdirs()){"Temporary staging unavailable"}
        val target=File(folder,item.sha256+".media")
        if(target.exists()){
            if(NexusOriginalStore.matches(target,item.length,item.sha256,hashProgress))return target
            check(target.delete()){"Invalid temporary file could not be removed"}
        }
        val used=folder.listFiles().orEmpty().filter{it.isFile}.sumOf{it.length()}
        check(item.length<=LIMIT-used&&folder.usableSpace>=item.length+256L*1024*1024){"Insufficient temporary storage for selected cloud videos (8 GiB session limit)"}
        val part=File.createTempFile("source-",".part",folder)
        try{
            val original=NexusLibraryProvider.uriFor(context,item.sha256)
            (context.contentResolver.openInputStream(original)?:throw IOException("Verified video source unavailable")).use{input->
                part.outputStream().use{output->
                    val bytes=ByteArray(262144);var count=0L;var reported=0L
                    progress?.report("staging_bytes",0)
                    while(true){
                        if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Staging cancelled")
                        val n=input.read(bytes);if(n<0)break;if(n==0)continue
                        if(n>item.length-count)throw IOException("Cloud stream exceeded expected size")
                        output.write(bytes,0,n);count+=n
                        if(count-reported>=4L*1024*1024){progress?.report("staging_bytes",count);reported=count}
                    }
                    check(count==item.length){"Incomplete cloud input"}
                    progress?.report("staging_bytes",count)
                }
            }
            progress?.report("checking_bytes",0)
            check(NexusOriginalStore.matches(part,item.length,item.sha256,hashProgress)){"Cloud input hash mismatch"}
            check(part.renameTo(target)){"Temporary publication failed"}
            return target
        }finally{part.delete()}
    }
}
