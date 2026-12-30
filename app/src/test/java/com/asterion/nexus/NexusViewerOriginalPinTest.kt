package com.asterion.nexus

import com.openlocal.office.core.FgCloudRevision
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.security.MessageDigest

class NexusViewerOriginalPinTest {
    @Test fun deviceRetryCannotForgetPreviousSizeOrRevision(){
        val pin=NexusViewerOriginalPin()
        val listing=NexusObservedDeviceImage(30L,0L)
        pin.confirmDevice("tree/image",listing,30L,null)
        assertThrows(IOException::class.java){pin.confirmDevice("tree/image",listing,31L,null)}
        pin.confirmDevice("tree/image",listing,30L,9L)
        assertThrows(IOException::class.java){pin.confirmDevice("tree/image",listing,null,9L)}
        assertThrows(IOException::class.java){pin.confirmDevice("tree/image",listing,30L,10L)}
        assertThrows(IOException::class.java){pin.confirmDevice("tree/other",listing,30L,9L)}
    }
    @Test fun oversizedGalleryWitnessIsStableAndRevisionSpecific(){
        val id="document".repeat(5000)
        assertTrue(galleryWitness(id).length<128)
        assertEquals(galleryWitness(id),galleryWitness(id))
        assertNotEquals(galleryWitness(id+":97"),galleryWitness(id+":98"))
    }

    private val path = "/art/view.jpg"
    private val md5 = "900150983cd24fb0d6963f7d28e17f72"
    private val requested = FgCloudRevision.Selection(path, 42L, 3L, 1760000000000L)

    private fun details() = JSONObject().put("path", path).put("isdir", 0)
        .put("fs_id", 42L).put("size", 3L).put("server_mtime", 1760000000L).put("md5", md5)

    @Test fun retainedCopyRequiresBothTheObservedRevisionAndTheRegistryChecksum() {
        val pin = NexusViewerOriginalPin()
        val bound = pin.bind("scope",path,3L,null,details())
        bound.requireRetained("scope",path,42L,3L,md5)
        assertThrows(IOException::class.java){bound.requireRetained("other",path,42L,3L,md5)}
        assertThrows(IOException::class.java){bound.requireRetained("scope","/art/alias.jpg",42L,3L,md5)}
        assertThrows(IOException::class.java){bound.requireRetained("scope",path,43L,3L,md5)}
        assertThrows(IOException::class.java){bound.requireRetained("scope",path,42L,4L,md5)}
        assertThrows(IOException::class.java){bound.requireRetained("scope",path,42L,3L,"f".repeat(32))}
        val weak = NexusViewerOriginalPin().bind("scope",path,3L,null,details().apply{remove("md5")})
        assertThrows(IOException::class.java){weak.requireRetained("scope",path,42L,3L,"")}
        assertThrows(IOException::class.java){
            NexusViewerOriginalPin().bind("scope",path,3L,bound.revision,details().put("server_mtime",1760000010L))
        }
    }

    @Test fun selectedRevisionNeverOpensSameSizeReplacement() {
        for (row in listOf(details().put("fs_id", 43L), details().put("server_mtime", 1760000001L),
            details().put("path", "/art/other.jpg"), details().put("isdir", 1))) {
            assertThrows(IOException::class.java) {
                NexusViewerOriginalPin().bind("scope", path, 3L, requested, row)
            }
        }
        val selection = NexusViewerOriginalPin().bind("scope", path, 3L, requested, details())
        assertSame(requested, selection.revision)
    }

    @Test fun fileActionsAndRangedViewerUseOneChecksumBoundSelection(){
        for(launch in listOf(null,requested)){
            val pin=NexusViewerOriginalPin()
            val opened=pin.bind("scope",path,3L,launch,details().put("md5",md5.uppercase()))
            val action=FgCloudRevision.parseSelection(path,opened.qualifiedRevision().suffix())
            assertEquals("scope",opened.account)
            assertEquals(requested.objectId,action.objectId)
            assertEquals(requested.modified,action.modified)
            assertEquals(md5,action.md5)
            action.requireDetails(details())
            assertThrows(IOException::class.java){
                action.requireDetails(details().put("md5","f".repeat(32)))
            }
            assertThrows(IOException::class.java){action.requireDetails(details().put("fs_id",43L))}
            assertEquals(action.suffix(),pin.bind("scope",path,3L,launch,details()).qualifiedRevision().suffix())
        }
    }

    @Test fun fileActionsDoNotInventAChecksumWhenProviderOmittedIt(){
        val row=details().apply{remove("md5")}
        val exact=NexusViewerOriginalPin().bind("scope",path,3L,requested,row).qualifiedRevision()
        assertNull(exact.md5)
        assertSame(requested,exact)
        assertEquals(requested.suffix(),exact.suffix())
    }

    @Test fun legacyUriIsUpgradedOnceAndRetryCannotRebind() {
        val pin = NexusViewerOriginalPin()
        val first = pin.bind("scope", path, -1L, null, details())
        assertEquals(requested.suffix(), first.revision.suffix())
        for (row in listOf(details().put("fs_id", 43L), details().put("server_mtime", 1760000001L),
            details().put("size", 4L), details().put("md5", "f".repeat(32)), details().put("md5", ""))) {
            assertThrows(IOException::class.java) { pin.bind("scope", path, -1L, null, row) }
        }
        assertThrows(IOException::class.java) { pin.bind("other", path, -1L, null, details()) }
        assertSame(first, pin.bind("scope", path, -1L, null, details().put("md5", md5.uppercase())))
    }

    @Test fun legacyRequiresCompleteRevisionEvenWhenDigestExists() {
        for (field in listOf("fs_id", "size", "server_mtime", "isdir", "path")) {
            val row = details().apply { remove(field) }
            assertThrows(IOException::class.java) { NexusViewerOriginalPin().bind("scope", path, -1L, null, row) }
        }
        assertThrows(IOException::class.java) { NexusViewerOriginalPin().bind("scope", path, 4L, null, details()) }
        // An opaque provider token is not an MD5. Exact observed object,
        // length and modification clock may still authorize ordinary read;
        // it must not become a retained-content integrity receipt.
        val opaque = NexusViewerOriginalPin().bind("scope",path,-1L,null,details().put("md5","invalid"))
        assertEquals(requested.suffix(),opaque.qualifiedRevision().suffix())
        assertFalse(opaque.hasChecksum)
        assertThrows(IOException::class.java){opaque.requireRetained("scope",path,42L,3L,md5)}
        val pinned=NexusViewerOriginalPin().bind("scope",path,3L,requested,details())
        assertThrows(IOException::class.java){pinned.qualifiedRevision().requireDetails(details().put("md5","invalid"))}
        val noDigest = NexusViewerOriginalPin().bind("scope", path, 3L, null, details().apply { remove("md5") })
        assertEquals(requested.suffix(), noDigest.revision.suffix())
        assertFalse(noDigest.hasChecksum)
    }

    @Test fun badBytesAreRejectedWithoutDiscardingThePin() {
        val pin = NexusViewerOriginalPin()
        val selected = pin.bind("scope", path, 3L, requested, details())
        fun digest(bytes: String) = MessageDigest.getInstance("MD5").digest(bytes.toByteArray())
        assertThrows(IOException::class.java) { selected.verifyDigest(digest("abd")) }
        val retry = pin.bind("scope", path, 3L, requested, details())
        assertSame(selected, retry)
        retry.verifyDigest(digest("abc"))
    }
}
