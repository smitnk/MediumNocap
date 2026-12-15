package com.smitnk.easymocap.studio;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Build;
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
import java.util.zip.*;

public final class MainActivity extends Activity {
    private static final int DATASET=1, MODEL=2, SAVE=3, VIDEO=4, SAVE_STUDIO=5;
    private static final long GiB=1024L*1024*1024;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final List<Button> controls=new ArrayList<>();
    private TextView status;
    private File job, guest, zip;
    private Uri dataset, model;
    private Button run, save, process, export, play, orbit, forgetModel;
    private ScrollView scroll;
    private LinearLayout advanced, previewPanel;
    private TextView videoLabel, modelLabel, summary, timeline;
    private TextView hint;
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
    private volatile Process active;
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
        guest=new File(getFilesDir(),"guest-studio-v2");
        zip=new File(job,"EasyMocap-output.zip");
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
        label(screen,"One person. Live camera or MP4. Fully offline.",14,DIM,false);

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
        modelLabel=label(processing,"Landmarks mode · no SMPL file needed",13,DIM,false);
        LinearLayout modelRow=row(processing);
        add(modelRow,"Add SMPL model",v->pick(MODEL));
        forgetModel=add(modelRow,"Remove model",v->{model=null;renderModel();refresh(true);});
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
        hint=label(previewPanel,"Landmarks export: timestamped BODY25 JSON. SMPL fit also exports BVH.",12,DIM,false);

        Button more=add(screen,"Advanced tools",v->{
            boolean show=advanced.getVisibility()!=View.VISIBLE;
            advanced.setVisibility(show?View.VISIBLE:View.GONE);
            if(show)scroll.post(()->scroll.fullScroll(View.FOCUS_DOWN));
        });
        advanced=card(screen);
        advanced.setVisibility(View.GONE);
        label(advanced,"Calibrated multi-camera",18,TEXT,true);
        label(advanced,"The original workflow remains available for a prepared dataset ZIP and trusted SMPL model.",12,DIM,false);
        add(advanced,"Choose calibrated dataset ZIP",v->pick(DATASET));
        run=add(advanced,"Run upstream multi-camera pipeline",v->submit(this::fit));
        save=add(advanced,"Save multi-camera outputs",v->saveTo(SAVE,"EasyMocap-output.zip"));
        add(advanced,"Verify upstream runtime",v->submit(this::verify));
        add(advanced,"Verify video and upstream fitting",v->submit(this::verifyStudio));
        setContentView(scroll);
        File existing=new File(job,"preview.json");
        if(existing.isFile()&&studioZip.isFile()){
            try{showPreview(new JSONObject(new String(Files.readAllBytes(existing.toPath()),java.nio.charset.StandardCharsets.UTF_8)));}
            catch(Exception e){Log.w("UpstreamEasyMocap","Could not restore preview",e);}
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
        forgetModel.setEnabled(enabled&&model!=null);
        run.setEnabled(enabled&&dataset!=null&&model!=null);
        save.setEnabled(enabled&&zip.isFile());
        for(Button b:controls)b.setAlpha(b.isEnabled()?1f:.42f);
        busy.setVisibility(enabled?View.GONE:View.VISIBLE);
    }
    private void submit(Work action){
        stopPlayback();refresh(false);
        worker.submit(()->{
            try {action.run();}
            catch(Exception ex){Log.e("UpstreamEasyMocap","Task failed",ex);show("Couldn’t finish: "+ex.getMessage());}
            finally {runOnUiThread(()->{if(!disposed)refresh(true);});}
        });
    }
    private void show(String message){
        Log.i("UpstreamEasyMocap",message);
        runOnUiThread(()->{if(!disposed)status.setText(message);});
    }
    private void pick(int selection){
        Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE).setType(selection==VIDEO?"video/mp4":"*/*");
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
    private void renderModel(){
        modelLabel.setText(model==null?"Landmarks mode · no SMPL file needed":"Upstream SMPL fit · "+name(model));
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
        if(request==DATASET){dataset=chosen;show("Dataset selected.");}
        if(request==MODEL){
            new android.app.AlertDialog.Builder(this)
                .setTitle("Use a trusted SMPL model only")
                .setMessage("Python pickle files can execute code. Only use the official licensed SMPL_NEUTRAL.pkl from a source you trust.")
                .setNegativeButton("Cancel",null)
                .setPositiveButton("Use this model",(d,w)->{model=chosen;renderModel();refresh(true);}).show();
        }
        if(request==SAVE||request==SAVE_STUDIO){submit(()->{
            try(OutputStream out=getContentResolver().openOutputStream(chosen,"w")){
                if(out==null)throw new IOException("Cannot open export location");
                Files.copy((request==SAVE?zip:studioZip).toPath(),out);
            }
            if(request==SAVE_STUDIO)Log.i("UpstreamEasyMocap","STUDIO_EXPORT_SAVED");
            show(request==SAVE?"Saved original EasyMocap outputs.":"Motion ZIP saved.");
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
        boolean smpl="smpl".equals(result.optString("mode"));
        summary.setText((result.optBoolean("demo")?"Demo · ":"")+
            (smpl?"EasyMocap fitted body":"Detected landmarks (not SMPL)")+" · "+
            result.optInt("detectedFrames")+"/"+result.optInt("totalFrames")+" frames tracked"+
            (result.optBoolean("limitedTo20Seconds")?" · first 20 s":""));
        hint.setText(smpl?"Exports BVH, SMPL JSON and detected BODY25 joints. Motion is hip-relative.":
            "Exports timestamped BODY25 positions. Add a licensed model and process again for BVH.");
    }
    private void processVideo(boolean demo) throws Exception {
        File output=new File(job,"studio-staging");
        File input=new File(job,"input.mp4");
        File modelFile=new File(job,"studio-model.pkl");
        File temporaryZip=new File(job,"studio-export.tmp");
        try{
            installRuntime();
            delete(output);
            File source=demo?new File(guest,"opt/studio-assets/demo.mp4"):input;
            if(!demo){
                show("Copying MP4 from your phone.");
                try(InputStream in=getContentResolver().openInputStream(video);OutputStream out=new FileOutputStream(input)){
                    copy(in,out,512L*1024*1024);
                }
            }
            List<String> args=new ArrayList<>(Arrays.asList("video",
                demo?"/opt/studio-assets/demo.mp4":"/work/input.mp4","/work/studio-staging","/opt/studio-assets"));
            if(!source.isFile())throw new IOException("The MP4 could not be read");
            if(demo)args.add("--demo");
            if(!demo&&model!=null){
                try(InputStream in=getContentResolver().openInputStream(model);OutputStream out=new FileOutputStream(modelFile)){
                    copy(in,out,128L*1024*1024);
                }
                Collections.addAll(args,"--model","/work/studio-model.pkl");
            }
            upstream(args.toArray(new String[0]));
            File preview=new File(output,"preview.json");
            JSONObject result=new JSONObject(new String(Files.readAllBytes(preview.toPath()),java.nio.charset.StandardCharsets.UTF_8));
            try(ZipOutputStream out=new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(temporaryZip)))){
                zipFiles(output,output,out);
            }
            Files.move(temporaryZip.toPath(),studioZip.toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            Files.copy(preview.toPath(),new File(job,"preview.json").toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            runOnUiThread(()->{
                if(disposed)return;
                try{showPreview(result);scroll.post(()->scroll.smoothScrollTo(0,previewPanel.getTop()));}
                catch(Exception ex){show("Couldn’t open the saved preview: "+ex.getMessage());}
            });
            Log.i("UpstreamEasyMocap","STUDIO_PREVIEW_READY");
            show(result.optInt("detectedFrames")+" frames tracked. Preview or export below.");
        }finally{input.delete();modelFile.delete();temporaryZip.delete();delete(output);}
    }

    private void verifyStudio() throws Exception {
        installRuntime();
        show("Testing MP4 processing and original fitting with an artificial model.");
        File evidence=new File(job,"studio-fit-evidence.json");
        Files.deleteIfExists(evidence.toPath());
        upstream("verify-video","/opt/studio-assets","/work/studio-fit-evidence.json");
        show("STUDIO_FIT_VERIFIED · The test MP4 produced upstream SMPL parameters and BVH.");
    }

    private void installRuntime() throws Exception {
        File marker=new File(guest,".ready");
        if(marker.isFile())return;
        delete(guest);
        if(!guest.mkdirs())throw new IOException("Cannot create runtime directory");
        show("Extracting bundled CPU runtime. Keep the app open.");
        // Tar is a build-generated APK asset, not user input.
        File tar=new File(getCacheDir(),"upstream-runtime.tar.gz");
        try {
            try(InputStream in=getAssets().open("guest.tar.gz"); OutputStream out=new FileOutputStream(tar)){
                copy(in,out,2*GiB);
            }
            command(new ProcessBuilder("/system/bin/toybox","tar","-xzf",tar.getPath(),"-C",guest.getPath()));
            if(!new File(guest,"opt/run_upstream.py").isFile())throw new IOException("Missing upstream runtime entry point");
            if(!marker.createNewFile())throw new IOException("Cannot mark runtime ready");
        } finally {tar.delete();}
    }

    private void verify() throws Exception {
        installRuntime();
        show("Running original EasyMocap triangulation and optimizer on CPU.");
        File evidence=new File(job,"evidence.json");
        Files.deleteIfExists(evidence.toPath());
        upstream("verify","/work/evidence.json");
        String report=new String(Files.readAllBytes(evidence.toPath()),java.nio.charset.StandardCharsets.UTF_8);
        show("UPSTREAM_VERIFIED\n"+report);
    }

    private void fit() throws Exception {
        installRuntime();
        show("Preparing local calibrated dataset.");
        File input=new File(job,"dataset");
        File output=new File(job,"result");
        File modelFile=new File(job,"SMPL_NEUTRAL.pkl");
        delete(input);delete(output);Files.deleteIfExists(zip.toPath());
        if(!input.mkdirs()||!output.mkdirs())throw new IOException("Cannot create job directories");
        try {
            try(InputStream in=getContentResolver().openInputStream(dataset)){extractZip(in,input);}
            try(InputStream in=getContentResolver().openInputStream(model);OutputStream out=new FileOutputStream(modelFile)){
                copy(in,out,128L*1024*1024);
            }
            File root=input;
            File[] children=input.listFiles();
            if(children!=null&&children.length==1&&children[0].isDirectory())root=children[0];
            if(!new File(root,"intri.yml").isFile()||!new File(root,"extri.yml").isFile()
                ||!new File(root,"images").isDirectory()||!new File(root,"annots").isDirectory())
                throw new IOException("Need intri.yml, extri.yml, images/ and annots/ in dataset ZIP");
            String relative=input.toPath().relativize(root.toPath()).toString();
            show("Running upstream apps/demo/mv1p.py.");
            upstream("multiview","/work/dataset"+(relative.isEmpty()?"":"/"+relative),"/work/SMPL_NEUTRAL.pkl","/work/result");
            File temp=new File(job,"output.tmp");
            try(ZipOutputStream out=new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(temp)))){
                zipFiles(output,output,out);
            }
            Files.move(temp.toPath(),zip.toPath());
            show("EasyMocap finished. Save the original output ZIP.");
        } finally {modelFile.delete();}
    }

    @Override public void onRequestPermissionsResult(int code,String[] permissions,int[] grants){
        super.onRequestPermissionsResult(code,permissions,grants);
        if(code!=100)return;
        if(grants.length>0 && grants[0]==android.content.pm.PackageManager.PERMISSION_GRANTED)openLive();
        else Toast.makeText(this,"Enable Camera in app permissions to use live mode. MP4 still works.",Toast.LENGTH_LONG).show();
    }

    private boolean foreground,liveReady;
    private void launchIfReady(){
        if(foreground && liveReady && !disposed && !isFinishing()){
            liveReady=false;
            startActivity(new Intent(this,LiveActivity.class));
        }
    }
    @Override protected void onResume(){
        super.onResume();
        foreground=true;
        launchIfReady();
    }
    private void openLive(){
        show("Preparing offline camera…");
        submit(()->{
            installRuntime();
            try(InputStream script=getAssets().open("live.py")){
                Files.copy(script,new File(job,"live.py").toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            show("Camera ready");
            runOnUiThread(()->{
                liveReady=true;launchIfReady();
            });
        });
    }

    private void upstream(String... args) throws Exception {
        List<String> opts=new ArrayList<>(Arrays.asList("/opt/run_upstream.py","--source","/opt/easymocap"));
        Collections.addAll(opts,args);
        command(runtime(this,opts));
    }

    static ProcessBuilder runtime(android.content.Context context,List<String> options) throws IOException {
        File job=new File(context.getFilesDir(),"work"),guest=new File(context.getFilesDir(),"guest-studio-v2");
        File libs=new File(context.getApplicationInfo().nativeLibraryDir);
        File exe=new File(libs,"libmocap_proot.so");
        if(!exe.canExecute())throw new IOException("Runtime not packaged for "+Build.SUPPORTED_ABIS[0]);
        List<String> cmd=new ArrayList<>(Arrays.asList(exe.getPath(),"-r",guest.getPath(),"-w","/work",
            "-b","/dev","-b","/proc","-b",job.getAbsolutePath()+":/work",
            "/opt/python/bin/python3.11","-B"));
        cmd.addAll(options);
        ProcessBuilder pb=new ProcessBuilder(cmd);
        Map<String,String> env=pb.environment();
        env.put("LD_LIBRARY_PATH",libs.getPath());
        env.put("PROOT_LOADER",new File(libs,"libmocap_loader.so").getPath());
        env.put("PROOT_NO_SECCOMP","1");
        env.put("PROOT_TMP_DIR",context.getCacheDir().getPath());
        env.put("HOME","/tmp");
        env.put("TMPDIR","/tmp");
        env.put("PYTHONNOUSERSITE","1");
        env.put("OPENBLAS_NUM_THREADS","2");
        env.put("OMP_NUM_THREADS","2");
        return pb;
    }
    private void command(ProcessBuilder pb) throws Exception {
        if(disposed)throw new IOException("Activity closed");
        Process p=pb.redirectErrorStream(true).start();
        active=p;
        try {
            String tail="";
            try(BufferedReader reader=new BufferedReader(new InputStreamReader(p.getInputStream()))){
                for(String line;(line=reader.readLine())!=null;){
                    if(!line.trim().isEmpty()){
                        tail=line;Log.i("UpstreamEasyMocap",line);
                        if(line.startsWith("STUDIO_PROGRESS "))show(line.substring(16));
                    }
                }
            }
            int code=p.waitFor();
            if(code!=0)throw new IOException("Process exited "+code+": "+tail);
        } finally {p.destroy();active=null;}
    }
    private static void extractZip(InputStream stream,File dest) throws IOException {
        if(stream==null)throw new IOException("Cannot open dataset");
        String prefix=dest.getCanonicalPath()+File.separator;
        long budget=2*GiB;
        int entries=0;
        try(ZipInputStream in=new ZipInputStream(new BufferedInputStream(stream))){
            for(ZipEntry e;(e=in.getNextEntry())!=null;){
                if(++entries>50000)throw new IOException("Dataset archive has too many entries");
                File file=new File(dest,e.getName());
                if(!file.getCanonicalPath().startsWith(prefix))throw new IOException("Invalid ZIP entry path");
                if(e.isDirectory()){if(!file.mkdirs()&&!file.isDirectory())throw new IOException("Invalid directory");continue;}
                File parent=file.getParentFile();
                if(!parent.mkdirs()&&!parent.isDirectory())throw new IOException("Invalid directory");
                if(file.exists())throw new IOException("Duplicate ZIP entry: "+e.getName());
                try(OutputStream out=new FileOutputStream(file)){budget-=copy(in,out,budget);}
            }
        }
    }
    private static long copy(InputStream in,OutputStream out,long limit) throws IOException {
        if(in==null)throw new IOException("Cannot read input");
        long n=0;byte[] buffer=new byte[65536];
        for(int k;(k=in.read(buffer))!=-1;){if((n+=k)>limit)throw new IOException("Input exceeds size limit");out.write(buffer,0,k);}
        return n;
    }
    private static void delete(File file) throws IOException {
        if(!Files.isSymbolicLink(file.toPath())&&file.isDirectory()){
            File[] children=file.listFiles();
            if(children==null)throw new IOException("Cannot read directory");
            for(File child:children)delete(child);
        }
        Files.deleteIfExists(file.toPath());
    }
    private static void zipFiles(File root,File node,ZipOutputStream out) throws IOException {
        if(Files.isSymbolicLink(node.toPath()))return;
        if(node.isDirectory()){
            File[] children=node.listFiles();
            if(children==null)throw new IOException("Cannot read output directory");
            for(File child:children)zipFiles(root,child,out);
        }else{
            out.putNextEntry(new ZipEntry(root.toPath().relativize(node.toPath()).toString()));
            Files.copy(node.toPath(),out);out.closeEntry();
        }
    }
    @Override protected void onPause(){
        foreground=false;
        stopPlayback();
        super.onPause();
    }
    @Override protected void onDestroy(){
        releaseCharacter();
        disposed=true;
        stopPlayback();
        Process p=active;if(p!=null)p.destroy();
        worker.shutdownNow();
        super.onDestroy();
    }
}
