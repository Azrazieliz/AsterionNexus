package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusDownloadV11SegmentedTest {
    @Test fun exactFmp4InitializationAndImplicitRangesAreRetained(){
        val raw="""#EXTM3U
#EXT-X-MAP:URI="complete.mp4",BYTERANGE="100@0"
#EXTINF:2.0,
#EXT-X-BYTERANGE:200@100
complete.mp4
#EXTINF:2.0,
#EXT-X-BYTERANGE:300
complete.mp4
#EXT-X-ENDLIST"""
        val plan=NexusDownloadV11Segmented.hlsTrack(raw,"https://media.example.org/album/index.m3u8","video")
        assertEquals("fmp4",plan.format)
        assertEquals(listOf(0L,100L,300L),plan.parts.map{it.range?.start})
        assertEquals(listOf(100L,200L,300L),plan.parts.map{it.range?.length})
        assertEquals(4.0,plan.duration,0.0)
        assertTrue(runCatching{NexusDownloadV11Segmented.hlsTrack(raw.replace("complete.mp4\n#EXT-X-ENDLIST","other.mp4\n#EXT-X-ENDLIST"),"https://media.example.org/album/index.m3u8","video")}.isFailure)
    }

    @Test fun staticDashChoosesCompleteVideoAndOriginalAudioRosters(){
        val dollar='$'
        val raw="""<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT4S">
          <Period>
            <AdaptationSet mimeType="video/mp4">
              <SegmentTemplate timescale="1" duration="2" initialization="v-${dollar}RepresentationID${dollar}-init.mp4" media="v-${dollar}Number${dollar}.m4s"/>
              <Representation id="720" bandwidth="800000" width="1280" height="720"/>
              <Representation id="1080" bandwidth="1600000" width="1920" height="1080"/>
            </AdaptationSet>
            <AdaptationSet mimeType="audio/mp4" lang="ja">
              <Role value="main"/>
              <SegmentTemplate timescale="1" duration="2" initialization="a-init.mp4" media="a-${dollar}Number${dollar}.m4s"/>
              <Representation id="original" bandwidth="128000"/>
            </AdaptationSet>
          </Period>
        </MPD>"""
        val plan=NexusDownloadV11Segmented.dashPlan(raw,"https://media.example.org/album/stream.mpd",null){false}
        assertEquals(listOf("v-1080-init.mp4","v-1.m4s","v-2.m4s"),plan.video.parts.map{it.url.substringAfterLast('/')})
        assertEquals("ja",plan.audio?.language)
        assertEquals(listOf("a-init.mp4","a-1.m4s","a-2.m4s"),plan.audio?.parts?.map{it.url.substringAfterLast('/')})
        assertTrue(runCatching{NexusDownloadV11Segmented.dashPlan(raw.replace("<Period>","<Period><ContentProtection/>"),"https://media.example.org/album/stream.mpd",null){false}}.isFailure)
    }
    @Test fun nonzeroDashOffsetRequiresExactObservedAlignedTimeline(){
        val d='$'
        val raw="""<MPD type="static" mediaPresentationDuration="PT4S"><Period>
          <AdaptationSet mimeType="video/mp4">
            <SegmentTemplate timescale="1000" presentationTimeOffset="10000" initialization="v-init.mp4" media="v-${d}Time${d}.m4s">
              <SegmentTimeline><S t="10000" d="2000" r="1"/></SegmentTimeline>
            </SegmentTemplate><Representation id="v" bandwidth="1000000" width="1920" height="1080"/>
          </AdaptationSet>
          <AdaptationSet mimeType="audio/mp4" lang="en">
            <SegmentTemplate timescale="48000" presentationTimeOffset="480000" initialization="a-init.mp4" media="a-${d}Time${d}.m4s">
              <SegmentTimeline><S t="480000" d="96000" r="1"/></SegmentTimeline>
            </SegmentTemplate><Representation id="a" bandwidth="128000"/>
          </AdaptationSet></Period></MPD>"""
        val url="https://media.example.org/album/stream.mpd"
        val plan=NexusDownloadV11Segmented.dashPlan(raw,url,"en"){false}
        assertEquals(listOf("v-init.mp4","v-10000.m4s","v-12000.m4s"),plan.video.parts.map{it.url.substringAfterLast('/')})
        assertEquals(listOf("a-init.mp4","a-480000.m4s","a-576000.m4s"),plan.audio?.parts?.map{it.url.substringAfterLast('/')})
        assertTrue(runCatching{NexusDownloadV11Segmented.dashPlan(raw.replace("t=\"10000\" ",""),url,"en"){false}}.isFailure)
        assertTrue(runCatching{NexusDownloadV11Segmented.dashPlan(raw.replace("480000","528000"),url,"en"){false}}.isFailure)
        assertTrue(runCatching{NexusDownloadV11Segmented.dashPlan(raw.replace("d=\"2000\" r=\"1\"","d=\"2000\" r=\"2\""),url,"en"){false}}.isFailure)
    }
    @Test fun staticDashMultipleExactContiguousEpochsRetainIndependentOriginalRosters(){
        val d='$';val url="https://media.example.org/album/stream.mpd"
        fun epoch(id:String,start:String,span:String="PT4S",segmentDuration:Int=2)="""<Period id="$id" start="$start" duration="$span">
            <AdaptationSet mimeType="video/mp4"><SegmentTemplate timescale="1" duration="$segmentDuration" initialization="$id-v-init.mp4" media="$id-v-${d}Number${d}.m4s"/>
                <Representation id="video" bandwidth="900000" width="1280" height="720"/></AdaptationSet>
            <AdaptationSet mimeType="audio/mp4" lang="ja"><SegmentTemplate timescale="1" duration="$segmentDuration" initialization="$id-a-init.mp4" media="$id-a-${d}Number${d}.m4s"/>
                <Representation id="audio" bandwidth="128000"/></AdaptationSet></Period>"""
        fun manifest(second:String)="<MPD type='static' mediaPresentationDuration='PT8S'>"+epoch("first","PT0S")+second+"</MPD>"
        val plan=NexusDownloadV11Segmented.dashPlan(manifest(epoch("second","PT4S")),url,"ja"){false}
        assertEquals(8.0,plan.duration,0.0)
        assertEquals(listOf(0L,4000000L),plan.epochs.map{it.startUs})
        assertEquals(listOf(4000000L,4000000L),plan.epochs.map{it.durationUs})
        assertEquals(listOf("second-v-init.mp4","second-v-1.m4s","second-v-2.m4s"),plan.epochs[1].video.parts.map{it.url.substringAfterLast('/')})
        assertEquals("ja",plan.epochs[1].audio?.language)
        for(invalid in listOf(epoch("second","PT5S"),epoch("second","PT3S"),epoch("second","PT4S","PT3S"),
            epoch("second","PT4S",segmentDuration=3),epoch("second","PT4S").replace("lang=\"ja\"","lang=\"en\""),
            epoch("second","PT4S").replace("<AdaptationSet mimeType=\"video/mp4\">","<ContentProtection/><AdaptationSet mimeType=\"video/mp4\">")))
            assertTrue(runCatching{NexusDownloadV11Segmented.dashPlan(manifest(invalid),url,"ja"){false}}.isFailure)
    }

    @Test fun clockedHlsDiscontinuityRequiresActualAbsoluteAlignedRenditions(){
        fun playlist(prefix:String) = """#EXTM3U
#EXT-X-MAP:URI="$prefix-init0.mp4"
#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:00Z
#EXTINF:3.200000,
$prefix-0.m4s
#EXT-X-DISCONTINUITY
#EXT-X-MAP:URI="$prefix-init1.mp4"
#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:03.200000Z
#EXTINF:3.200000,
$prefix-1.m4s
#EXT-X-ENDLIST"""
        val location="https://media.example.org/album/index.m3u8"
        fun plan(video:String,audio:String?)=NexusDownloadV11Segmented.hlsEpochPlan(video,location,audio,location,"ja",false,"fixture")
        val video=playlist("v");val audio=playlist("a")
        val aligned=plan(video,audio)
        assertEquals(listOf(0L,3200000L),aligned.epochs.map{it.startUs})
        assertEquals(1L,aligned.epochToleranceUs)
        assertEquals(listOf("v-init1.mp4","v-1.m4s"),aligned.epochs.last().video.parts.map{it.url.substringAfterLast('/')})
        assertEquals("ja",aligned.epochs.last().audio?.language)
        assertTrue(runCatching{plan(video,audio.replace("03.200000","03.200001"))}.isFailure)
        assertTrue(runCatching{plan(video.replace("03.200000","03.199999"),null)}.isFailure)
        assertTrue(runCatching{plan(video.replace("#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:03.200000Z\n",""),null)}.isFailure)
        assertTrue(runCatching{plan(video.replace("#EXT-X-DISCONTINUITY","#EXT-X-DISCONTINUITY\n#EXT-X-GAP"),null)}.isFailure)
        assertTrue(runCatching{plan(video.replace("#EXT-X-DISCONTINUITY","#EXT-X-DISCONTINUITY\n#EXT-X-KEY:METHOD=AES-128,URI=\"protected\""),null)}.isFailure)
    }
}
