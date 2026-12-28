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
}
