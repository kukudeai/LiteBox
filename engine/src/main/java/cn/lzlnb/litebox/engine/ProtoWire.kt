package cn.lzlnb.litebox.engine

import java.io.ByteArrayOutputStream

/** Narrow protobuf edits preserve unknown fields, wire types and repeated-field order. */
internal object ProtoWire {
    data class Field(val number:Int,val wire:Int,val start:Int,val value:Int,val end:Int,val scalar:Long)
    fun fields(bytes:ByteArray):List<Field> {
        require(bytes.size<=8*1024*1024);var at=0;val fields=ArrayList<Field>()
        fun read():Long { var value=0L;for(i in 0..9) { require(at<bytes.size);val byte=bytes[at++].toInt() and 255;require(i<9 || byte<=1);value=value or ((byte and 127).toLong() shl (7*i));if(byte<128)return value };error("Invalid varint") }
        while(at<bytes.size) {
            val start=at;val tag=read();val number=tag ushr 3;require(number in 1..536870911)
            val wire=(tag and 7).toInt();var value=at;var scalar=0L
            when(wire) { 0->scalar=read();1->at+=8;5->at+=4;2->{ val size=read();require(size>=0 && size<=bytes.size-at);value=at;at+=size.toInt() };else->error("Unsupported wire type") }
            require(at<=bytes.size);fields.add(Field(number.toInt(),wire,start,value,at,scalar))
        }
        return fields
    }
    fun bytes(bytes:ByteArray,number:Int):ByteArray { val field=fields(bytes).filter { it.number==number && it.wire==2 }.single();return bytes.copyOfRange(field.value,field.end) }
    fun number(bytes:ByteArray,number:Int):Long=fields(bytes).filter { it.number==number && it.wire==0 }.single().scalar
    private fun varint(value:Long):ByteArray { val out=ByteArrayOutputStream();var n=value;while(n and -128L!=0L) { out.write((n.toInt() and 127) or 128);n=n ushr 7 };out.write(n.toInt());return out.toByteArray() }
    fun replace(bytes:ByteArray,path:List<Int>,value:Long):ByteArray {
        require(path.isNotEmpty() && path.size<=16)
        val field=fields(bytes).filter { it.number==path.first() }.single()
        val replacement=if(path.size==1) { require(field.wire==0);varint(value) } else {
            require(field.wire==2);val inner=replace(bytes.copyOfRange(field.value,field.end),path.drop(1),value);varint(inner.size.toLong())+inner
        }
        return bytes.copyOfRange(0,field.start)+varint((field.number.toLong() shl 3) or field.wire.toLong())+replacement+bytes.copyOfRange(field.end,bytes.size)
    }
}
