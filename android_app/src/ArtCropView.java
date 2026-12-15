package com.atelier.android;

import android.content.Context;
import android.graphics.*;
import android.view.MotionEvent;
import android.view.View;

/** All positions are stored in normalized display space, independent of rotation and pixel density. */
final class ArtCropView extends View{
    final Bitmap source,mask;
    final float outputAspect,sourceAspect;
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
    private boolean guides;
    private float x=.5f,y=.5f,zoom=1,lastX,lastY;
    ArtCropView(Context ctx,Bitmap source,Bitmap mask,float outputAspect,float sourceAspect){
        super(ctx);this.source=source;this.mask=mask;this.outputAspect=outputAspect;this.sourceAspect=sourceAspect;
        setLayerType(View.LAYER_TYPE_SOFTWARE,null);
    }
    void cropGuides(){guides=true;setContentDescription("背景裁切区域，拖动调整位置，使用缩放滑块调整大小");invalidate();}
    void setZoom(float z){zoom=Math.max(1,z);constrain();invalidate();}
    void reset(){x=y=.5f;zoom=1;invalidate();}
    private RectF viewport(){
        float inset=guides?12*getResources().getDisplayMetrics().density:0;
        float w=Math.max(1,Math.min(getWidth()-2*inset,(getHeight()-2*inset)*outputAspect)),h=w/outputAspect;
        return new RectF((getWidth()-w)/2,(getHeight()-h)/2,(getWidth()+w)/2,(getHeight()+h)/2);
    }
    private void render(Canvas c,float w,float h){
        float imgWidth=zoom*Math.max(1,sourceAspect/outputAspect)*w;
        float imgHeight=zoom*Math.max(1,outputAspect/sourceAspect)*h;
        float left=x*w-imgWidth/2,top=y*h-imgHeight/2;
        c.drawBitmap(source,null,new RectF(left,top,left+imgWidth,top+imgHeight),paint);
        if(mask!=null){
            paint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
            c.drawBitmap(mask,null,new RectF(0,0,w,h),paint);paint.setXfermode(null);
        }
    }
    private void constrain(){
        if(!guides)return;
        float halfWidth=zoom*Math.max(1,sourceAspect/outputAspect)/2,halfHeight=zoom*Math.max(1,outputAspect/sourceAspect)/2;
        x=Math.max(1-halfWidth,Math.min(halfWidth,x));y=Math.max(1-halfHeight,Math.min(halfHeight,y));
    }
    protected void onDraw(Canvas c){
        if(guides){drawGuides(c);return;}
        c.drawColor(0xff101820);RectF v=viewport();int level=c.saveLayer(v,null);
        c.clipRect(v);c.translate(v.left,v.top);render(c,v.width(),v.height());c.restoreToCount(level);
    }
    private void drawGuides(Canvas c){
        c.drawColor(0xff363e4b);RectF v=viewport();int save=c.save();c.translate(v.left,v.top);render(c,v.width(),v.height());c.restoreToCount(save);
        Paint overlay=new Paint(Paint.ANTI_ALIAS_FLAG);overlay.setColor(0x99000000);
        c.drawRect(0,0,getWidth(),v.top,overlay);c.drawRect(0,v.bottom,getWidth(),getHeight(),overlay);c.drawRect(0,v.top,v.left,v.bottom,overlay);c.drawRect(v.right,v.top,getWidth(),v.bottom,overlay);
        float dp=getResources().getDisplayMetrics().density;overlay.setStyle(Paint.Style.STROKE);overlay.setColor(0xee101319);overlay.setStrokeWidth(5*dp);c.drawRect(v,overlay);overlay.setColor(Color.WHITE);overlay.setStrokeWidth(2*dp);c.drawRect(v,overlay);
        overlay.setColor(0xaaffffff);overlay.setStrokeWidth(dp);
        for(int i=1;i<3;i++){float px=v.left+v.width()*i/3,py=v.top+v.height()*i/3;c.drawLine(px,v.top,px,v.bottom,overlay);c.drawLine(v.left,py,v.right,py,overlay);}
        overlay.setColor(0xff67dbff);overlay.setStrokeWidth(4*dp);float length=Math.min(24*dp,Math.min(v.width(),v.height())/5);
        for(float px:new float[]{v.left,v.right})for(float py:new float[]{v.top,v.bottom}){c.drawLine(px,py,px+(px==v.left?length:-length),py,overlay);c.drawLine(px,py,px,py+(py==v.top?length:-length),overlay);}
    }
    public boolean onTouchEvent(MotionEvent e){
        if(e.getActionMasked()==MotionEvent.ACTION_DOWN){lastX=e.getX();lastY=e.getY();getParent().requestDisallowInterceptTouchEvent(true);return true;}
        if(e.getActionMasked()==MotionEvent.ACTION_MOVE){
            RectF v=viewport();if(v.width()>0&&v.height()>0){x+=(e.getX()-lastX)/v.width();y+=(e.getY()-lastY)/v.height();}
            lastX=e.getX();lastY=e.getY();constrain();invalidate();return true;
        }
        if(e.getActionMasked()==MotionEvent.ACTION_UP||e.getActionMasked()==MotionEvent.ACTION_CANCEL){performClick();getParent().requestDisallowInterceptTouchEvent(false);}return true;
    }
    @Override public boolean performClick(){super.performClick();return true;}
    Bitmap result(int w,int h){
        Bitmap bitmap=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);render(new Canvas(bitmap),w,h);return bitmap;
    }
}
