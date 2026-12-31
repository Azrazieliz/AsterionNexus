package com.asterion.nexus

import com.asterion.nexus.NexusDownloadV11Contract.Member
import com.asterion.nexus.NexusDownloadV11Contract.Work
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusTorrentBookReceivingTest {
    private fun book(id:String,name:String)=Member(id,"torrent://test/$id",name,"application/epub+zip",
        42,null,"torrent","{}",name,"Books")
    private fun work(members:List<Member>)=Work("test","test","Torrents","mixed torrent","descriptor","edition",
        members,true)
    @Test fun selectedCompleteVolumesUseWholeTitleAndPreserveExactMemberIds(){
        val a=book("a","Sample Vol 1.epub")
        val b=book("b","Sample Vol 2.epub")
        val audio=Member("c","torrent://test/c","original.wav","audio/wav",24,null,"torrent","{}","original.wav","Audio")
        val original=work(listOf(b,a,audio))
        val edition=NexusDownloadV11Torrents.bookEdition(original,listOf(b,a))
        assertEquals("Sample",edition.title)
        assertEquals("Books",edition.module)
        assertEquals(listOf("a","b"),edition.members.map{it.id})
        assertEquals(listOf(1,2),edition.members.map{JSONObject(it.metadata).getInt("volumeOrdinal")})
        assertFalse(JSONObject(edition.metadata).getBoolean("torrentExternalPublishedInventoryVerified"))
        assertEquals("Torrents",original.module)
    }
    @Test fun refusesLooseChapterAndMissingVolumes(){
        val chapter=book("a","Sample Chapter 3.epub")
        assertThrows(IllegalArgumentException::class.java){NexusDownloadV11Torrents.bookEdition(work(listOf(chapter)),listOf(chapter))}
        val volumes=listOf(book("a","Sample Vol 1.epub"),book("b","Sample Vol 3.epub"))
        assertThrows(IllegalArgumentException::class.java){NexusDownloadV11Torrents.bookEdition(work(volumes),volumes)}
    }
}
