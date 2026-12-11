package com.smitnk.easymocap.upstream;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Build;
import android.widget.*;
import android.view.View;
import android.util.Log;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.*;

public final class MainActivity extends Activity {
    private static final int DATASET=1, MODEL=2, SAVE=3;
    private static final long GiB=1024L*1024*1024;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final List<Button> controls=new ArrayList<>();
    private TextView status;
    private File job, guest, zip;
    private Uri dataset, model;
    private Button run, save;
    private volatile Process active;
    private volatile boolean disposed;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        job=new File(getFilesDir(),"work");
        guest=new File(getFilesDir(),"guest-v1");
        zip=new File(job,"EasyMocap-output.zip");
        job.mkdirs();
        ScrollView scroll=new ScrollView(this);
        LinearLayout screen=new LinearLayout(this);
        screen.setOrientation(LinearLayout.VERTICAL);
        int p=(int)(16*getResources().getDisplayMetrics().density);
        screen.setPadding(p,p,p,p);
        scroll.addView(screen);
        status=new TextView(this);
        status.setText("Upstream EasyMocap (offline)\nCalibrated, annotated multi-camera capture, one person, BODY25.\nUse only the official licensed neutral SMPL pickle. Pickle can execute code.");
        screen.addView(status);
        add(screen,"Verify upstream runtime",v->submit(this::verify));
        add(screen,"Choose calibrated dataset ZIP",v->pick(DATASET));
        add(screen,"Choose official SMPL_NEUTRAL.pkl",v->pick(MODEL));
        run=add(screen,"Run upstream multi-camera pipeline",v->submit(this::fit));
        save=add(screen,"Save original EasyMocap outputs",v->{
            Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/zip")
                .putExtra(Intent.EXTRA_TITLE,"EasyMocap-output.zip");
            i.addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(i,SAVE);
        });
        refresh(true);
        setContentView(scroll);
    }

    private Button add(LinearLayout parent,String label,View.OnClickListener work) {
        Button button=new Button(this);button.setText(label);button.setOnClickListener(work);
        parent.addView(button);controls.add(button);return button;
    }
    private interface Work {void run() throws Exception;}
    private void refresh(boolean enabled) {
        for(Button b:controls)b.setEnabled(enabled);
        run.setEnabled(enabled&&dataset!=null&&model!=null);
        save.setEnabled(enabled&&zip.isFile());
    }
    private void submit(Work action) {
        refresh(false);
        worker.submit(()->{
            try {action.run();}
            catch(Exception ex){Log.e("UpstreamEasyMocap","Task failed",ex);show("Failed: "+ex.getMessage());}
            finally {runOnUiThread(()->{if(!disposed)refresh(true);});}
        });
    }
    private void show(String message) {
        Log.i("UpstreamEasyMocap",message);
        runOnUiThread(()->{if(!disposed)status.setText(message);});
    }
    private void pick(int selection) {
        Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        startActivityForResult(i,selection);
    }
    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if(result!=RESULT_OK||data==null||data.getData()==null)return;
        Uri chosen=data.getData();
        if(request==DATASET){dataset=chosen;show("Dataset selected.");}
        if(request==MODEL){model=chosen;show("Model selected.");}
        if(request==SAVE){submit(()->{
            try(OutputStream out=getContentResolver().openOutputStream(chosen,"w")) {
                if(out==null)throw new IOException("Cannot open export location");
                Files.copy(zip.toPath(),out);
            }
            show("Saved original EasyMocap outputs.");
        });return;}
        refresh(true);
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

    private void upstream(String... args) throws Exception {
        File libs=new File(getApplicationInfo().nativeLibraryDir);
        File exe=new File(libs,"libmocap_proot.so");
        if(!exe.canExecute())throw new IOException("Runtime not packaged for "+Build.SUPPORTED_ABIS[0]);
        List<String> cmd=new ArrayList<>(Arrays.asList(exe.getPath(),"-r",guest.getPath(),"-w","/work",
            "-b","/dev","-b","/proc","-b",job.getAbsolutePath()+":/work",
            "/opt/python/bin/python3.11","-B","/opt/run_upstream.py","--source","/opt/easymocap"));
        Collections.addAll(cmd,args);
        ProcessBuilder pb=new ProcessBuilder(cmd);
        Map<String,String> env=pb.environment();
        env.put("LD_LIBRARY_PATH",libs.getPath());
        env.put("PROOT_LOADER",new File(libs,"libmocap_loader.so").getPath());
        env.put("PROOT_NO_SECCOMP","1");
        env.put("PROOT_TMP_DIR",getCacheDir().getPath());
        env.put("HOME","/tmp");
        env.put("TMPDIR","/tmp");
        env.put("PYTHONNOUSERSITE","1");
        env.put("OPENBLAS_NUM_THREADS","2");
        env.put("OMP_NUM_THREADS","2");
        command(pb);
    }
    private void command(ProcessBuilder pb) throws Exception {
        if(disposed)throw new IOException("Activity closed");
        Process p=pb.redirectErrorStream(true).start();
        active=p;
        try {
            String tail="";
            try(BufferedReader reader=new BufferedReader(new InputStreamReader(p.getInputStream()))){
                for(String line;(line=reader.readLine())!=null;){
                    if(!line.trim().isEmpty()){tail=line;Log.i("UpstreamEasyMocap",line);}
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
    @Override protected void onDestroy(){
        disposed=true;
        Process p=active;if(p!=null)p.destroy();
        worker.shutdownNow();
        super.onDestroy();
    }
}
