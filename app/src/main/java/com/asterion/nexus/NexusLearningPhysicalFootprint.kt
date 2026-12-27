package com.asterion.nexus

import android.os.CancellationSignal
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

/** On-demand physical accounting of the shared private learning workspaces.
 * Count the same immutable inode once, including across executables and
 * rollback generations, rather than adding every logical reference. No
 * external Library media is acquired or read, and no file is changed. */
internal object NexusLearningPhysicalFootprint {
    data class Inode(val device:Long,val number:Long)
    data class Entry(val identity:Inode,val links:Long,val logical:Long,val blocks:Long)
    data class Footprint(val names:Long,val distinctFiles:Long,val logical:Long,val distinctLogical:Long,val allocated:Long){
        fun label()="Shared local learning workspaces: $allocated allocated bytes across $distinctFiles physical files ($logical logical bytes across $names names). TeraBox and media Library not included."
    }
    internal class Accumulator {
        private data class Physical(val logical:Long,val blocks:Long)
        private val aliases=HashMap<Inode,Physical>()
        private var names=0L;private var unique=0L;private var logical=0L;private var distinct=0L;private var allocated=0L
        fun add(entry:Entry){
            require(entry.links>0&&entry.logical>=0&&entry.blocks>=0)
            names=Math.addExact(names,1);logical=Math.addExact(logical,entry.logical)
            if(entry.links>1){
                val physical=Physical(entry.logical,entry.blocks)
                val earlier=aliases.putIfAbsent(entry.identity,physical)
                if(earlier!=null){require(earlier==physical){"A shared learning file changed during measurement"};return}
            }
            unique=Math.addExact(unique,1);distinct=Math.addExact(distinct,entry.logical)
            allocated=Math.addExact(allocated,Math.multiplyExact(entry.blocks,512L))
        }
        fun result()=Footprint(names,unique,logical,distinct,allocated)
    }
    private val workspaces=listOf("nexus-integrated-executables","nexus-native-creator","asterion-native-acquisition-work",
        "nexus-creator-components","nexus-portable-learning","nexus-e09-private-candidates","nexus-learning-cloud-archive")
    fun measure(base:File,signal:CancellationSignal):Footprint{
        require(base.canonicalFile==base&&base.isDirectory)
        val sum=Accumulator()
        for(name in workspaces){
            signal.throwIfCanceled();val root=File(base,name)
            if(!Files.exists(root.toPath(),LinkOption.NOFOLLOW_LINKS))continue
            require(root.canonicalFile==root&&Files.isDirectory(root.toPath(),LinkOption.NOFOLLOW_LINKS))
            Files.walk(root.toPath()).use{entries->
                val iterator=entries.iterator()
                while(iterator.hasNext()){
                    signal.throwIfCanceled();val path=iterator.next();val stat=Os.lstat(path.toString())
                    if(OsConstants.S_ISDIR(stat.st_mode))continue
                    require(OsConstants.S_ISREG(stat.st_mode)){"Unexpected private learning storage entry"}
                    sum.add(Entry(Inode(stat.st_dev,stat.st_ino),stat.st_nlink.toLong(),stat.st_size,stat.st_blocks))
                }
            }
        }
        signal.throwIfCanceled();return sum.result()
    }
}
