package com.zenflip.focus;

import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.os.Build;
import android.view.View;

public final class LiquidGlassHelper {

    private LiquidGlassHelper() {
    }

    public static void setBackdropBlur(View target, boolean enable, float radiusPx) {
        if (target == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                if (enable && radiusPx > 0.5f) {
                    RenderEffect blur = RenderEffect.createBlurEffect(
                            radiusPx,
                            radiusPx,
                            Shader.TileMode.CLAMP
                    );
                    target.setRenderEffect(blur);
                } else {
                    target.setRenderEffect(null);
                }
            } catch (Throwable ignored) {
            }
        }
    }
}
