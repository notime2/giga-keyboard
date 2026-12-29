package com.dot.gigaime;

import android.os.Build;
import android.view.inputmethod.ExtractedText;
import android.view.inputmethod.ExtractedTextRequest;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.SurroundingText;

/** Short-lived editor snapshots. Selection notifications may lag behind a batch of edits. */
final class EditorEdit {
    final int start, end;
    final String before, selected, after;

    private EditorEdit(int start, int end, String before, String selected, String after) {
        this.start = start;
        this.end = end;
        this.before = before;
        this.selected = selected;
        this.after = after;
    }

    static EditorEdit read(InputConnection c, int left, int right) {
        if (Build.VERSION.SDK_INT >= 31) {
            SurroundingText s = c.getSurroundingText(left, right, 0);
            if (s != null && s.getOffset() >= 0) {
                return snapshot(s.getText(), s.getOffset(), s.getSelectionStart(), s.getSelectionEnd(), left, right);
            }
        }
        ExtractedTextRequest request = new ExtractedTextRequest();
        request.hintMaxChars = Math.max(128, left + right);
        ExtractedText e = c.getExtractedText(request, 0);
        if (e == null || e.partialStartOffset >= 0) return null;
        return snapshot(e.text, e.startOffset, e.selectionStart, e.selectionEnd, left, right);
    }

    // Some editors only implement the older, cursor-relative input methods.
    static EditorEdit readRelative(InputConnection c, int left) {
        CharSequence selected = c.getSelectedText(0);
        CharSequence before = c.getTextBeforeCursor(left, 0);
        return new EditorEdit(-1, -1, before == null ? "" : before.toString(),
            selected == null ? "" : selected.toString(), "");
    }

    private static EditorEdit snapshot(CharSequence text, int offset, int anchor, int focus, int left, int right) {
        int lo = Math.min(anchor, focus), hi = Math.max(anchor, focus);
        if (text == null || offset < 0 || lo < 0 || hi > text.length()) return null;
        return new EditorEdit(offset + lo, offset + hi,
            text.subSequence(Math.max(0, lo - left), lo).toString(),
            lo == hi ? "" : text.subSequence(lo, hi).toString(),
            text.subSequence(hi, Math.min(text.length(), hi + right)).toString());
    }

    private boolean at(int position) { return start == position && end == position; }

    /**
     * Caller holds a batch edit. Keep the literal intact until the editor has accepted
     * the new characters. A successful commitText call alone cannot tell us that.
     * Returns the confirmed cursor, or -1 if the edit could not be verified.
     */
    static int replaceSuffix(InputConnection c, String original, String replacement) {
        EditorEdit old = read(c, original.length(), 1);
        if (old == null || old.start != old.end || !old.before.equals(original)) return -1;
        if (original.equals(replacement)) return old.end;

        // Most corrections change just one letter. Leave the common parts in place,
        // including the separator and any following word in a retroactive repair.
        int prefix = 0, tail = 0;
        int shorter = Math.min(original.length(), replacement.length());
        while (prefix < shorter && original.charAt(prefix) == replacement.charAt(prefix)) prefix++;
        while (tail < shorter - prefix && original.charAt(original.length() - 1 - tail)
                == replacement.charAt(replacement.length() - 1 - tail)) tail++;
        String add = replacement.substring(prefix, replacement.length() - tail);
        int remove = original.length() - prefix - tail;
        int start = old.end - original.length() + prefix;
        String unchanged = original.substring(0, prefix);
        String remaining = original.substring(prefix) + old.after;

        if (!c.setSelection(start, start)) return -1;
        EditorEdit here = read(c, prefix, remaining.length());
        if (here == null || !here.at(start)) return -1;
        if (!here.before.equals(unchanged) || !here.after.equals(remaining)) {
            c.setSelection(old.end, old.end);
            return -1;
        }
        if (!add.isEmpty()) {
            c.commitText(add, 1);
            EditorEdit staged = read(c, prefix + add.length(), remaining.length());
            if (staged == null || staged.start != staged.end || !staged.after.equals(remaining)) return -1;
            int accepted = staged.end - start;
            if (accepted < 0 || accepted > add.length()) return -1;
            int offset = staged.before.length() - accepted - prefix;
            if (offset < 0 || !staged.before.startsWith(unchanged, offset)) return -1;
            if (accepted != add.length() || !staged.before.endsWith(add)) {
                // A filter shortened or transformed the insertion between the two known sides.
                if (accepted > 0) c.deleteSurroundingText(accepted, 0);
                c.setSelection(old.end, old.end);
                return -1;
            }
        }
        if (remove > 0 && !c.deleteSurroundingText(0, remove)) {
            if (!add.isEmpty()) c.deleteSurroundingText(add.length(), 0);
            c.setSelection(old.end, old.end);
            return -1;
        }
        int end = start + add.length() + tail;
        if (tail > 0) c.setSelection(end, end);
        EditorEdit result = read(c, replacement.length(), 1);
        return result != null && result.at(end) && result.before.equals(replacement)
            && result.after.equals(old.after) ? end : -1;
    }

    static final class Insertion {
        final String text;
        final int end;

        Insertion(String text, int end) {
            this.text = text;
            this.end = end;
        }

        boolean canUndo(InputConnection c) {
            if (end < 0) return false;
            EditorEdit current = read(c, text.length(), 0);
            return current != null && current.at(end) && current.before.equals(text);
        }
    }

    static Insertion insertDictation(InputConnection c, String transcript) {
        EditorEdit editor = read(c, 1, 0);
        CharSequence left = editor == null ? c.getTextBeforeCursor(1, 0) : editor.before;
        boolean collapsed = editor == null ? c.getSelectedText(0) == null : editor.start == editor.end;
        boolean space = collapsed && left != null && left.length() > 0
            && Character.isLetterOrDigit(left.charAt(left.length() - 1))
            && Character.isLetterOrDigit(transcript.charAt(0));
        String text = space ? " " + transcript : transcript;
        if (!c.commitText(text, 1)) return null;
        Insertion inserted = new Insertion(text, editor == null ? -1 : editor.start + text.length());
        return inserted.canUndo(c) ? inserted : new Insertion(text, -1);
    }
}
