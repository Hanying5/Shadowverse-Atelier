package com.atelier.android;

import java.util.*;

/** Display only. Keep the original event keys and WEM indices for editing. */
final class VoiceTitles {
    private static String named(MasterTable table,String id){
        for(int cut=0;cut<=2&&cut<id.length();cut++){
            try{
                String name=table.name(Long.parseLong(id.substring(0,id.length()-cut)));
                if(!name.isEmpty())return cut==0?name:name+"（"+id+"）";
            }catch(NumberFormatException badId){break;}
        }
        return id;
    }
    static String describe(MasterTable table,String voice,String event,String title){
        String prefix="Play_"+voice+"_";
        if(!event.startsWith(prefix))return title;
        String[] parts=event.substring(prefix.length()).split("_+");
        if(parts.length<2)return title;
        if(Arrays.asList("7","8","9","11").contains(parts[0])){
            List<String> names=new ArrayList<>();
            for(int i=1;i<parts.length;i++)if(parts[i].matches("[0-9]+"))names.add(named(table,parts[i]));
            return names.isEmpty()?title:title+" · 联动 "+String.join(" 与 ",names);
        }
        List<String> fields=new ArrayList<>();
        fields.add(title);
        for(int i=1;i<parts.length;i++){
            String s=parts[i];
            if(s.equals("sp"))fields.set(0,"超进化时");
            else if(s.equals("evo")||s.equals("token"))continue;
            else if(s.equals("skill")&&i+1<parts.length)fields.add("联动 "+named(table,parts[++i]));
            else if(s.equals("lottery")&&i+1<parts.length)fields.add("抽选 "+parts[++i]);
            else if(s.startsWith("enh"))fields.add(("增强 "+s.substring(3)).trim());
            else if(s.startsWith("mode"))fields.add(("模式 "+s.substring(4)).trim());
            else if(s.equals("super")&&i+1<parts.length&&parts[i+1].equals("sky")){fields.add("超级天空");i++;}
            else fields.add(s.equals("sky")?"天空":s);
        }
        return String.join(" · ",fields);
    }
    static int rank(String title){
        if(title.startsWith("出牌时"))return 0;
        if(title.startsWith("攻击时")||title.startsWith("进化后攻击时"))return 1;
        if(title.startsWith("被破坏时")||title.startsWith("进化后被破坏时")||title.startsWith("衍生卡被破坏时"))return 2;
        if(title.startsWith("进化时"))return 3;
        if(title.startsWith("超进化时"))return 4;
        if(title.startsWith("技能发动时")||title.startsWith("进化后技能发动时"))return 6;
        return title.equals("其他语音")?7:5;
    }
    static Map<String,String> events(MasterTable table,long card){
        Map<String,String> result=new LinkedHashMap<>();
        String voice=table.voices.get(card);
        table.voiceEvents.getOrDefault(card,Collections.emptyMap()).entrySet().stream()
            .sorted(Comparator.comparingInt(e->rank(e.getValue())))
            .forEach(e->result.put(e.getKey(),describe(table,voice,e.getKey(),e.getValue())));
        return result;
    }
}
