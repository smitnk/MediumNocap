package com.smitnk.mediapipe.studio;

/** Convert NV21 to upright, unmirrored ARGB in one pass. */
final class CameraPixels {
    private static int clamp(int channel){return Math.max(0,Math.min(255,channel>>8));}

    static void convert(byte[] data,int w,int h,int rotation,int[] pixels){
        int size=w*h;
        if(data==null||data.length<size+size/2||(w&1)!=0||(h&1)!=0)
            throw new IllegalArgumentException("Invalid camera frame");
        for(int y=0;y<h;y++){
            int uv=size+(y>>1)*w;
            for(int x=0;x<w;x++){
                int i=y*w+x;
                int l=298*Math.max(0,(data[i]&255)-16)+128;
                int v=(data[uv+(x&~1)]&255)-128;
                int u=(data[uv+(x&~1)+1]&255)-128;
                int index;
                switch(rotation){
                    case 90:index=x*h+h-1-y;break;
                    case 180:index=size-1-i;break;
                    case 270:index=(w-1-x)*h+y;break;
                    default:index=i;
                }
                pixels[index]=0xff000000|(clamp(l+409*v)<<16)|(clamp(l-100*u-208*v)<<8)|clamp(l+516*u);
            }
        }
    }
}
