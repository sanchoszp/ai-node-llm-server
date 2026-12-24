package ua.sasha.ainodeserver;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

import org.json.JSONObject;

public class NightScreenActivity extends Activity {
    private TextView hintView;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private long lastTapMs = 0L;

    private final Runnable hideHint = () -> {
        if (hintView != null) hintView.setVisibility(View.INVISIBLE);
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        applyMinBrightness();

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        hintView = new TextView(this);
        hintView.setTextColor(Color.parseColor("#3A3A3A"));
        hintView.setTypeface(Typeface.MONOSPACE);
        hintView.setTextSize(13);
        hintView.setGravity(Gravity.CENTER);
        hintView.setPadding(32, 32, 32, 32);
        hintView.setText("Ночной экран (Anti-Sleep)\nДвойной тап — выход");

        root.addView(hintView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));

        root.setOnTouchListener((v, ev) -> {
            if (ev.getAction() == MotionEvent.ACTION_DOWN) {
                long now = System.currentTimeMillis();
                if (now - lastTapMs < 420L) {
                    finish();
                    return true;
                }
                lastTapMs = now;
                showBriefStatus();
                return true;
            }
            return false;
        });

        setContentView(root);
        applyImmersive();
        handler.postDelayed(hideHint, 2500);
    }

    private void applyMinBrightness() {
        WindowManager.LayoutParams p = getWindow().getAttributes();
        p.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_OFF;
        getWindow().setAttributes(p);
    }

    private void applyImmersive() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
        );
    }

    private void showBriefStatus() {
        handler.removeCallbacks(hideHint);
        SharedPreferences sp = getSharedPreferences("node_llm_cfg", MODE_PRIVATE);
        int llmPort = sp.getInt("llm_port", 8080);
        new Thread(() -> {
            JSONObject m = MetricsCollector.collect(this, llmPort);
            String line = m.optInt("battery_pct") + "% · "
                    + m.optDouble("battery_temp_c") + "°C · CPU "
                    + m.optDouble("cpu_temp_c") + "°C · "
                    + (m.optBoolean("llm_alive") ? "LLM OK" : "LLM OFF")
                    + "\nДвойной тап — выход";
            handler.post(() -> {
                if (!isFinishing()) {
                    hintView.setText(line);
                    hintView.setVisibility(View.VISIBLE);
                    handler.removeCallbacks(hideHint);
                    handler.postDelayed(hideHint, 3500);
                }
            });
        }).start();
    }

    @Override
    protected void onResume() {
        super.onResume();
        applyMinBrightness();
        applyImmersive();
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(hideHint);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            applyMinBrightness();
            applyImmersive();
        }
    }
}
