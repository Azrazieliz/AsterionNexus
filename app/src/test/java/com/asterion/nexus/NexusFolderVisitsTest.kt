package com.asterion.nexus
import org.junit.Assert.*
import org.junit.Test
class NexusFolderVisitsTest{
    @Test fun pinsSurviveHistoryEvictionWithoutInventingVisitsOrChangingAccount(){
        val saved=NexusFolderTarget("one","/Art/Series")
        val alias=saved.copy(scope="two")
        val recent=NexusFolderTarget("one","/Video")
        val pins=listOf(saved to 3L,alias to 8L,recent to 4L,saved to 1L,saved.copy(path="/../folder") to 5L)
        var rows=listOf(NexusFolderVisit(saved,12,10L))
        repeat(50){rows=NexusFolderVisits.increment(rows,NexusFolderTarget("one","/Book "+it),100L+it)}
        rows=NexusFolderVisits.increment(rows,recent,200L)
        val shelf=NexusFolderVisits.shelf(rows,pins,setOf("one"))
        assertEquals(listOf(recent,saved),shelf.filter{it.pinned}.map{it.target})
        assertEquals(6,shelf.count{!it.pinned})
        assertEquals(0,shelf.single{it.target==saved}.visits)
        assertEquals(1,shelf.single{it.target==recent}.visits)
        assertEquals(listOf(alias),NexusFolderVisits.shelf(rows,pins,setOf("two")).map{it.target})
        assertTrue(NexusFolderVisits.shelf(rows,pins,emptySet()).isEmpty())
    }
    @Test fun frequencyAndScopeAreRealAndIndependent(){
        val a=NexusFolderTarget("account-a","/Artwork/Series A")
        val b=NexusFolderTarget("account-a","/Books")
        val other=NexusFolderTarget("account-b",a.path)
        var rows=emptyList<NexusFolderVisit>()
        rows=NexusFolderVisits.increment(rows,a,1)
        rows=NexusFolderVisits.increment(rows,a,2)
        rows=NexusFolderVisits.increment(rows,b,3)
        rows=NexusFolderVisits.increment(rows,other,4)
        assertEquals(listOf(a,b),NexusFolderVisits.ranked(rows,setOf("account-a")).map{it.target})
        assertEquals(listOf(other),NexusFolderVisits.ranked(rows,setOf("account-b")).map{it.target})
        assertEquals(2,rows.single{it.target==a}.visits)
    }
    @Test fun equalLeafsKeepTheirActualParentAndAccount(){
        val a=NexusFolderTarget("one","/Alpha/Art/Series")
        val b=NexusFolderTarget("one","/Beta/Art/Series")
        val c=NexusFolderTarget("two",a.path)
        val visits=listOf(a,b,c,a).map{NexusFolderVisit(it,1,1L)}
        val labels=mapOf("one" to "Work","two" to "Personal")
        assertEquals(3,NexusFolderVisits.ranked(visits,labels.keys).size)
        assertEquals("Work · Alpha",NexusFolderVisits.hint(a,visits,labels))
        assertEquals("Work · Beta",NexusFolderVisits.hint(b,visits,labels))
        assertEquals("Personal · Art",NexusFolderVisits.hint(c,visits,labels))
        assertEquals("",NexusFolderVisits.hint(NexusFolderTarget("one","/Books/Books"),visits,labels))
    }
    @Test fun uniqueLeavesAvoidPathNoiseAndCrossedBranchesStayDistinct(){
        val paths=listOf("/Alpha/Art/Series","/Alpha/Work/Series","/Beta/Art/Series","/Beta/Work/Series","/Alpha/Artworks")
        val visits=paths.map{NexusFolderVisit(NexusFolderTarget("one",it),1,1L)}
        val hints=visits.map{NexusFolderVisits.hint(it.target,visits,mapOf("one" to "Work"))}
        assertEquals(listOf("Alpha / Art","Alpha / Work","Beta / Art","Beta / Work",""),hints)
        assertEquals(paths,visits.map{it.target.path})
    }
    @Test fun historyIsBoundedAndInvalidPathsNotRecorded(){
        var rows=emptyList<NexusFolderVisit>()
        repeat(70){rows=NexusFolderVisits.increment(rows,NexusFolderTarget("scope","/Folder "+it),it.toLong())}
        assertEquals(48,rows.size)
        assertEquals(rows,NexusFolderVisits.increment(rows,NexusFolderTarget("scope","/../file"),100))
        assertEquals(rows,NexusFolderVisits.increment(rows,NexusFolderTarget("scope","/"),100))
    }
}
