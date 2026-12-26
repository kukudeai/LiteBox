package cn.lzlnb.litebox.shell;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.List;
import static bsh.org.objectweb.asm.Opcodes.*;

/** Emits bytecode using the carrier's BeanShell compiler. The engine selects the host ABI. */
final class MenuClassWriter {
    private MenuClassWriter() {}
    static Constructor<?> define(ClassLoader loader,String name,Class<?> base,Class<?> msg,List<Method> strings,List<Method> ids,Method click)throws Exception {
        var writer=new bsh.org.objectweb.asm.ClassWriter(0);
        String generated=name.replace('.','/'),parent=base.getName().replace('.','/'),message="L"+msg.getName().replace('.','/')+";";
        int pub=ACC_PUBLIC,fin=ACC_FINAL;
        writer.visit(V1_5,pub|fin,generated,null,parent,null);
        writer.visitField(pub|fin,"label","Ljava/lang/String;",null,null).visitEnd();
        writer.visitField(pub|fin,"firstId","I",null,null).visitEnd();
        writer.visitField(pub|fin,"secondId","I",null,null).visitEnd();
        writer.visitField(pub|fin,"action","Ljava/lang/Runnable;",null,null).visitEnd();
        var ctor=writer.visitMethod(pub,"<init>","("+message+"Ljava/lang/String;IILjava/lang/Runnable;)V",null,null);
        ctor.visitCode();ctor.visitVarInsn(ALOAD,0);ctor.visitVarInsn(ALOAD,1);ctor.visitMethodInsn(INVOKESPECIAL,parent,"<init>","("+message+")V",false);
        ctor.visitVarInsn(ALOAD,0);ctor.visitVarInsn(ALOAD,2);ctor.visitFieldInsn(PUTFIELD,generated,"label","Ljava/lang/String;");
        ctor.visitVarInsn(ALOAD,0);ctor.visitVarInsn(ILOAD,3);ctor.visitFieldInsn(PUTFIELD,generated,"firstId","I");
        ctor.visitVarInsn(ALOAD,0);ctor.visitVarInsn(ILOAD,4);ctor.visitFieldInsn(PUTFIELD,generated,"secondId","I");
        ctor.visitVarInsn(ALOAD,0);ctor.visitVarInsn(ALOAD,5);ctor.visitFieldInsn(PUTFIELD,generated,"action","Ljava/lang/Runnable;");
        ctor.visitInsn(RETURN);ctor.visitMaxs(2,6);ctor.visitEnd();
        for(Method method:strings){
            var getter=writer.visitMethod(pub,method.getName(),"()Ljava/lang/String;",null,null);
            getter.visitCode();getter.visitVarInsn(ALOAD,0);getter.visitFieldInsn(GETFIELD,generated,"label","Ljava/lang/String;");getter.visitInsn(ARETURN);getter.visitMaxs(1,1);getter.visitEnd();
        }
        for(int index=0;index<ids.size();index++) {
            var getter=writer.visitMethod(pub,ids.get(index).getName(),"()I",null,null);
            getter.visitCode();getter.visitVarInsn(ALOAD,0);getter.visitFieldInsn(GETFIELD,generated,index==0?"firstId":"secondId","I");getter.visitInsn(IRETURN);getter.visitMaxs(1,1);getter.visitEnd();
        }
        var action=writer.visitMethod(pub,click.getName(),"()V",null,null);
        action.visitCode();action.visitVarInsn(ALOAD,0);action.visitFieldInsn(GETFIELD,generated,"action","Ljava/lang/Runnable;");action.visitMethodInsn(INVOKEINTERFACE,"java/lang/Runnable","run","()V",true);action.visitInsn(RETURN);action.visitMaxs(1,1);action.visitEnd();
        writer.visitEnd();
        return bsh.AndroidClassDefiner.define(name,writer.toByteArray(),loader).getConstructor(msg,String.class,int.class,int.class,Runnable.class);
    }
}
