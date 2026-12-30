package com.asterion.nexus

import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.security.MessageDigest

/** The native section receipts remain authoritative. Assembly is only a
 * resumable private byte-copy transaction, not a new generation, review or
 * quality judgment. Every committed prefix is content-addressed and bound
 * to the entire effective-section receipt basis; a partial section never
 * becomes a complete result until its full source hash is verified. */
internal class NexusWritingAssemblyJournal(private val base:File,private val basis:String,
    private val sections:List<JSONObject>,private val maximum:Long,private val signal:CancellationSignal,
    private val authority:()->Unit,completedSeal:JSONObject?=null):Closeable{
    private val p=NexusCorpusProtocol
    data class Result(val file:File,val sha:String,val bytes:Long)
    companion object{
        private const val SCHEMA="nexus.writing-assembly-progress/1"
        private const val PAGE=8L*1024*1024
        private fun output(base:File,basis:String)=File(base,"document-$basis.tmp").also{
            require(pinned(base,basis,it))
        }
        private fun journal(base:File,basis:String)=AtomicFile(File(base,"$basis.assembly-progress").also{
            require(pinned(base,basis,it))
        })
        private fun pinned(base:File,basis:String,file:File)=NexusCorpusProtocol.sha.matches(basis)&&
            base.canonicalFile==base&&file.canonicalFile==file&&!Files.isSymbolicLink(file.toPath())
        /** Only the exact completed/recovered private transaction can be
         * retired. Other work, immutable sections and published files remain. */
        fun retire(base:File,basis:String){
            val file=output(base,basis)
            if(file.exists())require(file.isFile&&file.delete())
            journal(base,basis).delete()
        }
    }
    val file=output(base,basis)
    private val mark=journal(base,basis)
    private val data:RandomAccessFile
    private val digest=MessageDigest.getInstance("SHA-256")
    private var partialDigest=MessageDigest.getInstance("SHA-256")
    private var section=0
    private var copied=0L
    private var extent=0L
    private var checkpointBytes=0L
    private val buffer=ByteArray(65536)
    private fun active()=signal.throwIfCanceled()
    init{
        require(sections.isNotEmpty()&&maximum>0)
        var retained=NexusPhoneReview.load(mark)
        if(retained!=null){
            require(retained.getString("schema")==SCHEMA&&retained.getString("basis")==basis&&retained.getInt("sections")==sections.size)
            if(!file.exists()){
                // Publication may have moved the complete exact assembly out
                // of this workspace before the process died. The caller
                // already attempted recovery of that staged/visible result.
                // Reassembly is allowed only against its unchanged final seal.
                require(completedSeal!=null&&retained.getInt("section")==sections.size&&retained.getLong("copied")==0L&&
                    completedSeal.getString("basis")==basis&&completedSeal.getString("sha256")==retained.getString("sha256")&&
                    completedSeal.getLong("bytes")==retained.getLong("bytes"))
                mark.delete();retained=null
            }
        }
        if(file.exists())require(file.isFile&&android.system.Os.lstat(file.path).st_nlink.toLong()==1L)
        data=RandomAccessFile(file,"rw")
        try{
            if(retained==null){
                // No signed prefix exists. An uncommitted tail is not
                // evidence and can be safely replayed from its signed source.
                data.setLength(0);data.fd.sync()
            }else{
                section=retained.getInt("section");copied=retained.getLong("copied");extent=retained.getLong("bytes")
                require(section in 0..sections.size&&copied>=0L&&extent in 0..maximum&&data.length()>=extent)
                require(if(section==sections.size)copied==0L else copied<sections[section].getLong("bytes"))
                var expected=0L
                for(i in 0 until section){
                    active();expected=Math.addExact(expected,Math.addExact(if(i==0)0L else 2L,sections[i].getLong("bytes")))
                }
                if(copied>0)expected=Math.addExact(expected,Math.addExact(if(section==0)0L else 2L,copied))
                require(expected==extent&&p.sha.matches(retained.getString("sha256"))){"Invalid ordered manuscript frontier"}
                data.setLength(extent);data.seek(0)
                var at=0L;val partialStart=extent-copied
                while(at<extent){
                    active();val n=minOf(buffer.size.toLong(),extent-at).toInt();data.readFully(buffer,0,n)
                    digest.update(buffer,0,n)
                    if(copied>0&&at+n>partialStart){
                        val start=maxOf(0L,partialStart-at).toInt();partialDigest.update(buffer,start,n-start)
                    }
                    at+=n
                }
                require(snapshot()==retained.getString("sha256")){"The signed partial manuscript changed; retained sections were not modified."}
                checkpointBytes=extent
            }
            data.seek(extent)
        }catch(failure:Throwable){data.close();throw failure}
    }
    private fun snapshot():String{
        val copy=runCatching{digest.clone() as MessageDigest}.getOrNull()
        if(copy!=null)return p.hex(copy.digest())
        // A provider without clonable SHA state still verifies exact local
        // derived bytes using bounded memory, without resetting the live hash.
        val hash=MessageDigest.getInstance("SHA-256")
        RandomAccessFile(file,"r").use{input->
            val block=ByteArray(65536);var left=extent
            while(left>0){active();val n=minOf(left,block.size.toLong()).toInt();input.readFully(block,0,n);hash.update(block,0,n);left-=n}
        }
        return p.hex(hash.digest())
    }
    private fun emit(bytes:ByteArray,n:Int){
        active();val next=Math.addExact(extent,n.toLong())
        require(next<=maximum&&NexusPhoneBudget.spendable(base)>=n){"Preserve space for the ordered document"}
        data.write(bytes,0,n);digest.update(bytes,0,n);extent=next
    }
    private fun checkpoint(){
        active();authority();require(data.filePointer==extent)
        data.fd.sync()
        val row=JSONObject().put("schema",SCHEMA).put("basis",basis).put("sections",sections.size)
            .put("section",section).put("copied",copied).put("bytes",extent).put("sha256",snapshot())
        NexusPhoneReview.save(mark,row);checkpointBytes=extent
    }
    /** Source callback reopens the authoritative immutable span exactly at
     * the saved offset. Completed section payloads are never copied again. */
    fun assemble(source:(JSONObject,Long,(RandomAccessFile)->Unit)->Unit):Result{
        while(section<sections.size){
            active();authority()
            val row=sections[section];val expected=row.getLong("bytes")
            require(expected>0&&p.sha.matches(row.getString("literalSha256"))&&copied in 0 until expected)
            if(copied==0L&&section>0)emit(byteArrayOf(10,10),2)
            source(row,copied){input->
                while(copied<expected){
                    active();val n=minOf(buffer.size.toLong(),expected-copied).toInt();input.readFully(buffer,0,n)
                    emit(buffer,n);partialDigest.update(buffer,0,n);copied+=n
                    if(copied<expected&&extent-checkpointBytes>=PAGE)checkpoint()
                }
            }
            require(p.hex(partialDigest.digest())==row.getString("literalSha256")){"A protected section changed while assembling this document"}
            section++;copied=0L;partialDigest=MessageDigest.getInstance("SHA-256");checkpoint()
        }
        active();require(extent>0&&data.length()==extent&&data.filePointer==extent)
        return Result(file,snapshot(),extent)
    }
    override fun close(){data.close()}
}
