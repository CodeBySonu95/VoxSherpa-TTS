package com.CodeBySonu.VoxSherpa.ui;

import android.app.Activity;
import android.content.Context;
import android.view.View;
import android.view.Window;

import androidx.annotation.NonNull;
import androidx.annotation.StyleRes;

import com.google.android.material.bottomsheet.BottomSheetDialog;

/**
 * Hardened BottomSheetDialog that prevents WindowManager$BadTokenException
 * and IllegalArgumentException ("View not attached to window manager") when
 * slide-down dismiss animations complete after the host Activity detaches.
 */
public class SafeBottomSheetDialog extends BottomSheetDialog {

    public SafeBottomSheetDialog(@NonNull Context context) {
        super(context);
    }

    public SafeBottomSheetDialog(@NonNull Context context, @StyleRes int theme) {
        super(context, theme);
    }

    @Override
    public void show() {
        if (!UiSafetyHelper.isActivityValid(getContext())) {
            return;
        }
        try {
            super.show();
        } catch (IllegalArgumentException | IllegalStateException | SecurityException ignored) {
            // Host window token is no longer valid
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void cancel() {
        if (!isSafeToDetach()) {
            return;
        }
        try {
            super.cancel();
        } catch (IllegalArgumentException | IllegalStateException ignored) {
            // DecorView already detached from WindowManager during close animation
        }
    }

    @Override
    public void dismiss() {
        if (!isSafeToDetach()) {
            return;
        }
        try {
            super.dismiss();
        } catch (IllegalArgumentException | IllegalStateException ignored) {
            // DecorView already detached from WindowManager
        }
    }

    private boolean isSafeToDetach() {
        Activity activity = UiSafetyHelper.findActivity(getContext());
        if (activity != null && (activity.isFinishing() || activity.isDestroyed())) {
            return false;
        }
        Window window = getWindow();
        if (window == null) {
            return false;
        }
        View decor = window.peekDecorView();
        return decor == null || decor.isAttachedToWindow();
    }
}
