package com.dot.gigaime;

import android.content.Context;
import android.media.AudioAttributes;
import android.os.Build;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.view.HapticFeedbackConstants;
import android.view.View;

/** Reuse the selected feedback until the user changes the mode or duration. */
final class KeyVibration {
    enum Mode { SYSTEM, MANUAL, MECHANICAL }

    static boolean supportsMechanicalMode() { return Build.VERSION.SDK_INT >= 33; }

    private static final Runnable SILENT = () -> {};

    @SuppressWarnings("deprecation") // Android 8-12 use the audio attributes overload.
    static Runnable pulse(View source, int millis) {
        if (millis <= 0) return SILENT;
        Context context = source.getContext();
        Mode mode = SwipePrefs.vibrationMode(context);
        if (mode == Mode.SYSTEM) {
            // The board disables long-press feedback. Resolve the window root after attachment
            // so a key tap still respects Android's feedback settings without firing twice.
            return () -> source.getRootView().performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        }
        Vibrator vibrator;
        if (Build.VERSION.SDK_INT >= 31) {
            VibratorManager manager = context.getSystemService(VibratorManager.class);
            vibrator = manager == null ? null : manager.getDefaultVibrator();
        } else {
            vibrator = context.getSystemService(Vibrator.class);
        }
        if (vibrator == null || !vibrator.hasVibrator()) return SILENT;
        // Explicit opt-in only. Emulate the click of a mechanical switch, once per key down.
        if (Build.VERSION.SDK_INT >= 33 && mode == Mode.MECHANICAL) {
            VibrationEffect click = VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK);
            VibrationAttributes physical = VibrationAttributes.createForUsage(
                VibrationAttributes.USAGE_PHYSICAL_EMULATION);
            return () -> vibrator.vibrate(click, physical);
        }
        VibrationEffect effect = VibrationEffect.createOneShot(millis, VibrationEffect.DEFAULT_AMPLITUDE);
        if (Build.VERSION.SDK_INT >= 33) {
            VibrationAttributes touch = VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH);
            return () -> vibrator.vibrate(effect, touch);
        }
        AudioAttributes touch = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build();
        return () -> vibrator.vibrate(effect, touch);
    }

    private KeyVibration() {}
}
