package com.asterion.nexus;

import org.junit.Test;
import static org.junit.Assert.*;

public class NexusReaderPagePolicyTest {
    @Test public void visibleGalleryTapWinsUntilMotionButNeverUsesAnOffscreenSlot(){
        int large=NexusReaderPagePolicy.galleryPriority(false,200,2000,0,1800);
        assertTrue(NexusReaderPagePolicy.galleryPriority(true,-500,700,0,1800)>large);
        assertTrue(NexusReaderPagePolicy.galleryPriority(false,-500,700,0,1800)<large);
        assertEquals(0,NexusReaderPagePolicy.galleryPriority(true,-700,700,0,1800));
        assertEquals(0,NexusReaderPagePolicy.galleryPriority(true,1800,Integer.MAX_VALUE,0,1800));
        assertEquals(0,NexusReaderPagePolicy.galleryPriority(true,0,500,0,0));
    }
    @Test public void fittedImageTurnsOnlyOnSingleHorizontalRelease(){
        assertEquals(1,NexusReaderPagePolicy.pageSwipe(-90,12,64,false));
        assertEquals(-1,NexusReaderPagePolicy.pageSwipe(90,12,64,false));
        assertEquals(0,NexusReaderPagePolicy.pageSwipe(-200,0,64,true));
        assertEquals(0,NexusReaderPagePolicy.pageSwipe(-12,140,64,false));
        assertEquals(0,NexusReaderPagePolicy.pageSwipe(80,76,64,false));
        assertEquals(0,NexusReaderPagePolicy.pageSwipe(63,0,64,false));
        assertEquals(0,NexusReaderPagePolicy.pageSwipe(128,0,Float.NaN,false));
    }
    @Test public void tappingLongStripsCanReachTheCrossAxisInEitherOrientation(){
        assertEquals(2f,NexusReaderPagePolicy.readingZoom(1080,1800,1080,2340),0f);
        assertEquals(8f,NexusReaderPagePolicy.readingZoom(135,2340,1080,2340),0f);
        assertEquals(8f,NexusReaderPagePolicy.readingZoom(2340,135,2340,1080),0f);
        assertEquals(2f,NexusReaderPagePolicy.readingZoom(0,0,1080,2340),0f);
    }
    @Test public void oversizedLastPageRemainsInProgressUntilItsTrailingEdgeIsVisible(){
        assertFalse(NexusReaderPagePolicy.finalEdgeVisible(0,2000,0,500));
        assertFalse(NexusReaderPagePolicy.finalEdgeVisible(-1499,2000,0,500));
        assertTrue(NexusReaderPagePolicy.finalEdgeVisible(-1500,2000,0,500));
        assertTrue(NexusReaderPagePolicy.finalEdgeVisible(250,250,0,500));
        assertFalse(NexusReaderPagePolicy.finalEdgeVisible(-250,250,0,500));
        assertFalse(NexusReaderPagePolicy.finalEdgeVisible(0,0,0,500));
        assertFalse(NexusReaderPagePolicy.finalEdgeVisible(Integer.MAX_VALUE,1,0,500));
    }
    @Test public void directPageSelectionRejectsInvalidAndOverflowInputs(){
        assertEquals(0,NexusReaderPagePolicy.pageIndex(1,27000));
        assertEquals(19999,NexusReaderPagePolicy.pageIndex(20000,27000));
        assertEquals(26999,NexusReaderPagePolicy.pageIndex(27000,27000));
        assertEquals(-1,NexusReaderPagePolicy.pageIndex(27001,27000));
        assertEquals(-1,NexusReaderPagePolicy.pageIndex(Integer.MIN_VALUE,27000));
        assertEquals(-1,NexusReaderPagePolicy.pageIndex(0,27000));
        assertEquals(-1,NexusReaderPagePolicy.pageIndex(1,0));
    }
    @Test public void smallViewportChangesReuseOneDecodedSize(){
        assertEquals(NexusReaderPagePolicy.viewportBucket(1080),NexusReaderPagePolicy.viewportBucket(1100));
        assertEquals(1152,NexusReaderPagePolicy.viewportBucket(1080));
        assertEquals(4096,NexusReaderPagePolicy.viewportBucket(Integer.MAX_VALUE));
    }
    @Test public void largePagesAreBoundedWithoutDownsamplingSmallPages(){
        assertEquals(1,NexusReaderPagePolicy.sample(720,1000,1080,false));
        int sample=NexusReaderPagePolicy.sample(6000,10000,1080,false);
        assertTrue((long)(6000/sample)*(10000/sample)<=6_000_000L);
        assertTrue(10000/sample<=4096);
    }
    @Test public void oddCodecEdgesAndLongStripsStayInsideTheActualBitmapBudget(){
        assertEquals(4,NexusReaderPagePolicy.sample(401,8193,1080,false));
        assertEquals(4,NexusReaderPagePolicy.sample(8193,401,1080,true));
        assertEquals(4,NexusReaderPagePolicy.sample(4001,6001,4096,false));
        assertEquals(2,NexusReaderPagePolicy.sample(4000,6000,4096,false));
        assertEquals(512,NexusReaderPagePolicy.sample(720,1_048_579,1080,false));
        int largest=Integer.MAX_VALUE;
        int sample=NexusReaderPagePolicy.sample(largest,largest,1080,true);
        assertEquals(1,Integer.bitCount(sample));
        int extent=1+(largest-1)/sample;
        assertTrue(NexusReaderPagePolicy.overviewFits(extent,extent));
        assertTrue(NexusReaderPagePolicy.overviewFits(2000,3000));
        assertFalse(NexusReaderPagePolicy.overviewFits(2001,3000));
        assertFalse(NexusReaderPagePolicy.overviewFits(4097,1));
        assertFalse(NexusReaderPagePolicy.overviewFits(0,50));
    }
    @Test public void proseBoundaryRequiresCorrectAxisAndActualEdge(){
        assertEquals(1,NexusReaderPagePolicy.boundaryDelta(true,-100,4,64,false,true));
        assertEquals(-1,NexusReaderPagePolicy.boundaryDelta(false,4,100,64,true,false));
        assertEquals(0,NexusReaderPagePolicy.boundaryDelta(false,-100,4,64,false,true));
        assertEquals(0,NexusReaderPagePolicy.boundaryDelta(true,-100,4,64,false,false));
        assertEquals(0,NexusReaderPagePolicy.boundaryDelta(true,-30,4,64,false,true));
    }
    @Test public void continuousProseCanCrossAChapterEdgeReachedDuringTheSameDrag(){
        var next=new NexusReaderPagePolicy.ChapterBoundaryGesture(false,100,300);
        next.observe(100,300,false,false);
        next.observe(100,294,false,false);
        next.observe(101,287,false,true);
        next.observe(103,210,false,true);
        assertEquals(1,next.release(103,210,64));

        var previous=new NexusReaderPagePolicy.ChapterBoundaryGesture(true,100,300);
        previous.observe(100,300,false,false);
        previous.observe(111,302,true,false);
        previous.observe(188,303,true,false);
        assertEquals(-1,previous.release(188,303,64));
    }
    @Test public void onlyDeliberateReadingAxisTravelBeyondACurrentEdgeChangesChapter(){
        var next=new NexusReaderPagePolicy.ChapterBoundaryGesture(false,100,300);
        next.observe(100,300,false,false);
        next.observe(101,202,false,true);
        assertEquals(0,next.release(104,191,64));
        next.observe(200,190,false,true);
        assertEquals(0,next.release(200,190,64));
        next.observe(102,184,false,false);
        assertEquals(0,next.release(102,100,64));
        next.observe(102,100,false,true);
        assertEquals(0,next.release(102,90,64));

        var alreadyAtEnd=new NexusReaderPagePolicy.ChapterBoundaryGesture(false,100,300);
        alreadyAtEnd.observe(100,300,false,true);
        alreadyAtEnd.observe(100,210,false,true);
        assertEquals(1,alreadyAtEnd.release(100,210,64));
    }
    @Test public void decodedWorkingSetRemainsBounded(){
        assertEquals(24*1024*1024,NexusReaderPagePolicy.cacheBytes(128L*1024*1024));
        assertEquals(112*1024*1024,NexusReaderPagePolicy.cacheBytes(2L*1024*1024*1024));
    }
    @org.junit.Test public void perpendicularMetadataNeverClaimsReadingAxis(){
        org.junit.Assert.assertEquals(-1,NexusReaderPagePolicy.metadataGesture(true,80,5,24,64));
        org.junit.Assert.assertEquals(1,NexusReaderPagePolicy.metadataGesture(true,8,90,24,64));
        org.junit.Assert.assertEquals(-1,NexusReaderPagePolicy.metadataGesture(false,4,-90,24,64));
        org.junit.Assert.assertEquals(1,NexusReaderPagePolicy.metadataGesture(false,-90,5,24,64));
        org.junit.Assert.assertEquals(0,NexusReaderPagePolicy.metadataGesture(true,50,70,24,64));
        org.junit.Assert.assertEquals(0,NexusReaderPagePolicy.metadataGesture(true,0,20,24,64));
    }
    @Test public void galleryPagingCannotStealZoomOrMetadata(){
        assertTrue(NexusReaderPagePolicy.galleryPagingAllowed(false,false));
        assertFalse(NexusReaderPagePolicy.galleryPagingAllowed(true,false));
        assertFalse(NexusReaderPagePolicy.galleryPagingAllowed(false,true));
        assertFalse(NexusReaderPagePolicy.galleryPagingAllowed(true,true));
        assertFalse(NexusReaderPagePolicy.transformOwnsMotion(false,1,1f));
        assertTrue(NexusReaderPagePolicy.transformOwnsMotion(false,2,1f));
        assertTrue(NexusReaderPagePolicy.transformOwnsMotion(false,1,2f));
        assertTrue(NexusReaderPagePolicy.transformOwnsMotion(true,1,1f));
        assertTrue(NexusReaderPagePolicy.transformOwnsMotion(true,0,1f));
    }
    @Test public void pdfRasterFollowsRealViewportWithoutUnboundedBitmap(){
        int[] portrait=NexusReaderPagePolicy.pdfRasterSize(612,792,1080,false);
        assertEquals(1152,portrait[0]);
        assertTrue(Math.abs(portrait[1]/(double)portrait[0]-792.0/612)<.002);
        int[] landscape=NexusReaderPagePolicy.pdfRasterSize(792,612,1080,true);
        assertEquals(1152,landscape[1]);
        assertTrue(Math.abs(landscape[0]/(double)landscape[1]-792.0/612)<.002);
        int[] huge=NexusReaderPagePolicy.pdfRasterSize(100000,100000,4096,false);
        assertTrue((long)huge[0]*huge[1]<=6_000_000L);
        assertTrue(Math.max(huge[0],huge[1])<=4096);
    }
    @Test public void continuousAnchorSurvivesAxisChangeOnlyWithNormalizedExtent(){
        assertTrue(NexusReaderPagePolicy.canRestoreContinuousAnchor(1,2,0.42));
        assertTrue(NexusReaderPagePolicy.canRestoreContinuousAnchor(2,1,0.0));
        assertTrue(NexusReaderPagePolicy.canRestoreContinuousAnchor(1,1,-1.0));
        assertFalse(NexusReaderPagePolicy.canRestoreContinuousAnchor(1,2,-1.0));
        assertFalse(NexusReaderPagePolicy.canRestoreContinuousAnchor(2,1,Double.NaN));
        assertFalse(NexusReaderPagePolicy.canRestoreContinuousAnchor(1,2,1.01));
        assertFalse(NexusReaderPagePolicy.canRestoreContinuousAnchor(0,1,0.42));
        assertFalse(NexusReaderPagePolicy.canRestoreContinuousAnchor(2,0,0.42));
    }
    @org.junit.Test public void normalizedContinuousAnchorSurvivesViewportChange(){
        org.junit.Assert.assertEquals(0.25,NexusReaderPagePolicy.anchorFraction(300,1200),0.00001);
        org.junit.Assert.assertEquals(500,NexusReaderPagePolicy.anchorOffset(0.25,2000));
        org.junit.Assert.assertEquals(0,NexusReaderPagePolicy.anchorOffset(Double.NaN,2000));
        org.junit.Assert.assertEquals(1999,NexusReaderPagePolicy.anchorOffset(1.0,2000));
    }

    @Test public void shortFinalPageOwnsJumpAndProgressEvenWithLargerVisibleNeighbour(){
        int last=26999;
        assertEquals(0,NexusReaderPagePolicy.visibleExtent(last,last-1,true,-380,1100,0,800));
        assertEquals(0,NexusReaderPagePolicy.visibleExtent(last,last,false,720,80,0,800));
        assertEquals(80,NexusReaderPagePolicy.visibleExtent(last,last,true,720,80,0,800));
        assertEquals(720,NexusReaderPagePolicy.visibleExtent(-1,last-1,true,-380,1100,0,800));
    }
    @Test public void staleOrInvisiblePagesNeverEnterProgressOrPrefetch(){
        assertEquals(0,NexusReaderPagePolicy.visibleExtent(27,4,true,0,1000,0,800));
        assertEquals(0,NexusReaderPagePolicy.visibleExtent(27,27,true,800,1024,0,800));
        assertEquals(0,NexusReaderPagePolicy.visibleExtent(-1,27,true,-800,800,0,800));
        assertEquals(0,NexusReaderPagePolicy.visibleExtent(-1,27,false,0,800,0,800));
        assertEquals(600,NexusReaderPagePolicy.visibleExtent(-1,27,true,-300,900,0,800));
        assertEquals(200,NexusReaderPagePolicy.visibleExtent(-1,28,true,600,Integer.MAX_VALUE,0,800));
    }
    @Test public void restoredViewportIsNotMistakenForAnExplicitPageJump(){
        assertEquals(27,NexusReaderPagePolicy.initialSelection(27,27,0,-1));
        assertEquals(27,NexusReaderPagePolicy.initialSelection(27,27,0,0.0));
        assertEquals(-1,NexusReaderPagePolicy.initialSelection(27,26,0,0.0));
        assertEquals(-1,NexusReaderPagePolicy.initialSelection(27,27,30,-1));
        assertEquals(-1,NexusReaderPagePolicy.initialSelection(27,27,0,0.45));
    }
}
