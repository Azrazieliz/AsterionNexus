package com.openlocal.office.core;

/** Pure pixel-quality policy for selecting representative video posters.
 * Reject black/near-black frames but keep dark scenes with visible detail.
 * Scores apply to thumbnails only; originals are never modified. */
public final class FgVideoFrameQuality {
    private FgVideoFrameQuality(){}
    public static double score(int[] pixels){
        if(pixels==null||pixels.length==0)return -1;
        int visible=0,detail=0;
        double sum=0,square=0;
        for(int p:pixels){
            int a=(p>>>24)&255;
            int r=(p>>>16)&255,g=(p>>>8)&255,b=p&255;
            int l=((77*r+150*g+29*b)>>>8)*a/255;
            int max=Math.max(r,Math.max(g,b))*a/255;
            if(l>=20||max>=35)visible++;
            if(l>=48||max>=72)detail++;
            sum+=l;
            square+=(double)l*l;
        }
        double fraction=(double)visible/pixels.length;
        double detailFraction=(double)detail/pixels.length;
        if(fraction<.04)return -1;
        double mean=sum/pixels.length;
        double deviation=Math.sqrt(Math.max(0,square/pixels.length-mean*mean));
        return mean*.45+deviation*.70+fraction*18.0+detailFraction*8.0;
    }
}
