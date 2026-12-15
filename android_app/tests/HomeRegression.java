package com.atelier.android;
import java.nio.file.*;import java.util.*;
public final class HomeRegression {
 public static void main(String[] args)throws Exception {
  Path root=Paths.get(args[0]);Map<String,String[]> resources=new HashMap<>();for(String line:Files.readAllLines(root.resolve("resources.tsv"))) {String[] row=line.split("\\t");resources.put(row[0],row);}
  HomeResources.Source source=new HomeResources.Source(){public byte[] original(String n)throws Exception{return Files.readAllBytes(root.resolve(resources.get(n)[1]));}public List<String> dependencies(String n){String[]r=resources.get(n);return r==null?Collections.emptyList():Arrays.asList(Arrays.copyOfRange(r,3,r.length));}public long seed(String n){return Long.parseLong(resources.get(n)[2]);}public byte[] key()throws Exception{return Files.readAllBytes(Paths.get(args.length>1?args[1]:"desktop_app/candidate.bin"));}};
  for(long id:new long[]{107541102,900005}){
   byte[] output=HomeResources.replacement(source,1005,id);TextureBundle.crypt(output,source.key(),source.seed(HomeResources.name(1005)));Files.write(root.resolve("home-"+id+".bundle"),output);
   BundleArchive b=new BundleArchive(output);int files=0;for(String n:b.files.keySet())if((b.flags.get(n)&4)!=0)files++;if(files!=1)throw new AssertionError("not flat");System.out.println("PASS flattened home "+id+" bytes="+output.length);
  }
  String prefix="sound/Android/d/Japanese(JP)/dx_home_";
  for(long[] ids:new long[][]{{1005,107541102},{107541102,1005}}){
   VoiceBank original=new VoiceBank(source.original(prefix+ids[0]+".pck")), donor=new VoiceBank(source.original(prefix+ids[1]+".pck"));if(original.clips.size()!=4||donor.clips.size()!=4)throw new AssertionError("4 lines");byte[] output=source.original(prefix+ids[0]+".pck");
   for(int n=1;n<=4;n++){
    VoiceBank current=new VoiceBank(output);int to=current.labels(Collections.singletonMap("Play_dx_home_"+ids[0]+"_"+n,"line")).keySet().iterator().next();int from=donor.labels(Collections.singletonMap("Play_dx_home_"+ids[1]+"_"+n,"line")).keySet().iterator().next();output=current.replace(to,donor.clip(from));
   }
   VoiceBank result=new VoiceBank(output);
   for(int n=1;n<=4;n++){int to=result.labels(Collections.singletonMap("Play_dx_home_"+ids[0]+"_"+n,"line")).keySet().iterator().next(),from=donor.labels(Collections.singletonMap("Play_dx_home_"+ids[1]+"_"+n,"line")).keySet().iterator().next();if(!Arrays.equals(result.clip(to),donor.clip(from)))throw new AssertionError("voice mismatch");}
   Files.write(root.resolve("voice-"+ids[0]+".pck"),output);System.out.println("PASS voice embedded/external mapping "+ids[0]+" <- "+ids[1]);
  }
 }
}
