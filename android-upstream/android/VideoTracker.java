package com.smitnk.mediapipe.studio;

import android.content.Context;
import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.zip.*;
import org.json.*;
import static android.media.MediaMetadataRetriever.*;

/** Decode one sample at a time and commit a complete session only after detection. */
final class VideoTracker {
    private static final int FPS=12;
    static JSONObject process(Context context,Uri video,File work,File destination,Consumer<String> status)throws Exception{
        boolean demo=video==null;
        MediaMetadataRetriever reader=new MediaMetadataRetriever();
        JSONArray frames=new JSONArray(),times=new JSONArray();
        int detected=0;
        long duration;
        try{
            if(demo){
                File source=new File(work,"demo.mp4");
                try(InputStream in=context.getAssets().open("demo.mp4")){
                    Files.copy(in,source.toPath(),StandardCopyOption.REPLACE_EXISTING);
                }
                reader.setDataSource(source.getPath());
            }else reader.setDataSource(context,video);
            duration=Long.parseLong(reader.extractMetadata(METADATA_KEY_DURATION));
            int width=Integer.parseInt(reader.extractMetadata(METADATA_KEY_VIDEO_WIDTH));
            int height=Integer.parseInt(reader.extractMetadata(METADATA_KEY_VIDEO_HEIGHT));
            if(duration<=0||width<=0||height<=0)throw new IOException("Invalid video dimensions or duration");
            float scale=Math.min(1f,640f/Math.max(width,height));
            int w=Math.max(1,Math.round(width*scale)),h=Math.max(1,Math.round(height*scale));
            String rotation=reader.extractMetadata(METADATA_KEY_VIDEO_ROTATION);
            if("90".equals(rotation)||"270".equals(rotation)){int swap=w;w=h;h=swap;}
            int count=(int)Math.ceil(Math.min(20000,duration)*FPS/1000d);
            try(MediaPipeTracker tracker=new MediaPipeTracker(context,false)){
                for(int i=0;i<count;i++){
                    if(Thread.interrupted())throw new InterruptedException();
                    if(i%6==0)status.accept("MediaPipe Full • Frame "+(i+1)+" of "+count);
                    long us=Math.round(i*1000000d/FPS),ms=Math.round(us/1000d);
                    Bitmap bitmap=Build.VERSION.SDK_INT>=27?reader.getScaledFrameAtTime(us,OPTION_CLOSEST,w,h)
                        :reader.getFrameAtTime(us,OPTION_CLOSEST);
                    JSONArray joints=null;
                    if(bitmap!=null){
                        try{
                            if(bitmap.getConfig()!=Bitmap.Config.ARGB_8888){
                                Bitmap copy=bitmap.copy(Bitmap.Config.ARGB_8888,false);
                                bitmap.recycle();bitmap=copy;
                            }
                            joints=tracker.track(bitmap,ms,false);
                        }finally{bitmap.recycle();}
                    }
                    if(joints!=null)detected++;
                    times.put(ms);
                    frames.put(new JSONObject().put("ms",ms).put("observed",joints!=null)
                        .put("joints",joints==null?JSONObject.NULL:joints));
                }
            }
        }finally{reader.release();}
        if(detected==0)throw new IOException("No pose detected. Try a brighter video with shoulders in view.");
        JSONObject session=new JSONObject().put("mode","landmarks").put("demo",demo)
            .put("track_source","Google MediaPipe Pose Landmarker Full").put("fps",FPS)
            .put("detectedFrames",detected).put("totalFrames",frames.length())
            .put("limitedTo20Seconds",duration>20000).put("frameTimesMs",times)
            .put("coordinate_system","Y up, hip-relative metres, no global travel");
        File temp=new File(work,"motion.tmp"),preview=new File(work,"preview.tmp");
        try{
            try(ZipOutputStream zip=new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(temp)))){
                entry(zip,"session.json",session.toString());
                for(int i=0;i<frames.length();i++){
                    JSONArray joints=frames.getJSONObject(i).optJSONArray("joints");
                    if(joints!=null)entry(zip,String.format(Locale.ROOT,"keypoints3d/%06d.json",i),
                        new JSONArray().put(new JSONObject().put("id",0).put("keypoints3d",joints)).toString());
                }
                session.put("frames",frames);
                String json=session.toString();
                entry(zip,"preview.json",json);
                Files.write(preview.toPath(),json.getBytes("UTF-8"));
            }
            Files.move(temp.toPath(),destination.toPath(),StandardCopyOption.REPLACE_EXISTING);
            Files.move(preview.toPath(),new File(work,"preview.json").toPath(),StandardCopyOption.REPLACE_EXISTING);
            return session;
        }finally{temp.delete();preview.delete();}
    }
    private static void entry(ZipOutputStream zip,String path,String text)throws IOException{
        zip.putNextEntry(new ZipEntry(path));
        zip.write(text.getBytes("UTF-8"));
        zip.closeEntry();
    }
}
