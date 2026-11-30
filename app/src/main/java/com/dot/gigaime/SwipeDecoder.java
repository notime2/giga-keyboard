package com.dot.gigaime;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Arrays;
import java.util.PriorityQueue;
import java.util.Comparator;
import java.util.Set;
import java.util.Collections;

final class SwipeDecoder {
    static final class Point {
        final float x, y;
        Point(float x, float y) { this.x = x; this.y = y; }
        float sq(Point other) { float dx = x - other.x, dy = y - other.y; return dx * dx + dy * dy; }
    }

    static final class Entry {
        final String word;
        final int count;
        Entry(String word, int count) { this.word = word; this.count = count; }
    }

    private static final int STEPS = 20;
    private static final class Template {
        final Entry entry;
        final Point start, end;
        final float[] shape;
        final float length;
        Template(Entry entry, List<Point> path) {
            this.entry = entry; start = path.get(0); end = path.get(path.size() - 1);
            length = length(path);
            Point[] sampled = resample(path,length);
            shape = new float[STEPS*2];
            for (int i=0;i<STEPS;i++) { shape[i*2]=sampled[i].x; shape[i*2+1]=sampled[i].y; }
        }
    }

    final List<Template> templates = new ArrayList<>();
    private final Map<Character, Point> keys;

    SwipeDecoder(List<Entry> entries, Map<Character, Point> keys) {
        this.keys = new HashMap<>(keys);
        for(Entry e:entries) {
            Template item=template(e);
            if(item!=null) templates.add(item);
        }
    }
    private Template template(Entry entry) {
        ArrayList<Point> points=new ArrayList<>();
        for(char ch:entry.word.toCharArray()) {
            Point p=keys.get(ch=='ё' ? 'е' : ch);
            if(p==null) return null;
            if(points.isEmpty() || points.get(points.size()-1).sq(p)>.0001f) points.add(p);
        }
        return points.size()<2 ? null : new Template(entry,points);
    }
    private Set<String> personal=Collections.emptySet();
    private List<Template> additional=Collections.emptyList();
    private synchronized List<Template> custom(Set<String> words) {
        if(personal!=words) {
            List<Template> next=new ArrayList<>();
            for(String w:words) {
                Template item=template(new Entry(w,15000));
                if(item!=null) next.add(item);
            }
            personal=words; additional=next;
        }
        return additional;
    }

    static List<Entry> read(Reader source, boolean russian, int limit) throws IOException {
        List<Entry> entries = new ArrayList<>();
        try (BufferedReader br = new BufferedReader(source)) {
            String line;
            while ((line = br.readLine()) != null && entries.size() < limit) {
                int split = line.lastIndexOf(' ');
                if (split < 2 || split > 24) continue;
                String word = line.substring(0, split).toLowerCase(Locale.ROOT);
                boolean valid = true;
                for (int i=0; i<word.length(); i++) {
                    char c = word.charAt(i);
                    if (!(russian ? ((c >= 'а' && c <= 'я') || c == 'ё') : (c >= 'a' && c <= 'z'))) {
                        valid = false; break;
                    }
                }
                if (!valid) continue;
                try { entries.add(new Entry(word, Integer.parseInt(line.substring(split + 1).trim()))); }
                catch (NumberFormatException ignored) { }
            }
        }
        return entries;
    }

    static List<Entry> merged(Reader conversations, Reader general, boolean russian) throws IOException {
        Map<String,Entry> result = new LinkedHashMap<>();
        for (Entry e : read(conversations, russian, 32000)) result.putIfAbsent(e.word,e);
        for (Entry e : read(general, russian, 35000)) result.putIfAbsent(e.word,e);
        return new ArrayList<>(result.values());
    }

    private static final class Match {
        final Template template;
        final float approximate, anchor, lengthPenalty, frequency;
        Match(Template template,float approximate,float anchor,float lengthPenalty,float frequency) {
            this.template=template; this.approximate=approximate; this.anchor=anchor;
            this.lengthPenalty=lengthPenalty; this.frequency=frequency;
        }
    }
    String decode(List<Point> trace) {
        String[] ranked=rank(trace);
        return ranked.length==0 ? null : ranked[0];
    }
    String[] rank(List<Point> trace) { return rank(trace,Collections.emptySet()); }
    String[] rank(List<Point> trace,Set<String> wordsInDictionary) {
        if (trace.size()<2) return new String[0];
        float tracedLength=length(trace);
        if(tracedLength<.52f) return new String[0];
        Point[] observed=resample(trace,tracedLength);
        Point first=observed[0], last=observed[STEPS-1];
        final int shortlistSize=32;
        PriorityQueue<Match> shortlist=new PriorityQueue<>(shortlistSize,
            Comparator.comparingDouble((Match a) -> a.approximate).reversed());
        List<Template> extra=custom(wordsInDictionary);
        for(int ix=0,n=templates.size();ix<n+extra.size();ix++) {
            Template t=ix<n ? templates.get(ix) : extra.get(ix-n);
            float a=t.start.sq(first), b=t.end.sq(last);
            if(a>2.12f || b>2.12f) continue;
            float ratio=Math.abs(tracedLength-t.length)/Math.max(1.0f,t.length);
            if(ratio>.97f) continue;
            float anchor=.39f*(a+b);
            float lengthPenalty=.35f*ratio*ratio;
            float frequency=Math.min(.20f,.011f*(float)Math.log1p(t.entry.count));
            float straight=0;
            for(int i=1;i<STEPS-1;i++) {
                float dx=t.shape[i*2]-observed[i].x,dy=t.shape[i*2+1]-observed[i].y;
                straight+=dx*dx+dy*dy;
            }
            float coarse=anchor+lengthPenalty+straight/(STEPS-2)-frequency;
            if(shortlist.size()<shortlistSize || coarse<shortlist.peek().approximate) {
                if(shortlist.size()==shortlistSize) shortlist.poll();
                shortlist.add(new Match(t,coarse,anchor,lengthPenalty,frequency));
            }
        }
        String[] words=new String[3];
        float[] scores={Float.POSITIVE_INFINITY,Float.POSITIVE_INFINITY,Float.POSITIVE_INFINITY};
        // Locally align timing/curve shortcuts only for shortlisted candidates, not the whole lexicon.
        float[] prev=new float[STEPS+1],next=new float[STEPS+1];
        for(Match m:shortlist) {
            float warped=warp(observed,m.template.shape,prev,next);
            float shape=m.approximate-m.anchor-m.lengthPenalty+m.frequency;
            float total=m.anchor+m.lengthPenalty + .36f*shape+.64f*warped-m.frequency;
            int duplicate=Arrays.asList(words).indexOf(m.template.entry.word);
            if(duplicate>=0) {
                if(total>=scores[duplicate]) continue;
                for(int i=duplicate;i<2;i++) { scores[i]=scores[i+1]; words[i]=words[i+1]; }
                scores[2]=Float.POSITIVE_INFINITY; words[2]=null;
            }
            for(int slot=0;slot<words.length;slot++) {
                if(total>=scores[slot]) continue;
                for(int k=2;k>slot;k--) { scores[k]=scores[k-1]; words[k]=words[k-1]; }
                scores[slot]=total; words[slot]=m.template.entry.word; break;
            }
        }
        if(scores[0]>=.95f) return new String[0];
        int count=1;
        while(count<words.length && words[count]!=null && scores[count]<=Math.max(.95f,scores[0]+.48f)) count++;
        return Arrays.copyOf(words,count);
    }
    private static float warp(Point[] trace,float[] shape,float[] a,float[] b) {
        final int band=4;
        Arrays.fill(a,Float.POSITIVE_INFINITY); a[0]=0;
        for(int i=1;i<=STEPS;i++) {
            Arrays.fill(b,Float.POSITIVE_INFINITY);
            for(int j=Math.max(1,i-band);j<=Math.min(STEPS,i+band);j++) {
                float dx=trace[i-1].x-shape[(j-1)*2],dy=trace[i-1].y-shape[(j-1)*2+1];
                float cost=dx*dx+dy*dy;
                b[j]=cost+Math.min(a[j-1],Math.min(a[j]+.08f,b[j-1]+.08f));
            }
            float[] next=a;a=b;b=next;
        }
        return a[STEPS]/STEPS;
    }

    private static float length(List<Point> points) {
        float distance = 0;
        for (int i = 1; i < points.size(); i++)
            distance += (float)Math.sqrt(points.get(i).sq(points.get(i-1)));
        return distance;
    }

    private static Point[] resample(List<Point> points, float length) {
        Point[] result = new Point[STEPS];
        result[0] = points.get(0); result[STEPS - 1] = points.get(points.size() - 1);
        int segment = 1;
        float prefix = 0;
        float d = (float)Math.sqrt(points.get(0).sq(points.get(1)));
        for (int i = 1; i < STEPS - 1; i++) {
            float target = length * i / (STEPS - 1);
            while (segment < points.size() - 1 && (prefix + d < target || d == 0)) {
                prefix += d;
                segment++;
                d = (float)Math.sqrt(points.get(segment - 1).sq(points.get(segment)));
            }
            Point a = points.get(segment - 1), b = points.get(segment);
            float f = d == 0 ? 0 : Math.max(0, Math.min(1, (target - prefix) / d));
            result[i] = new Point(a.x + (b.x-a.x)*f, a.y + (b.y-a.y)*f);
        }
        return result;
    }
}
