package com.dot.gigaime;

import java.nio.file.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

public final class HumanSwipeBench {
    public static void main(String[] args) throws Exception {
        Path dictionary=Path.of(args[0]);
        Path modern = dictionary.resolve("en-modern.txt");
        List<SwipeDecoder.Entry> lexicon=SwipeDecoder.merged(
            Files.newBufferedReader(dictionary.resolve("en.txt"),StandardCharsets.UTF_8),
            Files.newBufferedReader(dictionary.resolve("en-aosp.txt"),StandardCharsets.UTF_8),
            Files.isRegularFile(modern) ? Files.newBufferedReader(modern,StandardCharsets.UTF_8) : null,false);
        Set<String> spellings=new HashSet<>();
        for(SwipeDecoder.Entry e:lexicon) spellings.add(e.word);
        Map<Character,SwipeDecoder.Point> normalLayout=new HashMap<>();
        int total=0, match=0, rejected=0, absent=0;
        Map<Float,SwipeDecoder> byAspect=new HashMap<>();
        try(BufferedReader source=Files.newBufferedReader(Path.of(args[1]))) {
            String line;
            while((line=source.readLine())!=null) {
                String[] f=line.split("\t");
                if(f[0].equals("K")) {
                    normalLayout.put(f[1].charAt(0),new SwipeDecoder.Point(Float.parseFloat(f[2]),Float.parseFloat(f[3])));
                    continue;
                }
                if(f.length<7) continue;
                String expected=f[1];
                float aspect=Math.round(Float.parseFloat(f[2])*25)/25f;
                SwipeDecoder decoder=byAspect.get(aspect);
                if(decoder==null) {
                    Map<Character,SwipeDecoder.Point> keys=new HashMap<>();
                    for(Map.Entry<Character,SwipeDecoder.Point> e:normalLayout.entrySet())
                        keys.put(e.getKey(),new SwipeDecoder.Point(e.getValue().x*10,e.getValue().y*aspect*10));
                    decoder=new SwipeDecoder(lexicon,keys); byAspect.put(aspect,decoder);
                }
                ArrayList<SwipeDecoder.Point> trace=new ArrayList<>();
                for(int i=3;i<f.length;i+=2) trace.add(new SwipeDecoder.Point(Float.parseFloat(f[i])*10,Float.parseFloat(f[i+1])*aspect*10));
                String got=decoder.decode(trace);
                total++; if(!spellings.contains(expected)) absent++;
                if(expected.equals(got)) match++; if(got==null) rejected++;
            }
        }
        System.out.printf(Locale.ROOT,"real EN traces=%d correct=%d no-match=%d missing from lexicon=%d%n",total,match,rejected,absent);
    }
}
