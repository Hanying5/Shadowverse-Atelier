package com.atelier.android;
import android.graphics.*;
import android.util.Base64;
import java.io.*;
import java.util.*;
import org.json.*;

/** Android-native material inspection for the same WebGL approximation used by the desktop UI. */
final class FoilPreview {
    static final String COMMON="Card/Materials/108641211_M";
    final BundleArchive bundle;final Map<String,SerializedAssets> files=new HashMap<>();
    String materialFile;SerializedAssets.Entry entry;UnityTree.Value material;
    final Map<String,UnityTree.Value> slots=new HashMap<>(),floats=new HashMap<>(),colors=new HashMap<>();
    FoilPreview(byte[] plain)throws Exception{
        bundle=new BundleArchive(plain);for(String f:bundle.files.keySet())if((bundle.flags.get(f)&4)!=0)files.put(f,new SerializedAssets(bundle.files.get(f)));
        for(String f:files.keySet())for(SerializedAssets.Entry e:files.get(f).objects)if(e.type==21){UnityTree.Value v=files.get(f).tree(e);boolean main=false;for(UnityTree.Value pair:v.get("m_SavedProperties").get("m_TexEnvs").array().children)if(pair.get("first").text.equals("_MainTex"))main=true;if(main){materialFile=f;entry=e;material=v;break;}}
        if(material==null)throw new IOException("没有可预览的闪卡材质");UnityTree.Value props=material.get("m_SavedProperties");pairs(props.get("m_TexEnvs"),slots);pairs(props.get("m_Floats"),floats);pairs(props.get("m_Colors"),colors);
    }
    private static void pairs(UnityTree.Value array,Map<String,UnityTree.Value> into)throws IOException{for(UnityTree.Value v:array.array().children)into.put(v.get("first").text,v.get("second"));}
    private float value(String key,float fallback)throws Exception{return floats.containsKey(key)?floats.get(key).decimal():fallback;}
    private boolean exists(String slot)throws Exception{return slots.containsKey(slot)&&slots.get(slot).get("m_Texture").get("m_PathID").number()!=0;}
    private String[] texture(String slot)throws Exception{
        UnityTree.Value pointer=slots.get(slot).get("m_Texture");int index=(int)pointer.get("m_FileID").number();long id=pointer.get("m_PathID").number();String file=materialFile;
        if(index!=0){List<String> external=files.get(materialFile).externals;if(index<1||index>external.size())throw new IOException("闪卡贴图引用越界");file=external.get(index-1);file=file.substring(file.lastIndexOf('/')+1);}
        SerializedAssets data=files.get(file);if(data==null)throw new IOException("闪卡贴图依赖未下载");for(SerializedAssets.Entry e:data.objects)if(e.id==id&&e.type==28)return new String[]{file,data.tree(e).get("m_Name").text,Long.toString(e.id)};throw new IOException("闪卡贴图引用不存在");
    }
    private String image(String slot,UnityTree.Value tint)throws Exception{return image(slot,tint,384);}
    private String image(String slot,UnityTree.Value tint,int limit)throws Exception{
        String[] ref=texture(slot);Bitmap original=new TextureBundle(bundle.encode(),ref[1],ref[0]).bitmap();int w=Math.min(limit,original.getWidth()),h=Math.max(1,Math.round(w*(float)original.getHeight()/original.getWidth()));Bitmap resized=Bitmap.createScaledBitmap(original,w,h,true);if(resized!=original)original.recycle();
        try{if(tint!=null){if(!resized.isMutable()){Bitmap mutable=resized.copy(Bitmap.Config.ARGB_8888,true);resized.recycle();resized=mutable;}int[] pixels=new int[w*h];resized.getPixels(pixels,0,w,0,0,w,h);float r=tint.get("r").decimal(),g=tint.get("g").decimal(),b=tint.get("b").decimal();for(int i=0;i<pixels.length;i++){int c=pixels[i];pixels[i]=(c&0xff000000)|Math.min(255,Math.max(0,Math.round(((c>>>16)&255)*r)))<<16|Math.min(255,Math.max(0,Math.round(((c>>>8)&255)*g)))<<8|Math.min(255,Math.max(0,Math.round((c&255)*b)));}resized.setPixels(pixels,0,w,0,0,w,h);}
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();resized.compress(Bitmap.CompressFormat.PNG,100,bytes);return "data:image/png;base64,"+Base64.encodeToString(bytes.toByteArray(),Base64.NO_WRAP);
        }finally{resized.recycle();}
    }
    private JSONArray vector(UnityTree.Value v,String a,String b)throws Exception{return new JSONArray().put((double)v.get(a).decimal()).put((double)v.get(b).decimal());}
    JSONObject preview()throws Exception{
        JSONArray layers=new JSONArray(),distortion=new JSONArray();Set<String> keywords=new HashSet<>();UnityTree.Value valid=material.optional("m_ValidKeywords");if(valid!=null)for(UnityTree.Value v:valid.array().children)keywords.add(v.text);
        for(String slot:new TreeSet<>(slots.keySet()))if(slot.matches("_(Front|Back|Middle)[0-9]+Tex")&&exists(slot)){
            String key=slot.substring(0,slot.length()-3),required=key.startsWith("_Middle")?Integer.parseInt(key.substring(7))<=2?"USE_MIDDLE1_2":"USE_MIDDLE3_4":key.matches("_(Back|Front)[34]")?key.startsWith("_Back")?"USE_BACK3_4":"USE_FRONT3_4":null;
            if(valid!=null&&required!=null&&!keywords.contains(required))continue;UnityTree.Value env=slots.get(slot),color=colors.get(key+"Color");
            layers.put(new JSONObject().put("kind",key).put("image",image(slot,color)).put("u",value(key+"ScrollU",0)).put("v",value(key+"ScrollV",0)).put("rotation",value(key+"Rotate",0)).put("angle",value(key+"ScrollAngle",0)).put("offset",vector(env.get("m_Offset"),"x","y")).put("scale",vector(env.get("m_Scale"),"x","y")).put("flash",(valid==null||keywords.contains("USE_FLASH"))&&value(key+"_Flash",0)!=0).put("speed",value(key+"FlashSpeed",1)).put("minimum",value(key+"FlashMin",0)).put("maximum",value(key+"FlashMax",1)).put("spiral",value(key+"Spiral",0)).put("warp",(int)value(key+"_Distortion",0)).put("motion",(int)value(key+"_MoveType",1)).put("fixed",value(key+"FixedRotate",0)).put("blend",(int)value(key+"_RenderType",1)).put("alpha",color==null?1:color.get("a").decimal()));
        }
        for(int i=1;i<=2;i++){String key="_Distortion"+i,slot=key+"Tex";if(!exists(slot)||valid!=null&&!keywords.contains("USE_DISTORTION"+i)){distortion.put(JSONObject.NULL);continue;}UnityTree.Value env=slots.get(slot);distortion.put(new JSONObject().put("image",image(slot,null)).put("radial",texture(slot)[1].toLowerCase(Locale.ROOT).contains("_ring")).put("scale",vector(env.get("m_Scale"),"x","y")).put("offset",vector(env.get("m_Offset"),"x","y")).put("u",value(key+"ScrollU",0)).put("v",value(key+"ScrollV",0)).put("angle",value(key+"ScrollAngle",0)).put("rotation",value(key+"Rotate",0)).put("motion",(int)value(key+"_MoveType",1)).put("fixed",0).put("spiral",value(key+"Spiral",0)).put("intensity",new JSONArray().put(value(key+"IntensityU",0)).put(value(key+"IntensityV",0))));}
        return new JSONObject().put("layers",layers).put("distortion",distortion).put("mask",exists("_MaskTex")?image("_MaskTex",null):JSONObject.NULL).put("secondary",exists("_MaskTexSub")?image("_MaskTexSub",null):JSONObject.NULL);
    }
    JSONObject nativeInputs()throws Exception{
        JSONObject values=new JSONObject(),textures=new JSONObject();
        for(String key:floats.keySet())values.put(key,new JSONArray().put(floats.get(key).decimal()));
        for(String key:colors.keySet()){UnityTree.Value c=colors.get(key);values.put(key,new JSONArray().put(c.get("r").decimal()).put(c.get("g").decimal()).put(c.get("b").decimal()).put(c.get("a").decimal()));}
        for(String key:slots.keySet()){UnityTree.Value env=slots.get(key);values.put(key+"_ST",new JSONArray().put(env.get("m_Scale").get("x").decimal()).put(env.get("m_Scale").get("y").decimal()).put(env.get("m_Offset").get("x").decimal()).put(env.get("m_Offset").get("y").decimal()));if(!key.equals("_MainTex")&&exists(key))textures.put(key,image(key,null,2048));}
        return new JSONObject().put("values",values).put("textures",textures);
    }
    void preset(String mode)throws Exception{
        String[] selected;float[][] tints;float[] speeds;
        if(mode.equals("common:frost")){selected=new String[]{"_Back3","_Back4","_Front2"};tints=new float[][]{{.35f,.64f,.83f},{.61f,.84f,1},{.61f,.85f,.96f}};speeds=new float[]{.57f,.70f,.61f};}
        else if(mode.equals("common:silk")){selected=new String[]{"_Back1","_Back2","_Middle1","_Front2"};tints=new float[][]{{.76f,.51f,.86f},{.70f,.38f,.65f},{.42f,.24f,.50f},{.49f,.37f,.64f}};speeds=new float[]{.53f,.69f,.46f,.77f};}
        else{selected=new String[]{"_Back2","_Front1","_Front3"};tints=new float[][]{{1,.64f,.48f},{.86f,.62f,.29f},{.34f,.21f,.11f}};speeds=new float[]{.52f,.76f,.68f};}
        Set<String> active=new HashSet<>(Arrays.asList("_MainTex","_MaskTex"));for(String key:selected)active.add(key+"Tex");
        for(String slot:slots.keySet())if(!active.contains(slot)){UnityTree.Value p=slots.get(slot).get("m_Texture");p.get("m_FileID").number(0);p.get("m_PathID").number(0);}
        for(String key:floats.keySet()){if(key.contains("Intensity")||key.endsWith("_Distortion"))floats.get(key).decimal(0);if(key.startsWith("_Flag")&&key.endsWith("MoveType")){String layer=key.substring(5,key.length()-8);if(!Arrays.asList(selected).contains("_"+layer))floats.get(key).decimal(-1);}}
        for(int i=0;i<selected.length;i++){String key=selected[i];for(String suffix:new String[]{"ScrollU","ScrollV","Rotate","FlashSpeed"})if(floats.containsKey(key+suffix))floats.get(key+suffix).decimal(value(key+suffix,0)*speeds[i]);UnityTree.Value color=colors.get(key+"Color");if(color!=null){color.get("r").decimal(tints[i][0]);color.get("g").decimal(tints[i][1]);color.get("b").decimal(tints[i][2]);}}
        if(mode.equals("common:frost")&&slots.containsKey("_Back3Tex")){UnityTree.Value scale=slots.get("_Back3Tex").get("m_Scale");scale.get("x").decimal(scale.get("x").decimal()/3);scale.get("y").decimal(scale.get("y").decimal()/3);for(String axis:new String[]{"U","V"})if(floats.containsKey("_Back3Scroll"+axis))floats.get("_Back3Scroll"+axis).decimal(value("_Back3Scroll"+axis,0)/3);}
        files.get(materialFile).save(entry,material);bundle.files.put(materialFile,files.get(materialFile).encode());
        if(mode.equals("common:frost"))frostTexture();
        if(exists("_MaskTex")){String[] ref=texture("_MaskTex");Bitmap mask=Bitmap.createBitmap(128,128,Bitmap.Config.ARGB_8888);int[] pixels=new int[128*128];for(int y=0;y<128;y++)for(int x=0;x<128;x++){double u=x/127.0,v=y/127.0,weight=mode.equals("common:frost")?Math.max(Math.exp(-Math.pow((u-.88)/.24,2)-Math.pow((v-.24)/.29,2)),Math.exp(-Math.pow((u-.10)/.25,2)-Math.pow((v-.76)/.31,2))):mode.equals("common:silk")?Math.exp(-Math.pow((v-.80+.15*u)/.16,2)):Math.exp(-Math.pow((u-.14)/.32,2)-Math.pow((v-.82)/.34,2));int c=(int)Math.round(235*weight);pixels[y*128+x]=0xff000000|c<<16|c<<8|c;}mask.setPixels(pixels,0,128,0,0,128,128);try{byte[] changed=LayerTextures.replace(bundle.encode(),ref[1],ref[0],Long.parseLong(ref[2]),mask);BundleArchive next=new BundleArchive(changed);bundle.files.clear();bundle.files.putAll(next.files);bundle.flags.clear();bundle.flags.putAll(next.flags);}finally{mask.recycle();}}
    }
    private void frostTexture()throws Exception{
        if(!exists("_Back3Tex"))return;String[] ref=texture("_Back3Tex");Bitmap original=new TextureBundle(bundle.encode(),ref[1],ref[0]).bitmap(),source=Bitmap.createScaledBitmap(original,256,256,true);if(source!=original)original.recycle();Bitmap tile=Bitmap.createBitmap(768,768,Bitmap.Config.ARGB_8888);tile.eraseColor(Color.BLACK);Canvas canvas=new Canvas(tile);Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);Random random=new Random(48219);List<int[]> centers=new ArrayList<>();
        for(int i=0;i<36;i++){int diameter=i<18?67+random.nextInt(46):18+random.nextInt(21),x=0,y=0;boolean accepted=false;for(int attempt=0;attempt<2048;attempt++){x=random.nextInt(768);y=random.nextInt(768);accepted=true;for(int[] c:centers){int dx=Math.abs(x-c[0]),dy=Math.abs(y-c[1]);if(Math.hypot(Math.min(dx,768-dx),Math.min(dy,768-dy))<=(diameter+c[2])*.5+9){accepted=false;break;}}if(accepted)break;}if(!accepted)continue;centers.add(new int[]{x,y,diameter});Rect crop=i<18?new Rect(131,132,252,251):new Rect(113,17,155,59);for(int dx=-768;dx<=768;dx+=768)for(int dy=-768;dy<=768;dy+=768)canvas.drawBitmap(source,crop,new RectF(x-diameter*.5f+dx,y-diameter*.5f+dy,x+diameter*.5f+dx,y+diameter*.5f+dy),paint);}
        try{BundleArchive changed=new BundleArchive(LayerTextures.replace(bundle.encode(),ref[1],ref[0],Long.parseLong(ref[2]),tile));bundle.files.clear();bundle.files.putAll(changed.files);bundle.flags.clear();bundle.flags.putAll(changed.flags);}finally{source.recycle();tile.recycle();}
    }
    byte[] encode()throws IOException{return bundle.encode();}
}
