package com.openlocal.office.core;

/** Quantize decoded display working sets, never the persistent source
 * derivative. The sample retains at least the requested longest dimension
 * where the original derivative provides it. */
final class FgPreviewDisplayPolicy {
    static int edge(int requested,int maximum){
        if(requested<=0||requested>=maximum)return 0;
        int quantized=(int)Math.min(maximum,((Math.max(128L,requested)+127L)/128L)*128L);
        return quantized>=maximum?0:quantized;
    }
    static int sample(int width,int height,int target){
        if(width<=0||height<=0||target<=0)return 1;
        int largest=Math.max(width,height),sample=1;
        while((long)largest/(2L*sample)>=target)sample*=2;
        return sample;
    }
}
