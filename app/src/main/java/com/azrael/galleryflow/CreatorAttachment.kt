package com.azrael.galleryflow

import com.azrael.pixivdumpsync.AdaptiveProviderRouting
import com.azrael.pixivdumpsync.ArchiveContent
import com.azrael.pixivdumpsync.ArchiveCreator
import com.azrael.pixivdumpsync.ArchiveFile
import com.azrael.pixivdumpsync.ArchivePost
import com.azrael.pixivdumpsync.ArchiveSection
import com.azrael.pixivdumpsync.CreatorArchives
import com.azrael.pixivdumpsync.CreatorTransferGrant
import java.net.URI
import java.util.Locale

/** A scoped attachment is not permission to inspect a creator page, infer
 * neighbouring files, or extract unrelated media from a package. Keep the
 * exact post and filename inside the existing encrypted request only. */
internal class CreatorAttachment private constructor(
    val creator:ArchiveCreator,val post:String,val grant:String,val name:String,
    val kind:MediaKind,val format:AdaptiveFileFormat?,val area:String
){
    fun encode(address:String,account:String)=PREFIX+
        listOf(account,creator.url,post,grant,name,area,address).joinToString("\n")

    fun candidate(address:String):AdaptiveCandidate{
        require(CreatorArchives.fileUrl(creator.host,address)==address)
        return AdaptiveCandidate(address,address,kind,fileFormat=format)
    }
    fun validate(address:String){
        require(CreatorArchives.parseCreatorUrl(creator.url)?.url==creator.url&&
            CreatorTransferGrant.id(grant)!=null&&ID.matches(post)&&
            CreatorArchives.fileUrl(creator.host,address)==address&&
            address.toByteArray().size<=3800&&name.length in 1..180&&name.none{
                it=='/'||it=='\\'||it.isISOControl()
            })
        require(shape(name,address,area)==(kind to format))
        require(AdaptiveProviderRouting.accepts(area,kind,format?.area))
    }

    companion object{
        private const val PREFIX="nexus-creator-original:1\n"
        private val ID=Regex("[A-Za-z0-9_-]{1,150}")
        private val images=setOf("jpg","jpeg","png","webp","gif","avif","heic","heif","bmp")
        private val packages=setOf("zip","rar","7z")
        private fun extension(name:String)=name.substringAfterLast('.',"").lowercase(Locale.ROOT)
        private fun shape(name:String,url:String,area:String):Pair<MediaKind,AdaptiveFileFormat?>?{
            val suffix=extension(name)
            val path=extension(URI(url).path.substringAfterLast('/'))
            // An image URL standing in for a package (or a different
            // declared format) is not an acceptable preview substitution.
            if(suffix.isNotBlank()&&path.isNotBlank()&&path!=suffix&&
                !(suffix in setOf("jpg","jpeg")&&path in setOf("jpg","jpeg"))&&
                !(suffix in setOf("cbz","epub","apk")&&path=="zip"))return null
            val ext=suffix.ifBlank{path}
            val format=if(ext=="zip"&&area=="COMICS")AdaptiveFileFormat.CBZ
                else AdaptiveFileFormat.fromName("original."+ext)
            return when{
                format!=null&&area==format.area->MediaKind.FILE to format
                ext in images&&area in setOf("COSPLAY","ARTWORK")->MediaKind.IMAGE to null
                ext in packages&&area in setOf("COSPLAY","ARTWORK","ASSETS","GAMES")->MediaKind.ARCHIVE to null
                else->null
            }
        }

        /** Unknown formats remain explicit-only, never generic images. */
        fun from(post:ArchivePost,file:ArchiveFile,grant:String):CreatorAttachment?{
            val display=file.title.substringAfterLast('/').substringAfterLast('\\').trim()
            if(CreatorArchives.fileUrl(post.creator.host,file.url)!=file.url)return null
            val section=ArchiveContent.category(file,post)
            val ext=extension(display).ifBlank{extension(URI(file.url).path.substringAfterLast('/'))}
            val area=when{
                ext in images->if(section==ArchiveSection.COSPLAY)"COSPLAY" else "ARTWORK"
                section==ArchiveSection.BOOKS&&ext=="zip"->"COMICS"
                else->AdaptiveFileFormat.fromName("original."+ext)?.area?:section.name
            }
            val shape=shape(display,file.url,area)?:return null
            return CreatorAttachment(post.creator,post.id,grant,display,shape.first,shape.second,area)
                .also{it.validate(file.url)}
        }
        fun parse(value:String):SelectedPageTransfer.Request?{
            if(!value.startsWith(PREFIX))return null
            val parts=value.removePrefix(PREFIX).split('\n',limit=7)
            require(parts.size==7)
            val creator=requireNotNull(CreatorArchives.parseCreatorUrl(parts[1]))
            val shape=requireNotNull(shape(parts[4],parts[6],parts[5]))
            val source=CreatorAttachment(creator,parts[2],parts[3],parts[4],shape.first,shape.second,parts[5])
            return SelectedPageTransfer.Request(parts[6],parts[5],parts[0],source).also{
                it.validate()
                require(it.encoded()==value)
            }
        }
    }
}
