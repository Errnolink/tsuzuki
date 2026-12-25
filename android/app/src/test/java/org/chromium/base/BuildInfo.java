package org.chromium.base;

import android.content.Context;

/** Stands in for the web view's own class of this name, which asks the app for its package name as it is made. */
public class BuildInfo {
    public final String packageName;

    public BuildInfo(Context context) {
        packageName = context.getPackageName();
    }

    public static String getAll(Context context) {
        return context.getPackageName();
    }

    public static String somethingElse(Context context) {
        return context.getPackageName();
    }
}
