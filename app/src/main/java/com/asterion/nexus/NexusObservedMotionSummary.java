package com.asterion.nexus;

/** Fixed spatial readback of independent adjacent video observations. This
 * stores only aggregate measurements, never frames, generated semantic labels,
 * or an assessment of liking. A decoded sample is not a full motion track. */
final class NexusObservedMotionSummary {
    private long pairs;
    private double motion, motionSquared, changed, lum, contrast, saturation, edges;
    private static double luma(int p){return (0.2126*((p>>>16)&255)+0.7152*((p>>>8)&255)+0.0722*(p&255))/255.0;}
    void add(int[] before,int[] after,int width,int height){
        if(width<2||height<2||before.length!=Math.multiplyExact(width,height)||before.length!=after.length)throw new IllegalArgumentException("Incomplete sample");
        double delta=0, activity=0, brightness=0, second=0, chroma=0, edge=0;
        for(int i=0;i<after.length;i++){
            double a=luma(before[i]),b=luma(after[i]);double d=Math.abs(a-b);delta+=d;if(d>=0.1)activity++;
            brightness+=b;second+=b*b;
            int r=(after[i]>>>16)&255,g=(after[i]>>>8)&255,bl=after[i]&255;
            chroma+=(Math.max(r,Math.max(g,bl))-Math.min(r,Math.min(g,bl)))/255.0;
            if(i%width!=0)edge+=Math.abs(b-luma(after[i-1]));
            if(i>=width)edge+=Math.abs(b-luma(after[i-width]));
        }
        double n=after.length;double m=delta/n;motion+=m;motionSquared+=m*m;changed+=activity/n;
        lum+=brightness/n;contrast+=Math.sqrt(Math.max(0,second/n-(brightness/n)*(brightness/n)));
        saturation+=chroma/n;edges+=edge/((long)(width-1)*height+(long)(height-1)*width);pairs++;
    }
    double[] finish(){
        if(pairs==0)throw new IllegalStateException("No observed video pairs");
        double m=motion/pairs;return new double[]{m,Math.sqrt(Math.max(0,motionSquared/pairs-m*m)),changed/pairs,lum/pairs,contrast/pairs,saturation/pairs,edges/pairs};
    }
}
