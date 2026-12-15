package com.smitnk.easymocap.studio;

import android.content.Context;
import android.net.Uri;
import android.webkit.*;
import java.io.*;
import org.json.JSONArray;
import org.json.JSONObject;

/** A local origin for the bundled viewer. No JS bridge, file access or remote requests. */
final class CharacterView extends WebView {
    private static final String ORIGIN="https://studio.invalid/";
    private boolean ready,live,half,loaded;
    private String rig;
    private JSONArray joints;

    CharacterView(Context context){
        super(context);
        setBackgroundColor(0xff101820);
        WebSettings settings=getSettings();
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setJavaScriptEnabled(true);
        setWebChromeClient(new WebChromeClient(){
            @Override public void onReceivedTitle(WebView view,String title){
                loaded="Ready".equals(title);
                if("Ready".equals(title) || "Error".equals(title)){
                    android.util.Log.i("UpstreamEasyMocap","CHARACTER_"+title+" "+rig);
                }
            }
        });
        setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView view,WebResourceRequest request){
                return true;
            }
            @Override public WebResourceResponse shouldInterceptRequest(WebView view,WebResourceRequest request){
                Uri uri=request.getUrl();
                String name=uri.getLastPathSegment();
                if((ORIGIN+name).equals(uri.toString()) && ("index.html".equals(name) ||
                   "viewer.js".equals(name) || "Sky_Pilot.glb".equals(name) || "elf_character.glb".equals(name) || "Mallow.glb".equals(name))){
                    String mime=name.endsWith(".html")?"text/html":
                            name.endsWith(".js")?"application/javascript":"model/gltf-binary";
                    try{
                        return new WebResourceResponse(mime,name.endsWith(".glb")?null:"UTF-8",
                            context.getAssets().open("viewer/"+name));
                    }catch(IOException ignored){}
                }
                return new WebResourceResponse("text/plain","UTF-8",null);
            }
            @Override public void onPageFinished(WebView view,String url){
                if((ORIGIN+"index.html").equals(url)){
                    ready=true;half(half);
                    select(rig,joints);
                }
            }
        });
        loadUrl(ORIGIN+"index.html");
    }
    void select(String name,JSONArray points){
        loaded=false;rig=name;
        if(ready && rig!=null)evaluateJavascript("selectRig("+JSONObject.quote(name)+");void 0",null);
        pose(points);
    }
    boolean loaded(){return loaded;}
    String videoName(){return rig;}
    void half(boolean value){half=value;if(ready)evaluateJavascript("setHalf("+value+")",null);}
    void liveMode(){live=true;}
    void pose(JSONArray points){
        joints=points;
        // A waiting live camera displays the neutral rig. A missing file frame stays blank.
        if(ready)evaluateJavascript("queuePose("+(live&&points==null?"undefined":points)+")",null);
    }
    void rotate(){if(ready)evaluateJavascript("turn()",null);}
}
