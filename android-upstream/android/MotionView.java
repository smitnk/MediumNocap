package com.smitnk.easymocap.studio;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.Locale;

public final class MotionView extends View {
    private static final int[][] BONES={{1,8},{1,0},{1,2},{2,3},{3,4},{1,5},{5,6},{6,7},{8,9},{9,10},{10,11},
        {8,12},{12,13},{13,14},{0,15},{0,16},{15,17},{16,18},{14,19},{14,20},{14,21},{11,22},{11,23},{11,24}};
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private float[][][] frames = new float[0][][];
    private boolean[] observed = new boolean[0];
    private int[] times=new int[0];
    private int frame;
    private float bounds=1f, midY=.25f, yaw=0f,lastX;
    private double fps=12;
    public MotionView(Context c){super(c);setFocusable(true);}
    public int count(){return frames.length;}
    public void load(JSONArray sequence,double rate) throws JSONException{
        float min=0,max=0,radius=.2f;
        int size=sequence.length();
        frames=new float[size][][];
        observed=new boolean[size];times=new int[size];fps=Math.min(60,Math.max(1,rate));
        for(int i=0;i<size;i++){
            JSONObject entity=sequence.getJSONObject(i);
            observed[i]=entity.optBoolean("observed");
            times[i]=entity.optInt("ms");
            JSONArray joints=entity.optJSONArray("joints");
            if(joints==null||joints.length()!=25)continue;
            float[][] points=new float[25][4];
            for(int j=0;j<25;j++){
                JSONArray point=joints.getJSONArray(j);
                for(int k=0;k<4;k++)points[j][k]=(float)point.getDouble(k);
                if(points[j][3]>=.3f){
                    radius=Math.max(radius,(float)Math.hypot(points[j][0],points[j][2]));
                    min=Math.min(min,points[j][1]);max=Math.max(max,points[j][1]);
                }
            }
            frames[i]=points;
        }
        bounds=Math.max(.3f,Math.max(max-min,2f*radius));midY=(max+min)/2;
        frame=0;yaw=0;invalidate();
    }
    public int interval(int f){
        if(f+1<times.length)return Math.max(16,times[f+1]-times[f]);
        return (int)Math.max(16,Math.round(1000/fps));
    }
    public String timeLabel(int f){
        if(times.length==0||f<0||f>=times.length)return "0.00 s";
        return String.format(Locale.US,"%.2f s / %.2f s    ·    Frame %d of %d%s",
            times[f]/1000.0,times[times.length-1]/1000.0,f+1,times.length,
            observed[f]?"":" · no raw detection");
    }
    public void frame(int index){frame=Math.max(0,Math.min(index,frames.length-1));invalidate();}
    public void rotate(){yaw+=Math.PI/4;invalidate();}
    @Override protected void onDraw(Canvas c){
        super.onDraw(c);
        c.drawColor(0xff101820);
        paint.setColor(0xff223340);paint.setStrokeWidth(1f);
        float h=getHeight(),w=getWidth();
        for(int i=1;i<8;i++){float x=w*i/8;c.drawLine(x,0,x,h,paint);}
        for(int i=1;i<6;i++){float y=h*i/6;c.drawLine(0,y,w,y,paint);}
        if(frames.length==0||frames[frame]==null){
            paint.setTypeface(Typeface.DEFAULT);paint.setTextSize(15f*getResources().getDisplayMetrics().scaledDensity);
            paint.setColor(0xffaebdca);paint.setTextAlign(Paint.Align.CENTER);
            c.drawText(frames.length==0?"Motion will appear here":"No person tracked in this frame",w/2,h/2,paint);
            paint.setTextAlign(Paint.Align.LEFT);return;
        }
        float[][] pts=frames[frame];
        float[] x=new float[25],y=new float[25];
        float scale=.78f*Math.min(w,h)/bounds;
        float cos=(float)Math.cos(yaw),sin=(float)Math.sin(yaw);
        for(int i=0;i<25;i++){
            x[i]=.5f*w+scale*(cos*pts[i][0]+sin*pts[i][2]);
            y[i]=.5f*h-scale*(pts[i][1]-midY);
        }
        paint.setStrokeWidth(Math.max(4,w/115f));paint.setStrokeCap(Paint.Cap.ROUND);
        for(int[] b:BONES){
            int a=b[0],d=b[1];
            if(pts[a][3]<.3f||pts[d][3]<.3f)continue;
            paint.setColor((a==5||a==6||a==12||a==13)?0xff8cbcff:0xff71e4ce);
            c.drawLine(x[a],y[a],x[d],y[d],paint);
        }
        paint.setColor(0xfff1f8ff);
        for(int i=0;i<25;i++)if(pts[i][3]>=.3f)c.drawCircle(x[i],y[i],Math.max(3,w/170f),paint);
    }
    @Override public boolean onTouchEvent(MotionEvent e){
        switch(e.getActionMasked()){
            case MotionEvent.ACTION_DOWN:lastX=e.getX();getParent().requestDisallowInterceptTouchEvent(true);return true;
            case MotionEvent.ACTION_MOVE:yaw+=(e.getX()-lastX)/Math.max(1,getWidth())*4;lastX=e.getX();invalidate();return true;
            case MotionEvent.ACTION_UP:performClick();return true;
            case MotionEvent.ACTION_CANCEL:return true;
            default:return super.onTouchEvent(e);
        }
    }
    @Override public boolean performClick(){super.performClick();return true;}
}
