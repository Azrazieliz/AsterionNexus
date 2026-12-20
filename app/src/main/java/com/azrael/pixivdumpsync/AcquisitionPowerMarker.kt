package com.azrael.pixivdumpsync

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.UUID

/** An atomic, app-private register shared by all Android processes.
 * An existing legacy OFF stays OFF until the owner actually changes it.
 * A process never caches the master state: a previous OFF must not keep
 * VideoFlow asleep after an explicit resume in the main process. */
internal class AcquisitionPowerMarker(private val directory:File){
    internal data class Stamp(val enabled:Boolean,val generation:UUID?)
    internal data class Resume(val stamp:Stamp,val changed:Boolean,val wasPaused:Boolean)
    internal val file=File(directory,"asterion-acquisition-power.v1")

    internal fun read(legacy:()->Boolean):Stamp?{
        val bytes=ByteArray(17)
        val input=try{
            Files.newInputStream(file.toPath(),StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS)
        }catch(_:NoSuchFileException){
            // Only confirmed first use can consult the legacy switch.
            // A missing/unavailable state directory is not first use.
            return try{if(directory.isDirectory)Stamp(legacy(),null)else null}
            catch(_:Exception){null}
        }catch(_:Exception){return null}
        return try{
            input.use{
                var offset=0
                while(offset<bytes.size){
                    val n=it.read(bytes,offset,bytes.size-offset)
                    if(n<=0)return null
                    offset+=n
                }
                if(it.read()!=-1)return null
            }
            val enabled=when(bytes[0].toInt()){0->false;1->true;else->return null}
            val data=ByteBuffer.wrap(bytes,1,16)
            Stamp(enabled,UUID(data.long,data.long))
        }catch(_:IOException){null}
        catch(_:SecurityException){null}
    }

    /** Sync the new receipt before one atomic replacement. An interrupted
     * save cannot turn the previously installed switch into a default. */
    internal fun store(enabled:Boolean):Stamp=exclusive{storeLocked(enabled)}

    /** Test the old state and install ON under the same cross-process lock.
     * A repeated ON must not invalidate an accepted recovery intent. An
     * unreadable old state is not positive proof of a paused queue. */
    internal fun resume(legacy:()->Boolean):Resume=exclusive{
        val before=read(legacy)
        if(before?.enabled==true)Resume(before,false,false)
        else Resume(storeLocked(true),true,before?.enabled==false)
    }

    private fun storeLocked(enabled:Boolean):Stamp{
        val generation=UUID.randomUUID()
        val bytes=ByteBuffer.allocate(17).put(if(enabled)1.toByte() else 0.toByte())
            .putLong(generation.mostSignificantBits).putLong(generation.leastSignificantBits).array()
        val staged=Files.createTempFile(directory.toPath(),"acquisition-power-",".new")
        return try{
            FileOutputStream(staged.toFile()).use{
                it.write(bytes)
                it.fd.sync()
            }
            Files.move(staged,file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            Stamp(enabled,generation)
        }finally{Files.deleteIfExists(staged)}
    }

    /** Test-and-effect for Android scheduler stops. An obsolete OFF may
     * not cancel OS wakes installed by a later ON, even across processes. */
    internal fun ifCurrent(stamp:Stamp,effect:()->Unit):Boolean=exclusive{
        if(stamp.generation==null||read{false}!=stamp)false
        else{effect();true}
    }

    private fun <T> exclusive(action:()->T):T=synchronized(processGate){
        RandomAccessFile(File(directory,"asterion-acquisition-power.lock"),"rw").use{handle->
            handle.channel.lock().use{action()}
        }
    }

    private companion object{val processGate=Any()}
}
