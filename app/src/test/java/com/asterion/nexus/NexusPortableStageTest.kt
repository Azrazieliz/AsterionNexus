package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class NexusPortableStageTest {
    @Test fun removesOnlyAbandonedVersionedStageAndNeverAnActiveOrAdoptedCopy(){
        val root=Files.createTempDirectory("portable-stage-fixture").toRealPath()
        try{
            val name="private-stage-v2-11111111-1111-1111-1111-111111111111"
            val abandoned=Files.createDirectory(root.resolve(name))
            Files.write(abandoned.resolve("span"),byteArrayOf(1))
            Files.createFile(root.resolve(name+".hold"))
            val legacy=Files.createDirectory(root.resolve("import-legacy"))
            val approved=Files.createDirectory(root.resolve("a".repeat(64)))
            Files.write(approved.resolve("capsule.json"),byteArrayOf(2))
            NexusPortableStage.open(root.toFile(),{}){
                // Cold abandoned scratch must not prevent storage admission.
                assertFalse(Files.exists(abandoned))
            }.use{active->
                val open=active.directory.toPath()
                Files.write(open.resolve("span"),byteArrayOf(3))
                NexusPortableStage.sweep(root){}
                assertTrue(Files.exists(open.resolve("span")))
                assertTrue(Files.exists(legacy))
                assertTrue(Files.exists(approved.resolve("capsule.json")))
            }
            assertFalse(Files.exists(root.resolve(name+".hold")))
        }finally{root.toFile().deleteRecursively()}
    }

    @Test fun renameToAdoptedDirectoryDoesNotTurnItIntoCleanupWork(){
        val root=Files.createTempDirectory("portable-stage-adoption").toRealPath()
        try{
            val installed=root.resolve("b".repeat(64))
            NexusPortableStage.open(root.toFile(),{}).use{active->
                Files.write(active.directory.toPath().resolve("span"),byteArrayOf(12))
                Files.move(active.directory.toPath(),installed)
            }
            NexusPortableStage.sweep(root){}
            assertArrayEquals(byteArrayOf(12),Files.readAllBytes(installed.resolve("span")))
        }finally{root.toFile().deleteRecursively()}
    }
    @Test fun anotherWorkingMediaSessionCannotClearAWatchingCodecsBoundSource(){
        val root=Files.createTempDirectory("leased-stage-pair").toRealPath()
        try{
            NexusPortableStage.open(root.toFile(),{}).use{first->
                val media=first.directory.toPath().resolve("retained.media")
                Files.write(media,byteArrayOf(4,5))
                NexusPortableStage.open(root.toFile(),{}).use{second->
                    assertNotEquals(first.directory,second.directory)
                    NexusPortableStage.sweep(root){}
                    assertArrayEquals(byteArrayOf(4,5),Files.readAllBytes(media))
                }
                assertTrue(Files.exists(media))
            }
        }finally{root.toFile().deleteRecursively()}
    }
}
