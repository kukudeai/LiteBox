package cn.lzlnb.litebox.shell;

import android.graphics.*;
import android.graphics.drawable.Drawable;

/** Resource-independent copy of ic_litebox, usable inside QQ/TIM without resource-ID collisions. */
final class LiteBoxIcon extends Drawable {
    // A private resource package ID: the host never owns or resolves this ID itself.
    /** Resolve only our private icon ID; ordinary host resources retain their original behavior. */
    static void install(cn.lzlnb.litebox.api.HookAccess h)throws Throwable {
        h.begin();
        try {
            cn.lzlnb.litebox.api.ShellRuntime.HookCallback replace=call->{if((Integer)call.arguments()[0]==LiteBoxIcon.HOST_RESOURCE_ID)call.result(new LiteBoxIcon());};
            h.hook(h.method(android.content.res.Resources.class,"getDrawable",android.graphics.drawable.Drawable.class,int.class,android.content.res.Resources.Theme.class),replace,null);
            h.hook(h.method(android.content.res.Resources.class,"getDrawableForDensity",android.graphics.drawable.Drawable.class,int.class,int.class,android.content.res.Resources.Theme.class),replace,null);
            h.commit();LiteBoxIcon.resourcesReady();
        }catch(Throwable failure){h.rollback();throw failure;}
    }
    static final int HOST_RESOURCE_ID=0x7e4c4201;
    private static volatile boolean hostResourcesReady;
    static int resourceId(){return hostResourcesReady?HOST_RESOURCE_ID:android.R.drawable.ic_menu_edit;}
    static void resourcesReady(){hostResourcesReady=true;}
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path tile=new Path(),letterL=new Path(),letterB=new Path();
    private final Shader background=new LinearGradient(0,0,64,64,0xff183e46,0xff09252d,Shader.TileMode.CLAMP);
    private int alpha=255;

    LiteBoxIcon(){this(false);}
    LiteBoxIcon(boolean circular){
        if(circular)tile.addCircle(32,32,32,Path.Direction.CW);
        else {tile.moveTo(18,0);tile.lineTo(46,0);tile.quadTo(64,0,64,18);tile.lineTo(64,46);tile.quadTo(64,64,46,64);tile.lineTo(18,64);tile.quadTo(0,64,0,46);tile.lineTo(0,18);tile.quadTo(0,0,18,0);tile.close();}
        letterL.moveTo(15,16);letterL.lineTo(22,16);letterL.lineTo(22,40);letterL.quadTo(22,42,24,42);letterL.lineTo(29,42);letterL.lineTo(29,49);letterL.lineTo(18,49);letterL.quadTo(15,49,15,46);letterL.close();
        letterB.setFillType(Path.FillType.EVEN_ODD);letterB.moveTo(32,16);letterB.lineTo(40,16);letterB.quadTo(50,16,50,25);letterB.quadTo(50,30,46,32);letterB.quadTo(52,34,52,40);letterB.quadTo(52,49,41,49);letterB.lineTo(32,49);letterB.close();
        letterB.moveTo(38,22);letterB.lineTo(38,29);letterB.lineTo(40,29);letterB.quadTo(44,29,44,25.5f);letterB.quadTo(44,22,40,22);letterB.close();
        letterB.moveTo(38,35);letterB.lineTo(38,43);letterB.lineTo(41,43);letterB.quadTo(46,43,46,39);letterB.quadTo(46,35,41,35);letterB.close();
    }
    private void fill(Canvas canvas,Path path,int color){paint.setShader(null);paint.setColor(color);canvas.drawPath(path,paint);}
    @Override public void draw(Canvas canvas){
        Rect b=getBounds();float size=Math.min(b.width(),b.height());int save=canvas.save();
        canvas.translate(b.left+(b.width()-size)/2,b.top+(b.height()-size)/2);canvas.scale(size/64f,size/64f);
        int layer=alpha<255?canvas.saveLayerAlpha(0,0,64,64,alpha):-1;
        paint.setShader(background);canvas.drawPath(tile,paint);fill(canvas,letterL,0xfff6fffd);fill(canvas,letterB,0xff78e7ce);
        if(layer>=0)canvas.restoreToCount(layer);canvas.restoreToCount(save);
    }
    @Override public int getIntrinsicWidth(){return Math.round(48*android.content.res.Resources.getSystem().getDisplayMetrics().density);}
    @Override public int getIntrinsicHeight(){return getIntrinsicWidth();}
    @Override public void setAlpha(int value){alpha=Math.max(0,Math.min(255,value));invalidateSelf();}
    @Override public int getAlpha(){return alpha;}
    // QQ tints ordinary menu glyphs. A brand icon must retain all of its own colors.
    @Override public void setColorFilter(ColorFilter filter){}
    @Override public void setTint(int color){}
    @Override public void setTintList(android.content.res.ColorStateList colors){}
    @Override public void setTintMode(PorterDuff.Mode mode){}
    @Override public int getOpacity(){return PixelFormat.TRANSLUCENT;}
}
