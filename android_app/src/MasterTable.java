package com.atelier.android;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

final class MasterTable {
    final byte[] bytes;
    final int start;
    final Map<String,List<Number>> directory;
    final List<List<Object>> labels;
    final Map<String,List<Object>> byLabel = new LinkedHashMap<>();
    final Map<String,String> originalLabels=new HashMap<>();
    final Map<Long,String> cardKeys = new LinkedHashMap<>();
    final Map<Long,Set<Long>> links = new HashMap<>();
    final Map<Long,Integer> costs=new HashMap<>(),jobs=new HashMap<>(),rarities=new HashMap<>();
    final Map<Long,String> packs=new HashMap<>();
    final Map<Long,Integer> types = new HashMap<>();
    final Map<Long,Map<String,String>> voiceEvents=new HashMap<>();
    final Map<Long,String> voices=new HashMap<>();
    final Map<Long,String> artwork=new HashMap<>();
    final Map<Long,Long> evolved=new HashMap<>();
    private final Map<Long,Long> resourceByCard = new HashMap<>();
    private final Map<Long,String> resourceGroup = new HashMap<>();
    private final Map<Long,Set<Long>> sharedFields=new HashMap<>();
    private final Map<String,Set<Long>> linkedResources = new HashMap<>();
    private final Map<Long,Integer> fieldOffsets = new HashMap<>();
    private byte[] originalFields, editedFields;
    final Map<Long,String> descriptions = new HashMap<>();
    final Map<Long,List<String>> skills = new HashMap<>();
    final Map<Long,String> homeNames=new LinkedHashMap<>();
    final Map<Long,List<Long>> catalogGroups=new LinkedHashMap<>();
    final Map<Long,Long> packIds=new HashMap<>();
    final Map<Long,List<String>> styleArt=new HashMap<>();
    final Map<String,Long> resourceForArt=new HashMap<>();
    final Map<String,String> premiumArt=new HashMap<>();
    final Map<String,String> artVoices=new HashMap<>();
    final Map<String,Map<String,String>> artEvents=new HashMap<>();

    @SuppressWarnings("unchecked")
    MasterTable(byte[] bytes) throws IOException {
        this.bytes=bytes;
        Reader header=new Reader(bytes);
        directory=(Map<String,List<Number>>)header.read();
        start=header.position();
        labels=(List<List<Object>>)table("MasterTextLabel");
        for(List<Object> row:labels) if(row.size()>=2) byLabel.put((String)row.get(0),row);
        for(Map.Entry<String,List<Object>> entry:byLabel.entrySet())originalLabels.put(entry.getKey(),(String)entry.getValue().get(1));
        for(Object value:table("HomeIllustrationMaster")){
            long home=id(((List<?>)value).get(0));List<Object> title=byLabel.get("HomeIllustrationName_"+home);
            homeNames.put(home,title==null?"主界面 "+home:String.valueOf(title.get(1)));
        }
        Map<Long,List<?>> texts=new HashMap<>();
        for(Object value:table("CardText")){
            List<?> row=(List<?>)value;
            texts.put(id(row.get(0)),row);
        }
        Map<Long,String> resourceArt=new HashMap<>(),resourceVoice=new HashMap<>();
        Map<Long,Map<String,String>> resourceEvents=new HashMap<>();
        Map<String,Set<Long>> byTexture=new HashMap<>();
        for(Object value:table("CardResourceMaster")){
            List<?> row=(List<?>)value;resourceArt.put(id(row.get(0)),String.valueOf(row.get(1)));
            String artKey=String.valueOf(row.get(1));long resourceId=id(row.get(0));
            // Match actual texture AND base UV resource. Emblems can reuse the latter alone.
            if(row.size()>=38 && row.get(1)!=null && row.get(2)!=null && !"0".equals(artKey)){
                Set<Long> peers=byTexture.computeIfAbsent(artKey+"/"+row.get(2),k->new HashSet<>());
                peers.add(resourceId);
                sharedFields.put(resourceId,peers);
            }
            // Emblems/tokens can reuse the same artwork with zero UVs. Prefer the
            // canonical resource whose ID equals its artwork, independent of row order.
            boolean selectedArtResource=!resourceForArt.containsKey(artKey)||artKey.equals(Long.toString(resourceId));
            if(selectedArtResource)resourceForArt.put(artKey,resourceId);
            if(row.size()>38&&row.get(38)!=null)resourceVoice.put(id(row.get(0)),String.valueOf(row.get(38)));
            Map<String,String> events=new LinkedHashMap<>();
            int[] indexes={39,41,42,43,45,46,47,48,49,50};
            String[] titles={"出牌时","攻击时","进化后攻击时","进化时","被破坏时","进化后被破坏时","衍生卡被破坏时","技能发动时","进化后技能发动时","行动时"};
            for(int i=0;i<indexes.length;i++)if(row.size()>indexes[i]&&row.get(indexes[i]) instanceof String)
                for(String event:((String)row.get(indexes[i])).split(","))if(!event.isEmpty()){
                    String label=event.contains("_sp")?"超进化时":titles[i];events.put(event,label);
                }
            resourceEvents.put(id(row.get(0)),events);
            if(selectedArtResource){artEvents.put(artKey,events);artVoices.remove(artKey);if(resourceVoice.containsKey(resourceId))artVoices.put(artKey,resourceVoice.get(resourceId));}
        }
        for(Object value:table("CardMaster")){
            List<?> row=(List<?>)value;
            long card=id(row.get(0));
            long resource=id(row.get(2));
            artwork.put(card,resourceArt.get(resource));voices.put(card,resourceVoice.get(resource));voiceEvents.put(card,resourceEvents.getOrDefault(resource,Collections.emptyMap()));
            evolved.put(card,id(row.get(7)));
            String pack="CPN_"+id(row.get(3));packs.put(card,byLabel.containsKey(pack)?String.valueOf(byLabel.get(pack).get(1)):"卡包 "+row.get(3));
            packIds.put(card,id(row.get(3)));
            String group=row.get(6)+"/"+row.get(1);
            resourceByCard.put(card,resource);
            resourceGroup.put(card,group);
            linkedResources.computeIfAbsent(group,k->new HashSet<>()).addAll(fieldPeers(resource));
            List<?> text=texts.get(id(row.get(4)));
            if(text!=null){
                String key=(String)text.get(1);
                if(byLabel.containsKey(key))cardKeys.put(card,key);
                descriptions.put(card,(String)text.get(2));
            }
        }
        Map<Long,String> stats=new HashMap<>();
        for(Object value:table("BaseCardMaster")){
            List<?> row=(List<?>)value;
            Set<Long> related=new HashSet<>();
            for(int i=9;i<Math.min(row.size(),12);i++)
                for(Object reference:(List<?>)row.get(i)) related.add(id(reference));
            links.put(id(row.get(0)),related);
            types.put(id(row.get(0)),((Number)row.get(1)).intValue());
            jobs.put(id(row.get(0)),((Number)row.get(2)).intValue());costs.put(id(row.get(0)),((Number)row.get(4)).intValue());rarities.put(id(row.get(0)),((Number)row.get(8)).intValue());
            stats.put(id(row.get(0)),Arrays.asList(row.get(3),row.get(5),row.get(6),row.get(7)).toString());
        }
        for(Object value:table("SkillMaster")){
            List<?> row=(List<?>)value;
            skills.computeIfAbsent(id(row.get(4)),k->new ArrayList<>()).add("SSL_"+id(row.get(0)));
        }
        Map<Long,List<String>> rules=new HashMap<>();for(String key:byLabel.keySet())if(key.matches("SD_[0-9]+_.+")){String[] parts=key.split("_",3);rules.computeIfAbsent(Long.parseLong(parts[1]),k->new ArrayList<>()).add(parts[2]+"="+byLabel.get(key).get(1));}
        Map<List<Object>,List<Long>> groups=new LinkedHashMap<>();
        for(long card:links.keySet()){if(!cardKeys.containsKey(card)||types.getOrDefault(card,0)>=5&&types.getOrDefault(card,0)<=7)continue;List<String> rule=rules.getOrDefault(card,new ArrayList<>());Collections.sort(rule);
            List<Object> key=Arrays.asList(name(card),types.get(card),jobs.get(card),costs.get(card),rarities.get(card),artwork.get(card),artwork.get(evolved.get(card)),voices.get(card),stats.get(card),rule);groups.computeIfAbsent(key,k->new ArrayList<>()).add(card);
        }
        for(List<Long> group:groups.values()){group.sort(Comparator.comparing((Long c)->packIds.getOrDefault(c,99999L)>=80000).thenComparingLong(c->c));catalogGroups.put(group.get(0),group);}
        if(directory.containsKey("CardStyleResource")){
            Map<Long,Map<Long,String>> styles=new HashMap<>();for(Object value:table("CardStyleResource")){List<?> row=(List<?>)value;String art=resourceArt.get(id(row.get(2)));if(art!=null)styles.computeIfAbsent(id(row.get(1)),k->new TreeMap<>()).put(id(row.get(0)),art);}
            for(long card:cardKeys.keySet()){Map<Long,String> variants=styles.get(card);if(variants==null)continue;styleArt.put(card,new ArrayList<>(variants.values()));Map<Long,String> premium=types.getOrDefault(card,0)==1&&evolved.getOrDefault(card,card)!=card?styles.get(evolved.get(card)):null;if(premium!=null)for(long style:variants.keySet())if(premium.containsKey(style)&&!variants.get(style).equals(premium.get(style))){premiumArt.put(variants.get(style),premium.get(style));premiumArt.put(Long.toString(Long.parseLong(variants.get(style))+1),Long.toString(Long.parseLong(premium.get(style))+1));}}
        }
        Map<String,Set<String>> shared=new HashMap<>();
        for(long card:styleArt.keySet()){String art=artwork.get(card);if(art!=null)shared.computeIfAbsent(art,k->new TreeSet<>()).addAll(styleArt.get(card));}
        for(long card:cardKeys.keySet()){Set<String> list=shared.get(artwork.get(card));if(list!=null)styleArt.put(card,new ArrayList<>(list));}

    }

    static long id(Object value){return ((Number)value).longValue();}

    Map<String,String> homeMessages(long home){
        String prefix="HomeIllustMessageText_dx_home_"+home+"_";Map<String,String> values=new LinkedHashMap<>();
        for(Map.Entry<String,List<Object>> entry:byLabel.entrySet())if(entry.getKey().startsWith(prefix))values.put(entry.getKey().substring(prefix.length()),String.valueOf(entry.getValue().get(1)));
        return values;
    }
    void setHomeMessages(long home,Map<String,String> messages)throws IOException{
        String prefix="HomeIllustMessageText_dx_home_"+home+"_";
        for(String key:homeMessages(home).keySet()){
            String value=messages.getOrDefault(key,"");if(value.length()>4096)throw new IOException("主界面台词过长");
            byLabel.get(prefix+key).set(1,value);
        }
    }

    String name(long card){
        List<Object> row=byLabel.get(cardKeys.get(card));
        return row==null?"":(String)row.get(1);
    }

    private List<?> table(String name) throws IOException {
        return (List<?>)new Reader(rawTable(name)).read();
    }

    private byte[] rawTable(String name) throws IOException {
        List<Number> entry=directory.get(name);
        if(entry==null)throw new IOException("资源缺少 "+name);
        int offset=start+entry.get(0).intValue(),size=entry.get(1).intValue();
        if(offset<start||size<0||offset>bytes.length-size)throw new IOException("资源目录无效");
        byte[] data=Arrays.copyOfRange(bytes,offset,offset+size);
        Extension ext=(Extension)new Reader(data).read();
        if(ext.type!=99||ext.data.length<5||(ext.data[0]&255)!=210)throw new IOException("不支持的主表压缩格式");
        DataInputStream packed=new DataInputStream(new ByteArrayInputStream(ext.data,1,ext.data.length-1));
        int length=packed.readInt();
        return unpackLz4(ext.data,5,length);
    }

    void rename(long card,String title){
        title=title.trim();
        if(title.isEmpty()||title.length()>60||title.matches("(?s).*[<>『』\\p{Cntrl}].*"))
            throw new IllegalArgumentException("请输入 1–60 个字符的单行名称");
        String old=name(card);
        if(old.isEmpty())throw new IllegalArgumentException("找不到卡名记录");
        if(old.equals(title))return;
        Set<String> references=new HashSet<>();
        for(Map.Entry<Long,Set<Long>> entry:links.entrySet()){
            if(!entry.getValue().contains(card))continue;
            boolean ambiguous=false;
            for(long other:entry.getValue()){
                if(other==card)continue;
                if(name(other).equals(title))throw new IllegalArgumentException("关联效果引用了同名卡牌，请换一个名称");
                if(name(other).equals(old))ambiguous=true;
            }
            if(ambiguous)continue;
            references.add(descriptions.get(entry.getKey()));
            references.addAll(skills.getOrDefault(entry.getKey(),Collections.emptyList()));
        }
        for(String reference:references){
            List<Object> row=byLabel.get(reference);
            if(row==null)continue;
            String text=(String)row.get(1);
            row.set(1,text.replace("『"+old+"』","『"+title+"』")
                .replace("『<color=Keyword>"+old+"</color>』","『<color=Keyword>"+title+"</color>』"));
        }
        byLabel.get(cardKeys.get(card)).set(1,title);
        if(card==10734120){
            List<Object> summon=byLabel.get("ENT_107341200");
            if(summon!=null){
                String oldSummon=(String)summon.get(1);
                String summonTitle=title.equals(originalLabels.get(cardKeys.get(card)))?originalLabels.get("ENT_107341200"):title;
                summon.set(1,summonTitle);
                List<Object> alternate=byLabel.get("ENT_107341250");
                if(alternate!=null)alternate.set(1,title.equals(originalLabels.get(cardKeys.get(card)))?originalLabels.get("ENT_107341250"):title);
                for(String key:Arrays.asList("SD_10734120_01","SD_86534930_01","SSL_107341205","SSL_865349302","CN_86534930")){
                    List<Object> row=byLabel.get(key);
                    if(row!=null)row.set(1,((String)row.get(1)).replace(oldSummon,summonTitle));
                }
            }
        }
    }

    private void loadFields() throws IOException {
        if(editedFields!=null)return;
        byte[] data=rawTable("CardResourceMaster");
        Reader reader=new Reader(data);
        int rows=reader.arrayLength();
        Map<Long,Integer> offsets=new HashMap<>();
        for(int row=0;row<rows;row++){
            int count=reader.arrayLength();
            long resource=id(reader.read());
            int startOffset=0;
            boolean supported=count>=38;
            for(int i=1;i<count;i++){
                int pos=reader.position();
                if(i==26)startOffset=pos;
                if(i>=26&&i<38&&(data[pos]&255)!=202)supported=false;
                reader.read();
            }
            if(supported)offsets.put(resource,startOffset);
        }
        originalFields=data;
        editedFields=data.clone();
        fieldOffsets.putAll(offsets);
    }

    float[] field(long card,int state,boolean original)throws IOException{
        return resourceField(resourceByCard.get(card),state,original);
    }
    float[] resourceField(Long resource,int state,boolean original)throws IOException{
        if(state<0||state>=3)throw new IOException("无效战场状态");
        loadFields();
        Integer offset=fieldOffsets.get(resource);
        if(offset==null)throw new IOException("此卡没有战场取景数据");
        java.nio.ByteBuffer buf=java.nio.ByteBuffer.wrap(original?originalFields:editedFields);
        float[] values=new float[4];
        for(int i=0;i<4;i++)values[i]=buf.getFloat(offset+1+(state*4+i)*5);
        return values;
    }

    void setField(long card,int state,float[] values)throws IOException{
        field(card,state,false);
        if(values!=null){
            if(values.length!=4)throw new IOException("取景参数数量错误");
            for(float v:values)if(!Float.isFinite(v)||Math.abs(v)>10)throw new IOException("取景参数超出范围");
            if(values[0]<=0||values[1]<=0)throw new IOException("取景宽高必须大于零");
        }
        java.nio.ByteBuffer buf=java.nio.ByteBuffer.wrap(editedFields);
        for(long key:linkedResources.get(resourceGroup.get(card))){
            Integer pos=fieldOffsets.get(key);
            if(pos==null)continue;
            int start=pos+state*20;
            if(values==null)System.arraycopy(originalFields,start,editedFields,start,20);
            else for(int i=0;i<4;i++)buf.putFloat(start+1+5*i,values[i]);
        }
    }

    Set<Long> fieldPeers(long resource){
        return sharedFields.getOrDefault(resource,Collections.singleton(resource));
    }
    void setResourceField(long resource,int state,float[] values)throws IOException{
        resourceField(resource,state,false);
        if(values!=null){if(values.length!=4)throw new IOException("取景参数数量错误");for(float v:values)if(!Float.isFinite(v)||Math.abs(v)>10)throw new IOException("取景参数超出范围");if(values[0]<=0||values[1]<=0)throw new IOException("取景范围必须大于零");}
        int offset=fieldOffsets.get(resource)+state*20;
        if(values==null)System.arraycopy(originalFields,offset,editedFields,offset,20);
        else for(int i=0;i<4;i++)java.nio.ByteBuffer.wrap(editedFields).putFloat(offset+1+5*i,values[i]);
    }
    MasterTable copyForEdit()throws IOException{
        MasterTable copy=new MasterTable(bytes);
        for(Map.Entry<String,List<Object>> entry:byLabel.entrySet())
            copy.byLabel.get(entry.getKey()).set(1,entry.getValue().get(1));
        if(editedFields!=null){copy.loadFields();System.arraycopy(editedFields,0,copy.editedFields,0,editedFields.length);}
        return copy;
    }
    void restoreCardFrom(MasterTable original,long card)throws IOException{
        if(!Objects.equals(artwork.get(card),original.artwork.get(card))||!cardKeys.containsKey(card))throw new IOException("备份与当前卡牌版本不匹配");
        rename(card,original.name(card));
        loadFields();original.loadFields();
        Set<Long> resources=linkedResources.get(resourceGroup.get(card));
        if(resources!=null)for(long resource:resources){
            Integer to=fieldOffsets.get(resource),from=original.fieldOffsets.get(resource);
            if(to!=null&&from!=null)System.arraycopy(original.editedFields,from,editedFields,to,60);
        }
    }
    boolean labelsEdited(){
        for(Map.Entry<String,List<Object>> entry:byLabel.entrySet())
            if(!Objects.equals(originalLabels.get(entry.getKey()),entry.getValue().get(1)))return true;
        return false;
    }
    boolean fieldsEdited(){return editedFields!=null&&!Arrays.equals(originalFields,editedFields);}
    Map<Long,float[]> changedResourceFields()throws IOException{
        Map<Long,float[]> result=new LinkedHashMap<>();if(!fieldsEdited())return result;
        for(long id:fieldOffsets.keySet()){float[] all=new float[12];boolean changed=false;for(int state=0;state<3;state++){float[] next=resourceField(id,state,false),old=resourceField(id,state,true);System.arraycopy(next,0,all,state*4,4);changed|=!Arrays.equals(next,old);}if(changed)result.put(id,all);}return result;
    }
    Set<Long> resourcesFor(long card){return linkedResources.getOrDefault(resourceGroup.get(card),Collections.emptySet());}
    MasterTable rebaseEditsOnto(MasterTable fresh,long restoredCard)throws IOException{
        String excluded=cardKeys.get(restoredCard);for(long card:cardKeys.keySet())if(!Objects.equals(cardKeys.get(card),excluded)&&fresh.cardKeys.containsKey(card)&&!Objects.equals(name(card),originalLabels.get(cardKeys.get(card))))fresh.rename(card,name(card));
        Set<Long> omitted=resourcesFor(restoredCard);for(Map.Entry<Long,float[]> entry:changedResourceFields().entrySet())if(!omitted.contains(entry.getKey()))for(int state=0;state<3;state++)fresh.setResourceField(entry.getKey(),state,Arrays.copyOfRange(entry.getValue(),state*4,state*4+4));return fresh;
    }
    byte[] encode() throws IOException {
        byte[] packed=bytes;
        if(labelsEdited()){
            ByteArrayOutputStream raw=new ByteArrayOutputStream();
            write(new DataOutputStream(raw),labels);
            packed=replaceTable("MasterTextLabel",raw.toByteArray(),bytes,start,directory);
        }
        if(!fieldsEdited())return packed;
        Reader reader=new Reader(packed);
        @SuppressWarnings("unchecked")
        Map<String,List<Number>> entries=(Map<String,List<Number>>)reader.read();
        return replaceTable("CardResourceMaster",editedFields,packed,reader.position(),entries);
    }

    private static byte[] replaceTable(String name,byte[] source,byte[] bytes,int start,Map<String,List<Number>> directory)throws IOException{
        ByteArrayOutputStream payload=new ByteArrayOutputStream();
        DataOutputStream pack=new DataOutputStream(payload);
        pack.writeByte(210);pack.writeInt(source.length);
        pack.writeByte(Math.min(source.length,15)<<4);
        if(source.length>=15){
            int remaining=source.length-15;
            while(remaining>=255){pack.writeByte(255);remaining-=255;}
            pack.writeByte(remaining);
        }
        pack.write(source);
        List<Number> changed=directory.get(name);
        int offset=changed.get(0).intValue(),oldLength=changed.get(1).intValue();
        byte[] compressed=payload.toByteArray();
        int size=compressed.length+6;
        ByteArrayOutputStream output=new ByteArrayOutputStream();
        DataOutputStream out=new DataOutputStream(output);
        out.writeByte(0xdf);out.writeInt(directory.size());
        for(Map.Entry<String,List<Number>> entry:directory.entrySet()){
            write(out,entry.getKey());
            int position=entry.getValue().get(0).intValue();
            out.writeByte(0x92);out.writeByte(0xd2);
            out.writeInt(position>offset?position+size-oldLength:position);
            out.writeByte(0xd2);
            out.writeInt(entry.getKey().equals(name)?size:entry.getValue().get(1).intValue());
        }
        out.write(bytes,start,offset);
        out.writeByte(0xc9);out.writeInt(compressed.length);out.writeByte(99);out.write(compressed);
        out.write(bytes,start+offset+oldLength,bytes.length-start-offset-oldLength);
        return output.toByteArray();
    }

    static byte[] unpackLz4(byte[] input,int from,int length) throws IOException {
        if(length<0||length>128*1024*1024)throw new IOException("主表过大");
        byte[] output=new byte[length];
        int p=from,q=0;
        while(p<input.length){
            int token=input[p++]&255, literals=token>>>4;
            if(literals==15){int extra;do{extra=input[p++]&255;literals+=extra;}while(extra==255);}
            System.arraycopy(input,p,output,q,literals);p+=literals;q+=literals;
            if(p==input.length)break;
            int distance=(input[p++]&255)|((input[p++]&255)<<8);
            if(distance==0||distance>q)throw new IOException("LZ4 距离无效");
            int count=token&15;
            if(count==15){int extra;do{extra=input[p++]&255;count+=extra;}while(extra==255);}
            count+=4;
            while(count-->0){output[q]=output[q-distance];q++;}
        }
        if(q!=length)throw new IOException("LZ4 长度不匹配");
        return output;
    }

    private static final class Extension {
        final int type; final byte[] data;
        Extension(int type,byte[] data){this.type=type;this.data=data;}
    }

    private static final class Reader {
        final byte[] bytes;
        final ByteArrayInputStream stream;
        final DataInputStream input;
        Reader(byte[] bytes){this.bytes=bytes;stream=new ByteArrayInputStream(bytes);input=new DataInputStream(stream);}
        int position(){return bytes.length-stream.available();}
        byte[] data(int n)throws IOException{
            if(n<0||n>stream.available())throw new IOException("MessagePack 长度超出文件");
            byte[] result=new byte[n];input.readFully(result);return result;
        }
        Object read()throws IOException {
            int type=input.readUnsignedByte();
            if(type<=127)return type;
            if(type>=224)return (int)(byte)type;
            if((type&0xe0)==0xa0)return new String(data(type&31),StandardCharsets.UTF_8);
            if((type&0xf0)==0x90)return array(type&15);
            if((type&0xf0)==0x80)return map(type&15);
            switch(type){
                case 0xc0:return null;
                case 0xc2:return false;
                case 0xc3:return true;
                case 0xc4:return data(input.readUnsignedByte());
                case 0xc5:return data(input.readUnsignedShort());
                case 0xc6:return data(input.readInt());
                case 0xc7:return extension(input.readUnsignedByte());
                case 0xc8:return extension(input.readUnsignedShort());
                case 0xc9:return extension(input.readInt());
                case 0xca:return input.readFloat();
                case 0xcb:return input.readDouble();
                case 0xcc:return input.readUnsignedByte();
                case 0xcd:return input.readUnsignedShort();
                case 0xce:return Integer.toUnsignedLong(input.readInt());
                case 0xcf:case 0xd3:return input.readLong();
                case 0xd0:return input.readByte();
                case 0xd1:return input.readShort();
                case 0xd2:return input.readInt();
                case 0xd4:return extension(1);
                case 0xd5:return extension(2);
                case 0xd6:return extension(4);
                case 0xd7:return extension(8);
                case 0xd8:return extension(16);
                case 0xd9:return new String(data(input.readUnsignedByte()),StandardCharsets.UTF_8);
                case 0xda:return new String(data(input.readUnsignedShort()),StandardCharsets.UTF_8);
                case 0xdb:return new String(data(input.readInt()),StandardCharsets.UTF_8);
                case 0xdc:return array(input.readUnsignedShort());
                case 0xdd:return array(input.readInt());
                case 0xde:return map(input.readUnsignedShort());
                case 0xdf:return map(input.readInt());
                default:throw new IOException("未知 MessagePack 标记 "+type);
            }
        }
        int arrayLength()throws IOException{
            int tag=input.readUnsignedByte();
            if((tag&0xf0)==0x90)return tag&15;
            if(tag==0xdc)return input.readUnsignedShort();
            if(tag==0xdd){int n=input.readInt();if(n>=0&&n<=stream.available())return n;}
            throw new IOException("无效的资源表数组");
        }
        Extension extension(int n)throws IOException{return new Extension(input.readByte(),data(n));}
        List<Object> array(int n)throws IOException{
            if(n<0||n>stream.available())throw new IOException("无效数组长度");
            List<Object> list=new ArrayList<>();
            for(int i=0;i<n;i++)list.add(read());
            return list;
        }
        Map<Object,Object> map(int n)throws IOException{
            if(n<0||n>stream.available()/2)throw new IOException("无效字典长度");
            Map<Object,Object> map=new LinkedHashMap<>();
            for(int i=0;i<n;i++)map.put(read(),read());
            return map;
        }
    }

    private static void write(DataOutputStream out,Object value)throws IOException{
        if(value instanceof String){
            byte[] data=((String)value).getBytes(StandardCharsets.UTF_8);
            if(data.length<32)out.writeByte(0xa0|data.length);
            else if(data.length<256){out.writeByte(0xd9);out.writeByte(data.length);}
            else if(data.length<65536){out.writeByte(0xda);out.writeShort(data.length);}
            else{out.writeByte(0xdb);out.writeInt(data.length);}
            out.write(data);
        }else if(value instanceof List){
            List<?> list=(List<?>)value;
            if(list.size()<16)out.writeByte(0x90|list.size());
            else{out.writeByte(0xdd);out.writeInt(list.size());}
            for(Object item:list)write(out,item);
        }else if(value==null)out.writeByte(0xc0);
        else throw new IOException("文本表字段格式不受支持");
    }
}

