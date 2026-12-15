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
    private long last=-1;

    MediaPipeTracker(Context context, boolean live){
        String model=live?"pose_landmarker_lite.task":"pose_landmarker_full.task";
        BaseOptions base=BaseOptions.builder().setModelAssetPath(model).build();
        // Synchronous VIDEO mode gives each accepted camera frame exactly one result.
        // The camera requests the next frame only after this result reaches the UI.
        detector=PoseLandmarker.createFromOptions(context,
            PoseLandmarker.PoseLandmarkerOptions.builder().setBaseOptions(base)
                .setRunningMode(RunningMode.VIDEO).setNumPoses(1)
                .setMinPoseDetectionConfidence(.4f).setMinPosePresenceConfidence(.4f)
                .setMinTrackingConfidence(.5f).build());
    }

    JSONArray track(Bitmap bitmap,long time,boolean half)throws JSONException{
        last=Math.max(last+1,time);
        try(MPImage image=new BitmapImageBuilder(bitmap).build()){
            PoseLandmarkerResult result=detector.detectForVideo(image,last);
            if(result.landmarks().isEmpty()||result.worldLandmarks().isEmpty())return null;
            List<Landmark> world=result.worldLandmarks().get(0);
            List<NormalizedLandmark> screen=result.landmarks().get(0);
            if(world.size()!=33||screen.size()!=33)return null;
            float[][] raw=new float[33][4];
            for(int i=0;i<33;i++){
                Landmark p=world.get(i);
                NormalizedLandmark q=screen.get(i);
                raw[i][0]=p.x();raw[i][1]=p.y();raw[i][2]=p.z();
                raw[i][3]=Math.min(q.presence().orElse(0f),q.visibility().orElse(0f));
            }
            return Body25.convert(raw,half);
        }
    }

    @Override public void close(){detector.close();}
}
