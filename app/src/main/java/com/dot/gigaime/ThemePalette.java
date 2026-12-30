package com.dot.gigaime;

/** Semantic color tokens for light, dark (Giga Indigo), and AMOLED themes. Pure Java, JVM-tested. */
final class ThemePalette {
    static final int SYSTEM = 0, LIGHT = 1, DARK = 2, AMOLED = 3;
    static final int MIC_HIGHLIGHT = 0xFFF96600, MIC_HIGHLIGHT_INK = 0xFF121624;

    final boolean dark;
    final int kbBg, kbStrip, kbKeyPrimary, kbKeySecondary;
    final int kbChipRegular, kbChipMain, kbAbortBg;
    final int kbAccent, kbOnAccent, kbInk, kbHint, kbHintProminent, kbMicDisabled;
    final int kbMicSoft, kbMicSoftInk;
    final int kbRipple, kbSwipeTrail, kbVoiceRec, kbVoiceDec;
    final int kbPopupBg, kbPopupStroke, kbPreviewBg, kbPreviewEdge;
    final int ledIdleFill, ledIdleStroke, ledLitFill, ledLitStroke;

    final int page, card, line, inset, insetLine, divider;
    final int ink, muted, accent, tonalBg, tonalFg, buttonRipple;
    final int switchOnThumb, switchOnTrack, switchOffThumb, switchOffTrack;
    final int inputBg, inputHint, inputStroke;
    final int greenBg, greenFg, amberBg, amberFg, grayBg, grayFg, danger;

    private ThemePalette(
            boolean dark,
            int kbBg, int kbStrip, int kbKeyPrimary, int kbKeySecondary,
            int kbChipRegular, int kbChipMain, int kbAbortBg,
            int kbAccent, int kbOnAccent, int kbInk, int kbHint, int kbHintProminent, int kbMicDisabled,
            int kbRipple, int kbSwipeTrail, int kbVoiceRec, int kbVoiceDec,
            int kbPopupBg, int kbPopupStroke, int kbPreviewBg, int kbPreviewEdge,
            int ledIdleFill, int ledIdleStroke, int ledLitFill, int ledLitStroke,
            int page, int card, int line, int inset, int insetLine, int divider,
            int ink, int muted, int accent, int tonalBg, int tonalFg, int buttonRipple,
            int switchOnThumb, int switchOnTrack, int switchOffThumb, int switchOffTrack,
            int inputBg, int inputHint, int inputStroke,
            int greenBg, int greenFg, int amberBg, int amberFg, int grayBg, int grayFg, int danger) {
        this.dark = dark;
        this.kbBg = kbBg;
        this.kbStrip = kbStrip;
        this.kbKeyPrimary = kbKeyPrimary;
        this.kbKeySecondary = kbKeySecondary;
        this.kbChipRegular = kbChipRegular;
        this.kbChipMain = kbChipMain;
        this.kbAbortBg = kbAbortBg;
        this.kbAccent = kbAccent;
        this.kbOnAccent = kbOnAccent;
        this.kbInk = kbInk;
        this.kbHint = kbHint;
        this.kbHintProminent = kbHintProminent;
        this.kbMicDisabled = kbMicDisabled;
        // Blend with the current keys so the softer color also dims on dark backgrounds.
        kbMicSoft = lerpRgb(kbKeyPrimary, MIC_HIGHLIGHT, .4f);
        kbMicSoftInk = lerpRgb(kbMicSoft, kbInk, dark ? .84f : .75f);
        this.kbRipple = kbRipple;
        this.kbSwipeTrail = kbSwipeTrail;
        this.kbVoiceRec = kbVoiceRec;
        this.kbVoiceDec = kbVoiceDec;
        this.kbPopupBg = kbPopupBg;
        this.kbPopupStroke = kbPopupStroke;
        this.kbPreviewBg = kbPreviewBg;
        this.kbPreviewEdge = kbPreviewEdge;
        this.ledIdleFill = ledIdleFill;
        this.ledIdleStroke = ledIdleStroke;
        this.ledLitFill = ledLitFill;
        this.ledLitStroke = ledLitStroke;
        this.page = page;
        this.card = card;
        this.line = line;
        this.inset = inset;
        this.insetLine = insetLine;
        this.divider = divider;
        this.ink = ink;
        this.muted = muted;
        this.accent = accent;
        this.tonalBg = tonalBg;
        this.tonalFg = tonalFg;
        this.buttonRipple = buttonRipple;
        this.switchOnThumb = switchOnThumb;
        this.switchOnTrack = switchOnTrack;
        this.switchOffThumb = switchOffThumb;
        this.switchOffTrack = switchOffTrack;
        this.inputBg = inputBg;
        this.inputHint = inputHint;
        this.inputStroke = inputStroke;
        this.greenBg = greenBg;
        this.greenFg = greenFg;
        this.amberBg = amberBg;
        this.amberFg = amberFg;
        this.grayBg = grayBg;
        this.grayFg = grayFg;
        this.danger = danger;
    }

    static final ThemePalette LIGHT_INDIGO = new ThemePalette(
        false,
        0xFFE7EBF7, 0xFFE0E6F6, 0xFFFFFFFF, 0xFFCFD8F0,
        0xFFFFFFFF, 0xFFCFD8F0, 0xFFF2F5FC,
        0xFF364CB4, 0xFFFFFFFF, 0xFF18223C, 0xFF7A849E, 0xFF36415E, 0xFF657083,
        0x273C52CA, 0xBA4059D0, 0xFF4258C8, 0xFF6B74AA,
        0xFFFFFFFF, 0xFFDCE3F4, 0xFFC2CEE7, 0xFF92A4D5,
        0xFF8F97A8, 0xFF596580, 0xFFB7EE95, 0xFF548A43,
        0xFFF2F5FC, 0xFFFFFFFF, 0xFFDCE3F4, 0xFFF6F8FD, 0xFFE2E8F6, 0xFFEDF1FA,
        0xFF18223C, 0xFF4A5878, 0xFF364CB4, 0xFFE6ECFA, 0xFF364CB4, 0x26364CB4,
        0xFF364CB4, 0x66364CB4, 0xFF8A96B8, 0x558A96B8,
        0xFFFFFFFF, 0xFF6B7794, 0xFF7683A6,
        0xFFDCFCE7, 0xFF166534, 0xFFFEF3C7, 0xFF92400E, 0xFFE6EAF4, 0xFF3B4764, 0xFFB42318
    );

    static final ThemePalette DARK_INDIGO = new ThemePalette(
        true,
        0xFF121624, 0xFF0E121E, 0xFF252D42, 0xFF1A2032,
        0xFF1C2336, 0xFF2B3B6E, 0xFF1F273D,
        0xFF4A66D8, 0xFFFFFFFF, 0xFFE8ECF8, 0xFF8F9BB8, 0xFFCFD6E8, 0xFF636E88,
        0x2E8BA4FF, 0xCC7595FF, 0xFF7595FF, 0xFF8E99C4,
        0xFF2B344D, 0xFF414E6E, 0xFF505B73, 0xFF6E80AC,
        0xFF7B859C, 0xFF4C556B, 0xFFA8EB84, 0xFF4E8B3D,
        0xFF0E121E, 0xFF171C2C, 0xFF273048, 0xFF121624, 0xFF232C44, 0xFF222A40,
        0xFFE8ECF8, 0xFFB4BEDB, 0xFF4A66D8, 0xFF212C4D, 0xFFA8BCFF, 0x2E8BA4FF,
        0xFF7595FF, 0x664A66D8, 0xFF7B86A6, 0x55485370,
        0xFF121624, 0xFF7F8BA8, 0xFF3E4B6B,
        0xFF133323, 0xFF75E0A7, 0xFF382810, 0xFFFCD34D, 0xFF22293D, 0xFFB4BEDB, 0xFFFF8A80
    );

    static final ThemePalette AMOLED_INDIGO = new ThemePalette(
        true,
        0xFF000000, 0xFF000000, 0xFF191B22, 0xFF101216,
        0xFF14161D, 0xFF202E57, 0xFF161820,
        0xFF445EC9, 0xFFFFFFFF, 0xFFE0E5F0, 0xFF838DA3, 0xFFC5CDDE, 0xFF5A6275,
        0x2E7E99FF, 0xCC6E8EFF, 0xFF6E8EFF, 0xFF828CB5,
        0xFF21242E, 0xFF393F52, 0xFF424854, 0xFF606C88,
        0xFF6E778C, 0xFF42495C, 0xFF9CE378, 0xFF447B35,
        0xFF000000, 0xFF000000, 0xFF262A36, 0xFF11131A, 0xFF232733, 0xFF1F232E,
        0xFFE0E5F0, 0xFFA9B2C7, 0xFF445EC9, 0xFF17203B, 0xFFA3B8FF, 0x2E7E99FF,
        0xFF6E8EFF, 0xFF5674EB, 0xFF7D859B, 0xFF8A94AB,
        0xFF000000, 0xFF7E879E, 0xFF525A70,
        0xFF0D291B, 0xFF6CE0A0, 0xFF2E200B, 0xFFF8CC46, 0xFF181B24, 0xFFA9B2C7, 0xFFFF8A80
    );

    static int normalizeMode(int mode) {
        return (mode == LIGHT || mode == DARK || mode == AMOLED) ? mode : SYSTEM;
    }

    static ThemePalette resolve(int mode, boolean systemNight) {
        int normalized = normalizeMode(mode);
        if (normalized == AMOLED) return AMOLED_INDIGO;
        if (normalized == DARK || (normalized == SYSTEM && systemNight)) return DARK_INDIGO;
        return LIGHT_INDIGO;
    }

    static int lerpRgb(int from, int to, float t) {
        float clamped = Math.max(0f, Math.min(1f, t));
        int r0 = (from >> 16) & 0xFF, g0 = (from >> 8) & 0xFF, b0 = from & 0xFF;
        int r1 = (to >> 16) & 0xFF, g1 = (to >> 8) & 0xFF, b1 = to & 0xFF;
        int r = (int) (r0 + (r1 - r0) * clamped);
        int g = (int) (g0 + (g1 - g0) * clamped);
        int b = (int) (b0 + (b1 - b0) * clamped);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }
}
