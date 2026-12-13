package com.dot.gigaime;

import android.content.Context;
import android.media.AudioAttributes;
import android.os.Build;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;

/** Reuse the same touch effect until the user changes its duration. */
final class KeyVibration {
    private static final Runnable SILENT = () -> {};

    @SuppressWarnings("deprecation") // Android 8-12 use the audio attributes overload.
    static Runnable pulse(Context context, int millis) {
        if (millis <= 0) return SILENT;
        Vibrator vibrator;
        if (Build.VERSION.SDK_INT >= 31) {
            VibratorManager manager = context.getSystemService(VibratorManager.class);
            vibrator = manager == null ? null : manager.getDefaultVibrator();
        } else {
            vibrator = context.getSystemService(Vibrator.class);
        }
        if (vibrator == null || !vibrator.hasVibrator()) return SILENT;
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
