package com.dot.gigaime;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Set;

final class WordProfileTest {
    private static void check(boolean ok, String why) {
        if (!ok) throw new AssertionError(why);
    }

    static void run() throws Exception {
        int[] day = {1000};
        WordProfile p = new WordProfile(() -> day[0]);
        WordTable table = WordTable.ofStrings(Set.of("ссылку", "адрес", "файл", "работе", "месте"));
        String[] base = {"его","её","не"};
        check(p.predict("скинь мне",base,table) == base, "cold profile");
        p.learn("Ссылку","скинь мне",null,1);
        check(p.predict("скинь мне",base,table) == base, "one use is not enough");
        p.learn("ссылку","Скинь мне",null,1);
        check(Arrays.equals(p.predict("скинь мне",base,table),new String[]{"ссылку","его","её"}), "learn new continuation");
        check(Arrays.equals(base,new String[]{"его","её","не"}), "do not mutate stock rows");
        check(p.predict("дай мне",base,table)==base, "do not generalize a specific phrase");
        check(p.predict("скинь мне",base,WordTable.EMPTY)==base,"no stale word after dictionary change");
        check(p.predict("скинь мне",null,table)[0].equals("ссылку"), "no stock row");
        check(Arrays.equals(p.predict("скинь мне",new String[]{"его","ссылку","не"},table),
            new String[]{"ссылку","его","не"}), "no duplicates");
        for (int i=0;i<1000;i++) p.learn("ссылку","скинь мне",null,1);
        check(p.affinity("ссылку") < 1 && p.affinity("Ссылку") > .75, "saturated");
        for (int i=0;i<4;i++) p.learn("файл","скинь мне",null,1);
        check(p.predict("скинь мне",null,table)[0].equals("файл"), "new phrase can displace an old favorite");
        for (int i=0;i<50;i++) p.learn("балл",null,"бал",4);
        float bonus=p.swipeBonus("бал","балл");
        check(bonus > .0155f && bonus<=.045f,"bounded correction");
        check(p.swipeBonus("балл","бал") < 0, "direction");
        p.learn("бал",null,"балл",4);
        p.learn("бал",null,"балл",4);
        check(p.swipeBonus("балл","бал") > .0155f, "switch direction quickly");
        p.reject("Привкт","Привет");
        check(!p.suppressed("привкт","привет"),"single rejection");
        p.reject("привкт","привет");
        check(p.suppressed("Привкт","Привет") && !p.suppressed("привкт","приветы"), "pair specific rejection");
        check(!new WordProfile().suppressed("привкт","привет"),"language isolation");
        ByteArrayOutputStream data=new ByteArrayOutputStream();
        p.write(new DataOutputStream(data));
        byte[] bytes=data.toByteArray();
        String dump=new String(bytes,StandardCharsets.UTF_8);
        check(!dump.contains("привкт") && !dump.contains("ссылку") && !dump.contains("мне"), "no text in profile");
        WordProfile restored = WordProfile.read(new DataInputStream(new ByteArrayInputStream(bytes)), () -> day[0]);
        check(restored.suppressed("привкт","привет") && restored.predict("скинь мне",null,table)[0].equals("файл"),"persistence");
        restored.accept("Привкт","Привет");
        check(!restored.suppressed("привкт","привет"),"deliberate reacceptance");
        try {
            WordProfile.read(new DataInputStream(new ByteArrayInputStream(bytes,0,bytes.length-1)), () -> day[0]);
            throw new AssertionError("short profile accepted");
        } catch (IOException expected) {}
        day[0]+=30;
        check(Math.abs(p.affinity("ссылку") - restored.affinity("ссылку")) < .001 && p.affinity("ссылку") < .65, "bounded history decays");
        day[0]+=240;
        check(!p.suppressed("привкт","привет") && p.affinity("ссылку") < .01, "forgotten");
        for (int i=0;i<20000;i++) p.reject("from"+i,"to");
        data.reset();
        p.write(new DataOutputStream(data));
        check(data.size() < 200000, "bounded storage");
        System.out.println("Word profile: saturation, decay, preferences, undo, persistence, context passed");
    }
}
