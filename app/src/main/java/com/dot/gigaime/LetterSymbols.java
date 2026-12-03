package com.dot.gigaime;

/** Long-hold symbol alternatives for letter keys. Pure table, JVM-tested. */
final class LetterSymbols {
    private static final String[] EN_TOP = {"q1","w2","e3","r4","t5","y6","u7","i8","o9","p0"};
    private static final String[] EN_TOP_NUM = {"q%","w\\","e|","r=","t[","y]","u<","i>","o{","p}"};
    private static final String[] EN_LOW = {"a@","s#","d$","f_","g&","h-","j+","k(","l)",
        "z*","x\"","c'","v:","b;","n!","m?"};
    private static final String[] RU_TOP = {"й1","ц2","у3","к4","е5","н6","г7","ш8","щ9","з0","х°"};
    private static final String[] RU_TOP_NUM = {"й%","ц\\","у|","к=","е[","н]","г<","ш>","щ{","з}","х°"};
    private static final String[] RU_LOW = {"ф@","ы#","в₽","а_","п&","р-","о+","л(","д)","ж/","э~",
        "я*","ч\"","с'","м:","и;","т!","ь?","б\\","ю%"};

    private static String lookup(char lower, boolean ru, boolean numberRow) {
        for (String e : (numberRow ? (ru ? RU_TOP_NUM : EN_TOP_NUM) : (ru ? RU_TOP : EN_TOP)))
            if (e.charAt(0) == lower) return e.substring(1);
        for (String e : (ru ? RU_LOW : EN_LOW))
            if (e.charAt(0) == lower) return e.substring(1);
        return null;
    }
    static String[] options(char lower, boolean ru, boolean numberRow, boolean symbolsOn) {
        if (ru && lower == 'е') {
            String s = symbolsOn ? lookup('е', true, numberRow) : null;
            return s == null ? new String[]{"ё"} : new String[]{"ё", s};
        }
        if (!symbolsOn) return new String[0];
        String s = lookup(lower, ru, numberRow);
        return s == null ? new String[0] : new String[]{s};
    }
    static String hint(char lower, boolean ru, boolean numberRow, boolean symbolsOn) {
        return symbolsOn ? lookup(lower, ru, numberRow) : null;
    }
    private LetterSymbols() {}
}
