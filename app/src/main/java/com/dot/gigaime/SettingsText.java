package com.dot.gigaime;

import android.content.Context;

/** Resolve transient UI messages against the current configuration, not the producer's locale. */
final class SettingsText {
    private final int resource;
    private final Object[] args;

    SettingsText(int resource, Object... args) {
        this.resource = resource;
        this.args = args;
    }

    String resolve(Context context) {
        return args.length == 0 ? context.getString(resource) : context.getString(resource, args);
    }
}
