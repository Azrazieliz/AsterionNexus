package com.azrael.galleryflow

import com.azrael.pixivdumpsync.*
import org.junit.Assert.*
import org.junit.Test

class CreatorAttachmentTest {
    private val creator=ArchiveCreator(CreatorArchiveHost.KEMONO,"patreon","neutral","Owned")
    private val post=ArchivePost(creator,"post-3","Neutral","",emptyList())
    private val grant=CreatorTransferGrant.origin(Long.MAX_VALUE)
    private val account="ace34021-e909-4d21-98dd-164722d2e3a3"
    private fun attachment(name:String,path:String=name)=ArchiveFile(name,creator.host.fileOrigin+"/data/aa/"+path)

    @Test fun typedSelectionRoundTripsWithoutBecomingAWebsiteOrDisclosingTheName(){
        val file=attachment("private.blend")
        val source=requireNotNull(CreatorAttachment.from(post,file,grant))
        val value=source.encode(file.url,account)
        val request=requireNotNull(SelectedPageTransfer.parse(value))
        val entry=requireNotNull(request.creator)
        assertEquals(account,request.account)
        assertEquals(creator.url,entry.creator.url)
        assertEquals(post.id,entry.post)
        assertEquals(grant,entry.grant)
        assertEquals(MediaKind.FILE,entry.kind)
        assertEquals("ASSETS",entry.area)
        assertEquals(AdaptiveFileFormat.BLEND,entry.format)
        assertFalse(request.label().contains("private"))
        assertFalse(request.label().contains("neutral"))
        assertEquals(value,request.encoded())
        assertThrows(IllegalArgumentException::class.java){
            SelectedPageTransfer.parse(value.replace(grant,"archive:01"))
        }
        assertThrows(IllegalArgumentException::class.java){
            SelectedPageTransfer.parse(value.replace("ASSETS","ARTWORK"))
        }
    }

    @Test fun failClosedOnPreviewSubstitutionOrUnknownMemberType(){
        assertNull(CreatorAttachment.from(post,attachment("source.glb","preview.jpg"),grant))
        assertNull(CreatorAttachment.from(post,attachment("unknown.raw"),grant))
        assertNull(CreatorAttachment.from(post,ArchiveFile("other.jpg","https://example.org/data/a.jpg"),grant))
        assertEquals(MediaKind.IMAGE,CreatorAttachment.from(post,attachment("one.jpeg","one.jpg"),grant)?.kind)
        assertEquals("AUDIO",CreatorAttachment.from(post,attachment("track.flac"),grant)?.area)
        assertEquals("COMICS",CreatorAttachment.from(post,attachment("one.cbz"),grant)?.area)
        assertEquals(MediaKind.ARCHIVE,CreatorAttachment.from(post,attachment("resources.7z"),grant)?.kind)
    }
}
