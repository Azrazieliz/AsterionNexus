package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.security.MessageDigest

/** Actual independent original GLBs, not analytic fixtures or claimed
 * trained output. Every measured triangle is traversed by production code. */
class NexusNeutralGeometryDatasetTest {
    private fun assets():File=listOf(File("src/main/assets"),File("app/src/main/assets"))
        .first{it.isDirectory}.resolve(NexusNeutralGeometryDataset.ROOT)
    @Test fun exactPublicOriginalsHaveCompleteStructuralReadbackAndIndependentFamilies(){
        val root=assets();val manifest=root.resolve("manifest.json").readBytes()
        val sources=NexusNeutralGeometryDataset.parse(manifest)
        assertTrue(sources.map{it.familyGroup()}.distinct().size>=3)
        assertEquals(sources.size,sources.map{it.workGroup()}.distinct().size)
        val reservations=NexusNeutralGeometryDataset.reservations(sources)
        assertEquals(setOf("construction","development","sealed"),reservations.values.toSet())
        assertEquals(reservations,NexusNeutralGeometryDataset.reservations(sources.reversed()))
        val originalGroups=sources.map{NexusGeometryRoleAssignment.Group(it.sha,NexusGeometryRoleAssignment.ALL,null)}
        val fixed=NexusGeometryRoleAssignment.withReservations(originalGroups,reservations.mapValues{setOf(it.value)})
        assertEquals(reservations,NexusGeometryRoleAssignment.solve(fixed) {})
        // A source already acquired from another permitted path cannot be
        // reassigned to a new held-out partition after learning its bytes.
        val held=originalGroups.map{if(reservations[it.id]=="sealed")it.copy(retained="construction")else it}
        val retained=NexusGeometryRoleAssignment.withReservations(held,reservations.mapValues{setOf(it.value)})
        assertEquals("construction",retained.single{reservations[it.id]=="sealed"}.retained)
        var triangles=0L
        for(source in sources){
            val file=root.resolve(source.file);assertEquals(source.bytes,file.length())
            assertEquals(source.sha,NexusCorpusProtocol.hex(MessageDigest.getInstance("SHA-256").digest(file.readBytes())))
            val observation=RandomAccessFile(file,"r").use{r->NexusGeometryTrialObservation.inspect(r.channel.map(FileChannel.MapMode.READ_ONLY,0,r.length()),{},r.length(),r.length())}
            assertTrue(source.file,NexusNeutralGeometryDataset.structurallySound(observation))
            triangles+=observation.getLong("triangles")
            assertFalse(NexusNeutralGeometryDataset.structurallySound(observation.put("zeroAreaTriangles",1)))
        }
        assertTrue(triangles>0)
        assertTrue(runCatching{NexusNeutralGeometryDataset.parse(manifest.copyOf().apply{this[lastIndex]=0})}.isFailure)
    }
}
