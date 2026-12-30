package com.asterion.nexus

import android.content.Context
import android.os.Bundle
import android.util.AtomicFile
import androidx.compose.runtime.saveable.Saver
import java.io.*
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest

/** The unsubmitted selection also belongs to the ordinary workflow. Only
 * a content-addressed private metadata pointer crosses Android saved state;
 * neither a giant SHA array nor per-location Bundle travels through Binder.
 * Old small Bundle/list saved instances can be restored without migration. */
internal object NexusEpisodePickerDraft{
    private const val SCHEMA="nexus-episode-picker-draft/1"
    private fun root(c:Context)=File(c.noBackupFilesDir,"episode-picker-drafts").also{
        require(it.isDirectory||it.mkdirs()||it.isDirectory){"Episode selection storage unavailable"}
    }
    private fun hex(bytes:ByteArray)=bytes.joinToString(""){(it.toInt() and 255).toString(16).padStart(2,'0')}
    private fun persist(c:Context,kind:String,write:(DataOutputStream)->Unit):String{
        fun encode(out:OutputStream){
            val data=DataOutputStream(out);data.writeUTF(SCHEMA);data.writeUTF(kind);write(data);data.flush()
        }
        val d=MessageDigest.getInstance("SHA-256")
        encode(DigestOutputStream(object:OutputStream(){
            override fun write(b:Int){}
            override fun write(b:ByteArray,off:Int,len:Int){}
        },d))
        val pin=hex(d.digest())
        val target=AtomicFile(File(root(c),"$pin.draft"))
        val stream=target.startWrite()
        try{encode(stream);target.finishWrite(stream)}
        catch(e:Exception){target.failWrite(stream);throw e}
        return pin
    }
    private fun <T> read(c:Context,pin:String,kind:String,minimum:Long,read:(DataInputStream,Int)->T):T{
        require(NexusAssemblyRequest.HEX.matches(pin))
        return AtomicFile(File(root(c),"$pin.draft")).openRead().use{file->
            val length=file.channel.size();require(length>0)
            val digest=MessageDigest.getInstance("SHA-256")
            DataInputStream(DigestInputStream(file,digest)).use{input->
                require(input.readUTF()==SCHEMA && input.readUTF()==kind)
                val count=input.readInt()
                require(count>=0&&count.toLong()<=length/minimum)
                NexusEpisodeResources.requireHeap(Math.addExact(Math.multiplyExact(length,3L),Math.multiplyExact(count.toLong(),256L)),
                    "Saved episode picker selection")
                val result=read(input,count)
                require(input.read()==-1&&file.channel.size()==length&&hex(digest.digest())==pin){"Episode picker extent changed"}
                result
            }
        }
    }
    private fun unavailable(c:Context){
        // Never reinterpret a corrupt or lost exact selection as a different
        // set of originals. The separately submitted worker order survives.
        android.widget.Toast.makeText(c,"The unsubmitted episode selection could not be restored. Saved assemblies were retained.",android.widget.Toast.LENGTH_LONG).show()
    }
    private fun validOrder(list:ArrayList<String>):ArrayList<String>{
        require(list.distinct().size==list.size&&list.all{NexusAssemblyRequest.HEX.matches(it)})
        return list
    }
    fun order(c:Context)=Saver<ArrayList<String>,Any>(
        save={list->
            runCatching<Any>{
                validOrder(list)
                persist(c,"order"){out->out.writeInt(list.size);list.forEach(out::writeUTF)}
            }.getOrElse{
                // Small legacy state can survive an unavailable metadata
                // workspace. A large list must never become a Binder crash.
                if(list.size.toLong()*160L<128L*1024L)ArrayList(list) else "unavailable"
            }
        },
        restore={saved->
            try{
                when(saved){
                    is String->read(c,saved,"order",66L){input,count->
                        validOrder(ArrayList<String>(count).also{rows->repeat(count){rows.add(input.readUTF())}})
                    }
                    is ArrayList<*>->validOrder(ArrayList(saved.map{it as String}))
                    else->error("Invalid episode draft")
                }
            }catch(_:Exception){unavailable(c);null}
        }
    )
    private fun validLocations(locations:Bundle):Bundle{
        require(locations.keySet().all{NexusAssemblyRequest.HEX.matches(it)&&locations.getLong(it)>0L})
        return locations
    }
    fun locations(c:Context)=Saver<Bundle,Any>(
        save={locations->
            runCatching<Any>{
                validLocations(locations)
                persist(c,"locations"){out->
                    val keys=locations.keySet().sorted()
                    out.writeInt(keys.size);keys.forEach{key->out.writeUTF(key);out.writeLong(locations.getLong(key))}
                }
            }.getOrElse{
                if(locations.size().toLong()*192L<128L*1024L)Bundle(locations) else "unavailable"
            }
        },
        restore={saved->
            try{
                when(saved){
                    is String->read(c,saved,"locations",74L){input,count->
                        validLocations(Bundle().apply{repeat(count){
                            val sha=input.readUTF();require(!containsKey(sha));putLong(sha,input.readLong())
                        }})
                    }
                    is Bundle->validLocations(Bundle(saved))
                    else->error("Invalid episode draft")
                }
            }catch(_:Exception){unavailable(c);null}
        }
    )
}
