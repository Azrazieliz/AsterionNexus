package com.asterion.nexus

import android.content.Context
import android.os.Bundle
import android.util.AtomicFile
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.UUID
import kotlin.reflect.KProperty
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible

/** A selectable row is a locator, not permission to mutate an original.
 * Only current observations may resolve these keys at the action boundary. */
internal object NexusSelectionCache {
    private const val version=0x4e535301
    private const val lifetime=24L*60*60*1000
    private fun active(){
        if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Selection changed")
    }
    private fun file(context:Context,token:String):AtomicFile{
        require(UUID.fromString(token).toString()==token)
        val dir=File(context.cacheDir,"folder-selections")
        check(dir.isDirectory||dir.mkdirs()||dir.isDirectory)
        return AtomicFile(File(dir,token+".keys"))
    }
    internal fun encode(output:OutputStream,revision:String,scope:String,keys:List<String>){
        val checksum=MessageDigest.getInstance("SHA-256")
        val checked=DigestOutputStream(output.buffered(),checksum)
        val data=DataOutputStream(checked)
        data.writeInt(version);data.writeUTF(revision);data.writeUTF(scope);data.writeInt(keys.size)
        for(key in keys){
            active()
            // Exact UTF-16 code units. Do not normalize file names, alter
            // ordered selections, or truncate long provider paths to writeUTF.
            require(key.isNotEmpty())
            data.writeInt(key.length)
            data.writeChars(key)
        }
        checked.on(false)
        data.write(checksum.digest())
        data.flush()
    }
    internal fun decode(input:InputStream,revision:String,scope:String,count:Int,extent:Long,budget:Long):List<String>{
        require(count>0&&extent>=0&&extent<=budget/3&&count.toLong()<=extent/6)
        val checksum=MessageDigest.getInstance("SHA-256")
        val checked=DigestInputStream(input.buffered(),checksum)
        val data=DataInputStream(checked)
        require(data.readInt()==version&&data.readUTF()==revision&&data.readUTF()==scope&&data.readInt()==count)
        var remaining=budget
        require(count.toLong()<=remaining/64L)
        remaining-=64L*count
        var unread=extent
        val keys=ArrayList<String>(count)
        repeat(count){
            active()
            val n=data.readInt()
            require(n>0&&n.toLong()<=remaining/4&&n.toLong()<=(unread-4)/2)
            remaining-=n*4L;unread-=4L+n*2L
            keys.add(CharArray(n){data.readChar()}.concatToString())
        }
        checked.on(false)
        val expected=ByteArray(32)
        data.readFully(expected)
        require(MessageDigest.isEqual(checksum.digest(),expected)&&data.read()==-1)
        return keys
    }
    fun write(context:Context,value:NexusSelectionRecord,scope:String){
        val cache=file(context,value.slot)
        val dir=checkNotNull(cache.baseFile.parentFile)
        val now=System.currentTimeMillis()
        // Only evict our own expired locator snapshots, never source files.
        dir.listFiles()?.forEach{old->
            if(old.name.endsWith(".keys")&&old.isFile&&now-old.lastModified()>lifetime)
                AtomicFile(old).delete()
        }
        val estimate=value.keys.sumOf{it.length*2L+4}+256
        if(estimate>dir.usableSpace/16)return
        val output=cache.startWrite()
        try{
            encode(output,value.revision,scope,value.keys)
            active();cache.finishWrite(output)
        }catch(e:Throwable){
            cache.failWrite(output)
            throw e
        }
    }
    fun read(context:Context,value:NexusSelectionRecord,scope:String):List<String>{
        val cache=file(context,value.slot)
        val age=System.currentTimeMillis()-cache.baseFile.lastModified()
        require(age in 0L..lifetime)
        val runtime=Runtime.getRuntime()
        val available=(runtime.maxMemory()-runtime.totalMemory()+runtime.freeMemory()).coerceAtLeast(0L)
        return cache.openRead().use{decode(it,value.revision,scope,value.pending,cache.baseFile.length(),available/3)}
    }
    fun discard(context:Context,slot:String)=file(context,slot).delete()
}

internal data class NexusSelectionRecord(
    val slot:String=UUID.randomUUID().toString(),
    val revision:String=UUID.randomUUID().toString(),
    val keys:List<String> = emptyList(),
    val pending:Int=0
){
    val allowsRowControls get()=pending<=0&&keys.isEmpty()
    fun matches(expected:List<String>)=pending<=0&&keys==expected

    /** Even an empty choice supersedes a pending disk read. Keep the
     * folder's cache slot but issue a fresh revision for the new choice. */
    fun replaceKeys(next:List<String>):NexusSelectionRecord =
        if(pending==0&&keys==next)this else NexusSelectionRecord(slot=slot,keys=next)
}

internal class NexusFolderSelectionState(private val state:MutableState<NexusSelectionRecord>){
    val restoring get()=state.value.pending>0
    val allowsRowControls get()=state.value.allowsRowControls
    val active get()=!allowsRowControls
    val menuKey get()=state.value.revision
    fun matches(expected:List<String>)=state.value.matches(expected)
    operator fun getValue(owner:Any?,property:KProperty<*>)=state.value.keys
    operator fun setValue(owner:Any?,property:KProperty<*>,keys:List<String>){
        state.value=state.value.replaceKeys(keys)
    }
}

/** One queue avoids interleaved AtomicFile writers across retained folders. */
private val selectionIO=Dispatchers.IO.limitedParallelism(1)

@Composable
internal fun rememberFolderSelection(scope:String,
        expiredMessage:String="Bulk selection expired or changed. Select the originals again."):NexusFolderSelectionState{
    val context=LocalContext.current
    val app=context.applicationContext
    val binding=remember(scope){NexusCorpusProtocol.digest(scope)}
    val memory=remember(context){
        (context as? ViewModelStoreOwner)?.let{ViewModelProvider(it)[NexusFolderSelectionMemory::class.java]}
    }
    val saver=remember(memory,binding){
        Saver<NexusSelectionRecord,Bundle>(save={value->
            Bundle().apply{
                putString("scope",binding)
                putString("slot",value.slot);putString("revision",value.revision)
                when{
                    value.pending>0->putInt("count",value.pending)
                    NexusFolderSelectionPolicy.fitsParcel(value.keys)->putStringArrayList("inline",ArrayList(value.keys))
                    else->{
                        memory?.keep(value.revision,binding,value.keys)
                        putInt("count",value.keys.size)
                    }
                }
            }
        },restore={bundle->
            val slot=bundle.getString("slot")
            val revision=bundle.getString("revision")
            if(bundle.getString("scope")!=binding||slot==null||revision==null)null else{
                val inline=bundle.getStringArrayList("inline")
                val keys=inline?.toList()?:memory?.recover(revision,binding)
                val pending=if(keys==null)bundle.getInt("count") else 0
                NexusSelectionRecord(slot,revision,keys.orEmpty(),pending)
            }
        })
    }
    val record=rememberSaveable(binding,stateSaver=saver){mutableStateOf(NexusSelectionRecord())}
    val current=record.value
    LaunchedEffect(binding,current.revision,current.pending){
        if(current.pending>0){
            val restored=runInterruptible(selectionIO){
                try{NexusSelectionCache.read(app,current,binding)}
                catch(_:Exception){null}
            }
            if(record.value===current){
                record.value=current.copy(keys=restored.orEmpty(),pending=0)
                if(restored==null)Toast.makeText(app,expiredMessage,Toast.LENGTH_LONG).show()
            }
        }else{
            // Recompose and scroll immediately. Binder receives only a tiny
            // descriptor for a large set, even if the cache is evicted.
            delay(180)
            runInterruptible(selectionIO){
                try{
                    if(!NexusFolderSelectionPolicy.fitsParcel(current.keys))NexusSelectionCache.write(app,current,binding)
                    else NexusSelectionCache.discard(app,current.slot)
                }catch(_:Exception){/* Same-process restoration still uses the ViewModel. */}
            }
        }
    }
    return remember(record){NexusFolderSelectionState(record)}
}
