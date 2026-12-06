package com.dot.gigaime;

import java.nio.file.*;
import java.util.*;
import java.io.*;
import java.nio.charset.StandardCharsets;

public final class TypingSmoke {
    private static Map<Character, SwipeDecoder.Point> geometry(boolean russian) {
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
    private static List<SwipeDecoder.Point> trace(String word, Map<Character, SwipeDecoder.Point> keys, boolean noisy) {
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

    public static void main(String[] args) throws IOException {
        for (boolean ru : new boolean[]{true,false}) {
            Map<Character, SwipeDecoder.Point> keys = geometry(ru);
            Path file = Path.of(args[0], ru ? "ru.txt" : "en.txt");
            Path general = Path.of(args[0], ru ? "ru-aosp.txt" : "en-aosp.txt");
            WordTable table = SwipeDecoder.mergedTable(Files.newBufferedReader(file, StandardCharsets.UTF_8),
                Files.newBufferedReader(general, StandardCharsets.UTF_8), ru);
            require(table.size() >= (ru ? 290_000 : 130_000),
                (ru ? "RU" : "EN") + " embedded lexicon unexpectedly small: " + table.size());
            SwipeDecoder decoder = new SwipeDecoder(table, keys);
            List<SwipeDecoder.Entry> mergedList = SwipeDecoder.merged(Files.newBufferedReader(file, StandardCharsets.UTF_8),
                Files.newBufferedReader(general, StandardCharsets.UTF_8), ru);
            require(mergedList.size() == table.size(), "merged() and mergedTable() counts match");
            String[] cases = ru ? new String[]{"привет","почему","спасибо","клавиатура","работает","программирование"}
                : new String[]{"hello","keyboard","because","good","thanks","algorithm","extraordinary"};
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
        shift.tap(600,true); require(shift.locked(),"first unlock tap keeps Caps Lock");
        shift.tap(820,true); require(!shift.locked()&&!shift.upper(false),"double Shift unlocks");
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
            for(char parent:extra.toCharArray()) found|=SymbolPages.alternatives(parent).indexOf(c)>=0;
            require(found,"missing extra symbol "+c);
        }
        System.out.println("Caps Lock, gesture activation and symbols passed");
        System.out.println("Double space eligibility passed");
        require(DeleteRule.wordUnits("привет мир  ") == 5, "trailing spaces + word");
        require(DeleteRule.wordUnits("слово, ") == 2, "trailing spaces + one punctuation mark");
        require(DeleteRule.wordUnits("don't") == 5, "apostrophe inside word");
        require(DeleteRule.wordUnits("a\uD83D\uDE00") == 2, "emoji surrogate pair stays whole");
        require(DeleteRule.wordUnits("") == 0, "empty input");
        require(DeleteRule.wordUnits("текст") == 5, "plain word");
        require(DeleteRule.wordUnits("  ") == 2, "only whitespace");
        MicGesture g = new MicGesture();
        require(g.down(0, MicGesture.State.IDLE) == MicGesture.Act.START, "PTT starts on down");
        require(g.up(200) == MicGesture.Act.NONE, "short press is a hands-free tap");
        require(g.down(500, MicGesture.State.IDLE) == MicGesture.Act.START, "next hold starts again");
        require(g.up(900) == MicGesture.Act.STOP, "hold release stops");
        require(g.down(2000, MicGesture.State.RECORDING) == MicGesture.Act.NONE, "tap during recording only arms stop");
        require(g.up(2100) == MicGesture.Act.STOP, "tap release stops recording");
        require(g.down(3000, MicGesture.State.DECODING) == MicGesture.Act.NONE, "decoding ignores down");
        require(g.up(3100) == MicGesture.Act.NONE, "decoding ignores up");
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
        checkNextWords(Path.of(args[0], "next-words.bin"), Path.of(args[1]));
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
            require(cProm > cHint && cProm < cInk && cProm >= 7.0 && (cInk - cProm) < (cProm - cHint),
                "prominent hints sit cleanly closer to main key ink than default hints");
            int idle = p.ledIdleFill;
            int r = (idle >> 16) & 0xFF, g = (idle >> 8) & 0xFF, b = idle & 0xFF;
            require(r >= 80 && r <= 175 && g >= 95 && g <= 185 && b >= 110 && b <= 200,
                "idle LED stays in ImeFlowTest gray range: " + Integer.toHexString(idle));
            require(ThemePalette.lerpRgb(p.ledIdleFill, p.ledLitFill, 0f) == p.ledIdleFill
                && ThemePalette.lerpRgb(p.ledIdleFill, p.ledLitFill, 1f) == p.ledLitFill,
                "LED lerp endpoints preserve exact colors");
        }
        System.out.println("ThemePalette: mode resolution, dark/AMOLED hierarchy, prominent hints and LED bounds passed");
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
}
