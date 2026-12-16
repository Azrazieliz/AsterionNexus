package com.asterion.nexus

import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class NexusAssemblyRequestTest {
    private val a="a".repeat(64)
    private val b="b".repeat(64)
    private val order=NexusAssemblyRequest("Épisodes 1–2",listOf(a,b),respectDraft=true)
    private val pin=NexusAssemblyRequest.digest(order.bytes())
    private val mine=UUID(1,1)
    private val previous=UUID(1,2)

    @Test fun historicalOrderRemainsReadableButCannotChooseAnArbitrarySameByteCopy(){
        val restored=NexusAssemblyRequest.decode(order.bytes(),pin)
        assertEquals(order,restored)
        assertFalse(NexusAssemblyAdmission.sourceSelection(restored))
        assertTrue(runCatching{NexusAssemblyAdmission.requireSourceSelection(restored)}.isFailure)
        val chosen=restored.copy(locations=listOf(31L,42L))
        assertTrue(NexusAssemblyAdmission.sourceSelection(chosen))
        NexusAssemblyAdmission.requireSourceSelection(chosen)
        val remote=restored.copy(ids=emptyList(),cloud=listOf("one","two").map{
            NexusAssemblyRequest.Remote("content://cloud/$it",it,"video/mp4","revision:$it")
        })
        assertTrue(NexusAssemblyAdmission.sourceSelection(remote))
    }

    @Test fun orderTitleAndDraftPolicyArePartOfOneReceipt(){
        assertEquals(order,NexusAssemblyRequest.decode(order.bytes(),pin))
        for(other in listOf(order.copy(ids=listOf(b,a)),order.copy(title="Different"),order.copy(respectDraft=false))){
            assertTrue(runCatching{NexusAssemblyRequest.decode(other.bytes(),pin)}.isFailure)
        }
        assertTrue(runCatching{order.copy(ids=listOf(a,a))}.isFailure)
        assertTrue(runCatching{order.copy(ids=listOf(a))}.isFailure)
    }

    @Test fun locationOrderAndResolvedCloudBytesArePartOfTheReview(){
        val locations=listOf(31L,42L)
        val selected=order.copy(locations=locations)
        val token=NexusAssemblyRequest.digest(selected.bytes())
        assertNotEquals(pin,token)
        assertEquals(selected,NexusAssemblyRequest.decode(selected.bytes(),token))
        listOf(listOf(8L),listOf(0L,1L),listOf(3L,3L)).forEach{
            assertTrue(runCatching{order.copy(locations=it)}.isFailure)
        }
        assertTrue(runCatching{NexusAssemblyAdmission.requireReview(selected,order)}.isFailure)
        assertTrue(runCatching{NexusAssemblyAdmission.requireReview(selected,selected.copy(locations=locations.reversed()))}.isFailure)
        val cloud=order.copy(ids=emptyList(),cloud=listOf("A","B").map{
            NexusAssemblyRequest.Remote("content://cloud/$it",it,"video/mp4","revision:$it")
        })
        NexusAssemblyAdmission.requireReview(cloud,selected)
        assertTrue(runCatching{NexusAssemblyAdmission.requireReview(cloud,order)}.isFailure)
        val original=NexusAssemblyRequest.digest(cloud.bytes())
        fun binding(sources:List<String>,rows:List<Long>,encoded:Boolean=false)=
            NexusAssemblyAdmission.joinBinding(original,sources,rows,token,pin,encoded)
        val bound=binding(order.ids,locations)
        assertNotEquals(bound,binding(order.ids.reversed(),locations))
        assertNotEquals(bound,binding(order.ids,locations.reversed()))
        assertNotEquals(bound,binding(order.ids,locations,true))
    }

    @Test fun publishedMp4IsBoundToOneJobLocationRendererAndJournal(){
        val join=NexusAssemblyAdmission.joinBinding(pin,order.ids,listOf(11L,22L),a,b,false)
        fun receipt(id:UUID=mine,location:Long=42L,journal:String=b,encoded:Boolean=false)=
            NexusEpisodeOutput.binding(id,pin,join,a,location,journal,encoded)
        val saved=receipt()
        assertNotEquals(saved,receipt(previous))
        assertNotEquals(saved,receipt(location=43L))
        assertNotEquals(saved,receipt(journal=a))
        assertNotEquals(saved,receipt(encoded=true))
        assertTrue(runCatching{receipt(location=0)}.isFailure)
        assertTrue(runCatching{NexusEpisodeOutput.binding(mine,pin,null,a,42L,b,false)}.isFailure)
    }

    @Test fun noTruncatedTrailingOrReplacedBytes(){
        val bytes=order.bytes()
        val changed=bytes.clone().also{it[it.lastIndex]='f'.code.toByte()}
        assertTrue(runCatching{NexusAssemblyRequest.decode(changed,pin)}.isFailure)
        for(bad in listOf(bytes.copyOf(bytes.size-1),bytes+byteArrayOf(0))){
            assertTrue(runCatching{NexusAssemblyRequest.decode(bad,NexusAssemblyRequest.digest(bad))}.isFailure)
        }
    }

    @Test fun hundredCloudClipsCanExceedWorkDataWithoutLosingRevisionOrOrder(){
        val clips=List(100){i->
            NexusAssemblyRequest.Remote("content://test/series/"+a+"/$i","Episode $i.mp4",
                "video/mp4","account:$i:50000:1750000000000")
        }
        val cloud=NexusAssemblyRequest("Series",emptyList(),clips,true)
        val bytes=cloud.bytes()
        assertTrue(bytes.size>10240)
        val token=NexusAssemblyRequest.digest(bytes)
        assertEquals(64,token.length)
        assertEquals(cloud,NexusAssemblyRequest.decode(bytes,token))
        val revised=cloud.copy(cloud=clips.dropLast(1)+clips.last().copy(identity="account:99:50000:1760000000000"))
        assertTrue(runCatching{NexusAssemblyRequest.decode(revised.bytes(),token)}.isFailure)
        assertTrue(runCatching{cloud.copy(cloud=clips+clips.first())}.isFailure)
        assertTrue(runCatching{cloud.copy(ids=listOf(a),cloud=clips.take(2))}.isFailure)
    }

    @Test fun keepIsNotAReceiptAndCannotBorrowAnotherRun(){
        fun observed(id:UUID,digest:String?,finished:Boolean)=
            NexusAssemblyAdmission.Seen(id,digest,finished)
        fun accept(vararg rows:NexusAssemblyAdmission.Seen)=
            NexusAssemblyAdmission.accepted(mine,pin,rows.toList())
        assertEquals(mine,accept(observed(mine,pin,true)))
        assertEquals(previous,accept(observed(previous,pin,false)))
        assertTrue(runCatching{accept(observed(previous,pin,true))}.isFailure)
        assertTrue(runCatching{accept(observed(previous,a,false))}.isFailure)
        assertTrue(runCatching{accept(observed(previous,null,false))}.isFailure)
        assertTrue(runCatching{accept(observed(mine,a,false),observed(previous,pin,false))}.isFailure)
        assertTrue(runCatching{accept()}.isFailure)
    }

    @Test fun notificationNeverFollowsAReplacementEvenWithSameOrder(){
        val seen=NexusAssemblyAdmission.Seen(mine,pin,false)
        assertTrue(NexusAssemblyAdmission.matchesNotice(mine,pin,seen))
        assertTrue(NexusAssemblyAdmission.matchesNotice(mine,pin,seen.copy(finished=true)))
        assertFalse(NexusAssemblyAdmission.matchesNotice(mine,pin,seen.copy(id=previous)))
        assertFalse(NexusAssemblyAdmission.matchesNotice(mine,pin,seen.copy(pin=b)))
        assertFalse(NexusAssemblyAdmission.matchesNotice(mine,pin,null))
    }

    @Test fun onlySuccessfulMatchingOutputCanOpen(){
        assertEquals(a,NexusAssemblyAdmission.output(true,pin,pin,a))
        assertEquals(a,NexusAssemblyAdmission.output(true,null,null,a)) // pre-upgrade job
        assertNull(NexusAssemblyAdmission.output(false,pin,pin,a))
        assertNull(NexusAssemblyAdmission.output(true,pin,b,a))
        assertNull(NexusAssemblyAdmission.output(true,pin,null,a))
        assertNull(NexusAssemblyAdmission.output(true,pin,pin,"partial"))
    }

    @Test fun earlierManualOrAutomaticReviewIsExposedBeforeAnotherEditorStarts(){
        assertEquals(listOf(true),NexusTimelineDrafts.choices(true,emptyList()))
        assertEquals(listOf(false,true),NexusTimelineDrafts.choices(true,listOf(false)))
        assertEquals(listOf(true,false),NexusTimelineDrafts.choices(false,listOf(true)))
        assertEquals(listOf(false,true),NexusTimelineDrafts.choices(false,listOf(true,false)))
        assertEquals(listOf(true),NexusTimelineDrafts.choices(true,listOf(true)))
    }

    @Test fun automaticJobsHonorEitherSavedTimelineEvenAfterLegacyDecode(){
        assertTrue(NexusAssemblyRequest("Series",listOf(a,b)).respectDraft)
        val old=order.copy(respectDraft=false).bytes()
        val decoded=NexusAssemblyRequest.decode(old,NexusAssemblyRequest.digest(old))
        assertFalse(decoded.respectDraft)
        val manual=NexusOriginalStore.sourceKey("$a:$b:false")
        val automatic=NexusOriginalStore.sourceKey("$a:$b:true")
        assertEquals(listOf(false),NexusTimelineDrafts.modes(decoded.ids){it==manual})
        assertEquals(listOf(true,false),NexusTimelineDrafts.modes(decoded.ids){it==automatic||it==manual})
        assertTrue(NexusTimelineDrafts.modes(decoded.ids.reversed()){it==automatic||it==manual}.isEmpty())
    }
}
