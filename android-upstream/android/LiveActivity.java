package com.smitnk.easymocap.studio;

import android.app.Activity;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.hardware.Camera;
import android.os.Bundle;
import android.util.Log;
import android.view.*;
import android.widget.*;
import org.json.JSONArray;
import org.json.JSONObject;
import android.content.Intent;
import android.os.SystemClock;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.io.*;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Camera pixels stay in memory. Request the next frame only after inference. */
@SuppressWarnings("deprecation")
public final class LiveActivity extends Activity implements TextureView.SurfaceTextureListener {
    private TextureView preview;
    private CharacterView viewer;
    private TextView status;
    private Button pilot,elf,mallow,flip,crop,record,export,rotate;
    private boolean half,exporting;
    private MotionVideo movie;
    private String rig;
    private JSONArray capture;
    private long start;
    private File saved;
    private String notice;
    private long until;
    private final Runnable limit=()->stopTake();
    private void notice(String text){
        notice=text;until=SystemClock.elapsedRealtime()+4000;status.setText(text);
    }
    private void controls(){
        boolean free=!exporting && capture==null;
        for(Button b:new Button[]{pilot,elf,mallow,crop,rotate})b.setEnabled(free);
        flip.setEnabled(free && Camera.getNumberOfCameras()>1);
        export.setEnabled(free && saved.isFile());
        record.setEnabled(!exporting);
        record.setText(capture==null?"Record":"Stop");
        crop.setText(half?"Half view":"Full view");
    }
    private int cameraId=-1, width,height,rotation;
    private Camera camera;
    private Session session;
    private boolean resumed, front;
    private JSONArray joints;
    private final ExecutorService inference=Executors.newSingleThreadExecutor();

    private int dp(int v){return Math.round(v*getResources().getDisplayMetrics().density);}
    private Button button(LinearLayout row,String text,View.OnClickListener action){
        Button b=new Button(this);
        b.setAllCaps(false);b.setText(text);b.setTextSize(13);b.setPadding(0,0,0,0);b.setMinWidth(0);b.setOnClickListener(action);
        row.addView(b,new LinearLayout.LayoutParams(0,dp(50),1));
        return b;
    }
    private int findCamera(int facing){
        Camera.CameraInfo info=new Camera.CameraInfo();
        for(int i=0;i<Camera.getNumberOfCameras();i++){
            Camera.getCameraInfo(i,info);
            if(info.facing==facing)return i;
        }
        return -1;
    }
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        LinearLayout root=new LinearLayout(this);
        root.setBackgroundColor(0xff101820);root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(10),dp(6),dp(10),dp(6));
        LinearLayout top=new LinearLayout(this);
        root.addView(top);
        saved=new File(getFilesDir(),"last-take.json");
        button(top,"Stop camera",v->{if(!exporting)finish();});
        flip=button(top,"Flip camera",v->{
            int next=findCamera(front?Camera.CameraInfo.CAMERA_FACING_BACK:Camera.CameraInfo.CAMERA_FACING_FRONT);
            if(next>=0){closeCamera();cameraId=next;openCamera();}
        });
        crop=button(top,"Full view",v->{
            half=!half;viewer.half(half);closeCamera();openCamera();controls();
            notice(half?"Half view • Keep head and waist visible":"Full view • Keep head and feet visible");
        });
        LinearLayout panes=new LinearLayout(this);
        boolean wide=getResources().getConfiguration().orientation==android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        panes.setOrientation(wide?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
        root.addView(panes,new LinearLayout.LayoutParams(-1,0,1));
        preview=new TextureView(this);
        preview.setOpaque(false);
        panes.addView(preview,new LinearLayout.LayoutParams(wide?0:-1,wide?-1:0,1));
        viewer=new CharacterView(this);
        viewer.liveMode();
        panes.addView(viewer,new LinearLayout.LayoutParams(wide?0:-1,wide?-1:0,1));
        status=new TextView(this);status.setTextColor(0xff71e4ce);status.setGravity(Gravity.CENTER);
        status.setText("Starting offline camera…");root.addView(status,new LinearLayout.LayoutParams(-1,dp(44)));
        LinearLayout rigs=new LinearLayout(this);root.addView(rigs);
        mallow=button(rigs,"Mallow",v->select("Mallow"));
        pilot=button(rigs,"Sky Pilot",v->select("Sky_Pilot"));
        elf=button(rigs,"Elf",v->select("elf_character"));
        rotate=button(rigs,"Rotate",v->viewer.rotate());
        LinearLayout tools=new LinearLayout(this);root.addView(tools);
        record=button(tools,"Record",v->{
            if(capture!=null){stopTake();return;}
            if(!viewer.loaded()){notice("Waiting for character");return;}
            if(joints==null){notice("Waiting for a person. Step into frame.");return;}
            capture=new JSONArray();
            start=SystemClock.elapsedRealtime();
            append(joints);
            status.postDelayed(limit,60000);
            controls();
        });
        export=button(tools,"Export MP4",v->{
            if(!viewer.loaded()){notice("Wait for the character to finish loading");return;}
            exporting=true;
            closeCamera();
            viewer.setEnabled(false);
            controls();
            setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LOCKED);
            status.setText("Preparing MP4…");
            inference.execute(()->{
                try{
                    JSONObject take=new JSONObject(new String(Files.readAllBytes(saved.toPath()),"UTF-8"));
                    runOnUiThread(()->{
                        if(isFinishing()||isDestroyed())return;
                        movie=new MotionVideo(this,viewer);
                        movie.save(take,status::setText,this::finishMovie);
                    });
                }catch(Exception e){runOnUiThread(()->finishMovie("Unable to read the take"));}
            });
        });
        setContentView(root);
        half=state!=null&&state.getBoolean("half");
        viewer.half(half);
        select(state==null?"Mallow":state.getString("rig","Mallow"));
        controls();
        int selfie=findCamera(Camera.CameraInfo.CAMERA_FACING_FRONT);
        int back=findCamera(Camera.CameraInfo.CAMERA_FACING_BACK);
        cameraId=state==null?(selfie>=0?selfie:back):state.getInt("camera",-1);
        flip.setEnabled(selfie>=0 && back>=0);
        preview.setSurfaceTextureListener(this);
    }

    private void select(String name){
        rig=name;
        for(Button b:new Button[]{pilot,elf,mallow})b.setTextColor(0xffffffff);
        ("Mallow".equals(name)?mallow:"Sky_Pilot".equals(name)?pilot:elf).setTextColor(0xff71e4ce);
        viewer.select(name,joints);
    }
    private void append(JSONArray points){
        if(capture==null)return;
        long elapsed=Math.min(60000,SystemClock.elapsedRealtime()-start);
        try{
            capture.put(new JSONObject().put("ms",elapsed)
                .put("joints",points==null?JSONObject.NULL:points));
            status.setText("Recording  "+(elapsed/1000)+" / 60 s"+(points==null?" • Tracking lost":""));
        }catch(org.json.JSONException e){throw new IllegalStateException(e);}
    }
    private void stopTake(){
        if(capture==null)return;
        status.removeCallbacks(limit);
        JSONArray frames=capture;capture=null;
        try{
            if(frames.length()<2){notice("Too short. Hold the pose longer.");return;}
            JSONObject take=new JSONObject().put("duration",Math.min(60000,SystemClock.elapsedRealtime()-start))
                .put("frames",frames).put("filtered",true).put("mirror",front).put("half",half);
            File temp=new File(getFilesDir(),"take.tmp");
            Files.write(temp.toPath(),take.toString().getBytes("UTF-8"));
            Files.move(temp.toPath(),saved.toPath(),StandardCopyOption.REPLACE_EXISTING);
            notice("Take ready • Choose a character and export MP4");
        }catch(Exception e){notice("Could not save take. Check free space.");}
        finally{controls();}
    }
    private void finishMovie(String message){
        if(isDestroyed())return;
        exporting=false;movie=null;viewer.setEnabled(true);controls();
        openCamera();notice(message);
        Toast.makeText(this,message,Toast.LENGTH_LONG).show();
        setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
    }
    @Override public void onBackPressed(){
        if(exporting)Toast.makeText(this,"Please wait for export to finish",Toast.LENGTH_SHORT).show();
        else super.onBackPressed();
    }
    @Override protected void onActivityResult(int code,int result,Intent data){
        super.onActivityResult(code,result,data);
        if(code==MotionVideo.SAVE_COPY && movie!=null)
            movie.destination(result==RESULT_OK && data!=null?data.getData():null);
    }
    @Override protected void onSaveInstanceState(Bundle state){
        state.putString("rig",rig);
        state.putBoolean("half",half);state.putInt("camera",cameraId);
        super.onSaveInstanceState(state);
    }
    private void fit(){
        int w=preview.getWidth(),h=preview.getHeight();
        if(w==0||h==0||width==0)return;
        float aspect=rotation%180==0?(float)width/height:(float)height/width;
        float ratio=aspect*h/w;
        Matrix m=new Matrix();
        m.setScale(Math.min(1,ratio),Math.min(1,1/ratio),w/2f,h/2f);
        preview.setTransform(m);
    }
    private void openCamera(){
        if(exporting||!resumed||camera!=null||!preview.isAvailable())return;
        if(cameraId<0){status.setText("No camera available. Use MP4 instead.");return;}
        try{
            Camera.CameraInfo info=new Camera.CameraInfo();
            Camera.getCameraInfo(cameraId,info);
            front=info.facing==Camera.CameraInfo.CAMERA_FACING_FRONT;
            // Android mirrors the front preview, but returns unmirrored NV21.
            viewer.setScaleX(front?-1f:1f);
            int display=getWindowManager().getDefaultDisplay().getRotation()*90;
            rotation=(info.orientation+(front?display:360-display))%360;
            camera=Camera.open(cameraId);
            camera.setErrorCallback((code,c)->{if(c==camera)fail("Camera disconnected. Reopen live mode.");});
            Camera.Parameters params=camera.getParameters();
            Camera.Size best=null;
            int score=Integer.MAX_VALUE;
            for(Camera.Size size:params.getSupportedPreviewSizes()){
                int d=Math.abs(size.width-640)+Math.abs(size.height-480);
                if(d<score){best=size;score=d;}
            }
            if(best==null)throw new IOException("No preview sizes");
            width=best.width;height=best.height;
            params.setPreviewSize(width,height);
            params.setPreviewFormat(ImageFormat.NV21);
            camera.setParameters(params);
            camera.setDisplayOrientation(front?(360-rotation)%360:rotation);
            camera.setPreviewTexture(preview.getSurfaceTexture());
            fit();
            camera.startPreview();
            if(SystemClock.elapsedRealtime()>until)status.setText("Loading offline pose detector…");
            session=new Session(width,height,rotation);
            session.request();
        }catch(Exception e){
            Log.e("UpstreamEasyMocap","Camera open failed",e);
            fail("Can't access camera. Check permission or close other camera apps.");
        }
    }
    private void fail(String message){closeCamera();status.setText(message);}
    private void closeCamera(){
        if(session!=null){session.stop();session=null;}
        if(camera!=null){
            Camera old=camera;camera=null;
            try{old.setOneShotPreviewCallback(null);old.stopPreview();}
            catch(RuntimeException ignored){}finally{old.release();}
        }
        stopTake();
        joints=null;
        if(viewer!=null&&!exporting)viewer.pose(null);
    }

    private final class Session {
        final int w,h,degrees;
        volatile boolean closed;
        volatile Process process;
        BufferedReader results;
        OutputStream input;
        boolean first=true;
        final PoseFilter filter=new PoseFilter();
        Session(int w,int h,int degrees){this.w=w;this.h=h;this.degrees=degrees;}
        void request(){
            if(closed||camera==null)return;
            camera.setOneShotPreviewCallback((data,c)->{
                if(!closed&&camera==c)inference.execute(()->track(data));
            });
        }
        void stop(){
            closed=true;
            Process p=process;
            if(p!=null)p.destroy();
        }
        void track(byte[] data){
            if(closed)return;
            try{
                if(process==null){
                    process=MainActivity.runtime(LiveActivity.this,Arrays.asList(
                        "/work/live.py","/opt/studio-assets",""+w,""+h,""+degrees,half?"half":"full"))
                        .redirectErrorStream(true).start();
                    if(closed){process.destroy();return;}
                    input=process.getOutputStream();
                    results=new BufferedReader(new InputStreamReader(process.getInputStream()));
                }
                int n=w*h*3/2;
                if(data==null||data.length<n)throw new IOException("Short camera buffer");
                input.write(data,0,n);input.flush();
                String line;
                do{
                    line=results.readLine();
                    if(line==null)throw new IOException("Pose detector stopped");
                }while(!line.startsWith("POSE "));
                JSONArray pose=line.equals("POSE null")?null:new JSONArray(line.substring(5));
                long now=SystemClock.elapsedRealtime();
                JSONArray stable=filter.sample(pose,now);
                runOnUiThread(()->{
                    if(closed)return;
                    if(first){
                        Log.i("UpstreamEasyMocap","LIVE_FRAME "+(front?"front":"back"));
                        first=false;
                    }
                    joints=stable;
                    if(stable!=null)viewer.pose(stable);
                    append(stable);
                    String label=stable==null?(half?"Show head, shoulders and waist":"Step back so your whole body is visible"):"Tracking • Offline";
                    if(capture==null && SystemClock.elapsedRealtime()>until && !label.contentEquals(status.getText()))status.setText(label);
                    request();
                });
            }catch(Exception e){
                if(!closed)Log.e("UpstreamEasyMocap","Live inference failed",e);
                runOnUiThread(()->{if(!closed)fail("Tracking stopped. Reopen live camera to retry.");});
            }
        }
    }

    @Override protected void onResume(){super.onResume();resumed=true;openCamera();}
    @Override protected void onPause(){resumed=false;closeCamera();super.onPause();}
    @Override protected void onDestroy(){
        inference.shutdownNow();
        ((ViewGroup)viewer.getParent()).removeView(viewer);viewer.destroy();
        super.onDestroy();
    }
    public void onSurfaceTextureAvailable(SurfaceTexture t,int w,int h){openCamera();}
    public void onSurfaceTextureSizeChanged(SurfaceTexture t,int w,int h){fit();}
    public boolean onSurfaceTextureDestroyed(SurfaceTexture t){closeCamera();return true;}
    public void onSurfaceTextureUpdated(SurfaceTexture t){}
}
