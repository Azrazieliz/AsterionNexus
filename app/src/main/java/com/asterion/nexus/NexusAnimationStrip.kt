package com.asterion.nexus

import java.io.File
import java.security.MessageDigest

/** Volatile index over just the selected shot in a fully verified APNG.
 * Pages cover consecutive whole frames, never arbitrary byte prefixes.
 * Decode costs grow with the cut only when its index exhausts the grant. */
internal class NexusAnimationStrip private constructor(
    val clock:NexusAnimationFrames,private val file:File,private val expected:ByteArray,
    val first:Int,val frames:Int,private val span:Int,private val pages:List<Page>,
    private val extent:Long,private val stamp:Long
){
    private class Page(val at:Long,val end:Long,val digest:ByteArray)
    class Sample(val index:Int,val rgba:ByteArray,val png:ByteArray?)

    fun frame(index:Int,includePng:Boolean=false,check:()->Unit):Sample{
        require(index in 0 until frames)
        val number=index/span
        val page=pages[number]
        val start=number*span
        val size=minOf(span,frames-start)
        val digest=MessageDigest.getInstance("SHA-256")
        var image:ByteArray?=null
        var png:ByteArray?=null
        fun current(){
            check()
            require(file.canonicalFile==file&&file.isFile&&file.length()==extent&&file.lastModified()==stamp){
                "The saved picture changed. Reopen this cut."
            }
        }
        current()
        clock.open(file,expected).use{reader->
            reader.position(first+start,page.at,check)
            repeat(size){j->
                check()
                val selected=start+j==index
                val row=if(selected&&includePng)reader.next{png=it} else reader.next()
                if(selected)image=row
                digest.update(row)
            }
            require(reader.offset==page.end&&MessageDigest.isEqual(digest.digest(),page.digest)){
                "The selected frames no longer match the verified cut."
            }
        }
        current()
        return Sample(index,checkNotNull(image),png)
    }

    companion object{
        fun index(clock:NexusAnimationFrames,file:File,expected:ByteArray,first:Int,frames:Int,
                  budget:Long=Runtime.getRuntime().maxMemory()/4096,check:()->Unit):NexusAnimationStrip{
            require(first>=0&&frames>0&&first<=clock.count-frames&&expected.size==32&&budget>=128L)
            val extent=file.length()
            val stamp=file.lastModified()
            require(file.canonicalFile==file&&file.isFile)
            val maximum=minOf(frames.toLong(),budget/128L)
            val span=((frames+maximum-1)/maximum).toInt()
            val pages=ArrayList<Page>((frames-1)/span+1)
            val proof=expected.copyOf()
            val digest=MessageDigest.getInstance("SHA-256")
            var start=0L
            clock.open(file,proof).use{reader->
                repeat(clock.count){n->
                    check()
                    val local=n-first
                    if(local in 0 until frames&&local%span==0)start=reader.offset
                    val bytes=reader.next()
                    if(local in 0 until frames){
                        digest.update(bytes)
                        if(local==frames-1||(local+1)%span==0)pages.add(Page(start,reader.offset,digest.digest()))
                    }
                }
                reader.finish()
                require(reader.offset==extent)
            }
            check()
            require(file.length()==extent&&file.lastModified()==stamp&&pages.size==(frames-1)/span+1)
            return NexusAnimationStrip(clock,file,proof,first,frames,span,pages,extent,stamp)
        }
    }
}
