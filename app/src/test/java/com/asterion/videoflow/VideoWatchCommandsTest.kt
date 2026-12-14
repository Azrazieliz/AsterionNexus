package com.asterion.videoflow

import org.junit.Assert.*
import org.junit.Test

class VideoWatchCommandsTest {
    @Test fun aSingleSelectedVideoOrPrivateAddressCannotBecomeAListing(){
        assertTrue(VideoWatchCommands.listing("https://watchporn.to/models/example/"))
        assertTrue(VideoWatchCommands.listing("https://example.org/creator/name?filter=recent"))
        assertFalse(VideoWatchCommands.listing("https://watchporn.to/video/selected"))
        assertFalse(VideoWatchCommands.listing("https://example.org/watch?v=id"))
        assertFalse(VideoWatchCommands.listing("https://example.org/selected.mkv?quality=high"))
        assertFalse(VideoWatchCommands.listing("https://example.org/list?signature=temporary"))
        assertFalse(VideoWatchCommands.listing("https://example.org/list#one"))
        assertFalse(VideoWatchCommands.listing("http://example.org/list"))
        assertFalse(VideoWatchCommands.listing("https://www.pornpics.com/"))
    }
}
