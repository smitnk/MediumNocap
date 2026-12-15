package com.smitnk.easymocap.studio;
import java.nio.file.*;
import org.json.*;
public final class PoseTest {
    static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
    public static void main(String[] args)throws Exception{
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
