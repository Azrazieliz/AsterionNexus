package com.asterion.videoflow

import com.azrael.pixivdumpsync.NduRemoteReceipt
import org.junit.Assert.*
import org.junit.Test

class VideoPublicationTest {
    @Test fun identicalNamesAndLengthsDoNotProveTheSelectedOriginal(){
        val digest="a".repeat(64)
        val observed=NduRemoteReceipt("/Videos/A.mp4",1024,97L,"b".repeat(32),42,
            readbackSha256=digest,readbackAt=43)
        assertTrue(VideoPublication.accepts(observed,digest,1024))
        assertFalse(VideoPublication.accepts(observed.copy(readbackAt=0L),digest,1024))
        assertFalse(VideoPublication.accepts(observed.copy(fsId=0L),digest,1024))
        assertFalse(VideoPublication.accepts(observed.copy(verifiedAt=0L),digest,1024))
        assertFalse(VideoPublication.accepts(observed.copy(readbackSha256=null),digest,1024))
        assertFalse(VideoPublication.accepts(observed,"b".repeat(64),1024))
        assertFalse(VideoPublication.accepts(observed,digest,1023))
        assertFalse(VideoPublication.accepts(null,digest,1024))
    }
}
