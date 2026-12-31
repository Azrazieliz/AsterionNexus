package com.asterion.nexus

import android.content.Context
import android.net.Uri
import com.openlocal.office.core.BookArchive
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Actual private archive reading rosters, not catalogue titles or package
 * counts. Only independently declared numbered EPUB navigation or
 * explicit numbered comic chapter directories can support alignment.
 * Ambiguous archives remain original-only, never falsely complete English. */
internal object NexusDownloadV11ArchiveChapters {
    private val chapter=Regex("(?i)(?:^|[^\\p{L}\\p{N}])(?:chapter|chapitre|ch[.]?)\\s*[-_:#.]?\\s*([0-9]+(?:[._][0-9]+)?)(?![0-9.])")
    private val volume=Regex("(?i)(?:^|[^\\p{L}\\p{N}])(?:volume|vol[.]?)\\s*[-_:#.]?\\s*([0-9]+(?:[._][0-9]+)?)(?![0-9.])")
    private val chapterEastAsian=Regex("第\\s*([0-9]+(?:[._][0-9]+)?)\\s*[章話话回節节]")
    private val volumeEastAsian=Regex("第\\s*([0-9]+(?:[._][0-9]+)?)\\s*[巻卷冊册]")
    private val pageNumber=Regex("(?i)^(?:page[-_ ]*)?([0-9]+)$")
    private fun decimal(raw:String)=raw.replace('_','.').toBigDecimalOrNull()?.stripTrailingZeros()?.toPlainString()
    private fun label(regex:Regex, alternative:Regex, text:String):String?{
        val normalized=java.text.Normalizer.normalize(text,java.text.Normalizer.Form.NFKC)
        return (regex.findAll(normalized)+alternative.findAll(normalized)).mapNotNull{decimal(it.groupValues[1])}
            .distinct().toList().singleOrNull()
    }
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Archive chapter census interrupted")}
    private data class Leaf(val path:String,val bytes:Long,val sha:String)
    private data class Unit(val key:String,val title:String,val leaves:List<Leaf>)
    private data class Roster(val units:List<Unit>,val complete:Boolean)
    data class Selection(val file:File,val proof:JSONObject)
    private fun leaf(zip:ZipFile,path:String,stop:()->Boolean):Leaf{
        require(path.isNotBlank()&&!path.startsWith('/')&&!path.contains('\\')&&path.split('/').none{it in setOf("",".","..")})
        val entry=checkNotNull(zip.getEntry(path));require(!entry.isDirectory&&entry.size>0&&entry.crc>=0)
        val digest=MessageDigest.getInstance("SHA-256");val crc=CRC32();val buffer=ByteArray(128*1024);var bytes=0L
        zip.getInputStream(entry).use{input->
            while(true){active(stop);val n=input.read(buffer);if(n<0)break;require(n>0&&n<=entry.size-bytes)
                digest.update(buffer,0,n);crc.update(buffer,0,n);bytes+=n}
        }
        require(bytes==entry.size&&crc.value==entry.crc)
        return Leaf(path,bytes,digest.digest().joinToString(""){"%02x".format(it.toInt()and 255)})
    }
    private fun census(context:Context,file:File,written:Boolean,stop:()->Boolean):Roster{
        ZipFile(file).use{zip->
            BookArchive(context,Uri.fromFile(file),written).use{reader->
                val count=if(written)reader.chapterCount()else reader.imageCount()
                require(count>0)
                val groups=linkedMapOf<String,MutableList<Leaf>>()
                val directoryByKey=mutableMapOf<String,String>()
                val titles=linkedMapOf<String,String>()
                val seen=hashSetOf<String>()
                var previous:String?=null
                var complete=true
                for(i in 0 until count){
                    active(stop)
                    val path=if(written)checkNotNull(reader.chapterMember(i))else reader.imageName(i)
                    require(seen.add(path))
                    val parent=path.substringBeforeLast('/',"")
                    val name=if(written)reader.chapterTitle(i)else parent
                    val number=label(chapter,chapterEastAsian,name)
                    val volumeNumber=label(volume,volumeEastAsian,name)
                    val key=(volumeNumber?:"single")+":"+number
                    if(number==null||written&&!reader.chapterHasDeclaredTitle(i)||written&&reader.chapterFixedLayout(i)){
                        complete=false;continue
                    }
                    if(written&&groups.containsKey(key)||previous!=key&&groups.containsKey(key)){complete=false;continue}
                    if(!written){
                        val prior=directoryByKey.putIfAbsent(key,parent)
                        val numberInChapter=pageNumber.matchEntire(path.substringAfterLast('/').substringBeforeLast('.'))?.groupValues?.get(1)?.toIntOrNull()
                        if(prior!=null&&prior!=parent||numberInChapter==null){complete=false;continue}
                        // Explicit numbered leaves in one chapter must be
                        // continuous, with either a 0-based or 1-based root.
                        val priorCount=groups[key]?.size?:0
                        val first=groups[key]?.firstOrNull()?.path?.substringAfterLast('/')?.substringBeforeLast('.')
                            ?.let{pageNumber.matchEntire(it)?.groupValues?.get(1)?.toIntOrNull()}
                        if(priorCount==0&&numberInChapter !in 0..1||priorCount>0&&
                            numberInChapter.toLong()!=(first?:-100).toLong()+priorCount){complete=false;continue}
                    }
                    titles.putIfAbsent(key,name)
                    groups.getOrPut(key){mutableListOf()}.add(leaf(zip,path,stop));previous=key
                }
                val units=groups.map{Unit(it.key,titles.getValue(it.key),it.value.toList())}
                val labeled=units.map{it.key.substringBefore(':')}
                if(labeled.any{it=="single"}&&labeled.any{it!="single"})complete=false
                return Roster(units,complete&&units.sumOf{it.leaves.size}==count)
            }
        }
    }
    private fun rows(units:List<Unit>)=JSONArray(units.map{u->JSONObject().put("slot",u.key)
        .put("members",JSONArray(u.leaves.map{JSONObject().put("path",it.path).put("bytes",it.bytes).put("sha256",it.sha)}))})
    private fun copy(zip:ZipFile,leaf:Leaf,target:ZipOutputStream,name:String,stop:()->Boolean){
        val entry=checkNotNull(zip.getEntry(leaf.path));require(entry.size==leaf.bytes&&entry.crc>=0)
        target.putNextEntry(ZipEntry(name).apply{time=0L;method=ZipEntry.STORED;size=entry.size;compressedSize=size;crc=entry.crc})
        val hash=MessageDigest.getInstance("SHA-256");val buffer=ByteArray(128*1024);var bytes=0L
        zip.getInputStream(entry).use{input->
            while(true){active(stop);val n=input.read(buffer);if(n<0)break;require(n>0&&n<=leaf.bytes-bytes)
                target.write(buffer,0,n);hash.update(buffer,0,n);bytes+=n}
        }
        require(bytes==leaf.bytes&&hash.digest().joinToString(""){"%02x".format(it.toInt()and 255)}==leaf.sha)
        target.closeEntry()
    }
    fun select(context:Context,original:File,english:File,written:Boolean,directory:File,identity:String,stop:()->Boolean,title:String):Selection{
        val a=census(context,original,written,stop);val b=census(context,english,written,stop)
        val byKey=b.units.associateBy{it.key}
        val originals=a.units.map(Unit::key).toHashSet()
        val comparable=a.complete&&b.complete&&b.units.all{it.key in originals}&&
            a.units.filter{it.key in byKey}.map{it.key}==b.units.map{it.key}
        val slots=if(comparable)a.units.map{u->u to byKey[u.key]?.takeIf{it.leaves.size==u.leaves.size}}else emptyList()
        val full=comparable&&slots.all{it.second!=null}
        val proof=JSONObject().put("schema","nexus.archive-chapter-comparison/1")
            .put("originalReaderRosterComplete",a.complete).put("englishReaderRosterComplete",b.complete)
            .put("chapterCorrespondenceEstablished",comparable).put("independentSemanticEquivalence",false)
            .put("originalObservedSlots",rows(a.units)).put("englishObservedSlots",rows(b.units))
            .put("originalChapterCount",if(a.complete)a.units.size else JSONObject.NULL)
            .put("englishChapterCount",if(b.complete)b.units.size else JSONObject.NULL)
        if(full)return Selection(english,proof.put("selection","existing-english-complete-roster"))
        // Reuse only complete, independently established resource
        // closures, including dependencies between actual reading slots.
        if(written&&comparable&&slots.any{it.second!=null}){
            fun choice(u:Unit):NexusDownloadV11EpubClosure.Chapter{
                val leaf=u.leaves.single()
                return NexusDownloadV11EpubClosure.Chapter(u.key,u.title,leaf.path,leaf.bytes,leaf.sha)
            }
            val assembled=NexusDownloadV11EpubClosure.compose(context,original,english,
                slots.map{choice(it.first) to it.second?.let(::choice)},directory,identity,stop,title)
            if(assembled!=null)return Selection(assembled.file,proof.put("selection","mixed-numbered-epub-chapters")
                .put("chapterResourceClosure",assembled.proof))
        }
        if(written||!comparable||slots.none{it.second!=null})return Selection(original,
            proof.put("selection","original-only-translation").put("reason",
                if(!comparable)"numbered-reading-roster-unresolved" else if(written)"partial-epub-resource-closure-not-proven" else "no-compatible-english-chapter"))
        require(identity.matches(Regex("[0-9a-f]{64}")))
        val target=File(directory,"archive-composition-"+identity+".zip")
        val temp=File(directory,"archive-composition-"+identity+".part")
        require(target.canonicalFile.parentFile==directory.canonicalFile&&temp.canonicalFile.parentFile==directory.canonicalFile)
        val emitted=mutableListOf<Pair<String,Leaf>>()
        try{
            ZipFile(original).use{az->ZipFile(english).use{bz->
                ZipOutputStream(temp.outputStream().buffered()).use{out->
                    val volumes=slots.map{it.first.key.substringBefore(':')}.distinct()
                    val chapterOrdinals=mutableMapOf<String,Int>()
                    for((source,donor) in slots){
                        val group=donor?:source;val zip=if(donor!=null)bz else az
                        val volume=source.key.substringBefore(':')
                        val chapter=Math.addExact(chapterOrdinals[volume]?:0,1)
                        chapterOrdinals[volume]=chapter
                        val prefix=(if(volumes.size>1)(volumes.indexOf(volume)+1).toString().padStart(6,'0')+"/"else "")+
                            chapter.toString().padStart(6,'0')+"/"
                        for((page,item) in group.leaves.withIndex()){
                            active(stop);require(NexusPhoneBudget.spendable(directory)>=item.bytes)
                            val ext=item.path.substringAfterLast('.').lowercase()
                            val path=prefix+(page+1).toString().padStart(6,'0')+"."+ext
                            copy(zip,item,out,path,stop);emitted+=path to item
                        }
                    }
                }
            }}
            ZipFile(temp).use{zip->
                require(zip.size()==emitted.size)
                for((path,expected) in emitted){val observed=leaf(zip,path,stop);require(observed.bytes==expected.bytes&&observed.sha==expected.sha)}
            }
            active(stop);if(target.exists())require(target.delete());require(temp.renameTo(target))
            val choices=JSONArray(slots.map{(source,donor)->JSONObject().put("slot",source.key)
                .put("originalPageCount",source.leaves.size).put("selected",if(donor!=null)"existing-english"else "original-translation")})
            return Selection(target,proof.put("selection","mixed-numbered-comic-chapters").put("orderedSelections",choices))
        }finally{temp.delete()}
    }
}
