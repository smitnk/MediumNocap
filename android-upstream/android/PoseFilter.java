package com.smitnk.mediapipe.studio;

import org.json.*;

/** BODY25 animation copy. Leave detector measurements and SMPL inputs unchanged. */
final class PoseFilter {
    // Estimate limb vectors in parent space. A missing wrist follows its elbow.
    private static final int[] parent={1,-1,-1,2,3,-1,5,6,-1,-1,9,10,-1,12,13,1,1,1,1,14,14,14,11,11,11};
    private static final int[] order={8,1,2,5,9,12,0,3,4,6,7,10,11,13,14,15,16,17,18,19,20,21,22,23,24};
    private final double[][] state=new double[25][3];
    private final long[] seen=new long[25];
    private final boolean[] valid=new boolean[25];
    private long last=-1;
    private JSONArray held;
    private long tracked=-1000;

    JSONArray sample(JSONArray raw,long time)throws JSONException{
        long dt=last<0?80:Math.max(1,time-last);
        last=time;
        if(raw==null||raw.length()!=25||(!good(raw,1)&&!(good(raw,2)&&good(raw,5)))){
            return time-tracked<=420?held:null;
        }
        tracked=time;
        double[][] out=new double[25][4];
        for(int j:order){
            int p=parent[j];
            boolean fresh=valid[j] && time-seen[j]<=420;
            boolean ok=good(raw,j)&&(p<0||good(raw,p));
            if(ok){
                double[] value=new double[3];
                double dist=0,len=0;
                for(int k=0;k<3;k++){
                    value[k]=raw.getJSONArray(j).getDouble(k)-(p<0?0:raw.getJSONArray(p).getDouble(k));
                    double d=value[k]-state[j][k];
                    dist+=d*d;len+=value[k]*value[k];
                }
                dist=Math.sqrt(dist);
                // Reject collapsed segments and impossible jumps before smoothing.
                if(p>=0 && (len<.0001||len>.95))ok=false;
                if(fresh && dist>Math.min(.65,.23+.002*dt) && time-seen[j]<210)ok=false;
                if(ok){
                    double confidence=Math.min(1,raw.getJSONArray(j).getDouble(3));
                    double tau=(j>=15?125:95)/(1+Math.min(2.5,dist*10));
                    double alpha=fresh?1-Math.exp(-Math.min(dt,150)*confidence/tau):1;
                    for(int k=0;k<3;k++)state[j][k]+=alpha*(value[k]-state[j][k]);
                    valid[j]=true;seen[j]=time;
                }
            }
            if((ok||fresh)&&(p<0||out[p][3]>0)){
                for(int k=0;k<3;k++)out[j][k]=state[j][k]+(p<0?0:out[p][k]);
                out[j][3]=ok?raw.getJSONArray(j).getDouble(3):.5;
            }
        }
        JSONArray result=new JSONArray();
        for(double[] point:out){
            JSONArray row=new JSONArray();
            for(double value:point)row.put(value);
            result.put(row);
        }
        held=result;
        return result;
    }

    private static boolean good(JSONArray points,int joint){
        JSONArray v=points.optJSONArray(joint);
        if(v==null||!(v.optDouble(3,0)>=.30))return false;
        for(int k=0;k<3;k++)if(!(Math.abs(v.optDouble(k,Double.NaN))<5))return false;
        return true;
    }

    static JSONArray track(JSONArray frames)throws JSONException{
        PoseFilter filter=new PoseFilter();
        JSONArray result=new JSONArray();
        for(int i=0;i<frames.length();i++){
            JSONObject source=frames.getJSONObject(i);
            long ms=source.getLong("ms");
            JSONArray points=filter.sample(source.optJSONArray("joints"),ms);
            result.put(new JSONObject().put("ms",ms).put("joints",points==null?JSONObject.NULL:points));
        }
        return result;
    }
}
