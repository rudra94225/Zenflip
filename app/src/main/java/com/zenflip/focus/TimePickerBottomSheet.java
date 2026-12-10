package com.zenflip.focus;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import com.google.android.material.bottomsheet.BottomSheetDialog;

public class TimePickerBottomSheet {

    public interface OnTimePickedListener {
        void onTimePicked(boolean isTimerMode, long totalSeconds);
    }

    public static void show(Context context, boolean initialTimerMode, long initialSeconds,
                            OnTimePickedListener listener) {
        BottomSheetDialog dialog = new BottomSheetDialog(context, R.style.Theme_ZenFlip_BottomSheet);
        View view = LayoutInflater.from(context).inflate(R.layout.sheet_time_picker, null);
        dialog.setContentView(view);

        SlidingPillBar modeBar = view.findViewById(R.id.sheetModeBar);
        View wheelContainer = view.findViewById(R.id.wheelContainer);
        TextView tvHint = view.findViewById(R.id.tvWheelHint);
        WheelPickerView wheelH = view.findViewById(R.id.wheelHours);
        WheelPickerView wheelM = view.findViewById(R.id.wheelMinutes);
        WheelPickerView wheelS = view.findViewById(R.id.wheelSeconds);
        View btnCancel = view.findViewById(R.id.btnSheetCancel);
        View btnSave = view.findViewById(R.id.btnSheetSave);

        ZenMotion.attachSpringPress(btnCancel);
        ZenMotion.attachSpringPress(btnSave);

        final boolean[] isTimer = {initialTimerMode};

        wheelH.setRange(0, 23);
        wheelM.setRange(0, 59);
        wheelS.setRange(0, 59);

        long clamped = Math.max(60L, initialSeconds);
        wheelH.setValue((int) (clamped / 3600L));
        wheelM.setValue((int) ((clamped % 3600L) / 60L));
        wheelS.setValue((int) (clamped % 60L));

        Runnable syncModeUi = () -> {
            if (isTimer[0]) {
                wheelContainer.setVisibility(View.VISIBLE);
                wheelContainer.setAlpha(0f);
                wheelContainer.animate().alpha(1f).setDuration(180L).start();
                tvHint.setText("HH : MM : SS  •  MINIMUM 1 MINUTE");
            } else {
                wheelContainer.setVisibility(View.GONE);
                tvHint.setText("STOPWATCH / COUNTER STARTS FROM 00 : 00");
            }
        };

        modeBar.setItems(new String[]{"TIMER", "COUNTER"}, index -> {
            isTimer[0] = (index == 0);
            syncModeUi.run();
        });
        modeBar.setSelectedIndex(initialTimerMode ? 0 : 1, false);
        syncModeUi.run();

        btnCancel.setOnClickListener(v -> dialog.dismiss());

        btnSave.setOnClickListener(v -> {
            if (!isTimer[0]) {
                ZenMotion.performConfirmHaptic(v);
                if (listener != null) listener.onTimePicked(false, 0L);
                dialog.dismiss();
                return;
            }
            long total = wheelH.getValue() * 3600L + wheelM.getValue() * 60L + wheelS.getValue();
            if (total < 60L) {
                ZenMotion.shakeHorizontal(wheelContainer);
                Toast.makeText(context, "Minimum timer duration is 1 minute (00:01:00)", Toast.LENGTH_SHORT).show();
                wheelM.setValue(1);
                wheelS.setValue(0);
                return;
            }
            ZenMotion.performConfirmHaptic(v);
            if (listener != null) listener.onTimePicked(true, total);
            dialog.dismiss();
        });

        dialog.show();
    }
}
