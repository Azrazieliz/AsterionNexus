package com.asterion.nexus;

/** Pure, bounded reader sizing; reuse adjacent viewport measurements and
 * keep sufficient recent decoded pages without unbounded bitmap retention. */
final class NexusReaderPagePolicy {
    private static final long MIB=1024L*1024L;
    static int cacheBytes(long heap){
        return (int)Math.max(24*MIB,Math.min(112*MIB,heap/8));
    }
    static int viewportBucket(int pixels){
        long target=Math.max(1,Math.min(4096,pixels));
        return (int)(((target+127)/128)*128);
    }
    static boolean overviewFits(int width,int height){
        return width>0&&height>0&&width<=4096&&height<=4096&&(long)width*height<=6_000_000L;
    }
    static int sample(int width,int height,int viewport,boolean horizontal){
        if(width<=0||height<=0)throw new IllegalArgumentException("Invalid raster page");
        int fit=horizontal?height:width;
        int target=Math.max(720,viewportBucket(viewport)),sample=1;
        // Odd codec edges can round up. An arbitrary sample cutoff does not
        // bound the allocation of a long strip; derive it from both sides.
        while(fit/(2L*sample)>=target||!overviewFits(1+(width-1)/sample,1+(height-1)/sample))
            sample*=2;
        return sample;
    }
    /** A PDF page's dimensions are points, not pixels. Fit the requested
     * cross-axis viewport, with independent native bitmap extent limits. */
    static int[] pdfRasterSize(int width,int height,int viewport,boolean horizontal){
        if(width<=0||height<=0)throw new IllegalArgumentException("Invalid PDF page geometry");
        double target=Math.max(360,viewportBucket(viewport));
        double scale=target/(horizontal?height:width);
        scale=Math.min(scale,4096.0/Math.max(width,height));
        scale=Math.min(scale,Math.sqrt(6_000_000.0/((double)width*height)));
        int w=Math.max(1,(int)Math.floor(width*scale));
        int h=Math.max(1,(int)Math.floor(height*scale));
        return new int[]{w,h};
    }
    /** A continuous reading anchor is expressed in actual page extent, not
     * screen pixels from a previous orientation or viewport. */
    static double anchorFraction(int offset,int extent){
        return extent<=0?0:Math.max(0,Math.min(1,offset/(double)extent));
    }
    static int anchorOffset(double fraction,int extent){
        if(!Double.isFinite(fraction)||extent<=0)return 0;
        return (int)Math.min(extent-1,Math.max(0,Math.round(Math.max(0,Math.min(1,fraction))*extent)));
    }
    /** A last comic page may be many viewports tall. Merely becoming
     * the largest visible page does not mean its final edge was reached. */
    static boolean finalEdgeVisible(int offset,int size,int start,int end){
        long edge=(long)offset+size;
        return size>0&&end>start&&edge>start&&edge<=end;
    }
    static int tapDelta(float x,float width){
        if(!Float.isFinite(x)||!Float.isFinite(width)||width<=0)return 0;
        float fraction=x/width;
        return fraction<0.25f?-1:fraction>0.75f?1:0;
    }
    /** One deliberate horizontal release per fitted page. Multi-touch,
     * metadata and pan gestures cannot become turns when a finger lifts. */
    static int pageSwipe(float dx,float dy,float threshold,boolean transform){
        if(transform||!Float.isFinite(threshold))return 0;
        return boundaryDelta(true,dx,dy,threshold,true,true);
    }
    /** On a tall strip, twice the fitted width can still be a thumbnail.
     * Reach the short screen axis, with the usual 2x for ordinary pages. */
    static float readingZoom(float fittedWidth,float fittedHeight,int width,int height){
        if(!Float.isFinite(fittedWidth)||!Float.isFinite(fittedHeight)||
            fittedWidth<=0||fittedHeight<=0||width<=0||height<=0)return 2f;
        float fill=Math.max(width/fittedWidth,height/fittedHeight);
        return Float.isFinite(2f*fill)?Math.max(2f,fill):2f;
    }
    // OWNER-READER: Pages remain pages; continuous mode follows the
    // current viewport (portrait vertical, landscape horizontal).
    static int restoreLayout(int stored,boolean landscape){return stored==1||stored==2?(landscape?2:1):0;}
    static boolean normalizedAnchor(double fraction){
        return Double.isFinite(fraction)&&fraction>=0&&fraction<=1;
    }
    /** A cross-axis anchor is portable only with a real normalized extent.
     * Raw pixel offsets from an old axis may never be reused on the new one. */
    static boolean canRestoreContinuousAnchor(int saved,int current,double fraction){
        return (saved==1||saved==2)&&(current==1||current==2)&&
            (saved==current||normalizedAnchor(fraction));
    }
    static int boundaryDelta(boolean horizontal,float dx,float dy,float threshold,boolean atStart,boolean atEnd){
        if(!Float.isFinite(dx)||!Float.isFinite(dy)||threshold<=0)return 0;
        float along=horizontal?dx:dy,cross=horizontal?dy:dx;
        if(Math.abs(along)<threshold||Math.abs(along)<=Math.abs(cross)*1.5f)return 0;
        if(along<0&&atEnd)return 1;
        if(along>0&&atStart)return -1;
        return 0;
    }
    /** A continuous swipe can reach a chapter edge after DOWN. Require
     * deliberate additional outward motion from a measured real edge. */
    static final class ChapterBoundaryGesture {
        final boolean horizontal;
        private final float downX,downY;
        private float startX,startY,endX,endY;
        private boolean atStart,atEnd;

        ChapterBoundaryGesture(boolean horizontal,float x,float y){
            this.horizontal=horizontal;downX=x;downY=y;
        }
        void observe(float x,float y,boolean start,boolean end){
            if(start&&!atStart){startX=x;startY=y;}
            if(end&&!atEnd){endX=x;endY=y;}
            atStart=start;atEnd=end;
        }
        int release(float x,float y,float threshold){
            int direction=boundaryDelta(horizontal,x-downX,y-downY,threshold,atStart,atEnd);
            if(direction<0)return boundaryDelta(horizontal,x-startX,y-startY,threshold,true,false);
            if(direction>0)return boundaryDelta(horizontal,x-endX,y-endY,threshold,false,true);
            return 0;
        }
    }
    /** 0=undecided, -1=reading-axis motion (never steal it), 1=metadata.
     * The same axis arbitration applies to the actual reader touch stream. */
    static int metadataGesture(boolean horizontal,float dx,float dy,float slop,float threshold){
        if(!Float.isFinite(dx)||!Float.isFinite(dy)||slop<=0||threshold<slop)return -1;
        float cross=Math.abs(horizontal?dy:dx),along=Math.abs(horizontal?dx:dy);
        if(along>=slop&&along>=cross)return -1;
        return cross>=threshold&&cross>along*1.5f?1:0;
    }
    /** Gallery pages retain both owner tap navigation and direct swipe.
     * A zoomed original or open perpendicular panel owns its viewport. */
    static boolean galleryPagingAllowed(boolean zoomed,boolean metadataOpen){
        return !zoomed&&!metadataOpen;
    }
    /** A deliberate tap outranks a larger neighbour while the tapped
     * revision is visible. Real list motion returns to viewport coverage. */
    static int galleryPriority(boolean tapped,int offset,int size,int start,int end){
        int visible=visibleExtent(-1,0,true,offset,size,start,end);
        return tapped&&visible>0?Integer.MAX_VALUE:visible;
    }
    static boolean transformOwnsMotion(boolean alreadyOwned,int pressed,float scale){
        return alreadyOwned||pressed>=2||(pressed==1&&Float.isFinite(scale)&&scale>1.01f);
    }
    /** Exact 1-based user page selection. Invalid input must not silently jump. */
    static int pageIndex(int number,int count){return number>0&&number<=count?number-1:-1;}
    /** Direct selections own progress until a real scroll. A shorter page may
     * occupy less space than a neighbour when the list clamps at its end.
     * Loading, failed and edge-only pages must never claim progress. */
    static int visibleExtent(int preferred,int index,boolean decoded,int offset,int size,int start,int end){
        if(!decoded||size<=0||start>=end||(preferred>=0&&preferred!=index))return 0;
        return (int)Math.max(0L,Math.min((long)offset+size,end)-Math.max(offset,start));
    }
    static int initialSelection(int readingPage,int anchor,int offset,double fraction){
        // A nonzero scroll offset belongs to the restored viewport, not a jump.
        return readingPage==anchor&&offset==0&&fraction<=0?readingPage:-1;
    }
    private NexusReaderPagePolicy(){}
}
