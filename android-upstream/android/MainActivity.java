package com.smitnk.mediapipe.studio;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import org.json.JSONObject;
import android.widget.*;
import android.view.View;
import android.util.Log;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;

public final class MainActivity extends Activity {
    private static final int VIDEO=4, SAVE_STUDIO=5;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final List<Button> controls=new ArrayList<>();
    private TextView status;
    private File job;
    private Button process, export, play, orbit;
    private ScrollView scroll;
    private LinearLayout previewPanel;
    private TextView videoLabel, summary, timeline;
    private ProgressBar busy;
    private MotionView motion;
    private CharacterView character;
    private org.json.JSONArray frames;
    private Button skeleton, pilot, elf, mallow, saveMovie;
    private MotionVideo movie;
    private SeekBar seek;
    private Uri video;
    private File studioZip;
    private int currentFrame;
    private boolean playing;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private volatile boolean disposed;
    private static final int BG=0xff10151b, CARD=0xff1b2631, TEXT=0xffedf5fa, DIM=0xffaebdca, ACCENT=0xff71e4ce;

    private final Runnable player=new Runnable(){
        @Override public void run(){
            if(!playing||motion.count()<2)return;
            seek.setProgress((currentFrame+1)%motion.count());
            ui.postDelayed(this,motion.interval(currentFrame));
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        job=new File(getFilesDir(),"work");
        studioZip=new File(job,"MediumNocap-motion.zip");
        job.mkdirs();
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        scroll=new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setFillViewport(true);
        LinearLayout screen=column();
        screen.setPadding(dp(16),dp(12),dp(16),dp(22));
        scroll.addView(screen);
        label(screen,"MEDIUMNOCAP  /  OFFLINE STUDIO",12,ACCENT,true);
        label(screen,"Capture motion",29,TEXT,true);
        label(screen,"Google MediaPipe • One person • Fully offline",14,DIM,false);

        primary(add(screen,"Live camera",v->{
            if(checkSelfPermission(android.Manifest.permission.CAMERA)==android.content.pm.PackageManager.PERMISSION_GRANTED)
                openLive();
            else requestPermissions(new String[]{android.Manifest.permission.CAMERA},100);
        }));
        LinearLayout input=card(screen);
        label(input,"1  •  Choose a video",18,TEXT,true);
        videoLabel=label(input,"No video selected",13,DIM,false);
        LinearLayout inputRow=row(input);
        Button open=add(inputRow,"Import MP4",v->pick(VIDEO));
        primary(open);
        add(inputRow,"Run demo",v->submit(()->processVideo(true)));
        label(input,"Up to the first 20 seconds. For best results, keep the whole body in frame.",12,DIM,false);

        LinearLayout processing=card(screen);
        label(processing,"2  •  Process offline",18,TEXT,true);
        label(processing,"Pose Landmarker Full for video • Lite for live camera",13,DIM,false);
        process=add(processing,"Process offline",v->submit(()->processVideo(false)));
        primary(process);
        busy=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        busy.setIndeterminate(true);
        busy.setVisibility(View.GONE);
        processing.addView(busy,new LinearLayout.LayoutParams(-1,dp(6)));
        status=label(processing,"Import a clip or tap Run demo to try it without files.",13,DIM,false);

        previewPanel=card(screen);
        label(previewPanel,"3  •  Preview and export",18,TEXT,true);
        summary=label(previewPanel,"No processed clip yet",13,DIM,false);
        LinearLayout rigs=row(previewPanel);
        skeleton=add(rigs,"Skeleton",v->selectRig(null));
        mallow=add(rigs,"Mallow",v->selectRig("Mallow"));
        pilot=add(rigs,"Sky Pilot",v->selectRig("Sky_Pilot"));
        elf=add(rigs,"Elf",v->selectRig("elf_character"));
        primary(skeleton);
        motion=new MotionView(this);
        motion.setContentDescription("Motion preview. Drag to rotate.");
        previewPanel.addView(motion,new LinearLayout.LayoutParams(-1,dp(230)));
        seek=new SeekBar(this);
        seek.setContentDescription("Motion timeline");
        previewPanel.addView(seek);
        timeline=label(previewPanel,"0:00",13,DIM,false);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onStartTrackingTouch(SeekBar bar){stopPlayback();}
            public void onStopTrackingTouch(SeekBar bar){}
            public void onProgressChanged(SeekBar bar,int f,boolean user){
                currentFrame=f;motion.frame(f);if(character!=null)character.pose(points());timeline.setText(motion.timeLabel(f));
            }
        });
        LinearLayout playerControls=row(previewPanel);
        play=add(playerControls,"Play",v->togglePlayback());
        orbit=add(playerControls,"Rotate view",v->{if(character==null)motion.rotate();else character.rotate();});
        export=add(previewPanel,"Export motion ZIP",v->saveTo(SAVE_STUDIO,"MediumNocap-motion.zip"));
        primary(export);
        saveMovie=add(previewPanel,"Export character MP4",v->exportCharacter());
        saveMovie.setVisibility(View.GONE);
        label(previewPanel,"The ZIP includes timestamped, hip-relative BODY25 joints in metres.",12,DIM,false);
        setContentView(scroll);
        File existing=new File(job,"preview.json");
        if(existing.isFile()&&studioZip.isFile()){
            try{showPreview(new JSONObject(new String(Files.readAllBytes(existing.toPath()),java.nio.charset.StandardCharsets.UTF_8)));}
            catch(Exception e){Log.w("MediumNocap","Could not restore preview",e);}
        }
        refresh(true);
    }

    private int dp(int n){return (int)(n*getResources().getDisplayMetrics().density+.5f);}
    private LinearLayout column(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);return l;}
    private GradientDrawable background(int color,int rounded){
        GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(rounded));return d;
    }
    private LinearLayout row(LinearLayout parent){
        LinearLayout r=new LinearLayout(this);r.setOrientation(LinearLayout.HORIZONTAL);parent.addView(r);return r;
    }
    private LinearLayout card(LinearLayout parent){
        LinearLayout l=column();
        l.setBackground(background(CARD,16));
        l.setPadding(dp(13),dp(10),dp(13),dp(10));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);
        lp.topMargin=dp(11);parent.addView(l,lp);return l;
    }
    private TextView label(LinearLayout parent,String content,int size,int color,boolean strong){
        TextView t=new TextView(this);t.setText(content);t.setTextColor(color);t.setTextSize(size);
        t.setPadding(0,dp(2),0,dp(4));if(strong)t.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        parent.addView(t,new LinearLayout.LayoutParams(-1,-2));return t;
    }
    private Button add(LinearLayout parent,String text,View.OnClickListener action){
        Button b=new Button(this);b.setText(text);b.setAllCaps(false);b.setTextSize(13);
        b.setMinHeight(dp(45));b.setOnClickListener(action);b.setTextColor(TEXT);
        b.setBackground(background(0xff304253,11));
        LinearLayout.LayoutParams lp=parent.getOrientation()==LinearLayout.HORIZONTAL?
            new LinearLayout.LayoutParams(0,-2,1):new LinearLayout.LayoutParams(-1,-2);
        lp.setMargins(dp(2),dp(4),dp(2),dp(4));parent.addView(b,lp);controls.add(b);return b;
    }
    private void primary(Button button){button.setBackground(background(ACCENT,11));button.setTextColor(BG);}
    private interface Work {void run() throws Exception;}
    private void refresh(boolean enabled){
        for(Button b:controls)b.setEnabled(enabled);
        process.setEnabled(enabled&&video!=null);
        export.setEnabled(enabled&&studioZip.isFile());
        play.setEnabled(enabled&&motion.count()>1);
        for(Button button:new Button[]{skeleton,pilot,elf,mallow})button.setEnabled(enabled&&motion.count()>0);
        orbit.setEnabled(enabled&&motion.count()>0);
        seek.setEnabled(enabled&&motion.count()>1);
        for(Button b:controls)b.setAlpha(b.isEnabled()?1f:.42f);
        busy.setVisibility(enabled?View.GONE:View.VISIBLE);
    }
    private void submit(Work action){
        stopPlayback();refresh(false);
        worker.submit(()->{
            try {action.run();}
            catch(Exception | LinkageError ex){Log.e("MediumNocap","Task failed",ex);show("Couldn’t finish: "+ex.getMessage());}
            finally {runOnUiThread(()->{if(!disposed)refresh(true);});}
        });
    }
    private void show(String message){
        Log.i("MediumNocap",message);
        runOnUiThread(()->{if(!disposed)status.setText(message);});
    }
    private void pick(int selection){
        Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE).setType("video/mp4");
        i.putExtra(DocumentsContract.EXTRA_INITIAL_URI,
            Uri.parse("content://com.android.externalstorage.documents/document/primary%3ADownload"));
        startActivityForResult(i,selection);
    }
    private void saveTo(int which,String file){
        Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/zip").putExtra(Intent.EXTRA_TITLE,file);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.putExtra(DocumentsContract.EXTRA_INITIAL_URI,
            Uri.parse("content://com.android.externalstorage.documents/document/primary%3ADownload"));
        startActivityForResult(i,which);
    }
    private String name(Uri uri){
        try(Cursor c=getContentResolver().query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){
            if(c!=null&&c.moveToFirst()&&c.getString(0)!=null)return c.getString(0);
        }catch(Exception ignored){}
        return "Selected file";
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request==MotionVideo.SAVE_COPY){
            if(movie!=null)movie.destination(result==RESULT_OK&&data!=null?data.getData():null);
            return;
        }
        if(result!=RESULT_OK||data==null||data.getData()==null)return;
        Uri chosen=data.getData();
        if(request==VIDEO){video=chosen;videoLabel.setText(name(video));show("Video selected. Tap Process offline.");}
        if(request==SAVE_STUDIO){submit(()->{
            try(OutputStream out=getContentResolver().openOutputStream(chosen,"w")){
                if(out==null)throw new IOException("Cannot open export location");
                Files.copy(studioZip.toPath(),out);
            }
            Log.i("MediumNocap","STUDIO_EXPORT_SAVED");
            show("Motion ZIP saved.");
        });return;}
        refresh(true);
    }
    private org.json.JSONArray points(){
        JSONObject frame=frames==null?null:frames.optJSONObject(currentFrame);
        return frame==null?null:frame.optJSONArray("joints");
    }
    private void releaseCharacter(){
        if(character!=null){
            previewPanel.removeView(character);
            character.destroy();
            character=null;
        }
        motion.setVisibility(View.VISIBLE);
    }
    private void selectRig(String name){
        if(name==null)releaseCharacter();
        else{
            try{
                if(character==null){
                    character=new CharacterView(this);
                    previewPanel.addView(character,previewPanel.indexOfChild(motion)+1,
                        new LinearLayout.LayoutParams(-1,dp(230)));
                    motion.setVisibility(View.GONE);
                }
                character.select(name,points());
            }catch(RuntimeException e){
                releaseCharacter();
                show("Character preview needs Android System WebView. Skeleton is available.");
                name=null;
            }
        }
        for(Button b:new Button[]{skeleton,pilot,elf,mallow}){
            b.setBackground(background(0xff304253,11));b.setTextColor(TEXT);
        }
        saveMovie.setVisibility(character==null?View.GONE:View.VISIBLE);
        primary(name==null?skeleton:"Mallow".equals(name)?mallow:"Sky_Pilot".equals(name)?pilot:elf);
    }
    private void exportCharacter(){
        if(character==null||!character.loaded()){
            Toast.makeText(this,"Wait for the character to load",Toast.LENGTH_SHORT).show();return;
        }
        try{
            int last=frames.length()-1;
            JSONObject take=new JSONObject().put("frames",frames).put("filtered",true)
                .put("duration",frames.getJSONObject(last).getInt("ms")+motion.interval(last));
            stopPlayback();refresh(false);
            character.setEnabled(false);
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            movie=new MotionVideo(this,character);
            movie.save(take,timeline::setText,message->{
                movie=null;
                getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                character.setEnabled(true);character.pose(points());
                refresh(true);timeline.setText(message);
                Toast.makeText(this,message,Toast.LENGTH_LONG).show();
            });
        }catch(Exception e){refresh(true);show("Cannot export clip: "+e.getMessage());}
    }
    @Override public void onBackPressed(){
        if(movie!=null)Toast.makeText(this,"Please wait for export to finish",Toast.LENGTH_SHORT).show();
        else super.onBackPressed();
    }
    private void stopPlayback(){playing=false;ui.removeCallbacks(player);if(play!=null)play.setText("Play");}
    private void togglePlayback(){
        if(playing){stopPlayback();return;}
        playing=true;play.setText("Pause");ui.postDelayed(player,motion.interval(currentFrame));
    }
    private void showPreview(JSONObject result) throws org.json.JSONException {
        stopPlayback();
        frames=result.getJSONArray("frames");
        motion.load(frames,result.optDouble("fps",12));
        frames=PoseFilter.track(frames);
        seek.setMax(Math.max(0,motion.count()-1));
        seek.setProgress(0);currentFrame=0;motion.frame(0);timeline.setText(motion.timeLabel(0));
        if(character!=null)character.pose(points());
        summary.setText((result.optBoolean("demo")?"Demo · ":"")+"Google MediaPipe Full · "+
            result.optInt("detectedFrames")+"/"+result.optInt("totalFrames")+" frames tracked"+
            (result.optBoolean("limitedTo20Seconds")?" · first 20 s":""));
    }
    private void processVideo(boolean demo) throws Exception {
        show("Starting Google MediaPipe Full…");
        JSONObject result=VideoTracker.process(this,demo?null:video,job,studioZip,this::show);
        runOnUiThread(()->{
            if(disposed)return;
            try{
                showPreview(result);
                scroll.post(()->scroll.smoothScrollTo(0,previewPanel.getTop()));
                Log.i("MediumNocap","STUDIO_PREVIEW_READY");
                show(result.optInt("detectedFrames")+" frames tracked. Preview or export below.");
            }catch(Exception ex){show("Couldn’t open the saved preview: "+ex.getMessage());}
        });
    }

    @Override public void onRequestPermissionsResult(int code,String[] permissions,int[] grants){
        super.onRequestPermissionsResult(code,permissions,grants);
        if(code!=100)return;
        if(grants.length>0 && grants[0]==android.content.pm.PackageManager.PERMISSION_GRANTED)openLive();
        else Toast.makeText(this,"Enable Camera in app permissions to use live mode. MP4 still works.",Toast.LENGTH_LONG).show();
    }

    private void openLive(){
        startActivity(new Intent(this,LiveActivity.class));
    }
    @Override protected void onPause(){
        stopPlayback();
        super.onPause();
    }
    @Override protected void onDestroy(){
        releaseCharacter();
        disposed=true;
        stopPlayback();
        worker.shutdownNow();
        super.onDestroy();
    }
}
