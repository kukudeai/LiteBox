package cn.lzlnb.litebox.shell;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.view.View;
import cn.lzlnb.litebox.api.HookAccess;
import java.lang.ref.WeakReference;
import java.lang.reflect.Member;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/** Routes only this session's explicit document selections through HookAccess. */
final class LocalDocuments {
    private static final class Request implements Runnable {
        final WeakReference<Activity> owner;
        final Consumer<Uri> result;
        final int code;
        final PickerWait wait;
        Request(Activity owner,Consumer<Uri> result,int code){
            this.owner=new WeakReference<>(owner);this.result=result;this.code=code;
            wait=new PickerWait(this);
        }
        public void run(){
            if(pending.remove(code,this)){wait.close();result.accept(null);}
        }
    }
    private static final Map<Integer,Request> pending=new ConcurrentHashMap<>();
    private static final Set<Member> hooked=new HashSet<>();
    private static final AtomicInteger sequence=new AtomicInteger();
    private static HookAccess access;
    static void bind(HookAccess value){access=value;}
    static void cancel(Activity activity){pending.forEach((code,r)->{if(r.owner.get()==null||r.owner.get()==activity)r.run();});}
    static synchronized void open(Activity activity,View source,boolean save,String name,Consumer<Uri> result) throws Exception {
        if(access==null)throw new IllegalStateException("文件选择器暂不可用");
        Member method=access.method(activity.getClass(),"onActivityResult",void.class,int.class,int.class,Intent.class);
        if(!hooked.contains(method)){
            access.begin();
            try{access.hook(method,call->{
                int code=(Integer)call.arguments()[0];Request r=pending.get(code);
                if(r!=null&&r.owner.get()==call.receiver()&&pending.remove(code,r)){
                    r.wait.close();
                    call.result(null);Intent data=(Intent)call.arguments()[2];
                    Uri uri=(Integer)call.arguments()[1]==Activity.RESULT_OK&&data!=null?data.getData():null;
                    r.result.accept(uri!=null&&"content".equals(uri.getScheme())?uri:null);
                }
            },null);access.commit();hooked.add(method);}catch(Throwable e){access.rollback();throw new IllegalStateException("文件选择器初始化失败",e);}
        }
        cancel(activity);int code=0x7000+(sequence.getAndIncrement()&0x3ff);Request request=new Request(activity,result,code);pending.put(code,request);
        Intent intent=new Intent(save?Intent.ACTION_CREATE_DOCUMENT:Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(save?(name.endsWith(".zip")?"application/zip":name.endsWith(".png")?"image/png":"application/json"):"*/*");
        intent.addFlags(save?Intent.FLAG_GRANT_WRITE_URI_PERMISSION:Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if(save)intent.putExtra(Intent.EXTRA_TITLE,name);
        request.wait.start(source);
        try{activity.startActivityForResult(intent,code);}catch(RuntimeException e){if(pending.remove(code,request))request.wait.close();throw e;}
    }
}
