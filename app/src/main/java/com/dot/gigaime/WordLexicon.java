package com.dot.gigaime;
import java.util.Locale;
final class WordLexicon {
    static final int MAX=40, CAP=500_000, MANUAL_WEIGHT=15000, MAX_WEIGHT=100_000_000;
    static String normalize(String word,boolean ru) {
        if(word==null || word.length()<2 || word.length()>MAX) return null;
        String value=word.toLowerCase(Locale.ROOT);
        for(int i=0;i<value.length();i++) {
            char c=value.charAt(i);
            if(!(ru ? (c>='а'&&c<='я')||c=='ё' : c>='a'&&c<='z')) return null;
        }
        return value;
    }
    static String typedWord(String before,boolean ru) {
        int end=before.length(),start=end;
        while(start>0 && Character.isLetter(before.charAt(start-1))) start--;
        if(start==0 && end>MAX) return null;
        if(start>0) {
            char previous=before.charAt(start-1);
            if(Character.isLetterOrDigit(previous)||previous=='_'||Character.isSurrogate(previous)) return null;
        }
        String w=before.substring(start,end);
        return normalize(w,ru)==null ? null : w;
    }
}
