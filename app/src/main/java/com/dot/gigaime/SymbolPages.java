package com.dot.gigaime;

final class SymbolPages {
    static final String[] BASIC = {"1234567890", "@#$%&-+()/", "*_\"':;!?"};
    static final String[] EXTRA = {"~`|•√π÷×¶∆", "₽€£¢¥^°={}\\", "<>[]«»—–…"};
    static String[] rows(int page) { return page==1 ? BASIC : EXTRA; }
    static String alternatives(char c) {
        switch (c) {
            case '$': return "₽€£¢¥";
            case '-': return "–—·";
            case '+': return "±";
            case '%': return "‰";
            case '(': return "[{<";
            case ')': return "]}>"; 
            case '"': return "«»“”";
            case '\'': return "‘’′";
            case '?': return "¿";
            case '!': return "¡";
            case '*': return "×";
            case '•': return "·✓©®™";
            case 'π': return "ΠΩµ";
            case '¶': return "§№";
            case '^': return "↑↓←→";
            case '°': return "′″";
            case '=': return "≠≈∞";
            default: return "";
        }
    }
}
