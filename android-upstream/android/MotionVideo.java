package com.smitnk.easymocap.studio;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.*;
import android.net.Uri;
import android.util.Base64;
import android.util.Log;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Stream timestamped joint samples through the actual WebGL viewer into H.264. */
final class MotionVideo {
    private static final int SIZE=640, FPS=15;
    private final Activity activity;
    private final CharacterView viewer;
    private final int[] pixels=new int[SIZE*SIZE];
    private final MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
    private MediaCodec codec;
    private MediaMuxer mux;
    private int track=-1;

    MotionVideo(Activity activity,CharacterView viewer){
        this.activity=activity;this.viewer=viewer;
    }

    static final int SAVE_COPY=178;
    private Consumer<String> completion;
    private File prepared;
    private String name;

    private void complete(String message){
        activity.runOnUiThread(()->{
            if(!activity.isDestroyed()){
                viewer.evaluateJavascript("finishExport()",null);
                completion.accept(message);
            }
        });
    }
    private void release(){
        if(codec!=null)try{codec.release();}catch(Exception ignored){}
        if(mux!=null)try{mux.release();}catch(Exception ignored){}
        codec=null;mux=null;track=-1;
    }
    private void chooseDestination(){
        activity.runOnUiThread(()->{
            if(activity.isFinishing()||activity.isDestroyed())return;
            try{
                android.content.Intent pick=new android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(android.content.Intent.CATEGORY_OPENABLE).setType("video/mp4")
                    .putExtra(android.content.Intent.EXTRA_TITLE,name);
                activity.startActivityForResult(pick,SAVE_COPY);
            }catch(RuntimeException e){complete("Cannot open the save dialog. Your take is retained.");}
        });
    }
    void destination(Uri uri){
        if(uri==null){complete("Save cancelled. Your take is retained.");return;}
        new Thread(()->{
            try{
                VideoStore.copyVerified(activity.getContentResolver(),uri,prepared);
                prepared.delete();
                complete("MP4 saved and verified");
            }catch(Exception e){
                Log.e("UpstreamEasyMocap","Copy failed",e);
                complete("Could not verify the copy. Retry export to local storage.");
            }
        },"SaveMovie").start();
    }

    void save(JSONObject take,Consumer<String> progress,Consumer<String> done){
        completion=done;
        name=viewer.videoName()+"-"+System.currentTimeMillis()+".mp4";
        new Thread(()->{
            File file=null;
            try{
                file=File.createTempFile("motion-",".mp4",activity.getCacheDir());
                if(!take.optBoolean("filtered")){
                    take.put("frames",PoseFilter.track(take.getJSONArray("frames")));
                    take.put("filtered",true);
                }
                // Some vendor encoders do not support writable flexible YUV images.
                java.util.List<String> encoders=new java.util.ArrayList<>();
                encoders.add(null);
                for(MediaCodecInfo c:new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()){
                    if(c.isEncoder() && java.util.Arrays.asList(c.getSupportedTypes()).contains("video/avc")
                            && (c.getName().startsWith("c2.android.") || c.getName().startsWith("OMX.google.")))
                        encoders.add(c.getName());
                }
                for(int i=0;i<encoders.size();i++){
                    try{
                        int count;
                        try{count=encode(file,take,progress,encoders.get(i));}finally{release();}
                        VideoStore.validate(file,count);
                        break;
                    }catch(Exception ex){
                        if(i+1==encoders.size()||activity.isFinishing()||activity.isDestroyed()||
                           ex instanceof TimeoutException)throw ex;
                        Log.w("UpstreamEasyMocap","Retrying with software AVC",ex);
                        activity.runOnUiThread(()->viewer.evaluateJavascript("finishExport()",null));
                        try(FileOutputStream reset=new FileOutputStream(file)){reset.flush();}
                    }
                }
                if(activity.isFinishing()||activity.isDestroyed())return;
                prepared=new File(activity.getFilesDir(),"verified-motion.mp4");
                Files.move(file.toPath(),prepared.toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                if(android.os.Build.VERSION.SDK_INT>=29){
                    try{
                        VideoStore.publish(activity.getContentResolver(),prepared,name);
                        Log.i("UpstreamEasyMocap","MOTION_VIDEO_SAVED "+name);
                        prepared.delete();
                        complete("Saved to Movies/MediumNocap/"+name);
                        return;
                    }catch(Exception e){
                        Log.w("UpstreamEasyMocap","Could not publish. Choose another folder",e);
                    }
                }
                chooseDestination();
            }catch(Exception e){
                Log.e("UpstreamEasyMocap","MP4 export failed",e);
                complete("Export failed. Take retained. "+e.getMessage());
            }finally{
                if(file!=null)file.delete();
            }
        },"MocapMovie").start();
    }

    private int encode(File file,JSONObject take,Consumer<String> progress,String encoder) throws Exception{
        JSONArray frames=take.getJSONArray("frames");
        int duration=take.getInt("duration");
        if(frames.length()==0||duration<=0||duration>61000)throw new IOException("Invalid take");
        MediaFormat format=MediaFormat.createVideoFormat("video/avc",SIZE,SIZE);
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
        format.setInteger(MediaFormat.KEY_FRAME_RATE,FPS);
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,1);
        format.setInteger(MediaFormat.KEY_BIT_RATE,3000000);
        codec=encoder==null?MediaCodec.createEncoderByType("video/avc"):MediaCodec.createByCodecName(encoder);
        codec.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);
        codec.start();
        mux=new MediaMuxer(file.getPath(),MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        int count=(duration*FPS+999)/1000, index=0;
        for(int n=0;n<=count;n++){
            boolean end=n==count;
            long pts=1000000L*n/FPS;
            if(activity.isDestroyed()||activity.isFinishing())throw new IOException("Cancelled");
            if(!end){
                int ms=(int)(pts/1000);
                while(index+1<frames.length()&&frames.getJSONObject(index+1).getInt("ms")<=ms)index++;
                JSONObject current=frames.getJSONObject(index);
                JSONObject next=frames.getJSONObject(Math.min(index+1,frames.length()-1));
                String code="sampleMovie("+current+","+next+","+ms+","+take.optBoolean("mirror")+")";
                render(code);
                if(n%4==0){
                    String label="Rendering MP4  "+(100*n/count)+"%";
                    activity.runOnUiThread(()->progress.accept(label));
                }
            }
            int slot;
            long deadline=android.os.SystemClock.elapsedRealtime()+15000;
            while((slot=codec.dequeueInputBuffer(10000))<0){
                drain(false);
                if(android.os.SystemClock.elapsedRealtime()>deadline)throw new IOException("Encoder stalled");
            }
            if(!end){
                Image image=codec.getInputImage(slot);
                if(image==null)throw new IOException("Unsupported AVC input format");
                writePixels(image);
            }
            codec.queueInputBuffer(slot,0,end?0:SIZE*SIZE*3/2,pts,end?MediaCodec.BUFFER_FLAG_END_OF_STREAM:0);
            drain(end);
        }
        if(track<0)throw new IOException("No video track");
        mux.stop();
        return count;
    }

    private void render(String code) throws Exception{
        CompletableFuture<String> frame=new CompletableFuture<>();
        activity.runOnUiThread(()->{
            if(!activity.isDestroyed())viewer.evaluateJavascript(code,frame::complete);
        });
        String json=frame.get(20,TimeUnit.SECONDS);
        if(json==null||json.length()<32)throw new IOException("Wait for the character to load");
        String jpeg=new JSONArray("["+json+"]").getString(0);
        byte[] bytes=Base64.decode(jpeg,Base64.DEFAULT);
        Bitmap b=BitmapFactory.decodeByteArray(bytes,0,bytes.length);
        if(b==null)throw new IOException("Invalid preview frame");
        b.getPixels(pixels,0,SIZE,0,0,SIZE,SIZE);
        b.recycle();
    }

    private void drain(boolean end)throws IOException{
        long deadline=android.os.SystemClock.elapsedRealtime()+15000;
        while(true){
            int slot=codec.dequeueOutputBuffer(info,end?10000:0);
            if(slot==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){
                track=mux.addTrack(codec.getOutputFormat());
                mux.start();
            }else if(slot>=0){
                if(info.size>0&&(info.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)==0)
                    mux.writeSampleData(track,codec.getOutputBuffer(slot),info);
                codec.releaseOutputBuffer(slot,false);
                if((info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0)return;
            }else if(!end)return;
            if(android.os.SystemClock.elapsedRealtime()>deadline)throw new IOException("Encoder timeout");
        }
    }

    // BT.601 limited range. Honor interleaved chroma and padded rows.
    private void writePixels(Image image){
        Image.Plane[] planes=image.getPlanes();
        for(int i=0;i<3;i++){
            Image.Plane p=planes[i];
            ByteBuffer buf=p.getBuffer();
            int step=i==0?1:2;
            for(int y=0;y<SIZE;y+=step){
                int offset=buf.position()+y/step*p.getRowStride();
                for(int x=0;x<SIZE;x+=step){
                    int color=pixels[y*SIZE+x],r=(color>>16)&255,g=(color>>8)&255,b=color&255;
                    int v=i==0?16+((66*r+129*g+25*b+128)>>8):
                        i==1?128+((-38*r-74*g+112*b+128)>>8):128+((112*r-94*g-18*b+128)>>8);
                    buf.put(offset,(byte)v);
                    offset+=p.getPixelStride();
                }
            }
        }
    }
}
