package com.dot.gigaime;

import android.view.inputmethod.InputConnection;

/** One gesture. Only the selection changes until the finger lifts. */
final class DeleteSwipe {
    private static final int RIGHT_CONTEXT = 16;
    private static final int LEFT_CONTEXT = 512;
    private final EditorEdit origin;
    private final int[] stops;
    private int units;

    static DeleteSwipe start(InputConnection c) {
        EditorEdit editor = EditorEdit.read(c, LEFT_CONTEXT, RIGHT_CONTEXT);
        return new DeleteSwipe(editor != null ? editor : EditorEdit.readRelative(c, LEFT_CONTEXT));
    }

    private DeleteSwipe(EditorEdit origin) {
        this.origin = origin;
        boolean clipped = origin.start < 0 ? origin.before.length() == LEFT_CONTEXT
            : origin.start > origin.before.length();
        // Never expand a selection that the user made before the gesture.
        stops = origin.selected.isEmpty() ? DeleteRule.swipeStops(origin.before, clipped)
            : new int[]{0, origin.selected.length()};
    }

    // With no absolute position we cannot safely move the selection. Keep the
    // single-word gesture, checking the same relative text again at release.
    int limit() { return origin.start < 0 ? Math.min(1, stops.length - 1) : stops.length - 1; }
    int unselectedUnits() {
        return origin.start < 0 && origin.selected.isEmpty() && stops.length > 1 ? stops[1] : 0;
    }

    boolean isPreview(int start, int end) {
        return units > 0 && Math.min(start, end) == origin.end - units && Math.max(start, end) == origin.end;
    }

    private boolean matches(InputConnection c) {
        int left = origin.before.length() - units;
        EditorEdit current = origin.start < 0 ? EditorEdit.readRelative(c, LEFT_CONTEXT)
            : EditorEdit.read(c, left, RIGHT_CONTEXT);
        return current != null && current.start == origin.start - units && current.end == origin.end
            && current.before.equals(origin.before.substring(0, left))
            && current.selected.equals(units == 0 ? origin.selected : origin.before.substring(left))
            && current.after.equals(origin.after);
    }

    boolean preview(InputConnection c, int count) {
        if (origin.start < 0 || !origin.selected.isEmpty() || units == stops[count]) return true;
        if (!matches(c) || !c.setSelection(origin.end - stops[count], origin.end)) return false;
        units = stops[count];
        return true;
    }

    void cancel(InputConnection c) {
        if (units > 0 && matches(c)) c.setSelection(origin.end, origin.end);
    }

    boolean canDelete(InputConnection c) {
        return (units > 0 || !origin.selected.isEmpty() || unselectedUnits() > 0) && matches(c);
    }
}
