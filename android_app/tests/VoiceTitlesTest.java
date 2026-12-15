package com.atelier.android;
import java.nio.file.*;
import java.util.*;

public class VoiceTitlesTest {
 public static void main(String[] args)throws Exception{
    MasterTable table=new MasterTable(Files.readAllBytes(Paths.get(args[0])));
    int links=0,events=0,unknown=0;
    for(long card:table.voiceEvents.keySet()){
        Map<String,String> titles=VoiceTitles.events(table,card);
        if(!titles.keySet().equals(table.voiceEvents.get(card).keySet()))throw new AssertionError("event keys");
        events+=titles.size();
        for(String value:titles.values())if(value.contains("联动 ")){links++;if(value.matches(".*联动 [0-9]+.*"))unknown++;}
    }
    String[] order={"出牌时","攻击时","被破坏时","进化时","超进化时"};
    for(int i=0;i<order.length;i++)if(VoiceTitles.rank(order[i])!=i)throw new AssertionError(order[i]);
    long sample=table.cardKeys.keySet().iterator().next();
    String target=table.name(sample);
    if(target.isEmpty()||!VoiceTitles.describe(table,"dx","Play_dx_9_"+sample,"出牌时").equals("出牌时 · 联动 "+target))throw new AssertionError();
    if(!VoiceTitles.describe(table,"dx","Play_dx_1_skill_"+sample,"攻击时").equals("攻击时 · 联动 "+target))throw new AssertionError();
    if(!VoiceTitles.describe(table,"dx","Play_dx_3_sp","进化时").equals("超进化时"))throw new AssertionError();
    System.out.println("PASS events="+events+" links="+links+" numericFallback="+unknown);
    System.out.println(VoiceTitles.events(table,70403120L));
 }
}
