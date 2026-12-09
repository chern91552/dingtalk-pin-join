package com.cwj.dingtalksticker;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Toast;

/**
 * Settings entry for the lightweight WxPusher integration.
 *
 * Completely free. Resale is prohibited.
 * Project: https://github.com/chern91552/dingtalk-pin-join
 */
public final class WxPusherSettings
        implements View.OnClickListener, DialogInterface.OnClickListener,
        RadioGroup.OnCheckedChangeListener {
    private static final int MODE_STANDARD_ID = 0x53450001;
    private static final int MODE_SIMPLE_ID = 0x53450002;

    private final Activity activity;
    private EditText appTokenInput;
    private EditText uidInput;
    private EditText sptInput;
    private RadioGroup modeInput;
    private CheckBox enabledInput;
    private CheckBox dailyWaterInput;
    private CheckBox singleWaterInput;
    private CheckBox autoStickerInput;
    private CheckBox statisticsInput;
    private CheckBox charityTreeInput;
    private CheckBox joinGroupInput;
    private CheckBox groupOpsInput;

    public WxPusherSettings(Activity activity) {
        this.activity = activity;
    }

    @Override
    public void onClick(View ignored) {
        SharedPreferences prefs = WxPusher.preferences(activity);

        LinearLayout layout = new LinearLayout(activity);
        layout.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        layout.setPadding(pad, pad / 2, pad, 0);

        ScrollView scrollView = new ScrollView(activity);
        scrollView.addView(layout);

        enabledInput = new CheckBox(activity);
        enabledInput.setText("启用 WxPusher");
        enabledInput.setChecked(prefs.getBoolean(WxPusher.KEY_ENABLED, false));
        layout.addView(enabledInput);

        modeInput = new RadioGroup(activity);
        modeInput.setOrientation(LinearLayout.HORIZONTAL);
        RadioButton standardMode = new RadioButton(activity);
        standardMode.setId(MODE_STANDARD_ID);
        standardMode.setText("标准推送");
        modeInput.addView(standardMode);
        RadioButton simpleMode = new RadioButton(activity);
        simpleMode.setId(MODE_SIMPLE_ID);
        simpleMode.setText("极简推送");
        modeInput.addView(simpleMode);
        layout.addView(modeInput);

        appTokenInput = new EditText(activity);
        appTokenInput.setHint("AppToken（AT_ 开头）");
        appTokenInput.setSingleLine(true);
        appTokenInput.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        appTokenInput.setText(prefs.getString(WxPusher.KEY_APP_TOKEN, ""));
        layout.addView(appTokenInput, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        uidInput = new EditText(activity);
        uidInput.setHint("UID（UID_ 开头）");
        uidInput.setSingleLine(true);
        uidInput.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        uidInput.setText(prefs.getString(WxPusher.KEY_UID, ""));
        layout.addView(uidInput, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        sptInput = new EditText(activity);
        sptInput.setHint("SPT（SPT_ 开头）");
        sptInput.setSingleLine(true);
        sptInput.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        sptInput.setText(prefs.getString(WxPusher.KEY_SPT, ""));
        layout.addView(sptInput, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        boolean simple = WxPusher.MODE_SIMPLE.equals(
                prefs.getString(WxPusher.KEY_MODE, WxPusher.MODE_STANDARD));
        modeInput.check(simple ? MODE_SIMPLE_ID : MODE_STANDARD_ID);
        modeInput.setOnCheckedChangeListener(this);
        updateModeFields(simple);

        dailyWaterInput = addTask(layout, prefs, WxPusher.TASK_DAILY_WATER, "每日浇水");
        singleWaterInput = addTask(layout, prefs, WxPusher.TASK_SINGLE_WATER, "单次浇水");
        autoStickerInput = addTask(layout, prefs, WxPusher.TASK_AUTO_STICKER, "自动贴贴");
        statisticsInput = addTask(layout, prefs, WxPusher.TASK_STATISTICS, "统计与查水");
        charityTreeInput = addTask(layout, prefs, WxPusher.TASK_CHARITY_TREE, "公益树");
        joinGroupInput = addTask(layout, prefs, WxPusher.TASK_JOIN_GROUP, "置顶加群");
        groupOpsInput = addTask(layout, prefs, WxPusher.TASK_GROUP_OPS, "群管理");

        new AlertDialog.Builder(activity)
                .setTitle("WxPusher 消息推送")
                .setMessage("选择推送模式和需要通知的任务")
                .setView(scrollView)
                .setPositiveButton("保存", this)
                .setNeutralButton("保存并测试", this)
                .setNegativeButton("取消", null)
                .show();
    }

    @Override
    public void onClick(DialogInterface dialog, int which) {
        String appToken = appTokenInput.getText().toString().trim();
        String uid = uidInput.getText().toString().trim();
        String spt = sptInput.getText().toString().trim();
        String mode = modeInput.getCheckedRadioButtonId() == MODE_SIMPLE_ID
                ? WxPusher.MODE_SIMPLE : WxPusher.MODE_STANDARD;
        boolean enabled = enabledInput.isChecked();

        boolean saved = activity.getSharedPreferences(WxPusher.PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(WxPusher.KEY_ENABLED, enabled)
                .putString(WxPusher.KEY_MODE, mode)
                .putString(WxPusher.KEY_APP_TOKEN, appToken)
                .putString(WxPusher.KEY_UID, uid)
                .putString(WxPusher.KEY_SPT, spt)
                .putBoolean("task_" + WxPusher.TASK_DAILY_WATER, dailyWaterInput.isChecked())
                .putBoolean("task_" + WxPusher.TASK_SINGLE_WATER, singleWaterInput.isChecked())
                .putBoolean("task_" + WxPusher.TASK_AUTO_STICKER, autoStickerInput.isChecked())
                .putBoolean("task_" + WxPusher.TASK_STATISTICS, statisticsInput.isChecked())
                .putBoolean("task_" + WxPusher.TASK_CHARITY_TREE, charityTreeInput.isChecked())
                .putBoolean("task_" + WxPusher.TASK_JOIN_GROUP, joinGroupInput.isChecked())
                .putBoolean("task_" + WxPusher.TASK_GROUP_OPS, groupOpsInput.isChecked())
                .commit();

        boolean configSaved = saved && WxPusher.savePreferencesToConfig(activity);
        Toast.makeText(activity,
                configSaved ? "WxPusher 配置已保存" : "WxPusher 配置文件保存失败",
                Toast.LENGTH_SHORT).show();
        if (which == DialogInterface.BUTTON_NEUTRAL) {
            WxPusher.sendTestAsync("WxPusher 测试消息：润森模块推送配置正常。");
        }
    }

    @Override
    public void onCheckedChanged(RadioGroup group, int checkedId) {
        updateModeFields(checkedId == MODE_SIMPLE_ID);
    }

    private void updateModeFields(boolean simple) {
        int standardVisibility = simple ? View.GONE : View.VISIBLE;
        appTokenInput.setVisibility(standardVisibility);
        uidInput.setVisibility(standardVisibility);
        sptInput.setVisibility(simple ? View.VISIBLE : View.GONE);
    }

    private CheckBox addTask(LinearLayout layout, SharedPreferences prefs,
                             String key, String label) {
        CheckBox checkBox = new CheckBox(activity);
        checkBox.setText(label);
        checkBox.setChecked(prefs.getBoolean("task_" + key, false));
        layout.addView(checkBox);
        return checkBox;
    }

    private int dp(int value) {
        return (int) (value * activity.getResources().getDisplayMetrics().density + 0.5f);
    }
}
