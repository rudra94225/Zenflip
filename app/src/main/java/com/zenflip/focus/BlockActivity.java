package com.zenflip.focus;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.WindowCompat;

import java.util.Locale;

public class BlockActivity extends AppCompatActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.activity_block);
        bindData(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        bindData(intent);
    }

    private void bindData(Intent intent) {
        View card = findViewById(R.id.blockCardContainer);
        TextView tvTitle = findViewById(R.id.tvBlockTitle);
        TextView tvMsg = findViewById(R.id.tvBlockMessage);
        TextView tvTime = findViewById(R.id.tvBlockTime);
        TextView btnReturn = findViewById(R.id.btnReturnFocus);

        String title = intent.getStringExtra("title");
        String message = intent.getStringExtra("message");

        tvTitle.setText(title != null ? title : "Stay in Flow");
        tvMsg.setText(message != null ? message : "Paused to protect your study session.");

        PrefsManager prefs = new PrefsManager(this);
        long sec = prefs.getCurrentSeconds();
        long h = sec / 3600L;
        long m = (sec % 3600L) / 60L;
        long s = sec % 60L;
        if (h > 0) {
            tvTime.setText(String.format(Locale.US, "%02d:%02d:%02d", h, m, s));
        } else {
            tvTime.setText(String.format(Locale.US, "%02d:%02d", m, s));
        }

        if (card != null) {
            ZenMotion.animateFloatingCardIn(card);
        }
        ZenMotion.attachSpringPress(btnReturn);

        btnReturn.setOnClickListener(v -> {
            Intent main = new Intent(this, MainActivity.class);
            main.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivity(main);
            finish();
        });
    }
}
