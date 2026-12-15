package com.smitnk.mediapipe.studio;

import android.content.Context;
import android.graphics.Bitmap;
import com.google.mediapipe.framework.image.BitmapImageBuilder;
import com.google.mediapipe.framework.image.MPImage;
import com.google.mediapipe.tasks.components.containers.Landmark;
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark;
import com.google.mediapipe.tasks.core.BaseOptions;
import com.google.mediapipe.tasks.vision.core.RunningMode;
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker;
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarkerResult;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;

/** One temporal tracker per stream. Called serially from a background worker. */
final class MediaPipeTracker implements AutoCloseable {
    private final PoseLandmarker detector;
    private final Context context;
    private final BaseOptions base;
    private PoseLandmarker recovery;
    private long last=-1, lastRecovery=-1000;
    private int invertedMisses;

    MediaPipeTracker(Context context, boolean live){
        String model=live?"pose_landmarker_lite.task":"pose_landmarker_full.task";
        this.context=context.getApplicationContext();
        base=BaseOptions.builder().setModelAssetPath(model).build();
        // Synchronous VIDEO mode gives each accepted camera frame exactly one result.
        // The camera requests the next frame only after this result reaches the UI.
        detector=create(RunningMode.VIDEO);
    }

    private PoseLandmarker create(RunningMode mode){
        return PoseLandmarker.createFromOptions(context,
            PoseLandmarker.PoseLandmarkerOptions.builder().setBaseOptions(base)
                .setRunningMode(mode).setNumPoses(1)
                .setMinPoseDetectionConfidence(.4f).setMinPosePresenceConfidence(.4f)
                .setMinTrackingConfidence(.5f).build());
    }

    JSONArray track(Bitmap bitmap,long time,boolean half)throws JSONException{
        last=Math.max(last+1,time);
        try(MPImage image=new BitmapImageBuilder(bitmap).build()){
            JSONArray pose=map(detector.detectForVideo(image,last),half,false);
            if(half)return pose;
            // The temporal crop can follow a bent torso and lose the legs during
            // inversion. Ask a fresh detector only on ambiguous full-body frames.
            boolean retry=pose==null ? last-lastRecovery>=300 : Body25.foreshortened(pose);
            if(!retry&&invertedMisses==0)return pose;
            lastRecovery=last;
            if(recovery==null)recovery=create(RunningMode.IMAGE);
            android.graphics.Matrix matrix=new android.graphics.Matrix();
            matrix.setRotate(180);
            Bitmap rotated=Bitmap.createBitmap(bitmap,0,0,bitmap.getWidth(),bitmap.getHeight(),matrix,false);
            JSONArray candidate;
            try(MPImage other=new BitmapImageBuilder(rotated).build()){
                candidate=map(recovery.detect(other),false,true);
            }finally{rotated.recycle();}
            if(Body25.inverted(candidate)){
                invertedMisses=2;
                return candidate;
            }
            // Give the animation filter a short gap instead of one contradictory
            // upright frame if the alternate detector momentarily drops the legs.
            if(invertedMisses>0){
                invertedMisses--;
                if(pose==null||Body25.foreshortened(pose))return null;
                invertedMisses=0;
            }
            return pose;
        }
    }

    private static JSONArray map(PoseLandmarkerResult result,boolean half,boolean rotated)throws JSONException{
        if(result.landmarks().isEmpty()||result.worldLandmarks().isEmpty())return null;
        List<Landmark> world=result.worldLandmarks().get(0);
        List<NormalizedLandmark> screen=result.landmarks().get(0);
        if(world.size()!=33||screen.size()!=33)return null;
        float[][] raw=new float[33][4];
        for(int i=0;i<33;i++){
            Landmark p=world.get(i);
            NormalizedLandmark q=screen.get(i);
            raw[i][0]=rotated?-p.x():p.x();
            raw[i][1]=rotated?-p.y():p.y();
            raw[i][2]=p.z();
            raw[i][3]=Math.min(q.presence().orElse(0f),q.visibility().orElse(0f));
        }
        return Body25.convert(raw,half);
    }

    @Override public void close(){
        try{detector.close();}finally{if(recovery!=null)recovery.close();}
    }
}
