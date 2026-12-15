package com.smitnk.mediapipe.studio;

import org.json.JSONArray;
import org.json.JSONException;

/** MediaPipe world landmarks (metres) to the viewer's Y-up, hip-relative BODY25. */
final class Body25 {
    // Neck and mid-hip use pairs. MediaPipe has no independent little toes.
    private static final int[] SOURCE={0,11,12,14,16,11,13,15,23,24,26,28,23,25,27,5,2,8,7,31,-1,29,32,-1,30};

    static JSONArray convert(float[][] raw,boolean half)throws JSONException{
        JSONArray joints=new JSONArray();
        for(int j=0;j<25;j++){
            int a=SOURCE[j],b=j==1?12:j==8?24:a;
            boolean skip=a<0||half&&((j>=9&&j<=14)||j>=19);
            float score=skip?0:Math.min(raw[a][3],raw[b][3]);
            if(j==1&&!(score>=.30f))return null;
            JSONArray point=new JSONArray();
            if(score>=.30f){
                for(int k=0;k<3;k++){
                    double value=(raw[a][k]+raw[b][k]-(raw[23][k]+raw[24][k]))*.5;
                    if(!Double.isFinite(value))return null;
                    point.put(k==0?value:-value);
                }
                point.put(score);
            }else point.put(0).put(0).put(0).put(0);
            joints.put(point);
        }
        return joints;
    }

    static boolean foreshortened(JSONArray pose)throws JSONException{
        double y=pose.getJSONArray(1).getDouble(1);
        return y<.16&&y>-.32&&pose.getJSONArray(8).getDouble(3)>=.3;
    }

    static boolean inverted(JSONArray pose)throws JSONException{
        if(pose==null||pose.getJSONArray(1).getDouble(1)>-.18||
           pose.getJSONArray(8).getDouble(3)<.5)return false;
        // A downward-facing torso alone may just mean the person is bending.
        for(int knee:new int[]{10,13}){
            JSONArray joint=pose.getJSONArray(knee);
            if(joint.getDouble(3)>=.45&&joint.getDouble(1)>.10)return true;
        }
        return false;
    }
}
