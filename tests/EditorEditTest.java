package com.dot.gigaime;

import android.text.InputFilter;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.EditText;

/** Runs with a real EditText on the fixture's UI thread, without microphone access. */
public final class EditorEditTest {
    public static void run(EditText field) {
        field.requestFocus();
        InputConnection c = field.onCreateInputConnection(new EditorInfo());
        for (boolean reversed : new boolean[]{false, true}) {
            field.setText("мама папа");
            field.setSelection(reversed ? 9 : 5, reversed ? 5 : 9);
            EditorEdit.Insertion edit = EditorEdit.insertDictation(c, "мама");
            check("мама мама".contentEquals(field.getText()), "replace selected word");
            check(edit != null && edit.end == 9 && edit.canUndo(c), "confirm replaced range");
            field.setSelection(4);
            check(!edit.canUndo(c), "same text at another position");
            field.setSelection(5, 9);
            check(!edit.canUndo(c), "selection is not a cursor");
            field.getText().replace(5, 9, "папа");
            field.setSelection(9);
            check(!edit.canUndo(c), "modified suffix");
        }

        field.setText("раз два");
        field.setSelection(3);
        EditorEdit.Insertion edit = EditorEdit.insertDictation(c, "мама");
        check("раз мама два".contentEquals(field.getText()), "insert at cursor");
        check(edit != null && edit.canUndo(c) && edit.text.equals(" мама"), "include automatic space");

        field.setText("мама папа");
        field.setSelection(5, 9);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(7)});
        try {
            edit = EditorEdit.insertDictation(c, "мама");
            check(edit == null || !edit.canUndo(c), "truncated dictation must not be undoable");
        } finally {
            field.setFilters(new InputFilter[0]);
        }
    }

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }
}
