// SPDX-License-Identifier: GPL-3.0-only
package org.emergencenative.frontend;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Environment;
import android.view.Gravity;
import android.view.KeyEvent;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.File;
import org.emergencenative.host.ButtonMap;
import org.emergencenative.host.Gow3Visibility;

/** Direct launch and the in-game panel share the same settings in the launcher process. */
public final class LauncherActivity extends Activity {
    private static final String GAME = "gow3";
    private static final String ECO = "gow3.thorEco";

    private static final String HUD = "en.frame_hud";
    private boolean enabled(String key) { return Prefs.get(this).getBoolean(key, true); }


    private String visibility() {
        String saved = Prefs.get(this).getString(Gow3Visibility.EXTRA, null);
        if (saved != null) return Gow3Visibility.mode(saved);
        // An explicitly selected anti-flicker option survives an upgrade. The previous
        // default was implicit and forced all ordinary primitives to remain visible.
        if (Prefs.get(this).getBoolean("en.stable_models", false)) return Gow3Visibility.STABLE;
        return eco() ? Gow3Visibility.BALANCED : Gow3Visibility.STABLE;
    }

    private String visibilityLabel() {
        String mode = visibility();
        return "遮挡剔除     " + (Gow3Visibility.FAST.equals(mode) ? "优先性能" :
                Gow3Visibility.STABLE.equals(mode) ? "优先防闪烁" : "平衡");
    }

    private boolean eco() {
        return Prefs.get(this).getBoolean(ECO, "AYN Thor".equalsIgnoreCase(android.os.Build.MODEL));
    }
    private boolean panel, checking, resumed, pending;
    private ButtonMap buttons;
    private LinearLayout actions;
    private String problem;
    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        panel = OverlayActivity.ACTION.equals(getIntent().getAction()) && getPackageName().equals(getCallingPackage());
        pending = !panel && state == null && !Intent.ACTION_APPLICATION_PREFERENCES.equals(getIntent().getAction())
                && !getIntent().getBooleanExtra("force_setup", false);
        getWindow().setStatusBarColor(0xff101216);
        getWindow().setNavigationBarColor(0xff101216);
        if (Store.granted(this)) init();
        else permission();
    }

    private void init() {
        Store.refresh();
        Store.watchSettings(this);
        buttons = new ButtonMap(Prefs.get(this).getString(ButtonMap.EXTRA, null));
        if (!pending) menu();
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        if (!Store.granted(this)) {
            buttons = null;
            permission();
            return;
        }
        if (buttons == null) {
            Store.refresh();
            Store.settingsIn(this);
            init();
        }
        if (pending) launch();
    }

    @Override protected void onPause() {
        resumed = false;
        super.onPause();
    }

    private void permission() {
        layout("存储权限", "游戏和存档位于机身存储的 Games/GearsOfWar3。请允许访问所有文件，然后返回。");
        button("打开权限设置", () -> {
            try {
                startActivity(Store.grantIntent(this));
            } catch (ActivityNotFoundException e) {
                try { startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)); }
                catch (ActivityNotFoundException missing) {
                    android.widget.Toast.makeText(this, "请在系统设置中授权", android.widget.Toast.LENGTH_LONG).show();
                }
            }
        }).requestFocus();
    }

    private void launch() {
        if (checking || panel || !resumed) return;
        pending = false;
        Store.refresh();
        checking = true;
        layout("战争机器 3", "正在启动游戏…");
        new Thread(() -> {
            try {
                Games.Game g = Games.byId(GAME);
                File home = Games.home(this, g);
                File shared = new File(Environment.getExternalStorageDirectory(), Store.FOLDER);
                if (!shared.equals(Games.base(this))) {
                    failed("无法访问 Games/GearsOfWar3，请检查机身存储后重试。");
                } else if (Install.running(g) != null || AutoSetup.preparing == g) {
                    failed("正在安装，请等待安装完成。");
                } else if (home == null || !new File(home, "game/default.xex").isFile()) {
                    failed("缺少游戏文件。请安装《战争机器 3》。");
                } else if (Games.waitsForUpdate(home) || Games.updateGone(g, home)) {
                    failed("缺少游戏更新，请补装对应的 Title Update。");
                } else {
                    Intent game = Games.hosted(this, g);
                    if (game == null) failed("缺少游戏或运行库组件，请打开安装管理。");
                    else runOnUiThread(() -> start(game));
                }
            } catch (RuntimeException e) {
                android.util.Log.e("GowLauncher", "Launch check failed", e);
                failed("无法读取游戏配置，请检查文件或重新安装组件。");
            }
        }, "gow3-start").start();
    }

    private void failed(String message) {
        runOnUiThread(() -> {
            checking = false;
            if (isFinishing() || isDestroyed() || buttons == null) return;
            problem = message;
            menu();
        });
    }

    private void start(Intent game) {
        checking = false;
        if (isFinishing() || isDestroyed()) return;
        if (!resumed || buttons == null) { pending = true; return; }
        try {
            Prefs.get(this).edit().putString(Prefs.LAST_GAME, GAME).apply();
            Games.lastHosted = GAME;
            if (eco()) {
                game.putExtra("en.gow3_eco", "1");
                // Only change automatic filtering. Explicit quality and frame-rate choices win.
                if (Graphics.AUTO.equals(Graphics.chosen(this)) && Graphics.HIGH.equals(Graphics.effective(this)))
                    game.putExtra(Graphics.EXTRA, Graphics.MEDIUM);
            }
            game.putExtra(HUD, enabled(HUD) ? "1" : "0");
            game.putExtra(Gow3Visibility.EXTRA, visibility());

            startActivity(game.putExtra(ButtonMap.EXTRA, buttons.toString()));
            finish();
        } catch (ActivityNotFoundException | SecurityException e) {
            failed("游戏组件无法启动，请检查安装。");
        }
    }

    private void menu() {
        layout(panel ? "游戏暂停" : "战争机器 3", problem != null ? problem :
                (panel ? "按键和浮窗在继续时生效。其他设置下次启动生效。" : "按返回键或 Guide 可在游戏中打开设置。"));
        button(panel ? "继续游戏" : "启动游戏", () -> {
            if (panel) leave(); else launch();
        }).requestFocus();
        if (problem != null && new File(Environment.getExternalStorageDirectory(), Store.FOLDER).equals(Games.base(this))) {
            button("安装管理", () -> {
                startActivity(new Intent(this, MainActivity.class).putExtra("game", GAME));
                finish();
            });
        }
        button("手柄按键映射", this::mapping);
        toggle("性能浮窗", HUD);
        Button power = button(eco() ? "节能渲染     开" : "节能渲染     关", null);
        Button culling = button(visibilityLabel(), null);
        power.setOnClickListener(v -> {
            Prefs.get(this).edit().putBoolean(ECO, !eco()).apply();
            power.setText(eco() ? "节能渲染     开" : "节能渲染     关");
            culling.setText(visibilityLabel());
        });
        culling.setOnClickListener(v -> {
            Prefs.get(this).edit().putString(Gow3Visibility.EXTRA, Gow3Visibility.next(visibility())).apply();
            culling.setText(visibilityLabel());
        });
        Button fps = button("帧率上限", null);
        fps.setText("帧率上限     " + FrameRates.chosen(this, GAME) + " FPS");
        fps.setOnClickListener(v -> {
            int current = FrameRates.chosen(this, GAME);
            int next = current == 30 ? 40 : current == 40 ? 60 : 30;
            Prefs.get(this).edit().putString(FrameRates.key(GAME), String.valueOf(next)).apply();
            fps.setText("帧率上限     " + next + " FPS");
        });
        Button graphics = button(quality(), null);
        graphics.setOnClickListener(v -> { Graphics.next(this); graphics.setText(quality()); });
        Button driver = button(driver(), null);
        driver.setOnClickListener(v -> { Drivers.next(this); driver.setText(driver()); });
        if (panel) button("结束游戏", () -> new AlertDialog.Builder(this)
                .setMessage("结束本次游戏？未到达检查点的进度可能丢失。")
                .setNegativeButton("取消", null).setPositiveButton("结束", (dialog, which) -> {
                    Prefs.get(this).edit().putLong(Prefs.SESSION_ENDED, System.currentTimeMillis()).apply();
                    setResult(OverlayActivity.RESULT_END);
                    finish();
                }).show());
    }

    private void toggle(String title, String key) {
        Button b = button(title + (enabled(key) ? "     开" : "     关"), null);
        b.setOnClickListener(v -> {
            Prefs.get(this).edit().putBoolean(key, !enabled(key)).apply();
            b.setText(title + (enabled(key) ? "     开" : "     关"));
        });
    }

    private String quality() {
        String q = Graphics.chosen(this);
        return "画质     " + ("low".equals(q) ? "低" : "medium".equals(q) ? "中" : "high".equals(q) ? "高" : "自动");
    }

    private String driver() {
        String value = Drivers.chosen(this);
        return "驱动     " + (Drivers.AUTO.equals(value) ? "自动" : Drivers.DEVICE.equals(value)
                ? "系统" : Drivers.name(this, value));
    }

    private void mapping() {
        String[] rows = new String[ButtonMap.SIZE + 2];
        for (int i = 0; i < ButtonMap.SIZE; i++)
            rows[i] = ButtonMap.name(i) + "     →     " + ButtonMap.name(buttons.target(i));
        rows[ButtonMap.SIZE] = "交换 A/B 和 X/Y";
        rows[ButtonMap.SIZE + 1] = "恢复默认";
        new AlertDialog.Builder(this).setTitle("实体按键  →  游戏按键")
                .setItems(rows, (dialog, i) -> {
                    if (i < ButtonMap.SIZE) choose(i);
                    else {
                        if (i == ButtonMap.SIZE) {
                            buttons.assign(0, buttons.target(1));
                            buttons.assign(2, buttons.target(3));
                        } else buttons = new ButtonMap(null);
                        saveMap();
                    }
                }).setNegativeButton("完成", null).show();
    }

    private void choose(int physical) {
        String[] names = new String[ButtonMap.SIZE];
        for (int i = 0; i < names.length; i++) names[i] = ButtonMap.name(i);
        new AlertDialog.Builder(this).setTitle("为 " + names[physical] + " 选择功能（自动互换）")
                .setSingleChoiceItems(names, buttons.target(physical), (dialog, logical) -> {
                    dialog.dismiss();
                    buttons.assign(physical, logical);
                    saveMap();
                }).setNegativeButton("取消", null).show();
    }

    private void saveMap() {
        Prefs.get(this).edit().putString(ButtonMap.EXTRA, buttons.toString()).apply();
        mapping();
    }

    private void leave() {
        if (panel && buttons != null) setResult(RESULT_OK, new Intent().putExtra(ButtonMap.EXTRA, buttons.toString()).putExtra(HUD, enabled(HUD)));
        finish();
    }

    @Override public void onBackPressed() { leave(); }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        int key = event.getKeyCode();
        if (key == KeyEvent.KEYCODE_BUTTON_B || key == KeyEvent.KEYCODE_BUTTON_MODE) {
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) leave();
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    private void layout(String title, String detail) {
        LinearLayout root = new LinearLayout(this);
        root.setBackgroundColor(0xff101216);
        root.setGravity(Gravity.CENTER_VERTICAL);
        root.setPadding(dp(28), dp(12), dp(28), dp(12));
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setPadding(0, 0, dp(25), 0);
        label(left, "GEARS  OF  WAR   /   03", 13, 0xffff7868);
        label(left, title, 28, 0xfff7f5f2);
        label(left, detail, 14, 0xffb4bac6);
        root.addView(left, new LinearLayout.LayoutParams(0, -2, 0.44f));
        ScrollView scroll = new ScrollView(this);
        actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(actions);
        root.addView(scroll, new LinearLayout.LayoutParams(0, -2, 0.56f));
        setContentView(root);
    }

    private void label(LinearLayout parent, String text, int size, int color) {
        TextView v = new TextView(this);
        v.setText(text);
        v.setTextColor(color);
        v.setTextSize(size);
        if (size != 14) v.setTypeface(Typeface.DEFAULT_BOLD);
        v.setPadding(0, dp(5), 0, dp(5));
        parent.addView(v);
    }

    private Button button(String title, Runnable action) {
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setText(title);
        b.setTextColor(0xffffffff);
        b.setTextSize(16);
        b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        b.setPadding(dp(18), dp(10), dp(12), dp(10));
        android.graphics.drawable.StateListDrawable states = new android.graphics.drawable.StateListDrawable();
        for (int state : new int[]{android.R.attr.state_pressed, android.R.attr.state_focused, 0}) {
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(7));
            bg.setColor(state == 0 ? 0xff242830 : state == android.R.attr.state_pressed ? 0xff852b2a : 0xffad3330);
            states.addState(state == 0 ? new int[0] : new int[]{state}, bg);
        }
        b.setBackground(states);
        if (action != null) b.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(6);
        actions.addView(b, lp);
        return b;
    }
}
