package com.atelier.android;

import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Reads an embedded Unity type tree, retaining scalar bytes to avoid float re-encoding loss. */
final class UnityTree {
    static final class Node {
        String type,name;int size,flags,level;final List<Node> children=new ArrayList<>();
        boolean aligned(){return (flags&0x4000)!=0;}
    }
    static final class Value {
        final Node node;byte[] bytes;String text,originalText;final List<Value> children=new ArrayList<>();
        Value(Node node){this.node=node;}
        Value get(String name)throws IOException{for(Value v:children)if(v.node.name.equals(name))return v;throw new IOException("资源缺少字段 "+name);}
        Value optional(String name){for(Value v:children)if(v.node.name.equals(name))return v;return null;}
        long number()throws IOException{if(bytes==null)throw new IOException("字段不是数值");ByteBuffer b=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);switch(bytes.length){case 1:return bytes[0]&255;case 2:return b.getShort();case 4:return b.getInt();case 8:return b.getLong();default:throw new IOException("数值尺寸异常");}}
        float decimal()throws IOException{if(bytes==null||bytes.length!=4)throw new IOException("字段不是浮点数");return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getFloat();}
        void number(long value)throws IOException{if(bytes==null)throw new IOException("字段不是数值");ByteBuffer b=ByteBuffer.allocate(bytes.length).order(ByteOrder.LITTLE_ENDIAN);switch(bytes.length){case 1:b.put((byte)value);break;case 2:b.putShort((short)value);break;case 4:b.putInt((int)value);break;case 8:b.putLong(value);break;default:throw new IOException("数值尺寸异常");}bytes=b.array();}
        void decimal(float value)throws IOException{if(bytes==null||bytes.length!=4||!Float.isFinite(value))throw new IOException("浮点值无效");bytes=ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(value).array();}
        Value array()throws IOException{return node.type.equals("Array")?this:get("Array");}
    }
    static Node schema(ByteBuffer input,int count,int stringBytes)throws IOException{
        if(count<1||count>100000||stringBytes<0)throw new IOException("资源类型树异常");
        int start=input.position(),end=Math.addExact(start,Math.multiplyExact(count,32));
        if(end>input.limit()-stringBytes)throw new IOException("类型树越界");
        List<Node> nodes=new ArrayList<>();List<Node> stack=new ArrayList<>();Node root=null;
        for(int i=0;i<count;i++){
            int pos=start+i*32;Node n=new Node();n.level=input.get(pos+2)&255;
            n.type=string(input,end,stringBytes,input.getInt(pos+4));n.name=string(input,end,stringBytes,input.getInt(pos+8));n.size=input.getInt(pos+12);n.flags=input.getInt(pos+20);
            if(n.level>128||n.level>stack.size())throw new IOException("类型树层级异常");
            while(stack.size()>n.level)stack.remove(stack.size()-1);
            if(n.level==0){if(root!=null)throw new IOException("类型树多根节点");root=n;}else stack.get(n.level-1).children.add(n);
            stack.add(n);nodes.add(n);
        }
        input.position(end+stringBytes);return root;
    }
    private static String string(ByteBuffer input,int start,int size,int offset)throws IOException{
        if(offset<0){String value=UnityStrings.VALUES.get(offset&0x7fffffff);if(value==null)throw new IOException("未知公共字段字符串");return value;}
        if(offset>=size)throw new IOException("字段名称越界");int end=start+offset;while(end<start+size&&input.get(end)!=0)end++;
        if(end==start+size)throw new IOException("字段名称不完整");byte[] bytes=new byte[end-start-offset];ByteBuffer copy=input.duplicate();copy.position(start+offset);copy.get(bytes);return new String(bytes,StandardCharsets.UTF_8);
    }
    static Value read(Node schema,byte[] raw)throws IOException{
        if(schema==null)throw new IOException("此资源不含可编辑类型树");ByteBuffer in=ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        try{Value value=read(schema,in,0);if(in.remaining()!=0)throw new IOException("资源类型树与数据长度不一致："+schema.type+"，剩余 "+in.remaining());return value;}
        catch(BufferUnderflowException|IllegalArgumentException e){throw new IOException("资源字段越界",e);}
    }
    private static int length(ByteBuffer in,int unit)throws IOException{int n=in.getInt();if(n<0||n>(unit==1?192:16)*1024*1024||n>(in.remaining()/Math.max(1,unit)))throw new IOException("资源数组计数无效");return n;}
    private static Value read(Node node,ByteBuffer in,int depth)throws IOException{
        if(depth>128)throw new IOException("资源字段层级过深");Value value=new Value(node);
        if(node.type.equals("string")){int n=length(in,1);value.bytes=new byte[n];in.get(value.bytes);value.text=new String(value.bytes,StandardCharsets.UTF_8);value.originalText=value.text;in.position(BundleArchive.align(in.position(),4));}
        else if(node.type.equals("TypelessData")){int n=length(in,1);value.bytes=new byte[n];in.get(value.bytes);}
        else if(node.type.equals("Array")){
            if(node.children.size()!=2)throw new IOException("资源数组结构异常");Node item=node.children.get(1);int n=length(in,item.size>0?item.size:1);
            if(item.children.isEmpty()&&item.size==1&&!item.aligned()){value.bytes=new byte[n];in.get(value.bytes);}
            else for(int i=0;i<n;i++)value.children.add(read(item,in,depth+1));
        }else if(!node.children.isEmpty()){for(Node child:node.children)value.children.add(read(child,in,depth+1));}
        else{if(node.size<0||node.size>in.remaining())throw new IOException("不支持的资源字段 "+node.type);value.bytes=new byte[node.size];in.get(value.bytes);}
        if(node.aligned())in.position(BundleArchive.align(in.position(),4));return value;
    }
    static byte[] write(Value value)throws IOException{ByteArrayOutputStream out=new ByteArrayOutputStream();write(value,out,0);return out.toByteArray();}
    static Value empty(Node node)throws IOException{
        Value v=new Value(node);
        if(node.type.equals("string")){v.text="";v.originalText="";v.bytes=new byte[0];}
        else if(node.type.equals("TypelessData"))v.bytes=new byte[0];
        else if(node.type.equals("Array")){}
        else if(!node.children.isEmpty())for(Node child:node.children)v.children.add(empty(child));
        else{if(node.size<0)throw new IOException("不支持的默认字段");v.bytes=new byte[node.size];}
        return v;
    }
    private static void integer(ByteArrayOutputStream out,int n)throws IOException{out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(n).array());}
    private static void align(ByteArrayOutputStream out){while(out.size()%4!=0)out.write(0);}
    private static void write(Value v,ByteArrayOutputStream out,int depth)throws IOException{
        if(depth>128||out.size()>192*1024*1024)throw new IOException("资源序列化超出限制");
        if(v.node.type.equals("string")){byte[] bytes=Objects.equals(v.text,v.originalText)&&v.bytes!=null?v.bytes:v.text.getBytes(StandardCharsets.UTF_8);integer(out,bytes.length);out.write(bytes);align(out);}
        else if(v.node.type.equals("TypelessData")){integer(out,v.bytes.length);out.write(v.bytes);}
        else if(v.node.type.equals("Array")){integer(out,v.bytes!=null?v.bytes.length:v.children.size());if(v.bytes!=null)out.write(v.bytes);else for(Value child:v.children)write(child,out,depth+1);}
        else if(v.bytes!=null)out.write(v.bytes);else for(Value child:v.children)write(child,out,depth+1);
        if(v.node.aligned())align(out);
    }
}
