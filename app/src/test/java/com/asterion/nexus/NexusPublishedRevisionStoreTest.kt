package com.asterion.nexus

import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import org.junit.Assert.*
import org.junit.Test

class NexusPublishedRevisionStoreTest {
    private val key=NexusCorpusProtocol.digest("fixture-reviewed-edition")
    private val first="original-fixture-edition"
    private val second="replaced-fixture-edition" // same extent, different digest
    private fun file(root:File)=File(File(root,"targets"),key+".asterion")
    private fun archive(root:File,value:String)=File(File(root,"publications/"+key),NexusCorpusProtocol.digest(value)+".asterion")
    private fun sync(folder:File){
        FileChannel.open(folder.toPath(),StandardOpenOption.READ).use{it.force(true)}
    }
    private fun keep(root:File,value:String,check:()->Unit={},inspect:(File)->Unit={f->assertEquals(value,f.readText())}):File =
        NexusPublishedRevisionStore.retainReadback(root,key,NexusCorpusProtocol.digest(value),4096,check,::sync,inspect)
    private fun replace(root:File,value:String){
        val staged=File(root,"native-replacement").apply{writeText(value)}
        Files.move(staged.toPath(),file(root).toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
    }
    private fun temporary(block:(File)->Unit){
        val root=Files.createTempDirectory("creator-private-readback-").toFile()
        try{
            check(File(root,"targets").mkdir())
            file(root).writeText(first)
            block(root)
        }finally{root.deleteRecursively()}
    }

    @Test fun exactVerifiedPriorOutputReopensAfterAnAtomicSamePathSuccessor(){
        temporary{root->
            val old=keep(root,first)
            assertTrue(Files.isSameFile(file(root).toPath(),old.toPath()))
            replace(root,second)
            assertEquals(first.length,second.length)
            assertFalse(Files.isSameFile(file(root).toPath(),old.toPath()))
            assertEquals(first,NexusPublishedRevisionStore.readback(root,key,NexusCorpusProtocol.digest(first),first.length.toLong()).readText())
            val next=keep(root,second)
            assertNotEquals(old,next)
            assertEquals(second,next.readText())
            assertEquals(first,keep(root,first).readText())
            assertEquals(second,file(root).readText())
        }
    }

    @Test fun integratedAcceptedEditionsShareExactArchiveInodesAndSurviveUnvalidatedSuccessor(){
        temporary{root->
            val old=keep(root,first)
            val dir=File(root,"integrated").apply{check(mkdir())}
            val active=File(dir,NexusCorpusProtocol.digest(first)+".asterion")
            assertTrue(NexusPublishedRevisionStore.archiveSource(root,key,NexusCorpusProtocol.digest(first),old,first.length.toLong()))
            assertFalse(NexusPublishedRevisionStore.archiveSource(root,key,NexusCorpusProtocol.digest(first),file(root),first.length.toLong()))
            assertTrue(old.setReadOnly())
            assertTrue(NexusPublishedRevisionStore.linkArchive(old,active))
            assertTrue(Files.isSameFile(old.toPath(),active.toPath()))
            replace(root,second)
            val next=keep(root,second);assertTrue(next.setReadOnly())
            val current=File(dir,NexusCorpusProtocol.digest(second)+".asterion")
            current.writeText(second) // simulate an old redundant verified copy
            assertFalse(Files.isSameFile(next.toPath(),current.toPath()))
            assertTrue(NexusPublishedRevisionStore.coalesceVerified(next,current,::sync))
            assertTrue(Files.isSameFile(next.toPath(),current.toPath()))
            replace(root,"unvalidated-third-revision")
            assertEquals(first,active.readText());assertEquals(second,current.readText())
            assertEquals(first,old.readText());assertEquals(second,next.readText())
            assertFalse(Files.isSameFile(active.toPath(),current.toPath()))
        }
    }

    @Test fun interruptedReadbackCanRecoverExactStagedEditionAfterTargetMoves(){
        temporary{root->
            assertThrows(InterruptedIOException::class.java){
                keep(root,first,inspect={throw InterruptedIOException("cancel before receipt")})
            }
            val immutable=archive(root,first)
            val pending=File(immutable.parentFile,immutable.nameWithoutExtension+".pending")
            assertFalse(immutable.exists())
            assertEquals(first,pending.readText())
            replace(root,second)
            assertEquals(first,keep(root,first).readText())
            assertFalse(pending.exists())
            assertEquals(first,immutable.readText())
            assertEquals(second,file(root).readText())
        }
    }

    @Test fun newSameSizeTargetCannotPopulateAnOlderArchiveOrLeaveFalseSuccess(){
        temporary{root->
            replace(root,second)
            assertThrows(IOException::class.java){keep(root,first)}
            val immutable=archive(root,first)
            assertFalse(immutable.exists())
            assertFalse(File(immutable.parentFile,immutable.nameWithoutExtension+".pending").exists())
            assertEquals(second,file(root).readText())
        }
    }

    @Test fun corruptPrivateLocatorCannotFallBackToAWorkingEdition(){
        temporary{root->
            val old=keep(root,first)
            Files.delete(old.toPath())
            Files.createSymbolicLink(old.toPath(),file(root).toPath())
            assertThrows(IllegalArgumentException::class.java){
                NexusPublishedRevisionStore.readback(root,key,NexusCorpusProtocol.digest(first),first.length.toLong())
            }
            assertEquals(first,file(root).readText())
        }
    }

    @Test fun cancellationBeforeStagingLeavesNoPrivateClaimOrArtifact(){
        temporary{root->
            assertThrows(InterruptedIOException::class.java){
                keep(root,first,{throw InterruptedIOException("stopped")})
            }
            assertFalse(File(root,"publications").exists())
            assertEquals(first,file(root).readText())
        }
    }
}
