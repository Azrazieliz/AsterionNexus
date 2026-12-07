package com.asterion.nexus
import org.junit.Assert.*
import org.junit.Test
class NexusFolderVisitsTest{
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
    @Test fun historyIsBoundedAndInvalidPathsNotRecorded(){
        var rows=emptyList<NexusFolderVisit>()
        repeat(70){rows=NexusFolderVisits.increment(rows,NexusFolderTarget("scope","/Folder "+it),it.toLong())}
        assertEquals(48,rows.size)
        assertEquals(rows,NexusFolderVisits.increment(rows,NexusFolderTarget("scope","/../file"),100))
        assertEquals(rows,NexusFolderVisits.increment(rows,NexusFolderTarget("scope","/"),100))
    }
}
