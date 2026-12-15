package com.atelier.android;
import java.nio.file.*;
import java.util.*;

public class SharedFieldTest {
    public static void main(String[] args) throws Exception {
        byte[] raw=Files.readAllBytes(Paths.get(args[0]));
        MasterTable base=new MasterTable(raw);
        for(long[] pair:new long[][]{{86261180,90061110,900611104},{86211190,90011110,900111104},{86231170,90031120,900311202}}){
            MasterTable next=base.copyForEdit();
            for(int state=0;state<3;state++)
                next.setField(pair[0],state,base.resourceField(pair[2],state,false));
            MasterTable check=new MasterTable(next.encode());
            for(long card:new long[]{pair[0],pair[0]+1,pair[1],pair[1]+1})
                for(int state=0;state<3;state++)
                    if(!Arrays.equals(check.field(card,state,false),base.resourceField(pair[2],state,false)))throw new AssertionError(card);
            if(next.changedResourceFields().size()!=4)throw new AssertionError(next.changedResourceFields().keySet());
            next.restoreCardFrom(base,pair[1]);
            if(next.fieldsEdited())throw new AssertionError("restore");
            System.out.println("PASS "+pair[0]);
        }
    }
}
