package bsh;

import com.android.dx.cf.direct.DirectClassFile;
import com.android.dx.cf.direct.StdAttributeFactory;
import com.android.dx.command.dexer.DxContext;
import com.android.dx.dex.DexOptions;
import com.android.dx.dex.cf.CfOptions;
import com.android.dx.dex.cf.CfTranslator;
import com.android.dx.dex.file.DexFile;
import dalvik.system.InMemoryDexClassLoader;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.Collections;

/** Android adapter: generated JVM classes never go through ClassLoader.defineClass. */
public final class AndroidClassDefiner {
    private AndroidClassDefiner() {}

    public static Class<?> define(String name, byte[] bytes, ClassLoader parent) {
        try { return loader(Collections.singletonMap(name, bytes), parent).loadClass(name); }
        catch (ClassNotFoundException e) { throw new InterpreterError("Generated class missing: " + name, e); }
    }

    public static ClassLoader loader(Map<String, byte[]> classes, ClassLoader parent) {
        try {
            DexOptions options = new DexOptions();
            options.minSdkVersion = 28;
            DexFile output = new DexFile(options);
            CfOptions cf = new CfOptions();
            DxContext context = new DxContext();
            for (Map.Entry<String, byte[]> entry : classes.entrySet()) {
                DirectClassFile input = new DirectClassFile(entry.getValue(), entry.getKey().replace('.', '/') + ".class", true);
                input.setAttributeFactory(StdAttributeFactory.THE_ONE);
                input.getMagic();
                // CfTranslator interns constants into its sink; do not use the output as both sinks.
                output.add(CfTranslator.translate(context, input, entry.getValue(), cf, options, new DexFile(options)));
            }
            return new InMemoryDexClassLoader(ByteBuffer.wrap(output.toDex(null, false)), parent);
        } catch (Exception e) { throw new InterpreterError("Android class conversion failed", e); }
    }
}
