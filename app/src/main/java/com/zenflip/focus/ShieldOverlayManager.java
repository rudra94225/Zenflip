package com.zenflip.focus;

import android.content.Context;
import android.content.Intent;
import android.graphics.PixelFormat;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;

import java.util.Locale;

public class ShieldOverlayManager {

    public interface OnDismissAction {
        void onActionClicked();
    }

    private final Context context;
    private final WindowManager windowManager;
    private final AudioManager audioManager;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private View overlayView;
    private AudioFocusRequest transientFocusRequest;

    public ShieldOverlayManager(Context context) {
        this.context = context.getApplicationContext();
        this.windowManager = (WindowManager) this.context.getSystemService(Context.WINDOW_SERVICE);
        this.audioManager = (AudioManager) this.context.getSystemService(Context.AUDIO_SERVICE);
    }

    public boolean isShowing() {
        return overlayView != null;
    }

    public void haltMediaPlayback() {
        if (audioManager == null) return;
        try {
            long now = System.currentTimeMillis();
            audioManager.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE, 0));
            audioManager.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE, 0));
        } catch (Exception ignored) {
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                AudioAttributes attrs = new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build();
                transientFocusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                        .setAudioAttributes(attrs)
                        .setWillPauseWhenDucked(true)
                        .setOnAudioFocusChangeListener(focusChange -> {})
                        .build();
                audioManager.requestAudioFocus(transientFocusRequest);
            } else {
                @SuppressWarnings("deprecation")
                int ignoredRes = audioManager.requestAudioFocus(
                        focusChange -> {},
                        AudioManager.STREAM_MUSIC,
                        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
                );
            }
        } catch (Exception ignored) {
        }
    }

    public void releaseAudioFocus() {
        if (audioManager != null && transientFocusRequest != null) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    audioManager.abandonAudioFocusRequest(transientFocusRequest);
                }
            } catch (Exception ignored) {
            }
            transientFocusRequest = null;
        }
    }

    public void showShield(String title, String message, OnDismissAction onDismissAction) {
        showShield(title, message, "RETURN TO FOCUS", onDismissAction);
    }

    public void showShield(String title, String message, String buttonLabel, OnDismissAction onDismissAction) {
        mainHandler.post(() -> {
            haltMediaPlayback();

            if (!Settings.canDrawOverlays(context) || windowManager == null) {
                Intent intent = new Intent(context, BlockActivity.class);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                intent.putExtra("title", title);
                intent.putExtra("message", message);
                context.startActivity(intent);
                return;
            }

            if (overlayView != null) {
                bindOverlayContent(overlayView, title, message, buttonLabel, onDismissAction);
                return;
            }

            View view = LayoutInflater.from(context).inflate(R.layout.overlay_shield, null);
            bindOverlayContent(view, title, message, buttonLabel, onDismissAction);

            WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE,
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_FULLSCREEN
                            | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                    PixelFormat.OPAQUE
            );
            params.gravity = Gravity.CENTER;

            try {
                windowManager.addView(view, params);
                overlayView = view;
                View card = view.findViewById(R.id.overlayCardContainer);
                if (card != null) {
                    ZenMotion.animateFloatingCardIn(card);
                }
            } catch (Exception e) {
                Intent intent = new Intent(context, BlockActivity.class);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                intent.putExtra("title", title);
                intent.putExtra("message", message);
                context.startActivity(intent);
            }
        });
    }

    private void bindOverlayContent(View view, String title, String message, String buttonLabel,
                                    OnDismissAction onDismissAction) {
        TextView tvTitle = view.findViewById(R.id.tvOverlayTitle);
        TextView tvMsg = view.findViewById(R.id.tvOverlayMessage);
        TextView tvTime = view.findViewById(R.id.tvOverlayTime);
        TextView btnAction = view.findViewById(R.id.btnOverlayReturn);

        tvTitle.setText(title != null ? title : "Stay in Flow");
        tvMsg.setText(message != null ? message : "Paused to protect your focus.");
        btnAction.setText(buttonLabel != null && !buttonLabel.trim().isEmpty() ? buttonLabel : "RETURN TO FOCUS");
        btnAction.setEnabled(true);
        btnAction.setAlpha(1f);

        PrefsManager prefs = new PrefsManager(context);
        long sec = prefs.isSessionRunning() ? prefs.getCurrentSeconds() : prefs.getTodayStudySeconds();
        long h = sec / 3600L;
        long m = (sec % 3600L) / 60L;
        long s = sec % 60L;
        if (h > 0) {
            tvTime.setText(String.format(Locale.US, "%02d:%02d:%02d", h, m, s));
        } else {
            tvTime.setText(String.format(Locale.US, "%02d:%02d", m, s));
        }

        ZenMotion.attachSpringPress(btnAction);
        btnAction.setOnClickListener(v -> {
            btnAction.setEnabled(false);
            btnAction.setAlpha(0.6f);
            if (onDismissAction != null) {
                onDismissAction.onActionClicked();
            } else {
                dismiss();
            }
        });
    }

    public void dismiss() {
        mainHandler.post(() -> {
            if (overlayView != null && windowManager != null) {
                try {
                    windowManager.removeViewImmediate(overlayView);
                } catch (Exception ignored) {
                }
                overlayView = null;
            }
            releaseAudioFocus();
        });
    }
}
