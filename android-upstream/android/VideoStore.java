package com.smitnk.mediapipe.studio;

import android.content.*;
import android.media.*;
import android.net.Uri;
import android.provider.MediaStore;
import java.io.*;
import java.security.*;

/** Only expose a movie once the encoder has closed it and a decoder can open it. */
final class VideoStore {
    static void validate(File file,int count)throws Exception{
        if(file.length()<1024)throw new IOException("Empty MP4");
        MediaExtractor extractor=new MediaExtractor();
        try{
            extractor.setDataSource(file.getPath());
            if(extractor.getTrackCount()!=1 ||
               !"video/avc".equals(extractor.getTrackFormat(0).getString(MediaFormat.KEY_MIME)))
                throw new IOException("Missing AVC video track");
            extractor.selectTrack(0);
            int frames=0;
            while(extractor.getSampleTime()>=0){
                frames++;
                if(!extractor.advance())break;
            }
            if(frames!=count)throw new IOException("Incomplete MP4: "+frames+"/"+count);
        }finally{extractor.release();}
        MediaMetadataRetriever decoder=new MediaMetadataRetriever();
        try{
            decoder.setDataSource(file.getPath());
            android.graphics.Bitmap first=decoder.getFrameAtTime(0);
            if(first==null)throw new IOException("Cannot decode MP4");
            first.recycle();
        }finally{decoder.release();}
    }

    static void copyVerified(ContentResolver resolver,Uri uri,File file)throws Exception{
        MessageDigest written=MessageDigest.getInstance("SHA-256");
        MessageDigest read=MessageDigest.getInstance("SHA-256");
        byte[] block=new byte[65536];
        try(InputStream source=new FileInputStream(file);OutputStream out=resolver.openOutputStream(uri,"w")){
            if(out==null)throw new IOException("No writable destination");
            for(int n;(n=source.read(block))!=-1;){
                out.write(block,0,n);
                written.update(block,0,n);
            }
        }
        long size=0;
        try(InputStream in=resolver.openInputStream(uri)){
            if(in==null)throw new IOException("Cannot reopen saved file");
            for(int n;(n=in.read(block))!=-1;){
                size+=n;
                read.update(block,0,n);
            }
        }
        if(size==0||size!=file.length()||!MessageDigest.isEqual(written.digest(),read.digest()))
            throw new IOException("Saved copy failed verification");
    }

    static void publish(ContentResolver resolver,File file,String name)throws Exception{
        ContentValues values=new ContentValues();
        values.put(MediaStore.Video.Media.DISPLAY_NAME,name);
        values.put(MediaStore.Video.Media.MIME_TYPE,"video/mp4");
        values.put(MediaStore.Video.Media.RELATIVE_PATH,"Movies/MediumNocap");
        values.put(MediaStore.Video.Media.IS_PENDING,1);
        Uri uri=resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,values);
        if(uri==null)throw new IOException("Cannot create video");
        boolean success=false;
        try{
            copyVerified(resolver,uri,file);
            values.clear();
            values.put(MediaStore.Video.Media.IS_PENDING,0);
            if(resolver.update(uri,values,null,null)!=1)throw new IOException("Failed to publish");
            success=true;
        }finally{
            if(!success)resolver.delete(uri,null,null);
        }
    }
}
