package com.smitnk.mediapipe.studio;
import java.nio.file.*;
import org.json.*;
public final class PoseTest {
    static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
    public static void main(String[] args)throws Exception{
        float[][] raw=new float[33][4];
        for(int i=0;i<33;i++)raw[i]=new float[]{i*.01f,i*.02f,i*.03f,.99f};
        JSONArray body=Body25.convert(raw,false);
        check(body.length()==25&&body.getJSONArray(8).getDouble(1)==0,"hip origin");
        check(Math.abs(body.getJSONArray(1).getDouble(1)-.24)<.0001,"neck axis");
        check(body.getJSONArray(2).getDouble(0)>body.getJSONArray(5).getDouble(0),"shoulder sides");
        check(body.getJSONArray(4).getDouble(2)>0,"depth");
        check(body.getJSONArray(20).getDouble(3)==0&&body.getJSONArray(14).getDouble(3)>.9,"feet");
        check(Body25.convert(raw,true).getJSONArray(14).getDouble(3)==0,"half view legs");
        JSONArray turned=new JSONArray(body.toString());
        turned.getJSONArray(1).put(1,-.24);
        turned.getJSONArray(10).put(1,.20);
        check(Body25.foreshortened(turned)&&Body25.inverted(turned),"handstand recovery");
        turned.getJSONArray(10).put(3,.05);
        check(!Body25.inverted(turned)&&!Body25.inverted(body),"reject uncertain inversion");
        raw[16][3]=.1f;
        check(Body25.convert(raw,false).getJSONArray(4).getDouble(3)==0,"uncertain wrist");
        raw[12][3]=.2f;
        check(Body25.convert(raw,true)==null,"shoulder lost");
        byte[] nv21={16,40,60,80,100,120,(byte)140,(byte)160,-128,-128,-128,-128};
        int[] reference=new int[8],output=new int[8];
        CameraPixels.convert(nv21,4,2,0,reference);
        check(reference[0]==0xff000000&&reference[7]>reference[0],"camera levels");
        int[][] mapping={{4,0,5,1,6,2,7,3},{7,6,5,4,3,2,1,0},{3,7,2,6,1,5,0,4}};
        for(int turn=1;turn<=3;turn++){
            CameraPixels.convert(nv21,4,2,turn*90,output);
            for(int i=0;i<8;i++)check(output[i]==reference[mapping[turn-1][i]],"rotation "+turn);
        }
        JSONArray track=new JSONObject(new String(Files.readAllBytes(Paths.get("tests/walk.json")),"UTF-8")).getJSONArray("frames");
        JSONArray first=track.getJSONObject(0).getJSONArray("joints");
        String original=first.toString();
        PoseFilter f=new PoseFilter();
        JSONArray stable=f.sample(first,0);
        check(f.sample(null,80)!=null,"one missing frame should hold");
        JSONArray bad=new JSONArray(original);
        bad.getJSONArray(3).put(3,0);
        bad.getJSONArray(7).put(0,5);
        JSONArray fixed=f.sample(bad,160);
        check(fixed.getJSONArray(3).getDouble(3)>.3,"dropped elbow");
        check(Math.abs(fixed.getJSONArray(7).getDouble(0)-stable.getJSONArray(7).getDouble(0))<.04,"wrist teleport");
        check(f.sample(null,900)==null,"lost person");
        check(first.toString().equals(original),"raw input mutated");
        JSONArray repaired=PoseFilter.track(track);
        double dx=0;
        for(int i=1;i<repaired.length();i++)
            dx=Math.max(dx,Math.abs(repaired.getJSONObject(i).getJSONArray("joints").getJSONArray(4).getDouble(2)-stable.getJSONArray(4).getDouble(2)));
        check(dx>.12,"walk was frozen");
        System.out.println("Dropout, outlier, long loss, raw preservation and walk passed, wrist travel "+dx);
    }
}
