package com.dot.gigaime;

import java.nio.file.*;
import java.util.*;
import java.io.*;
import java.nio.charset.StandardCharsets;

public final class TypingSmoke {
    static Map<Character, SwipeDecoder.Point> geometry(boolean russian) {
        String[] rows = russian ? new String[]{"йцукенгшщзхъ","фывапролджэ","ячсмитьбю"}
            : new String[]{"qwertyuiop","asdfghjkl","zxcvbnm"};
        HashMap<Character, SwipeDecoder.Point> result = new HashMap<>();
        for (int j=0;j<3;j++) {
            String row = rows[j];
            float cursor = j == 2 ? 1.3f : 0;
            float total = row.length() + (j == 2 ? 2.6f : 0);
            for (char c: row.toCharArray()) result.put(c, new SwipeDecoder.Point((cursor++ + .5f)*10/total, (j+.5f)*1.12f));
        }
        return result;
    }
    static List<SwipeDecoder.Point> trace(String word, Map<Character, SwipeDecoder.Point> keys, boolean noisy) {
        ArrayList<SwipeDecoder.Point> points = new ArrayList<>();
        Random noise = new Random(42);
        SwipeDecoder.Point last = null;
        for (char c : word.toCharArray()) {
            SwipeDecoder.Point p = keys.get(c == 'ё' ? 'е' : c);
            if (p == last) continue;
            if (last == null) points.add(p);
            else for(int i=1;i<=9;i++) {
                float t=i/9f;
                float x = last.x*(1-t)+p.x*t + (noisy ? (noise.nextFloat()-.5f)*.14f : 0);
                float y = last.y*(1-t)+p.y*t + (noisy ? (noise.nextFloat()-.5f)*.14f : 0);
                points.add(new SwipeDecoder.Point(x,y));
            }
            last=p;
        }
        return points;
    }
    static void require(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    private static DictionaryBackup readDictionary(String contents) throws IOException {
        return DictionaryBackup.read(new ByteArrayInputStream(contents.getBytes(StandardCharsets.UTF_8)));
    }

    private static void checkDictionaryBackup() throws IOException {
        DictionaryBackup saved = new DictionaryBackup(Set.of("фдя", "ёж"), Set.of("zxqyx"));
        ByteArrayOutputStream file = new ByteArrayOutputStream();
        saved.write(file);
        DictionaryBackup restored = DictionaryBackup.read(new ByteArrayInputStream(file.toByteArray()));
        require(restored.ru.equals(saved.ru) && restored.en.equals(saved.en), "dictionary export/import preserves both languages");
        String header = "GigaKeyboard dictionary 1\n";
        DictionaryBackup additions = readDictionary(header + "ru\tЁЖ\r\nru\tёж\r\nen\tGIGATEST\r\nend\r\n");
        DictionaryBackup merged = restored.merge(additions);
        require(merged.ru.equals(saved.ru) && merged.en.equals(WordTable.ofStrings(Set.of("zxqyx", "gigatest"))),
            "import preserves existing words, normalizes case and skips duplicates");
        DictionaryBackup weighted = readDictionary(header + "ru\tфдя\t1\nru\tёлочка\t58\nen\tzxqyx\t25000\nen\tmanualword\nend\n");
        require(weighted.ru.weightOf("фдя") == 1 && weighted.ru.weightOf("ёлочка") == 58
            && weighted.en.weightOf("zxqyx") == 25000 && weighted.en.weightOf("manualword") == WordLexicon.MANUAL_WEIGHT,
            "weighted 3-column import parses weights and defaults 2-column entries to MANUAL_WEIGHT");
        ByteArrayOutputStream weightedFile = new ByteArrayOutputStream();
        weighted.write(weightedFile);
        String exportedText = weightedFile.toString(StandardCharsets.UTF_8);
        require(exportedText.contains("ru\tфдя\t1\n") && exportedText.contains("en\tmanualword\n")
            && !exportedText.contains("en\tmanualword\t"),
            "export preserves custom weights and omits default manual weight");
        DictionaryBackup weightedRestored = DictionaryBackup.read(new ByteArrayInputStream(weightedFile.toByteArray()));
        require(weightedRestored.ru.equals(weighted.ru) && weightedRestored.en.equals(weighted.en),
            "weighted dictionary export/import round-trips identically");
        DictionaryBackup mergedWeights = saved.merge(weighted);
        require(mergedWeights.ru.weightOf("фдя") == WordLexicon.MANUAL_WEIGHT
            && mergedWeights.ru.weightOf("ёлочка") == 58
            && mergedWeights.en.weightOf("zxqyx") == 25000,
            "merge retains maximum weight per word");
        for (String invalid : List.of("not a dictionary", header + "ru\tёж\n", header + "en\tёж\nend\n",
                header + "ru\t" + "я".repeat(WordLexicon.MAX + 1) + "\nend\n", header + "end\nextra",
                header + "ru\tёж\t0\nend\n", header + "ru\tёж\t-5\nend\n",
                header + "ru\tёж\tabc\nend\n", header + "ru\tёж\t1\textra\nend\n",
                header + "ru\tёж\t" + (WordLexicon.MAX_WEIGHT + 1) + "\nend\n")) {
            try {
                readDictionary(invalid);
                throw new AssertionError("malformed or incomplete dictionary accepted: " + invalid);
            } catch (IOException expected) {}
        }
        WordTable.Builder full = new WordTable.Builder(WordLexicon.CAP);
        char[] buf = new char[6];
        buf[0] = 'q';
        for (int i = 0; i < WordLexicon.CAP; i++) {
            int n = i;
            for (int p = 5; p >= 1; p--) { buf[p] = (char) ('a' + (n % 26)); n /= 26; }
            full.putMax(new String(buf), 1);
        }
        DictionaryBackup atCapacity = new DictionaryBackup(saved.ru, full.build());
        require(atCapacity.merge(additions) == null && atCapacity.en.size() == WordLexicon.CAP,
            "import exceeding capacity is rejected as a whole");
        System.out.println("Dictionary backup: round trip, weights, merge, malformed files and capacity passed");
    }

    private static void checkClipboard() {
        long hour = 3_600_000L, now = 123 * hour;
        ClipboardHistory h = new ClipboardHistory();
        require(h.hours == 2, "new clipboard history defaults to two hours");
        for (int hours : new int[]{1, 2, 6, 24, 0}) {
            h = new ClipboardHistory();
            h.retain(hours, now);
            require(h.hours == hours, "retention option " + hours);
            require(h.copy("alpha", now) && h.copy("beta", now + 1), "distinct clips");
            h.togglePin("alpha");
            require(h.copy("alpha", now + 2), "recopy refreshes time");
            require(h.recent().equals(List.of("alpha","beta")), "recopy moves to top without duplicates");
            if (hours == 0) {
                h.expire(now + hour * 365);
                require(h.recent().size() == 2, "no time limit");
            } else {
                h.expire(now + hours * hour + 1);
                require(h.recent().equals(List.of("alpha")), "exact expiry boundary");
                h.expire(now + hours * hour + 2);
                require(h.recent().isEmpty(), "renewed copy expires at its own deadline");
            }
            require(h.pinned.equals(List.of("alpha")), "pins survive expiry");
        }
        h.retain(1, now + 4 * hour);
        require(h.recent().isEmpty(), "shorter retention applies immediately");
        h.copy("expired", now + 5 * hour);
        h.retain(0, now + 6 * hour);
        require(h.recent().isEmpty(), "extending the interval cannot resurrect an expired entry");
        for (int n=0; n<25; n++) h.copy("item"+n, now+7*hour+n);
        require(h.recent().size()==20 && h.recent().get(19).equals("item5"), "limit of 20 unique recent clips");
        h.clearRecent();
        require(!h.copy("item24", now+7*hour+24) && h.recent().isEmpty(), "clear survives rereading the same system clip");
        require(h.pinned.equals(List.of("alpha")), "clear recent keeps pins");
        h.copy("alpha", now+8*hour);
        h.remove("alpha");
        require(h.recent().isEmpty() && h.pinned.isEmpty(), "delete removes both copies");
        System.out.println("Clipboard: all retention periods, expiry, recopy, limit, clear, pins and delete passed");
    }

    public static void main(String[] args) throws Exception {
        checkClipboard();
        for (boolean ru : new boolean[]{true,false}) {
            Map<Character, SwipeDecoder.Point> keys = geometry(ru);
            Path file = Path.of(args[0], ru ? "ru.txt" : "en.txt");
            Path general = Path.of(args[0], ru ? "ru-aosp.txt" : "en-aosp.txt");
            Path modern = Path.of(args[0], ru ? "ru-modern.txt" : "en-modern.txt");
            WordTable table = SwipeDecoder.mergedTable(Files.newBufferedReader(file, StandardCharsets.UTF_8),
                Files.newBufferedReader(general, StandardCharsets.UTF_8),
                Files.isRegularFile(modern) ? Files.newBufferedReader(modern, StandardCharsets.UTF_8) : null, ru);
            require(table.size() >= (ru ? 290_000 : 130_000),
                (ru ? "RU" : "EN") + " embedded lexicon unexpectedly small: " + table.size());
            SwipeDecoder decoder = new SwipeDecoder(table, keys);
            List<SwipeDecoder.Entry> mergedList = SwipeDecoder.merged(Files.newBufferedReader(file, StandardCharsets.UTF_8),
                Files.newBufferedReader(general, StandardCharsets.UTF_8),
                Files.isRegularFile(modern) ? Files.newBufferedReader(modern, StandardCharsets.UTF_8) : null, ru);
            require(mergedList.size() == table.size(), "merged() and mergedTable() counts match");
            if (ru) {
                for (String word : new String[]{"что-то", "почему-то", "кто-то", "где-то", "как-то",
                        "какой-то", "когда-то", "зачем-то", "что-нибудь", "кто-нибудь", "что-либо",
                        "кое-что", "кое-как", "из-за", "по-русски", "чуть-чуть"}) {
                    for (boolean noisy : new boolean[]{false,true}) {
                        String path = word.replace("-", "");
                        String[] ranked = decoder.rank(trace(path, keys, noisy));
                        require(ranked.length > 0 && word.equals(ranked[0]),
                            "swiping " + path + " should give " + word + ", got " + Arrays.toString(ranked));
                    }
                }
                require(table.weightOf("что-то") > 0 && !table.contains("чтото"), "keep the spelling, not a joined alias");
                for (String artifact : new String[]{"ч-что", "да-а", "потому-что", "как-будто", "что-бы"}) {
                    require(!table.contains(artifact), "subtitle artifact in swipe dictionary: "+artifact);
                }
                require(mergedList.stream().anyMatch(e -> e.word.equals("почему-то") && e.count==table.weightOf(e.word)),
                    "both loaders keep the original frequency");
                for (String word : new String[]{"что","почему","кто","когда","чтобы","зато","никто"}) {
                    require(word.equals(decoder.decode(trace(word,keys,false))),"plain swipe changed: "+word);
                }
                System.out.println("RU hyphenated swipes: 32 clean/jittered paths and plain-word controls passed");
            }
            String[] cases = ru
                ? new String[]{"привет","почему","спасибо","клавиатура","работает","программирование",
                    "нейросеть","телеграм","промпт","кэшбэк","деплой","созвон","голосовуха","удаленка","вайлдберриз"}
                : new String[]{"hello","keyboard","because","good","thanks","algorithm","extraordinary",
                    "chatgpt","deepseek","tiktok","github","kotlin","podcast","doomscroll","vibecoding"};
            for (String word : cases) {
                for (boolean noisy : new boolean[]{false,true}) {
                    List<SwipeDecoder.Point> sample=trace(word,keys,noisy);
                    String[] ranked=decoder.rank(sample);
                    String got = ranked.length==0 ? null : ranked[0];
                    require(ranked.length<=3 && new HashSet<>(Arrays.asList(ranked)).size()==ranked.length,"no duplicate alternatives");
                    require(Objects.equals(got,decoder.decode(sample)),"ranking preserves primary");
                    require(word.equals(got), word+" -> "+got+" (noisy="+noisy+")");
                }
            }
            // Short-word collision guard: classic high-frequency words keep top-1 on clean traces
            String[] classicShort = ru ? new String[]{"рис", "умер", "спать", "вон"} : new String[]{"sun", "ask"};
            for (String cw : classicShort) {
                String got = decoder.decode(trace(cw, keys, false));
                require(cw.equals(got), "classic short word kept top-1: " + cw + " -> " + got);
            }
            String taboo = ru ? "автохуйней" : "bullshits";
            require(taboo.equals(decoder.decode(trace(taboo, keys, false))),
                "embedded f=0 word matches on direct swipe: " + taboo);
            String learned=ru ? "фдя":"zxqyx";
            String[] personal=decoder.rank(trace(learned,keys,false),Set.of(learned));
            require(personal.length>0 && learned.equals(personal[0]), "personal dictionary "+Arrays.toString(personal));
            require(!Arrays.asList(decoder.rank(trace(learned,keys,false))).contains(learned),"personal words are not in the built-in data");
            WordTable.Builder lowWeight=new WordTable.Builder();
            String stretched=ru ? "даааа" : "goooo";
            lowWeight.putMax(learned,1);
            lowWeight.putMax(stretched,1);
            WordTable customLow=lowWeight.build();
            String[] directLow=decoder.rank(trace(learned,keys,false),customLow,WordTable.EMPTY);
            require(directLow.length>0 && learned.equals(directLow[0]),"low-weight word matches direct swipe: "+Arrays.toString(directLow));
            String shortWord=ru ? "да" : "go";
            String[] normalOverLow=decoder.rank(List.of(keys.get(shortWord.charAt(0)),keys.get(shortWord.charAt(1))),customLow,WordTable.EMPTY);
            require(normalOverLow.length>0 && shortWord.equals(normalOverLow[0]),"normal word beats weight=1 collision: "+Arrays.toString(normalOverLow));
            String coalesced=decoder.decode(List.of(keys.get(shortWord.charAt(0)), keys.get(shortWord.charAt(1))));
            require(shortWord.equals(coalesced),"two-point gesture: "+shortWord+" -> "+coalesced);
            require(decoder.decode(List.of(keys.values().iterator().next())) == null, "A tap must not become a swipe");
            System.out.println((ru ? "RU" : "EN") + ": " + cases.length*2 + " clean/jittered gesture tests passed");
        }
        require(ModelSpec.MAX_SECONDS==60 && ModelSpec.RATE*ModelSpec.MAX_SECONDS==960000,"60 s at 16kHz");
        String compounds = "ЧТО-ТО 8\nчто-то 3\n-то 9\nчто- 9\nчто--то 9\nчто-то! 9\nчто-тo 9\n";
        WordTable joined=SwipeDecoder.mergedTable(new StringReader(compounds),new StringReader(""),true);
        require(joined.size()==1 && joined.weightOf("что-то")==8, "RU internal hyphen, casing and maximum weight");
        require(SwipeDecoder.read(new StringReader("что-то 8\nчто-нибудь 9\n"),true,1).size()==1, "read limit");
        require(SwipeDecoder.read(new StringReader("re-enter 8\n"),false,5).isEmpty(), "English filtering is unchanged");
        String limited = "что-то 3\n" + "слово 8\n".repeat(31999) + "граница 4\nлишнее 1\nзачем-то 2\n";
        WordTable limitedTable=SwipeDecoder.mergedTable(new StringReader(limited),new StringReader(""),true);
        require(limitedTable.contains("граница") && !limitedTable.contains("лишнее") && limitedTable.contains("зачем-то"),
            "compounds do not displace any of the first 32,000 plain conversation words");
        require(WordLexicon.normalize("что-то",true)==null, "personal dictionary format stays letters only");
        require("Фдя".equals(WordLexicon.typedWord("я Фдя",true)),"Russian manual word");
        require("apple".equals(WordLexicon.normalize("Apple",false)),"English case normalization");
        require(WordLexicon.typedWord("1apple",false)==null,"words must not start in a numeric token");
        System.out.println("60-second buffer and RU/EN personal dictionary passed");
        checkDictionaryBackup();
        for(String yes : new String[]{"я ","A ","1 ","» "}) require(SpaceRule.canPunctuate(yes), "punctuation expected "+yes);
        for(String no : new String[]{""," ","  ",". ","! ","с.","\n "}) require(!SpaceRule.canPunctuate(no), "punctuation not expected "+no);
        ShiftLatch shift=new ShiftLatch();
        shift.tap(10,false); require(shift.upper(false)&&!shift.locked(),"one-shot Shift");
        shift.tap(130,true); require(shift.locked(),"double Shift locks");
        shift.typed(); require(shift.upper(false),"typing preserves Caps Lock");
        shift.tap(600,true);
        require(!shift.locked()&&!shift.upper(false)&&!shift.upper(true),"single Shift unlocks to lowercase even with auto caps");
        shift.tap(720,false); require(!shift.locked()&&shift.upper(false),"unlock does not count toward another double tap");
        shift.tap(820,true); require(shift.locked(),"a new double Shift locks again");
        shift.tap(920,true); require(!shift.locked()&&!shift.upper(true),"can unlock immediately after locking");
        shift.typed(); require(shift.upper(true)&&!shift.upper(false),"auto caps resumes after typing");
        shift.tap(1300,false);
        shift.typed();
        shift.tap(1400,false);
        require(!shift.locked(),"letter resets double tap");
        shift.tap(1800,true); require(!shift.locked(),"slow taps do not lock");
        GlideMotion m=new GlideMotion(8);
        m.down(10,10,'e',true); require(!m.update(15,11,'e'),"tap is no gesture");
        require(!m.update(50,10,(char)0),"moving on empty space is no gesture");
        require(m.update(50,10,'r'),"crossing onto another letter starts glide even on release");
        require(m.update(60,20,(char)0),"glide persists across key gaps");
        m.reset(); require(!m.update(50,10,'r'),"cancelled glide cannot resume");
        m.down(15,15,'g',false); require(!m.update(40,30,'o'),"off switch rejects gesture");
        m.down(15,15,'g',true); require(m.update(40,30,'o'),"two-letter swipe works");
        String extra=String.join("",SymbolPages.EXTRA);
        for(char c:new char[]{'₽','€','№','[',']','{','}','\\','—','…'}) {
            boolean found=extra.indexOf(c)>=0;
            for(char parent:extra.toCharArray()) found|=Arrays.asList(SymbolPages.alternatives(parent)).contains(String.valueOf(c));
            require(found,"missing extra symbol "+c);
        }
        System.out.println("Caps Lock, gesture activation and symbols passed");
        System.out.println("Double space eligibility passed");
        require(DeleteRule.wordUnits("привет мир  ") == 5, "trailing spaces + word");
        require(DeleteRule.wordUnits("слово, ") == 2, "trailing spaces + one punctuation mark");
        require(DeleteRule.wordUnits("ну что-то ") == 7, "hyphenated swipe and its automatic space");
        require(DeleteRule.wordUnits("don't") == 5, "apostrophe inside word");
        require(DeleteRule.wordUnits("we don’t") == 5, "typographic apostrophe inside word");
        require(DeleteRule.wordUnits("у мо\u0301ря") == 5, "stress mark inside word");
        require(DeleteRule.wordUnits("a\uD83D\uDE00") == 2, "emoji surrogate pair stays whole");
        require(DeleteRule.wordUnits("") == 0, "empty input");
        require(DeleteRule.wordUnits("текст") == 5, "plain word");
        require(DeleteRule.wordUnits("  ") == 2, "only whitespace");
        require(Arrays.equals(DeleteRule.swipeStops("See you Friday after work", false),
            new int[]{0,4,10,17,21,25}), "stop at the beginning of a short phrase");
        require(Arrays.equals(DeleteRule.swipeStops("0 1 2 3 4 5 6 7 8", false),
            new int[]{0,1,3,5,7,9,11,13,15}), "at most eight words from the original cursor");
        require(Arrays.equals(DeleteRule.swipeStops("что-то,  да ", false),
            new int[]{0,3,6,12}), "punctuation is a step, spaces stay with the word on the left");
        require(Arrays.equals(DeleteRule.swipeStops("word don’t\nты", true),
            new int[]{0,2,8}), "never delete across the truncated edge of a snapshot");
        require(Arrays.equals(DeleteRule.swipeStops("", false), new int[]{0}), "empty editor");
        require(DeleteRule.swipeCount(30,32,80,0)==0 && DeleteRule.swipeCount(32,32,80,0)==1,
            "preserve short swipe threshold");
        require(DeleteRule.swipeCount(240,32,80,0)==3 && DeleteRule.swipeCount(160,32,80,3)==2,
            "jump several steps, then bring one back");
        require(DeleteRule.swipeCount(120,32,80,1)==1 && DeleteRule.swipeCount(120,32,80,2)==2,
            "jitter at a divider must not toggle the selection");
        for (int i=1;i<=8;i++) {
            require(DeleteRule.swipeCount(i*40,32,40,0)==i && DeleteRule.swipeCount(i*40,32,40,8)==i,
                "reach each divider in either direction on a 360dp keyboard");
        }
        require(DeleteRule.swipeCount(60,32,40,0)==1 && DeleteRule.swipeCount(0,32,40,8)==0
            && DeleteRule.swipeCount(380,32,40,0)==8, "one short swipe, full reversal and eight-word cap");
        MicGesture g = new MicGesture();
        require(g.down(0, MicGesture.State.IDLE) == MicGesture.Act.START, "PTT starts on down");
        require(g.up(200) == MicGesture.Act.NONE, "short press is a hands-free tap");
        require(g.down(500, MicGesture.State.IDLE) == MicGesture.Act.START, "next hold starts again");
        require(g.up(900) == MicGesture.Act.STOP, "hold release stops");
        require(g.down(2000, MicGesture.State.RECORDING) == MicGesture.Act.NONE, "tap during recording only arms stop");
        require(g.up(2100) == MicGesture.Act.STOP, "tap release stops recording");
        require(g.down(3000, MicGesture.State.DECODING) == MicGesture.Act.NONE, "decoding ignores down");
        require(g.up(3100) == MicGesture.Act.NONE, "decoding ignores up");
        require(g.down(4000, MicGesture.State.IDLE) == MicGesture.Act.START, "start cancelled press");
        require(g.cancel() == MicGesture.Act.DISCARD, "cancel discards a new recording");
        require(g.up(4800) == MicGesture.Act.NONE, "release after cancellation must not decode");
        require(g.cancel() == MicGesture.Act.NONE, "duplicate cancellation");
        require(g.down(5000, MicGesture.State.RECORDING) == MicGesture.Act.NONE, "arm second press");
        require(g.cancel() == MicGesture.Act.NONE, "cancelled second press leaves hands-free running");
        require(g.up(5100) == MicGesture.Act.NONE, "cancel clears pending stop");
        require(g.down(6000, MicGesture.State.DECODING) == MicGesture.Act.NONE
            && g.cancel() == MicGesture.Act.NONE, "cancel ignores an earlier decode");
        require(g.down(7000, MicGesture.State.IDLE) == MicGesture.Act.START
            && g.up(7000 + MicGesture.HOLD_MS) == MicGesture.Act.STOP, "hold after cancel");
        System.out.println("Mic gesture and word-delete rules passed");
        require(Arrays.equals(LetterSymbols.options('е', true, false, true), new String[]{"ё","5"}), "е RU no number row");
        require(Arrays.equals(LetterSymbols.options('е', true, true, true), new String[]{"ё","["}), "е RU with number row");
        require(Arrays.equals(LetterSymbols.options('а', true, false, true), new String[]{"_"}), "а RU -> _");
        require(LetterSymbols.options('ъ', true, false, true).length == 0, "ъ has no symbol");
        require(Arrays.equals(LetterSymbols.options('q', false, true, true), new String[]{"%"}), "q EN number row -> %");
        require(Arrays.equals(LetterSymbols.options('q', false, false, true), new String[]{"1"}), "q EN -> 1");
        require(Arrays.equals(LetterSymbols.options('m', false, false, true), new String[]{"?"}), "m EN -> ?");
        require(Arrays.equals(LetterSymbols.options('в', true, false, true), new String[]{"₽"}), "в RU -> ₽");
        require(Arrays.equals(LetterSymbols.options('е', true, false, false), new String[]{"ё"}), "е keeps ё when hints off");
        require(LetterSymbols.options('а', true, false, false).length == 0, "hints off -> no options");
        require("5".equals(LetterSymbols.hint('е', true, false, true)) && "[".equals(LetterSymbols.hint('е', true, true, true)),
            "е hint is its symbol, not ё");
        require(LetterSymbols.hint('е', true, false, false) == null && LetterSymbols.hint('ъ', true, false, true) == null,
            "no hints when off or missing");
        System.out.println("Letter symbol table passed");
        checkThemePalette();
        checkKeyLift();
        checkNextWords(Path.of(args[0], "next-words.bin"), Path.of(args[1]));
        if (args.length >= 3 && Files.isDirectory(Path.of(args[2]))) {
            checkTypingAutocorrect(Path.of(args[2]), Path.of(args[0]));
            WordProfileTest.run();
            PredictiveInputTest.run(Path.of(args[0]), Path.of(args[2]));
            GestureModelTest.run(Path.of(args[0]), Path.of(args[2]));
            PersonalAdaptationTest.run(buildPlane(true), buildPlane(false), Path.of(args[0]), Path.of(args[2]));
            PersonalSwipeTest.run(Path.of(args[0]), Path.of(args[2]));
            PersonalCorrectionTest.run(Path.of(args[0]), Path.of(args[2]));
        }
        checkAdaptiveTouch();
        checkAdaptiveSwipe();
    }

    private static double luminance(int argb) {
        double r = ((argb >> 16) & 0xFF) / 255.0;
        double g = ((argb >> 8) & 0xFF) / 255.0;
        double b = (argb & 0xFF) / 255.0;
        return 0.2126 * r + 0.7152 * g + 0.0722 * b;
    }

    private static double linearChannel(int c) {
        double s = c / 255.0;
        return s <= 0.04045 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
    }

    private static double wcagContrast(int a, int b) {
        double la = 0.2126 * linearChannel((a >> 16) & 0xFF)
            + 0.7152 * linearChannel((a >> 8) & 0xFF)
            + 0.0722 * linearChannel(a & 0xFF);
        double lb = 0.2126 * linearChannel((b >> 16) & 0xFF)
            + 0.7152 * linearChannel((b >> 8) & 0xFF)
            + 0.0722 * linearChannel(b & 0xFF);
        return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
    }

    private static int maxChannel(int argb) {
        return Math.max((argb >> 16) & 0xFF, Math.max((argb >> 8) & 0xFF, argb & 0xFF));
    }

    private static void checkKeyLift() {
        KeyLiftMotion motion=new KeyLiftMotion();
        motion.press(100,true);
        float start=motion.offsetDp(100);
        require(start>0 && motion.opacity(100)==1, "letter visible at touch-down");
        require(motion.offsetDp(140)<start*.4f && motion.offsetDp(140)>0,
            "lift slows down as it reaches the top");
        require(motion.offsetDp(179)>0 && motion.needsFrame(179), "lift is still active at 79 ms");
        require(motion.offsetDp(180)==0 && !motion.needsFrame(180), "settles without bouncing in 80 ms");
        motion.release(300);
        require(motion.offsetDp(300)==0 && motion.opacity(300)==1, "release starts without a jump");
        require(motion.offsetDp(330)>0 && motion.offsetDp(330)<motion.offsetDp(360)*.4f,
            "return accelerates downwards");
        require(motion.opacity(315)>.75f && motion.opacity(345)<.25f, "nonlinear fade");
        require(motion.opacity(360)==0 && !motion.needsFrame(360), "gone after 60 ms");
        motion.press(400,true);
        float early=motion.offsetDp(412);
        motion.release(412);
        require(motion.offsetDp(412)==early && motion.offsetDp(418)<early, "early release keeps upward momentum");
        require(motion.opacity(472)==0, "a tap never waits for the lift to finish");
        motion.press(500,true);
        motion.release(520);
        motion.press(535,true);
        require(motion.opacity(580)==1 && motion.needsFrame(580), "new tap replaces a fading key");
        motion.press(700,false);
        motion.release(702);
        require(motion.offsetDp(700)==0 && motion.offsetDp(732)==0 && motion.opacity(732)==1
            && motion.opacity(762)==0, "disabled animations keep a short static preview");
        System.out.println("Key lift: easing, quick taps, replacement and reduced motion passed");
    }

    private static void checkThemePalette() {
        require(ThemePalette.normalizeMode(-1) == ThemePalette.SYSTEM && ThemePalette.normalizeMode(99) == ThemePalette.SYSTEM,
            "invalid theme modes fall back to SYSTEM");
        require(ThemePalette.normalizeMode(ThemePalette.AMOLED) == ThemePalette.AMOLED, "AMOLED mode preserved");
        require(ThemePalette.resolve(ThemePalette.SYSTEM, false) == ThemePalette.LIGHT_INDIGO, "SYSTEM + day -> light");
        require(ThemePalette.resolve(ThemePalette.SYSTEM, true) == ThemePalette.DARK_INDIGO, "SYSTEM + night -> dark");
        require(ThemePalette.resolve(ThemePalette.LIGHT, true) == ThemePalette.LIGHT_INDIGO, "LIGHT overrides night");
        require(ThemePalette.resolve(ThemePalette.DARK, false) == ThemePalette.DARK_INDIGO, "DARK overrides day");
        require(ThemePalette.resolve(ThemePalette.AMOLED, false) == ThemePalette.AMOLED_INDIGO
            && ThemePalette.resolve(ThemePalette.AMOLED, true) == ThemePalette.AMOLED_INDIGO, "AMOLED overrides system");
        ThemePalette amoled = ThemePalette.AMOLED_INDIGO;
        require(amoled.kbBg == 0xFF000000 && amoled.kbStrip == 0xFF000000
            && amoled.page == 0xFF000000 && amoled.card == 0xFF000000 && amoled.inputBg == 0xFF000000,
            "AMOLED uses pure black tray, strip, page, card and input background");
        for (int surface : new int[]{amoled.kbKeySecondary, amoled.kbKeyPrimary, amoled.kbChipRegular, amoled.inset}) {
            require(maxChannel(surface) >= 16,
                "AMOLED elevated surface stays above OLED near-black crush zone: " + Integer.toHexString(surface));
        }
        require(luminance(amoled.kbStrip) < luminance(amoled.kbChipRegular)
            && luminance(amoled.kbChipRegular) < luminance(amoled.kbChipMain),
            "AMOLED strip chips step cleanly above pure black");
        require(wcagContrast(amoled.inputStroke, amoled.inputBg) >= 3.0,
            "AMOLED input outline meets 3:1 non-text contrast");
        require(!ThemePalette.LIGHT_INDIGO.dark && ThemePalette.DARK_INDIGO.dark && ThemePalette.AMOLED_INDIGO.dark,
            "dark flags match");
        for (ThemePalette d : new ThemePalette[]{ThemePalette.DARK_INDIGO, ThemePalette.AMOLED_INDIGO}) {
            require(luminance(d.kbBg) < luminance(d.kbKeySecondary) && luminance(d.kbKeySecondary) < luminance(d.kbKeyPrimary),
                "dark key elevation order: tray < secondary < primary");
            require(d.kbChipMain != d.kbChipRegular && luminance(d.kbChipMain) > luminance(d.kbChipRegular),
                "dark primary candidate chip stands out over regular chips");
        }
        for (ThemePalette p : new ThemePalette[]{ThemePalette.LIGHT_INDIGO, ThemePalette.DARK_INDIGO, ThemePalette.AMOLED_INDIGO}) {
            double cHint = wcagContrast(p.kbHint, p.kbKeyPrimary);
            double cProm = wcagContrast(p.kbHintProminent, p.kbKeyPrimary);
            double cInk = wcagContrast(p.kbInk, p.kbKeyPrimary);
            require(wcagContrast(p.kbInk, p.kbPreviewBg) >= 4.5
                    && wcagContrast(p.kbPreviewBg, p.kbKeyPrimary) >= 1.3,
                "key preview is distinct from the keys underneath and keeps its character legible");
            require(cProm > cHint && cProm < cInk && cProm >= 7.0 && (cInk - cProm) < (cProm - cHint),
                "prominent hints sit cleanly closer to main key ink than default hints");
            double brightKey = wcagContrast(ThemePalette.MIC_HIGHLIGHT, p.kbKeyPrimary);
            double brightIcon = wcagContrast(ThemePalette.MIC_HIGHLIGHT_INK, ThemePalette.MIC_HIGHLIGHT);
            require(brightKey >= 3.0 && brightIcon >= 4.5,
                "highlighted microphone stands out from nearby keys and keeps a legible icon");
            double softKey = wcagContrast(p.kbMicSoft, p.kbKeyPrimary);
            double softIcon = wcagContrast(p.kbMicSoftInk, p.kbMicSoft);
            require(softKey > 1.3 && softKey < brightKey && softIcon >= 4.5 && softIcon < brightIcon,
                "soft microphone reduces contrast while keeping the key distinct and its icon legible");
            int idle = p.ledIdleFill;
            int r = (idle >> 16) & 0xFF, g = (idle >> 8) & 0xFF, b = idle & 0xFF;
            require(r >= 80 && r <= 175 && g >= 95 && g <= 185 && b >= 110 && b <= 200,
                "idle LED stays in ImeFlowTest gray range: " + Integer.toHexString(idle));
            require(ThemePalette.lerpRgb(p.ledIdleFill, p.ledLitFill, 0f) == p.ledIdleFill
                && ThemePalette.lerpRgb(p.ledIdleFill, p.ledLitFill, 1f) == p.ledLitFill,
                "LED lerp endpoints preserve exact colors");
        }
        System.out.println("ThemePalette: mode resolution, dark/AMOLED hierarchy, prominent hints, microphone contrast and LED bounds passed");
    }

    private static String unescape(String s) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '\\' || i + 1 == s.length()) { out.append(c); continue; }
            char n = s.charAt(++i);
            out.append(n == 't' ? '\t' : n == 'n' ? '\n' : n);
        }
        return out.toString();
    }

    private static void checkNextWords(Path asset, Path cases) throws IOException {
        NextWordLexicon lexicon;
        try (InputStream in = Files.newInputStream(asset)) { lexicon = NextWordLexicon.read(in); }
        int count = 0, shown = 0;
        for (String line : Files.readAllLines(cases, StandardCharsets.UTF_8)) {
            if (line.startsWith("#") || line.isEmpty()) continue;
            String[] parts = line.split("\t", -1);
            String prefix = unescape(parts[1]);
            String[] expected = Arrays.copyOfRange(parts, 2, parts.length);
            String[] got = lexicon.following(prefix, prefix.length(), true, parts[0].equals("ru"));
            require(Arrays.equals(got == null ? new String[0] : got, expected),
                "next words for [" + prefix + "]: " + Arrays.toString(got) + " != " + Arrays.toString(expected));
            count++;
            if (got != null) shown++;
        }
        require(count >= 1000 && shown * 10 >= count * 9, "parity cases: " + shown + "/" + count);
        String[] start = lexicon.following("", 0, true, true);
        require(start != null && start.length == 3 && Arrays.asList(start).contains("я"), "RU sentence start " + Arrays.toString(start));
        require(lexicon.following("", 0, false, true) == null, "unknown field start");
        require(lexicon.following("Привет", 6, true, true) == null, "no suggestion inside a word");
        require(lexicon.following("Привет « ", 9, true, true) == null, "no suggestion after a quote");
        require(lexicon.following("в 2020 ", 7, true, true) == null, "no suggestion after a number");
        String[] full = lexicon.following("Привет, как ", 12, true, true);
        require(full != null && full == lexicon.following("ет, как ", 8, false, true), "truncated window keeps two-word context");
        require(lexicon.following("Спасибо ", 8, true, true) == lexicon.following("Спасибо\u00a0", 8, true, true), "nbsp is a space");
        require(Arrays.equals(lexicon.following("Спасибо. ", 9, true, true), lexicon.following("Спасибо\n", 8, true, true)),
            "new line starts a sentence");
        String[] en = lexicon.following("Thank ", 6, true, false);
        require(en != null && "you".equals(en[0]), "EN thank -> " + Arrays.toString(en));
        String[] i = lexicon.following("", 0, true, false);
        require(i != null && Arrays.asList(i).contains("I"), "EN start offers capital I " + Arrays.toString(i));
        require(lexicon.following("I\u2019m ", 4, true, false) == lexicon.following("i'm ", 4, true, false), "curly apostrophe");
        System.out.println("Next-word table: " + count + " parity cases, " + shown + " with suggestions, edge cases passed");
    }

    static SpatialDecoder.KeyGrid buildGrid(boolean russian) {
        String[] rows = russian
            ? new String[]{"йцукенгшщзхъ", "фывапролджэ", "ячсмитьбю"}
            : new String[]{"qwertyuiop", "asdfghjkl", "zxcvbnm"};
        double boardW = 1080.0, keyH = 128.0, margin = 6.0, rowStep = keyH + 2 * margin;
        HashMap<Character, SpatialDecoder.KeyPoint> map = new HashMap<>();
        double pitchX = boardW / rows[1].length();
        double maxY = 0;
        for (int r = 0; r < 3; r++) {
            double totalUnits = rows[r].length() + (r == 2 ? 2.6 : 0.0);
            double kw = boardW / totalUnits;
            double startX = r == 2 ? 1.3 * kw : 0.0;
            double cy = margin + r * rowStep + keyH * 0.5;
            if (cy + keyH * 0.5 > maxY) maxY = cy + keyH * 0.5;
            for (int i = 0; i < rows[r].length(); i++) {
                map.put(rows[r].charAt(i), new SpatialDecoder.KeyPoint(startX + (i + 0.5) * kw, cy));
            }
        }
        SpatialDecoder.KeyRect space = new SpatialDecoder.KeyRect(boardW * 0.28, margin + 3 * rowStep,
            boardW * 0.68, margin + 3 * rowStep + keyH);
        return new SpatialDecoder.KeyGrid(map, pitchX, rowStep, space, maxY);
    }

    static List<SpatialDecoder.Tap> centerTaps(String raw, SpatialDecoder.KeyGrid grid,
                                                       AutocorrectEngine eng, boolean ru, boolean autoYo) {
        List<SpatialDecoder.Tap> out = new ArrayList<>(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char low = Character.toLowerCase(raw.charAt(i));
            if (low == 'ё') {
                out.add(eng.scoreExplicitTap(ru, 'ё'));
                continue;
            }
            SpatialDecoder.KeyPoint p = grid.centres.get(low);
            out.add(p != null ? eng.scoreTap(ru, grid, p.x, p.y, autoYo) : eng.scoreExplicitTap(ru, low));
        }
        return out;
    }

    static TypingModel loadTypingModel(Path dir, boolean ru) throws IOException {
        String lang = ru ? "ru" : "en";
        TypingModel base = TypingModel.fromPath(dir.resolve(lang + ".hextm"));
        CompactValidWords valid = CompactValidWords.fromPath(dir.resolve(lang + ".validb"));
        TypingModel.CapitalsTable caps = TypingModel.CapitalsTable.fromPath(dir.resolve(lang + ".capitals"));
        TypingModel.NeverSuggest never = TypingModel.NeverSuggest.fromPath(dir.resolve("never-suggest.tsv"), lang);
        TypingModel.UnambiguousYo yo = ru ? TypingModel.UnambiguousYo.fromPath(dir.resolve("ru.yo")) : null;
        return base.withTables(valid, caps, never, yo);
    }

    private static void checkTypingAutocorrect(Path typingDir, Path dictsDir) throws IOException {
        TypingModel ru = loadTypingModel(typingDir, true);
        TrigramModel ruTri = TrigramModel.fromPath(typingDir.resolve("ru.hxtr"));
        TypingModel en = loadTypingModel(typingDir, false);
        TrigramModel enTri = TrigramModel.fromPath(typingDir.resolve("en.hxtr"));

        require(ru.isRussian() && ru.wordCount() >= 40_000 && ru.pairCount() >= 50_000, "RU hextm counts");
        require(!en.isRussian() && en.wordCount() >= 30_000 && en.pairCount() >= 50_000, "EN hextm counts");
        require(ruTri.matches(ru) && ruTri.trigramCount() >= 50_000, "RU hxtr matches hash");
        require(enTri.matches(en) && enTri.trigramCount() >= 50_000, "EN hxtr matches hash");

        // Critical Cyrillic invariant: 'й' must NOT collapse onto 'и'; 'ё' maps base to 'е'.
        require(ru.code('й') > 0 && ru.baseCode(ru.code('й')) == ru.code('й')
            && ru.code('й') != ru.code('и'), "RU й stays distinct from и");
        require(ru.code('ё') > 0 && ru.baseCode(ru.code('ё')) == ru.code('е'), "RU ё maps base to е");

        // CompactValidWords contains long Russian inflections outside top-60K head.
        require(ru.isKnownWord("достопримечательностями"), "RU validb knows long inflection");
        require(ru.isKnownWord("воспользовавшись"), "RU validb knows participle");
        require(en.isKnownWord("deterministic"), "EN validb knows deterministic");

        // Unambiguous ё restoration vs homograph exclusion
        require("ещё".equals(ru.restoreUnambiguousYo("еще")), "еще -> ещё");
        require("ёлка".equals(ru.restoreUnambiguousYo("елка")), "елка -> ёлка");
        require("чёрный".equals(ru.restoreUnambiguousYo("черный")), "черный -> чёрный");
        for (String homograph : new String[]{"все", "небо", "сел", "лет", "берет", "осел", "мел",
                "весел", "узнаем", "передохнем", "совершенный", "падеж", "звезды", "тема"}) {
            require(ru.restoreUnambiguousYo(homograph) == null, "homograph must stay null: " + homograph);
        }

        // TokenPolicy guards
        require(TokenPolicy.shouldSkipToken("https://example.com", ""), "skip URL");
        require(TokenPolicy.shouldSkipToken("foo_bar", ""), "skip snake_case");
        require(TokenPolicy.shouldSkipToken("getElementById", ""), "skip camelCase");
        require(TokenPolicy.shouldSkipToken("NASA", ""), "skip ALL-CAPS");
        require(TokenPolicy.shouldSkipToken("v0.8.8", ""), "skip version");
        require(TokenPolicy.hasTechnicalPrecedingContext("https://"), "tech prefix https://");
        require(TokenPolicy.hasTechnicalPrecedingContext("user@"), "tech prefix email");
        require("later Mary".equals(TokenPolicy.tryShiftedSplit("laterMary", en)), "shifted split EN");
        require("потом Маша".equals(TokenPolicy.tryShiftedSplit("потомМаша", ru)), "shifted split RU");

        AutocorrectEngine eng = new AutocorrectEngine();
        eng.setRussianModel(ru, ruTri);
        eng.setEnglishModel(en, enTri);
        SpatialDecoder.KeyGrid ruGrid = buildGrid(true);
        SpatialDecoder.KeyGrid enGrid = buildGrid(false);

        // RU typo, hyphen, auto_yo OFF vs ON, homograph preservation
        AutocorrectEngine.BoundaryDecision dPrivkt = eng.decideOnBoundary(
            "привкт", centerTaps("привкт", ruGrid, eng, true, false), "", true, false, null);
        require("привет".equals(dPrivkt.replacement), "привкт -> привет, got " + dPrivkt.replacement);

        AutocorrectEngine.BoundaryDecision dChtoto = eng.decideOnBoundary(
            "чтото", centerTaps("чтото", ruGrid, eng, true, false), "", true, false, null);
        require("что-то".equals(dChtoto.replacement), "чтото -> что-то, got " + dChtoto.replacement);

        AutocorrectEngine.BoundaryDecision dYoOff = eng.decideOnBoundary(
            "еще", centerTaps("еще", ruGrid, eng, true, false), "", true, false, null);
        require(dYoOff.replacement == null, "еще stays untouched with auto_yo=false, got " + dYoOff.replacement);

        AutocorrectEngine.BoundaryDecision dYoOn = eng.decideOnBoundary(
            "еще", centerTaps("еще", ruGrid, eng, true, true), "", true, true, null);
        require("ещё".equals(dYoOn.replacement), "еще -> ещё with auto_yo=true, got " + dYoOn.replacement);

        AutocorrectEngine.BoundaryDecision dVseOn = eng.decideOnBoundary(
            "все", centerTaps("все", ruGrid, eng, true, true), "", true, true, null);
        require(dVseOn.replacement == null, "все homograph untouched with auto_yo=true, got " + dVseOn.replacement);

        // EN typo, contraction, capitalization, session suppression
        AutocorrectEngine.BoundaryDecision dTeh = eng.decideOnBoundary(
            "teh", centerTaps("teh", enGrid, eng, false, false), "", false, false, null);
        require("the".equals(dTeh.replacement), "teh -> the, got " + dTeh.replacement);

        AutocorrectEngine.BoundaryDecision dDont = eng.decideOnBoundary(
            "dont", centerTaps("dont", enGrid, eng, false, false), "i ", false, false, null);
        require("don't".equals(dDont.replacement), "dont -> don't, got " + dDont.replacement);

        AutocorrectEngine.BoundaryDecision dIm = eng.decideOnBoundary(
            "im", centerTaps("im", enGrid, eng, false, false), "", false, false, null);
        require("I'm".equals(dIm.replacement), "im -> I'm, got " + dIm.replacement);

        AutocorrectEngine.BoundaryDecision dI = eng.decideOnBoundary(
            "i", centerTaps("i", enGrid, eng, false, false), "when ", false, false, null);
        require("I".equals(dI.replacement), "i -> I, got " + dI.replacement);

        eng.suppress("teh", "the");
        AutocorrectEngine.BoundaryDecision dSup = eng.decideOnBoundary(
            "teh", centerTaps("teh", enGrid, eng, false, false), "", false, false, null);
        require(dSup.replacement == null, "session suppression blocks re-correcting teh->the");
        eng.clearSuppressions();

        // Personal dictionary protects custom words
        WordTable personalRu = WordTable.ofStrings(Set.of("фдя"));
        AutocorrectEngine.BoundaryDecision dPers = eng.decideOnBoundary(
            "фдя", centerTaps("фдя", ruGrid, eng, true, false), "", true, personalRu, WordTable.EMPTY, false, null);
        require(dPers.replacement == null, "personal word is not overwritten: " + dPers.replacement);

        // Unambiguous long-OOV 1-edit omission & hydrated manual tail-edit regression ("нейронкй" -> "нейронкой")
        AutocorrectEngine.BoundaryDecision dOmit = eng.decideOnBoundary(
            "нейронкй", centerTaps("нейронкй", ruGrid, eng, true, false), "Привет, тестирую ввод ", true, false, null);
        require("нейронкой".equals(dOmit.replacement), "long OOV omission нейронкй -> нейронкой, got " + dOmit.replacement);
        // Truncated high-frequency typos must not be shielded by validb ("Приве" -> "Привет", "abou" -> "about")
        require(!ru.isKnownWord("приве") && !ru.isKnownWord("всегд") && !ru.isKnownWord("сейча"),
            "RU validb must exclude truncated typos приве/всегд/сейча");
        require(!en.isKnownWord("abou") && !en.isKnownWord("interne"),
            "EN validb must exclude truncated typos abou/interne");
        AutocorrectEngine.BoundaryDecision dPrive = eng.decideOnBoundary(
            "Приве", centerTaps("Приве", ruGrid, eng, true, false), "", true, false, null);
        require("Привет".equals(dPrive.replacement), "Приве -> Привет, got " + dPrive.replacement);
        // Everyday "ввод" must have strictly higher prior than genitive plural "вод" in hextm
        int idxVvod = ru.indexOf("ввод"), idxVod = ru.indexOf("вод");
        require(idxVvod >= 0 && idxVod >= 0 && ru.unigramCost(idxVvod) < ru.unigramCost(idxVod),
            "ввод unigramCost (" + (idxVvod >= 0 ? ru.unigramCost(idxVvod) : -1)
                + ") must be lower than вод (" + (idxVod >= 0 ? ru.unigramCost(idxVod) : -1) + ")");
        List<SpatialDecoder.Tap> hydratedTail = new ArrayList<>();
        for (char pc : "нейронк".toCharArray()) hydratedTail.add(eng.scoreExplicitTap(true, pc));
        hydratedTail.addAll(centerTaps("ой", ruGrid, eng, true, false));
        AutocorrectEngine.SuggestionResult sugTail = eng.suggest(
            "нейронкой", hydratedTail, "Привет, тестирую ввод ", true, WordTable.EMPTY, WordTable.EMPTY, false);
        require(!sugTail.willReplaceOnSpace && sugTail.suggestions.size() == 1 && "нейронкой".equals(sugTail.suggestions.get(0)),
            "hydrated tail edit нейронкой stays clean without fragment junk: " + sugTail.suggestions);

        // Retroactive pre-flight & Stage-2 EN form->from transposition
        List<SpatialDecoder.Tap> formTaps = centerTaps("form", enGrid, eng, false, false);
        List<RetroactiveRepair.Candidate> formCands = RetroactiveRepair.snapshotTapCandidates("form", formTaps, en);
        RetroactiveRepair.FinishedWord fwForm = new RetroactiveRepair.FinishedWord(
            "form", "form", en.indexOf("form"), en.indexOf("it"), en.indexOf("is"), " ", false, false, formCands, 1L);
        String retroFrom = eng.checkRetroactive(fwForm, "the", false, false);
        require("from".equals(retroFrom), "Stage-2 retro 'it is form the' -> from, got " + retroFrom);
        require(RetroactiveRepair.validatePreFlight("it is form the ", fwForm, "the", " ", " "), "retro preflight passes");
        require(!RetroactiveRepair.validatePreFlight("it is farm the ", fwForm, "the", " ", " "), "retro preflight rejects mismatch");

        // SwipeDecoder contextual ranking (including ru-modern.txt)
        Path ruModern = dictsDir.resolve("ru-modern.txt");
        WordTable ruTable = SwipeDecoder.mergedTable(
            Files.newBufferedReader(dictsDir.resolve("ru.txt"), StandardCharsets.UTF_8),
            Files.newBufferedReader(dictsDir.resolve("ru-aosp.txt"), StandardCharsets.UTF_8),
            Files.isRegularFile(ruModern) ? Files.newBufferedReader(ruModern, StandardCharsets.UTF_8) : null, true);
        SwipeDecoder sw = new SwipeDecoder(ruTable, geometry(true));
        SwipeDecoder.Result swRes = sw.rankWithContext(
            trace("привет", geometry(true), false), WordTable.EMPTY, WordTable.EMPTY, ru, ruTri, -1, -1);
        require(swRes.stripWords.length > 0 && "привет".equals(swRes.stripWords[0]), "contextual swipe matches привет");
        SwipeDecoder.Result compound = sw.rankWithContext(trace("почемуто", geometry(true),false),
            WordTable.EMPTY, WordTable.EMPTY, ru, ruTri, -1, ru.indexOf("что-то"));
        require(compound.stripWords.length>0 && "почему-то".equals(compound.stripWords[0]),
            "context after что-то keeps the hyphen in почему-то");
        SwipeDecoder.Result swVvod = sw.rankWithContext(
            trace("ввод", geometry(true), false), WordTable.EMPTY, WordTable.EMPTY, ru, ruTri, -1, -1);
        require(swVvod.stripWords.length > 0 && "ввод".equals(swVvod.stripWords[0]),
            "swipe в-о-д ranks ввод above вод, got " + Arrays.toString(swVvod.stripWords));

        // Hybrid valid_only invariant: protected in validb, excluded from hextm and modern swipe
        for (String voRu : new String[]{"валберис", "вацап", "повербанк", "делулу", "квадробер", "пупупу", "лабубу"}) {
            require(ru.isKnownWord(voRu), "RU valid_only protected in validb: " + voRu);
            require(ru.indexOf(voRu) < 0, "RU valid_only excluded from hextm: " + voRu);
            require(!ruTable.contains(voRu), "RU valid_only excluded from swipe: " + voRu);
        }
        Path enModern = dictsDir.resolve("en-modern.txt");
        WordTable enTable = SwipeDecoder.mergedTable(
            Files.newBufferedReader(dictsDir.resolve("en.txt"), StandardCharsets.UTF_8),
            Files.newBufferedReader(dictsDir.resolve("en-aosp.txt"), StandardCharsets.UTF_8),
            Files.isRegularFile(enModern) ? Files.newBufferedReader(enModern, StandardCharsets.UTF_8) : null, false);
        for (String voEn : new String[]{"delulu", "slopaganda", "selfcare", "sidehustle", "mogging"}) {
            require(en.isKnownWord(voEn), "EN valid_only protected in validb: " + voEn);
            require(en.indexOf(voEn) < 0, "EN valid_only excluded from hextm: " + voEn);
            require(!enTable.contains(voEn), "EN valid_only excluded from swipe: " + voEn);
        }

        // Taboo policy: strict profanity blocked, RU false positives fixed, mild EN unblocked
        for (String badRu : new String[]{"хуй", "пиздец", "блядь"}) {
            require(ru.isBlocked(badRu), "RU hard profanity blocked: " + badRu);
        }
        for (String fpRu : new String[]{"бляха", "бляшка", "всухую", "вглухую", "втихую", "заштрихую", "лопоухую", "сучковатую", "плохую"}) {
            require(!ru.isBlocked(fpRu), "RU taboo false positive fixed: " + fpRu);
        }
        for (String badEn : new String[]{"fuck", "shit", "bitch"}) {
            require(en.isBlocked(badEn), "EN hard profanity blocked: " + badEn);
        }
        for (String mildEn : new String[]{"sex", "sexy", "nude", "nsfw", "sucks", "shitpost", "enshittification"}) {
            require(!en.isBlocked(mildEn), "EN mild word unblocked: " + mildEn);
        }

        // Tatoeba Kabyle/meta artifact cleanup
        for (String tat : new String[]{"ziri", "yanni", "rima", "mennad", "skura", "tatoeba"}) {
            require(en.indexOf(tat) < 0, "EN Tatoeba artifact removed from hextm: " + tat);
        }
        require(ru.indexOf("татоэба") < 0 && ru.indexOf("зири") < 0, "RU Tatoeba artifacts removed from hextm");

        // Modern unambiguous ё and modern .capitals
        require("удалёнка".equals(eng.formatSwipeWord("удаленка", true, false, false, true, true)), "modern ru.yo удаленка->удалёнка");
        require("удалёнке".equals(eng.formatSwipeWord("удаленке", true, false, false, true, true)), "modern ru.yo удаленке->удалёнке");
        require("Вайлдберриз".equals(eng.formatSwipeWord("вайлдберриз", true, false, false, true, false)), "modern ru.capitals вайлдберриз");
        require("Telegram".equals(eng.formatSwipeWord("telegram", false, false, false, true, false)), "modern en.capitals telegram");
        require("Kotlin".equals(eng.formatSwipeWord("kotlin", false, false, false, true, false)), "modern en.capitals kotlin");

        // Swipe post-processing: unambiguous ё restoration (behind autoYo) + .capitals
        require("еще".equals(eng.formatSwipeWord("еще", true, false, false, true, false)), "swipe autoYo=OFF keeps еще");
        require("ещё".equals(eng.formatSwipeWord("еще", true, false, false, true, true)), "swipe autoYo=ON restores ещё");
        require("Ещё".equals(eng.formatSwipeWord("еще", true, true, false, true, true)), "swipe autoYo=ON + shift -> Ещё");
        require("ЕЩЁ".equals(eng.formatSwipeWord("еще", true, true, true, true, true)), "swipe autoYo=ON + CapsLock -> ЕЩЁ");
        require("все".equals(eng.formatSwipeWord("все", true, false, false, true, true)), "swipe homograph все untouched");
        require("небо".equals(eng.formatSwipeWord("небо", true, false, false, true, true)), "swipe homograph небо untouched");
        require("Monday".equals(eng.formatSwipeWord("monday", false, false, false, true, false)), "swipe EN .capitals monday->Monday");
        require("I'm".equals(eng.formatSwipeWord("i'm", false, false, false, true, false)), "swipe EN .capitals i'm->I'm");
        require("monday".equals(eng.formatSwipeWord("monday", false, false, false, false, false)), "swipe .capitals OFF keeps monday");

        System.out.println("TypingModel, CompactValidWords, TrigramModel, SpatialDecoder, TokenPolicy, RetroactiveRepair passed");
    }

    private static TouchPlane buildPlane(boolean russian) {
        String[] rows = russian
            ? new String[]{"йцукенгшщзхъ", "фывапролджэ", "ячсмитьбю"}
            : new String[]{"qwertyuiop", "asdfghjkl", "zxcvbnm"};
        int count = 0;
        for (String r : rows) count += r.length();
        char[] letters = new char[count];
        TouchPlane.Rect[] caps = new TouchPlane.Rect[count];
        int[] rowIdx = new int[count];
        double boardW = 1080.0, keyH = 128.0, margin = 6.0, rowStep = keyH + 2 * margin;
        int k = 0;
        for (int r = 0; r < 3; r++) {
            double totalUnits = rows[r].length() + (r == 2 ? 2.6 : 0.0);
            double kw = boardW / totalUnits;
            double startX = r == 2 ? 1.3 * kw : 0.0;
            double top = margin + r * rowStep;
            for (int i = 0; i < rows[r].length(); i++) {
                double left = startX + i * kw + 2;
                letters[k] = rows[r].charAt(i);
                caps[k] = new TouchPlane.Rect(left, top, left + kw - 4, top + keyH);
                rowIdx[k] = r;
                k++;
            }
        }
        return TouchPlane.fromCaps((russian ? "ru" : "en") + ":1080x420:b", letters, caps, rowIdx);
    }

    private static void checkAdaptiveTouch() {
        Random rng = new Random(12345L);
        for (boolean ru : new boolean[]{true, false}) {
            TouchPlane plane = buildPlane(ru);
            int n = plane.count();
            double[] ox = new double[n];
            double[] oy = new double[n];
            for (int trial = 0; trial < 80; trial++) {
                for (int i = 0; i < n; i++) {
                    if (trial == 0) { ox[i] = (i % 2 == 0) ? 0.5 : -0.5; oy[i] = (plane.rows[i] % 2 == 0) ? 0.6 : -0.6; }
                    else { ox[i] = (rng.nextDouble() - 0.5) * 1.4; oy[i] = (rng.nextDouble() - 0.5) * 1.6; }
                }
                AdaptiveTouchModel.separate(plane, ox, oy);
                for (int i = 0; i < n; i++) {
                    require(Math.abs(ox[i]) <= AdaptiveTouchModel.MAX_OFFSET_X + 1e-9, "ox bound violated");
                    require(Math.abs(oy[i]) <= AdaptiveTouchModel.MAX_OFFSET_Y + 1e-9, "oy bound violated");
                }
                for (int i = 0; i < plane.horizPairCount(); i++) {
                    int l = plane.horizLeft(i), r = plane.horizRight(i);
                    double gap = (plane.caps[r].centerX() + ox[r] * plane.pitchX)
                        - (plane.caps[l].centerX() + ox[l] * plane.pitchX);
                    require(gap >= AdaptiveTouchModel.MIN_HORIZ_GAP * plane.pitchX - 1e-6, "horiz gap violated: " + gap);
                }
                for (int i = 0; i < plane.stackedPairCount(); i++) {
                    int u = plane.stackedUpper(i), d = plane.stackedLower(i);
                    double gap = (plane.caps[d].centerY() + oy[d] * plane.pitchY)
                        - (plane.caps[u].centerY() + oy[u] * plane.pitchY);
                    require(gap >= AdaptiveTouchModel.MIN_VERT_GAP * plane.pitchY - 1e-6, "vert gap violated: " + gap);
                }
                // Idempotent on already-valid offsets
                double[] ox2 = ox.clone(), oy2 = oy.clone();
                AdaptiveTouchModel.separate(plane, ox2, oy2);
                require(Arrays.equals(ox, ox2) && Arrays.equals(oy, oy2), "separate must be idempotent on valid offsets");
            }
        }

        // 150-tap / 2-session gate + binary round-trip + CRC check
        TouchPlane ruPlane = buildPlane(true);
        AdaptiveTouchModel model = new AdaptiveTouchModel();
        model.startSession();
        for (int i = 0; i < 140; i++) {
            int slot = i % ruPlane.count();
            double cx = ruPlane.caps[slot].centerX() + 0.16 * ruPlane.pitchX;
            double cy = ruPlane.caps[slot].centerY() + 0.14 * ruPlane.pitchY;
            model.recordTap(ruPlane, ruPlane.letters[slot], cx, cy);
        }
        require(!model.isActive(ruPlane), "not active before 150 taps / 2 sessions");
        model.startSession();
        for (int i = 0; i < 60; i++) {
            int slot = i % ruPlane.count();
            double cx = ruPlane.caps[slot].centerX() + 0.16 * ruPlane.pitchX;
            double cy = ruPlane.caps[slot].centerY() + 0.14 * ruPlane.pitchY;
            model.recordTap(ruPlane, ruPlane.letters[slot], cx, cy);
        }
        require(model.isActive(ruPlane), "active after 200 consistently offset taps across 2 sessions");
        AdaptiveTouchModel.Summary tapSum = model.summary(ruPlane.geometryKey);
        require(tapSum.state == AdaptiveTouchModel.Summary.STATE_ACTIVE && tapSum.taps == 200
            && tapSum.sessions == 2 && tapSum.rmsPercent >= 15, "touch summary active: " + tapSum.state + "/" + tapSum.rmsPercent);

        byte[] blob = model.encode();
        require(blob.length == AdaptiveTouchModel.BINARY_SIZE, "fixed 3012-byte adaptive blob");
        AdaptiveTouchModel decoded = AdaptiveTouchModel.decode(blob);
        require(decoded != null && decoded.isActive(ruPlane), "adaptive binary round-trip preserves active state");
        blob[20] ^= 0x55;
        require(AdaptiveTouchModel.decode(blob) == null, "corrupted CRC rejected");

        // AdaptiveTouchLabels protected field and delayed confirmation
        AdaptiveTouchModel m2 = new AdaptiveTouchModel();
        AdaptiveTouchLabels labels = new AdaptiveTouchLabels(m2);
        labels.setProtectedField(true);
        labels.onLetterTap(ruPlane, 'п', ruPlane.caps[ruPlane.slotOf('п')].centerX(), ruPlane.caps[ruPlane.slotOf('п')].centerY(), 1000L);
        labels.onWordCommitted(ruPlane, "привет", true, false, 1100L);
        labels.onLetterTap(ruPlane, 'м', ruPlane.caps[ruPlane.slotOf('м')].centerX(), ruPlane.caps[ruPlane.slotOf('м')].centerY(), 1200L);
        require(m2.tapCount(ruPlane) == 0, "protected field never learns");

        System.out.println("AdaptiveTouch: separate invariants, activation gate, 3012B binary CRC, labels passed");
    }

    private static void checkAdaptiveSwipe() {
        TouchPlane ruPlane = buildPlane(true);
        double scale = 10.0 / 1080.0;

        // 1. 60-anchor / 2-session gate + exact trace rectification + dual grip regime recall
        AdaptiveSwipeModel model = new AdaptiveSwipeModel();
        model.startSession();
        for (int i = 0; i < 40; i++) {
            int s = i % ruPlane.count();
            double sx = (ruPlane.caps[s].centerX() + 0.22 * ruPlane.pitchX) * scale;
            double sy = (ruPlane.caps[s].centerY() + 0.24 * ruPlane.pitchY) * scale;
            model.recordAnchor(ruPlane, scale, ruPlane.letters[s], sx, sy, 1.0);
        }
        require(!model.isActive(ruPlane), "adaptive swipe not active before 60 anchors / 2 sessions");
        AdaptiveSwipeModel.Summary swColl = model.summary(ruPlane.geometryKey);
        require(swColl.state == AdaptiveSwipeModel.Summary.STATE_COLLECTING && swColl.swipes == 20 && swColl.sessions == 1,
            "swipe collecting summary: " + swColl.state + "/" + swColl.swipes + "/" + swColl.sessions);

        model.startSession();
        for (int i = 0; i < 50; i++) {
            int s = i % ruPlane.count();
            double sx = (ruPlane.caps[s].centerX() + 0.22 * ruPlane.pitchX) * scale;
            double sy = (ruPlane.caps[s].centerY() + 0.24 * ruPlane.pitchY) * scale;
            model.recordAnchor(ruPlane, scale, ruPlane.letters[s], sx, sy, 1.0);
        }
        require(model.isActive(ruPlane) && model.activeRegime(ruPlane) == 0,
            "adaptive swipe activates Regime 0 after 2 sessions");
        AdaptiveSwipeModel.Summary swAct = model.summary(ruPlane.geometryKey);
        require(swAct.state == AdaptiveSwipeModel.Summary.STATE_ACTIVE && swAct.swipes == 45
            && swAct.regime == 0 && swAct.rmsPercent >= 20,
            "swipe active summary: " + swAct.state + "/" + swAct.swipes + "/" + swAct.rmsPercent);

        // Clean straight swipes should report STOCK_CLEAN once promoted
        AdaptiveSwipeModel cleanModel = new AdaptiveSwipeModel();
        for (int sess = 0; sess < 2; sess++) {
            cleanModel.startSession();
            for (int i = 0; i < 40; i++) {
                int s = i % ruPlane.count();
                cleanModel.recordAnchor(ruPlane, scale, ruPlane.letters[s],
                    ruPlane.caps[s].centerX() * scale, ruPlane.caps[s].centerY() * scale, 1.0);
            }
        }
        AdaptiveSwipeModel.Summary swClean = cleanModel.summary(ruPlane.geometryKey);
        require(swClean.state == AdaptiveSwipeModel.Summary.STATE_STOCK_CLEAN && swClean.swipes == 40,
            "clean swipes report STOCK_CLEAN, got " + swClean.state);

        // Rectifying a shifted point must land close to the stock key center
        int pSlot = ruPlane.slotOf('п');
        double stockX = ruPlane.caps[pSlot].centerX() * scale;
        double stockY = ruPlane.caps[pSlot].centerY() * scale;
        SwipeDecoder.Point shifted = new SwipeDecoder.Point(
            (float) ((ruPlane.caps[pSlot].centerX() + 0.22 * ruPlane.pitchX) * scale),
            (float) ((ruPlane.caps[pSlot].centerY() + 0.24 * ruPlane.pitchY) * scale));
        List<SwipeDecoder.Point> rect = model.rectifyTrace(ruPlane, scale, List.of(shifted));
        double errX = Math.abs(rect.get(0).x - stockX) / (ruPlane.pitchX * scale);
        double errY = Math.abs(rect.get(0).y - stockY) / (ruPlane.pitchY * scale);
        require(errX < 0.06 && errY < 0.06, "rectified point error too large: " + errX + ", " + errY);

        // Opposite grip must drop Regime 0, learn Regime 1, and activate Regime 1
        model.startSession();
        for (int i = 0; i < 64; i++) {
            int s = i % ruPlane.count();
            double sx = (ruPlane.caps[s].centerX() - 0.22 * ruPlane.pitchX) * scale;
            double sy = (ruPlane.caps[s].centerY() - 0.18 * ruPlane.pitchY) * scale;
            model.recordAnchor(ruPlane, scale, ruPlane.letters[s], sx, sy, 1.0);
        }
        model.startSession();
        for (int i = 0; i < 64; i++) {
            int s = i % ruPlane.count();
            double sx = (ruPlane.caps[s].centerX() - 0.22 * ruPlane.pitchX) * scale;
            double sy = (ruPlane.caps[s].centerY() - 0.18 * ruPlane.pitchY) * scale;
            model.recordAnchor(ruPlane, scale, ruPlane.letters[s], sx, sy, 1.0);
        }
        require(model.activeRegime(ruPlane) == 1, "opposite grip must activate Regime 1, got " + model.activeRegime(ruPlane));

        // Returning to original grip snaps back to Regime 0 within 48 anchors (24 swipes)
        for (int i = 0; i < 48; i++) {
            int s = i % ruPlane.count();
            double sx = (ruPlane.caps[s].centerX() + 0.22 * ruPlane.pitchX) * scale;
            double sy = (ruPlane.caps[s].centerY() + 0.24 * ruPlane.pitchY) * scale;
            model.recordAnchor(ruPlane, scale, ruPlane.letters[s], sx, sy, 1.0);
        }
        require(model.activeRegime(ruPlane) == 0, "returning to first grip must recall Regime 0");

        // 2. Fixed 3044B binary serialization & CRC-32 check
        byte[] blob = model.encode();
        require(blob.length == AdaptiveSwipeModel.BINARY_SIZE, "fixed 3044-byte adaptive swipe blob");
        AdaptiveSwipeModel decoded = AdaptiveSwipeModel.decode(blob);
        require(decoded != null && decoded.isActive(ruPlane) && Arrays.equals(blob, decoded.encode()),
            "adaptive swipe binary round-trip preserves state");
        blob[32] ^= 0x3C;
        require(AdaptiveSwipeModel.decode(blob) == null, "corrupted swipe CRC rejected");

        // 3. AdaptiveSwipeLabels: protected field, backspace discard, delayed confirm, alternative chip
        AdaptiveSwipeModel m2 = new AdaptiveSwipeModel();
        AdaptiveSwipeLabels labels = new AdaptiveSwipeLabels(m2);
        List<SwipeDecoder.Point> swipePrivet = List.of(
            new SwipeDecoder.Point((float) (ruPlane.caps[ruPlane.slotOf('п')].centerX() * scale),
                (float) (ruPlane.caps[ruPlane.slotOf('п')].centerY() * scale)),
            new SwipeDecoder.Point((float) (ruPlane.caps[ruPlane.slotOf('т')].centerX() * scale),
                (float) (ruPlane.caps[ruPlane.slotOf('т')].centerY() * scale)));
        labels.setProtectedField(true);
        labels.onSwipeCommitted(ruPlane, scale, swipePrivet, "привет", 1000L);
        labels.confirmPending(ruPlane, 1500L);
        require(m2.anchorCount(ruPlane) == 0, "protected field never learns swipe anchors");

        labels.setProtectedField(false);
        labels.onSwipeCommitted(ruPlane, scale, swipePrivet, "привет", 2000L);
        labels.onBackspace();
        labels.confirmPending(ruPlane, 2500L);
        require(m2.anchorCount(ruPlane) == 0, "backspaced swipe is discarded");

        labels.onSwipeCommitted(ruPlane, scale, swipePrivet, "привет", 3000L);
        require(m2.anchorCount(ruPlane) == 0, "delayed confirmation waits for next word");
        labels.confirmPending(ruPlane, 3500L);
        require(m2.anchorCount(ruPlane) == 2, "confirmed swipe records start + end anchors");

        labels.onSwipeCommitted(ruPlane, scale, swipePrivet, "привет", 4000L);
        labels.onAlternativePicked(ruPlane, "пример", 4200L);
        require(m2.anchorCount(ruPlane) >= 3, "picked alternative chip learns boundary anchor");

        System.out.println("AdaptiveSwipe: two-level rectification, dual-regime recall, 3044B CRC, labels passed");
    }
}
