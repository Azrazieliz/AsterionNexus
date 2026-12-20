package com.azrael.galleryflow

import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class GalleryReceiptRecoveryTest {
    private val retained = GalleryTransferJournal.Receipt("original.jpg", "image/jpeg", 17L, "a".repeat(64))

    @Test fun exactVerifiedReceiptSurvivesUnavailableCloudWithoutFetching() {
        val receipt = GalleryReceiptRecovery.resume(
            recover = { retained },
            beforeFetch = { error("Live folder checked for a completed original") },
            fetch = { error("Publisher contacted for a completed original") }
        )
        assertSame(retained, receipt)
    }

    @Test fun incompleteReceiptMustVerifyFolderBeforeAnyPublisherCall() {
        val order = mutableListOf<String>()
        val refused = IOException("Exact folder unavailable")
        val error = assertThrows(IOException::class.java) {
            GalleryReceiptRecovery.resume(
                recover = { order += "local"; null },
                beforeFetch = { order += "folder"; throw refused },
                fetch = { order += "publisher"; retained }
            )
        }
        assertSame(refused, error)
        assertEquals(listOf("local", "folder"), order)
    }

    @Test fun leaseRevocationDuringReceiptVerificationDoesNotFallThroughToNetwork() {
        val revoked = InterruptedException("Local authorization revoked")
        val error = assertThrows(InterruptedException::class.java) {
            GalleryReceiptRecovery.resume(
                recover = { throw revoked },
                beforeFetch = { error("Folder checked after local authorization was revoked") },
                fetch = { retained }
            )
        }
        assertSame(revoked, error)
    }

    @Test fun recoveredArchiveOpensOnlyVerifiedLocalBytesOrTheExactCloudCopy(){
        val selected=java.io.File("verified-archive.zip")
        val verifiedCloud=Any()
        val calls=mutableListOf<String>()
        val opened=GalleryReceiptRecovery.openRetainedArchive(null,true,
            openLocal={error("Damaged staging cannot shadow cloud proof")},
            openCloud={calls+="exact cloud";verifiedCloud})
        assertSame(verifiedCloud,opened)
        assertSame(selected,GalleryReceiptRecovery.openRetainedArchive(selected,true,
            openLocal={it},openCloud={error("Provider opened for verified local bytes")}))
        assertThrows(IOException::class.java){
            GalleryReceiptRecovery.openRetainedArchive(null,false,
                openLocal={error("No verified staging")},openCloud={error("Unscoped cloud lookup")})
        }
        val failure=IOException("Selected TeraBox copy changed")
        assertSame(failure,assertThrows(IOException::class.java){
            GalleryReceiptRecovery.openRetainedArchive<Any>(null,true,
                openLocal={error("Selected cloud failure fell back")},openCloud={throw failure})
        })
        assertEquals(listOf("exact cloud"),calls)
    }

    @Test fun matchingIllustratedArchiveMustRehashBeforeLocalHandoff() {
        val plan = GalleryReceiptRecovery.IllustratedArchive("selected", "current", 2, 128L, "a".repeat(64))
        assertEquals(plan.sha256, GalleryReceiptRecovery.reopenIllustrated(
            plan, "selected", "current", 2, false, 128L
        ) { plan.sha256 })
        assertNull(GalleryReceiptRecovery.reopenIllustrated(
            plan, "selected", "current", 2, false, 128L
        ) { "b".repeat(64) })
    }

    @Test fun aVerifiedIllustratedZipCanReopenAfterInterruptedPromotion(){
        val dir=java.nio.file.Files.createTempDirectory("nexus-illustrated-promotion").toFile()
        try{
            val final=java.io.File(dir,"complete.zip")
            val pending=java.io.File(dir,"complete.zip.part")
            val png=java.util.Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGOQmGAAAAGcANmP2yD7AAAAAElFTkSuQmCC")
            java.util.zip.ZipOutputStream(pending.outputStream()).use{zip->
                for(page in listOf("000001.png","000002.png")){
                    zip.putNextEntry(java.util.zip.ZipEntry(page))
                    zip.write(png)
                    zip.closeEntry()
                }
            }
            val exact=pending.readBytes()
            fun hash(file:java.io.File)=java.security.MessageDigest.getInstance("SHA-256")
                .digest(file.readBytes()).joinToString(""){"%02x".format(it)}
            val receipt=GalleryReceiptRecovery.IllustratedArchive("selected","binding",2,pending.length(),hash(pending))
            fun reopen(proof:GalleryReceiptRecovery.IllustratedArchive?,promote:()->Unit)=
                GalleryReceiptRecovery.reopenIllustratedStage(proof,"selected","binding",2,true,
                    final,pending,::hash,promote)
            assertFalse(final.exists())
            assertNull(reopen(null){error("Archive was never sealed")})
            assertNull(reopen(receipt.copy(binding=null)){error("Legacy pending file was not bound")})
            assertNull(reopen(receipt.copy(sha256="0".repeat(64))){error("Changed archive")})
            assertThrows(IOException::class.java){
                reopen(receipt){throw IOException("Rename interrupted")}
            }
            assertArrayEquals(exact,pending.readBytes())
            assertFalse(final.exists())
            assertEquals(receipt.sha256,reopen(receipt){
                java.nio.file.Files.move(pending.toPath(),final.toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            })
            assertFalse(pending.exists())
            assertArrayEquals(exact,final.readBytes())
            assertEquals(receipt.sha256,reopen(receipt){error("Already promoted")})
            java.util.zip.ZipFile(final).use{zip->
                assertEquals(listOf("000001.png","000002.png"),zip.entries().asSequence().map{it.name}.toList())
                assertArrayEquals(png,zip.getInputStream(zip.getEntry("000002.png")).use{it.readBytes()})
            }
        }finally{dir.deleteRecursively()}
    }

    @Test fun differentOrUnboundIllustratedArchiveIsNotOpenedForValidatorPinnedPages() {
        val plan = GalleryReceiptRecovery.IllustratedArchive("selected", "old", 2, 128L, "a".repeat(64))
        val notRead: () -> String = { error("Unrelated archive was read") }
        assertNull(GalleryReceiptRecovery.reopenIllustrated(plan, "selected", "current", 2, false, 128L, notRead))
        assertNull(GalleryReceiptRecovery.reopenIllustrated(plan.copy(binding = null), "selected", "current",
            2, false, 128L, notRead))
        assertNull(GalleryReceiptRecovery.reopenIllustrated(plan, "selected", "old", 3, true, 128L, notRead))
        assertNull(GalleryReceiptRecovery.reopenIllustrated(plan, "selected", "old", 2, true, 127L, notRead))
        assertEquals(plan.sha256, GalleryReceiptRecovery.reopenIllustrated(plan.copy(binding = null), "selected", "old",
            2, true, 128L) { plan.sha256 })
    }
}
