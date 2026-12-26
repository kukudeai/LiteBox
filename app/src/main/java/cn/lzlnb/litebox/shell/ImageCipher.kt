package cn.lzlnb.litebox.shell

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.util.Random

/** Legacy pixel permutation and RGB XOR; compatible with old PNGs, not cryptographic encryption. */
object ImageCipher {
    @JvmStatic fun transform(source:String,destination:String,key:Int,encrypt:Boolean) {
        val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true };BitmapFactory.decodeFile(source,bounds)
        require(bounds.outWidth>0 && bounds.outHeight>0 && bounds.outWidth.toLong()*bounds.outHeight<=8_000_000) { "图片无效或超过 800 万像素" }
        val bitmap=BitmapFactory.decodeFile(source) ?: error("图片无法解码")
        try {
            val width=bitmap.width;val pixels=IntArray(width*bitmap.height);bitmap.getPixels(pixels,0,width,0,0,width,bitmap.height)
            val indices=IntArray(pixels.size) { it };val random=Random(key.toLong())
            for(i in indices.size downTo 2) { val other=random.nextInt(i);val old=indices[i-1];indices[i-1]=indices[other];indices[other]=old }
            fun xor(pixel:Int,index:Int):Int { val mask=key xor (index%width*127) xor (index/width*255);return (pixel and 0xffffff xor ((mask and 255) shl 16 or (mask and 65280) or (mask ushr 16 and 255))) or -0x1000000 }
            val output=IntArray(pixels.size)
            for(i in pixels.indices)if(encrypt)output[indices[i]]=xor(pixels[i],indices[i]) else output[i]=xor(pixels[indices[i]],indices[i])
            val result=Bitmap.createBitmap(output,width,bitmap.height,Bitmap.Config.ARGB_8888)
            try { val file=File(destination);file.parentFile?.mkdirs();file.outputStream().use { check(result.compress(Bitmap.CompressFormat.PNG,100,it)) } } finally { result.recycle() }
        } finally { bitmap.recycle() }
    }
}
