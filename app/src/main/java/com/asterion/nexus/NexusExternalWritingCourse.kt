package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

/** Read only the four explicitly retained local role streams. The first
 * bulk pass freezes their exact length, raw SHA and aligned record count;
 * the second pass verifies that same full source, including untouched CRLF
 * and final newline. Only one complete field/record and one admitted page
 * need be resident, never the complete imported course. */
internal object NexusExternalWritingCourse {
    private val p=NexusCorpusProtocol
    private val widths=listOf(2,3,3,3)
    data class Role(val reference:String,val hash:String,val bytes:Long,val records:Int,val widest:Int)
    data class Audit(val roles:List<Role>){
        val roots get()=roles.map{it.hash}
        val lengths get()=roles.map{it.bytes}
        val references get()=roles.map{it.reference}
        val records get()=roles.first().records
        val extent get()=NexusWritingIntake.extentForByteCount(roles.maxOf{it.widest})
        fun fits():Boolean {
            val rt=Runtime.getRuntime()
            val heap=rt.maxMemory()-(rt.totalMemory()-rt.freeMemory())
            return lengths.all{it<=NexusWritingIntake.sourceAllowance().toLong()}&&
                NexusWritingIntake.courseFits(records,extent,heap,NexusJournalWire.request.toLong())
        }
    }

    private fun check(c:Context,uri:Uri){
        require(NexusCreatorWriting.local(c,uri)&&NexusRetainedRead.has(c,uri)){
            "Restore the exact authorized local Writing original."
        }
    }
    private fun descriptor(c:Context,uri:Uri,signal:CancellationSignal):ParcelFileDescriptor{
        check(c,uri);signal.throwIfCanceled()
        return checkNotNull(c.contentResolver.openFileDescriptor(uri,"r",signal))
    }
    fun audit(c:Context,refs:List<Uri>,signal:CancellationSignal):Audit{
        require(refs.size==4&&refs.distinct().size==4)
        val roles=refs.mapIndexed{i,uri->
            val fd=descriptor(c,uri,signal)
            val expected=fd.statSize
            val digest=MessageDigest.getInstance("SHA-256")
            var count=0L;var lines=0L;var field=0L;var widest=0L;var last=-1
            ParcelFileDescriptor.AutoCloseInputStream(fd).use{input->
                signal.setOnCancelListener{runCatching{input.close()}}
                try{
                    val buffer=ByteArray(65536)
                    while(true){
                        signal.throwIfCanceled()
                        val read=input.read(buffer)
                        if(read<0)break
                        require(read>0)
                        digest.update(buffer,0,read);count=Math.addExact(count,read.toLong())
                        for(n in 0 until read){
                            last=buffer[n].toInt() and 255
                            if(last==10){lines=Math.addExact(lines,1L);widest=maxOf(widest,field);field=0}
                            else field=Math.addExact(field,1L)
                        }
                    }
                }finally{signal.setOnCancelListener(null)}
            }
            signal.throwIfCanceled();check(c,uri)
            require(count>0&&(expected<0||count==expected)){"An imported Writing original is empty or incomplete."}
            if(last!=10){lines=Math.addExact(lines,1L);widest=maxOf(widest,field)}
            require(lines%widths[i]==0L&&lines/widths[i] in 1L..Int.MAX_VALUE.toLong()&&widest in 1L..Int.MAX_VALUE.toLong()-130L){
                "The imported Writing role does not contain complete aligned records."
            }
            Role(p.digest(uri.toString()),p.hex(digest.digest()),count,(lines/widths[i]).toInt(),widest.toInt())
        }
        require(roles.map{it.records}.distinct().size==1&&roles.map{it.hash}.distinct().size==4){
            "Choose four distinct originals with the same aligned record count."
        }
        return Audit(roles)
    }
    class Field(val bytes:ByteArray,val text:String)
    class Cursor internal constructor(private val input:BufferedInputStream,private val expected:Role,
                                     private val signal:CancellationSignal){
        private val complete=MessageDigest.getInstance("SHA-256")
        var offset=0L;private set
        private fun add(bytes:ByteArray,length:Int){
            complete.update(bytes,0,length);offset=Math.addExact(offset,length.toLong())
            require(offset<=expected.bytes){"The imported original changed after inspection."}
        }
        fun line():Field?{
            signal.throwIfCanceled()
            val output=ByteArrayOutputStream()
            val allowance=NexusWritingIntake.sourceAllowance()
            var ended=false
            while(true){
                val value=input.read()
                if(value<0)break
                require(output.size()<allowance){"One complete Writing field exceeds the present processing workspace."}
                output.write(value)
                if(value==10){ended=true;break}
                if(output.size()%65536==0)signal.throwIfCanceled()
            }
            if(output.size()==0)return null
            val raw=output.toByteArray()
            add(raw,raw.size)
            var length=raw.size
            if(ended){length--;if(length>0&&raw[length-1]==13.toByte())length--}
            val literal=raw.copyOf(length)
            val text=literal.toString(Charsets.UTF_8)
            require(p.utf8(text).contentEquals(literal)){"An imported field is not exact UTF-8."}
            return Field(raw,text)
        }
        /** The previously signed page already verified the role records.
         * Reauthenticate its exact raw range with bounded chunks rather
         * than allocating or parsing that earlier page's text again. */
        fun prior(end:Long,hash:String){
            require(end>offset&&end<=expected.bytes)
            val digest=MessageDigest.getInstance("SHA-256")
            val buffer=ByteArray(65536)
            while(offset<end){
                signal.throwIfCanceled()
                val n=input.read(buffer,0,minOf(buffer.size.toLong(),end-offset).toInt())
                require(n>0){"An imported original ended inside a retained page."}
                digest.update(buffer,0,n);add(buffer,n)
            }
            require(p.hex(digest.digest())==hash){"A previously retained Writing source range changed."}
        }
        fun finish(){
            signal.throwIfCanceled()
            require(offset==expected.bytes&&input.read()==-1&&p.hex(complete.digest())==expected.hash){
                "The complete imported original changed during paged preparation."
            }
        }
    }
    class Record(val roles:List<List<Field>>,val starts:List<Long>,val ends:List<Long>){
        val lengths get()=roles.map{fields->fields.sumOf{it.bytes.size.toLong()}}
        val widest get()=roles.flatten().maxOf{p.utf8(it.text).size}
    }
    fun record(cursors:List<Cursor>):Record{
        val start=cursors.map{it.offset}
        val result=cursors.mapIndexed{i,cursor->List(widths[i]){
            checkNotNull(cursor.line()){"An imported Writing original ended before a complete record."}
        }}
        NexusWritingIntake.validateAligned(result.map{role->role.map{it.text}})
        return Record(result,start,cursors.map{it.offset})
    }
    fun <T> reopen(c:Context,refs:List<Uri>,audit:Audit,signal:CancellationSignal,work:(List<Cursor>)->T):T{
        require(refs.map{p.digest(it.toString())}==audit.references)
        val opened=ArrayList<BufferedInputStream>(4)
        try{
            for((i,uri) in refs.withIndex()){
                val fd=descriptor(c,uri,signal)
                val size=fd.statSize
                if(size>=0&&size!=audit.lengths[i]){fd.close();error("An imported original changed after inspection.")}
                opened+=BufferedInputStream(ParcelFileDescriptor.AutoCloseInputStream(fd),65536)
            }
            signal.setOnCancelListener{opened.forEach{runCatching{it.close()}}}
            val cursors=opened.mapIndexed{i,input->Cursor(input,audit.roles[i],signal)}
            val result=work(cursors)
            cursors.forEach{it.finish()}
            refs.forEach{check(c,it)}
            signal.throwIfCanceled()
            return result
        }finally{
            signal.setOnCancelListener(null)
            opened.forEach{runCatching{it.close()}}
        }
    }
}
