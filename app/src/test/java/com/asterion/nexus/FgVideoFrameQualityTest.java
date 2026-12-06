package com.asterion.nexus;
import com.openlocal.office.core.FgVideoFrameQuality;
import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.*;
public class FgVideoFrameQualityTest {
    @Test public void rejectsBlackAndNearBlackOpeningFrames(){
        int[] pixels=new int[1024];
        Arrays.fill(pixels,0xff000000);
        assertTrue(FgVideoFrameQuality.score(pixels)<0);
        Arrays.fill(pixels,0xff080808);
        assertTrue(FgVideoFrameQuality.score(pixels)<0);
    }
    @Test public void acceptsDarkButVisibleDetail(){
        int[] pixels=new int[1024];
        Arrays.fill(pixels,0xff050505);
        Arrays.fill(pixels,0,128,0xff707070);
        assertTrue(FgVideoFrameQuality.score(pixels)>=0);
    }
    @Test public void meaningfulSceneScoresHigherThanMostlyBlack(){
        int[] dark=new int[1024],scene=new int[1024];
        Arrays.fill(dark,0xff000000);
        Arrays.fill(dark,0,64,0xff252525);
        Arrays.fill(scene,0xff404040);
        Arrays.fill(scene,0,512,0xffc0b050);
        assertTrue(FgVideoFrameQuality.score(scene)>FgVideoFrameQuality.score(dark));
    }
    @Test public void ignoresTransparentNonBlackPixels(){
        int[] pixels=new int[1024];
        Arrays.fill(pixels,0x00ffffff);
        assertTrue(FgVideoFrameQuality.score(pixels)<0);
    }
}
