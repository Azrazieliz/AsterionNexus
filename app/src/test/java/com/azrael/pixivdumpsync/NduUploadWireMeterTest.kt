package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class NduUploadWireMeterTest {
    @Test fun anAcknowledgedPrefixNeverCountsAsNewlySentBytes(){
        var clock=1_000L
        val meter=NduUploadWireMeter{clock}
        val request=NduUploadWireMeter.Row(4L,2L,9L)
        val part=checkNotNull(meter.begin(request,12_000_000L,4_000_000L,24_000_000L){true})
        assertNull(meter.reading())
        clock=2_000L
        part.wrote(1_000_000L)
        val first=checkNotNull(meter.reading())
        assertEquals(request,first.row)
        assertEquals(12_000_000L,first.accepted)
        assertEquals(1_000_000L,first.sent)
        assertEquals(1_000_000L,checkNotNull(first.rate))
        assertEquals(11L,checkNotNull(DownloadLiveRate.etaSeconds(first.accepted+first.sent,first.extent,first.rate)))
        clock=4_501L
        part.wrote(1_000_000L)
        assertNull(meter.reading())
    }

    @Test fun retriesCloseTheOldSampleAndCannotBorrowItsRate(){
        var clock=1_000L
        var epoch=8L
        val meter=NduUploadWireMeter{clock}
        val first=NduUploadWireMeter.Row(5L,3L,epoch)
        fun begin(row:NduUploadWireMeter.Row)=checkNotNull(meter.begin(row,4_000L,4_000L,12_000L){row.epoch==epoch})
        val old=begin(first)
        clock=2_000L
        old.wrote(2_000L)
        assertNotNull(meter.reading()?.rate)
        old.close()
        assertNull(meter.reading())
        val retry=begin(first)
        clock=2_500L
        old.wrote(3_000L)
        old.close()
        assertNull(meter.reading())
        retry.wrote(500L)
        assertNull(meter.reading()?.rate)
        clock=3_000L
        retry.wrote(1_000L)
        assertEquals(1_000L,checkNotNull(meter.reading()?.rate))
        epoch=9L
        assertNull(meter.reading())
        val replacement=begin(NduUploadWireMeter.Row(5L,4L,epoch))
        retry.close()
        assertNull(meter.reading())
        clock=4_000L
        replacement.wrote(2_000L)
        assertEquals(4L,checkNotNull(meter.reading()).row.revision)
        replacement.close()
        assertNull(meter.reading())
    }
}
