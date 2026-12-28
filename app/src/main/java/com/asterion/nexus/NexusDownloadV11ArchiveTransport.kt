package com.asterion.nexus

import com.azrael.galleryflow.GalleryRangePolicy
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.zip.CRC32

/** Pure archive member extraction. Never invokes the old gallery queue,
 * saves a local Library item, or opens a publication connection. */
internal object NexusDownloadV11ArchiveTransport {
    data class Member(val originalPath:String,val file:File,val bytes:Long,val sha256:String)
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Archive expansion paused")}
    private fun safePath(path:String):Boolean{
        val value=path.replace('\\','/')
        return !value.startsWith('/')&&value.split('/').all{it.isNotBlank()&&it !in setOf(".","..")&&!it.contains(':')&&!it.any(Char::isISOControl)}
    }
    private fun stage(input:InputStream,name:String,bytes:Long,crc:Long?,directory:File,stop:()->Boolean):Member{
        require(bytes>0)
        GalleryRangePolicy.requireSpace(directory.usableSpace,bytes)
        val target=File.createTempFile("unpack-",".part",directory)
        try{
            val hash=MessageDigest.getInstance("SHA-256");val checksum=CRC32()
            var count=0L
            input.use{from->FileOutputStream(target).use{out->
                val buffer=ByteArray(256*1024)
                while(true){active(stop);val n=from.read(buffer);if(n<0)break;if(n==0)continue
                    count=Math.addExact(count,n.toLong());require(count<=bytes){"Archive member exceeds its exact declared extent"}
                    out.write(buffer,0,n);hash.update(buffer,0,n);checksum.update(buffer,0,n)}
                require(count==bytes&&(crc==null||checksum.value==crc)){"Archive member CRC or extent differs"}
                out.fd.sync()
            }}
            val sha=hash.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
            require(NexusZipExtraction.matches(target,bytes,sha)){"Archive member readback differs"}
            return Member(name,target,bytes,sha)
        }catch(e:Throwable){target.delete();throw e}
    }
    /** A password-protected ZIP can have an intact central directory
     * rejected by java.util.zip before the password-aware extractor runs.
     * Permit its structurally verified selected transport only when the
     * explicit publisher/owner password is available. Extraction still
     * verifies every admitted member and actual plaintext. */
    fun validateEncryptedZipTransport(source:File,password:String?,stop:()->Boolean):Boolean{
        if(password.isNullOrBlank())return false
        active(stop)
        val marker=source.inputStream().use{it.readNBytes(4)}
        if(marker.size<4||marker[0]!=0x50.toByte()||marker[1]!=0x4b.toByte())return false
        val zip=net.lingala.zip4j.ZipFile(source,password.toCharArray())
        if(!zip.isEncrypted)return false
        require(zip.isValidZipFile&&!zip.isSplitArchive){"Split or invalid selected encrypted ZIP"}
        val names=hashSetOf<String>()
        val headers=zip.fileHeaders
        require(headers.any{!it.isDirectory}){"Selected ZIP has no original members"}
        for(header in headers){
            active(stop)
            if(header.isDirectory)continue
            val name=header.fileName
            require(safePath(name)&&names.add(java.text.Normalizer.normalize(name.replace('\\','/'),java.text.Normalizer.Form.NFC)))
            require(header.uncompressedSize>=0&&header.compressedSize>=0&&header.compressedSize<=source.length())
        }
        return true
    }

    fun extract(source:File,directory:File,password:String?,stop:()->Boolean,include:(String)->Boolean,consume:(Member)->Unit){
        require(source.isFile&&directory.isDirectory&&directory.canonicalFile==directory.absoluteFile)
        active(stop)
        val marker=source.inputStream().use{it.readNBytes(8)}
        val encryptedZip=if(marker.size>=4&&marker[0]==0x50.toByte()&&marker[1]==0x4b.toByte()){
            net.lingala.zip4j.ZipFile(source).let{zip->zip.isEncrypted}
        }else false
        // Explicit supplied passwords are allowed, never guessed or
        // recovered. AE-protected ZIP uses zip4j's end-of-stream integrity
        // check in addition to the actual member extent and local SHA.
        if(encryptedZip){
            require(!password.isNullOrBlank()){"The selected ZIP requires its supplied publisher/owner password"}
            val zip=net.lingala.zip4j.ZipFile(source,password.toCharArray())
            require(zip.isValidZipFile&&!zip.isSplitArchive){"Split or invalid ZIP is not a complete archive"}
            val names=hashSetOf<String>()
            for(header in zip.fileHeaders){
                active(stop);if(header.isDirectory)continue
                val name=header.fileName
                require(safePath(name)&&names.add(java.text.Normalizer.normalize(name.replace('\\','/'),java.text.Normalizer.Form.NFC))){"Unsafe or ambiguous archive member"}
                if(!include(name))continue
                val crc=header.crc.takeIf{it!=0L||!header.isEncrypted}
                val member=stage(zip.getInputStream(header),name,header.uncompressedSize,crc,directory,stop)
                try{consume(member)}finally{member.file.delete()}
            }
            return
        }
        var native:NexusArchiveSession?=null
        try{
            native=NexusArchiveSession.open(source,stop)
        }catch(e:Exception){
            active(stop)
            // Preserve the established password-aware RAR4 decoder only
            // when the actual archive marker and explicit password agree.
            // No fallback around native path/CRC or unsupported RAR5 gates.
            if(password.isNullOrBlank()||marker.size<7||!marker.copyOf(7).contentEquals(byteArrayOf(0x52,0x61,0x72,0x21,0x1a,0x07,0x00)))throw e
            com.github.junrar.Archive(source,password).use{rar->
                require(rar.isPasswordProtected&&!rar.mainHeader.isMultiVolume&&!rar.mainHeader.isSolid){"Not an intact password-protected RAR4"}
                val names=hashSetOf<String>()
                while(true){
                    active(stop)
                    val header=rar.nextFileHeader()?:break
                    if(header.isDirectory)continue
                    require(!header.isSplitBefore&&!header.isSplitAfter&&!header.isSolid&&header.redirection==null)
                    val name=header.fileName
                    require(safePath(name)&&names.add(java.text.Normalizer.normalize(name.replace('\\','/'),java.text.Normalizer.Form.NFC))){"Unsafe or ambiguous RAR member"}
                    if(!include(name))continue
                    val member=stage(rar.getInputStream(header),name,header.fullUnpackSize,Integer.toUnsignedLong(header.fileCRC),directory,stop)
                    try{consume(member)}finally{member.file.delete()}
                }
            }
            return
        }
        checkNotNull(native).use{session->
            for(entry in session.plan.files){
                active(stop)
                if(!include(entry.originalPath))continue
                GalleryRangePolicy.requireSpace(directory.usableSpace,entry.length)
                val proof=session.stageOne(entry,directory,stop)
                val member=Member(entry.originalPath,proof.file,entry.length,proof.sha256)
                try{consume(member)}finally{member.file.delete()}
            }
        }
    }
}
