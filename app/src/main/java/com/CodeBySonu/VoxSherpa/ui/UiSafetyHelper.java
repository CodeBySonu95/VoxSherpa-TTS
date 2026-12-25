package com.CodeBySonu.VoxSherpa.ui;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.net.Uri;
import android.view.View;
import android.widget.Toast;

import androidx.annotation.Nullable;

import com.google.android.material.snackbar.Snackbar;

/**
 * Shared UI lifecycle and safe external-Intent utilities.
 */
public final class UiSafetyHelper {

    private UiSafetyHelper() {}

    @Nullable
    public static Activity findActivity(@Nullable Context context) {
        Context current = context;
        while (current instanceof ContextWrapper) {
            if (current instanceof Activity) {
                return (Activity) current;
            }
            current = ((ContextWrapper) current).getBaseContext();
        }
        return null;
    }

    public static boolean isActivityValid(@Nullable Context context) {
        Activity activity = findActivity(context);
        return activity != null && !activity.isFinishing() && !activity.isDestroyed();
    }

    public static void openUrlSafely(@Nullable Context context, @Nullable String url, @Nullable View snackbarAnchor) {
        if (context == null || url == null || url.trim().isEmpty()) {
            return;
        }
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            if (!(context instanceof Activity)) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            context.startActivity(intent);
        } catch (ActivityNotFoundException e) {
            showFallbackMessage(context, snackbarAnchor, "No web browser found to open the link.");
        } catch (Throwable t) {
            showFallbackMessage(context, snackbarAnchor, "Unable to open link on this device.");
        }
    }

    private static void showFallbackMessage(Context context, @Nullable View snackbarAnchor, String message) {
        try {
            if (snackbarAnchor != null && snackbarAnchor.isAttachedToWindow()) {
                Snackbar.make(snackbarAnchor, message, Snackbar.LENGTH_SHORT).show();
            } else {
                Toast.makeText(context.getApplicationContext(), message, Toast.LENGTH_SHORT).show();
            }
        } catch (Throwable ignored) {}
    }
}
