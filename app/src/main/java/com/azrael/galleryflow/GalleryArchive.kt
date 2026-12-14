package com.azrael.galleryflow

import android.content.Context
import android.net.Uri
import com.asterion.nexus.NexusCorpusProtocol
import com.asterion.nexus.NexusGalleryItem
import com.asterion.videoflow.VideoDb
import java.io.InterruptedIOException
import java.util.Locale

/**
 * A page is a set of local receipt locators, not retained thumbnail views.
 * No remote URL, account token or pending download becomes an openable item.
 * Keep the original media order, including a stable tie-break for equal indices.
 */
internal object GalleryArchive {
    private val formats=mapOf("jpg" to "image/jpeg","jpeg" to "image/jpeg","png" to "image/png",
        "gif" to "image/gif","webp" to "image/webp","avif" to "image/avif","heic" to "image/heic",
        "heif" to "image/heif","bmp" to "image/bmp")
    private val videos=setOf("mp4","m4v","webm","mov","mkv","avi","ts")
    private fun predicate(types:Set<String>)=types.joinToString(" OR ","(",")"){"lower(filename) LIKE '%.$it'"}
    private const val RECEIPTS="source=? AND gallery_id=? AND state='complete' AND content_uri IS NOT NULL"
    private const val LIMIT=72
    data class After(val index:Long,val id:String)
    data class Page(val images:List<NexusGalleryItem>,val next:After?,val unavailable:Int)
    data class Videos(val local:Map<String,String>,val unavailable:Int)

    fun key(source:SourceId,gallery:String,media:String,location:String,revision:String):String {
        // Decode-independent identity. Never reopen a different revision on rotation.
        return "gallery:"+NexusCorpusProtocol.digest(listOf(source.wireName,gallery,media,location,revision)
            .joinToString(""){it.length.toString()+":"+it})
    }
    fun imageType(name:String):String?=formats[name.substringAfterLast('.', "").lowercase(Locale.ROOT)]
    private fun checkpoint(){if(Thread.currentThread().isInterrupted)throw InterruptedIOException()}

    fun page(context:Context,source:SourceId,id:String,after:After?):Page=GalleryDb(context).use{db->
        val args=mutableListOf(source.wireName,id)
        val tail=if(after==null)"" else {
            args+=after.index.toString();args+=after.index.toString();args+=after.id
            " AND (media_index>? OR (media_index=? AND media_id>?))"
        }
        val images=mutableListOf<NexusGalleryItem>()
        var unavailable=0
        var next:After?=null
        val sql="SELECT media_index,media_id,content_uri,filename,sha256,updated_at,bytes FROM media WHERE "+
            RECEIPTS+" AND "+predicate(formats.keys)+tail+" ORDER BY media_index,media_id LIMIT "+(LIMIT+1)
        db.readableDatabase.rawQuery(sql,args.toTypedArray()).use{c->
            var seen=0
            var last:After?=null
            while(c.moveToNext()){
                checkpoint()
                if(seen++==LIMIT){next=last;break}
                val cursor=After(c.getLong(0),c.getString(1))
                last=cursor
                val raw=c.getString(2)
                val uri=Uri.parse(raw)
                val title=c.getString(3)
                val mime=imageType(title)
                if(uri.scheme!="content"||uri.authority.isNullOrBlank()||mime==null){
                    unavailable++;continue
                }
                val revision=c.getString(4)?.takeIf{it.isNotBlank()}?:"local:"+c.getLong(5)+":"+c.getLong(6)
                val key=key(source,id,cursor.id,raw,revision)
                images+=NexusGalleryItem(key,uri,mime,title,key)
            }
        }
        Page(images,next,unavailable)
    }

    /** CosplayTele can have an independently confirmed fallback in VideoFlow.
     * Only readable, completed originals belong here. Never issue another fetch. */
    fun relatedVideos(context:Context,source:SourceId,id:String):Videos {
        require(source==SourceId.COSPLAYTELE)
        val originals=linkedMapOf<String,String>()
        var unavailable=0
        val albumUrl=GalleryDb(context).use { db->
            val sql="SELECT content_uri,filename FROM media WHERE "+RECEIPTS+" AND "+
                predicate(videos)+" ORDER BY media_index,media_id"
            db.readableDatabase.rawQuery(sql,arrayOf(source.wireName,id)).use { c->
                while(c.moveToNext()){
                    checkpoint()
                    val raw=c.getString(0)
                    val uri=Uri.parse(raw)
                    val readable=uri.scheme=="content"&&try{
                        context.contentResolver.openFileDescriptor(uri,"r")?.use{it.statSize>0L}==true
                    }catch(_:Exception){false}
                    if(readable)originals[raw]=c.getString(1) else unavailable++
                }
            }
            db.galleryCanonicalUrl(source,id)
        }
        checkpoint()
        if(!albumUrl.isNullOrBlank()){
            val fallback=try{VideoDb(context).use{it.verifiedLocalVideoUriForUrl(albumUrl)}}
            catch(_:Exception){unavailable++;null}
            if(fallback!=null)originals.putIfAbsent(fallback,"Saved article video")
        }
        return Videos(originals,unavailable)
    }
}
