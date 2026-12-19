package com.chen91552.dingtalkpinjoin;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.cwj.dingtalksticker.WxPusherSettings;

/** Settings entry injected into DingTalk's UserSettingsActivity. */
final class PinJoinSettings {

    private static final String ENTRY_TAG = "pinjoin_settings_entry_v2";

    private PinJoinSettings() {}

    static void injectEntry(Activity activity) {
        try {
            injectEntrySafely(activity);
        } catch (Throwable error) {
            FileLogger.e(FileLogger.CAT_SYSTEM, "PinJoinSettings",
                    "设置入口注入失败: " + error);
        }
    }

    private static void injectEntrySafely(Activity activity) {
        if (activity == null || activity.isFinishing()) return;
        View decor = activity.getWindow() == null
                ? null : activity.getWindow().getDecorView();
        ViewGroup container = findBestContainer(decor);
        if (container == null || findTaggedView(container, ENTRY_TAG) != null) return;

        boolean dark = isDarkMode(activity);
        LinearLayout wrapper = new LinearLayout(activity);
        wrapper.setOrientation(LinearLayout.VERTICAL);
        wrapper.setPadding(dp(activity, 12), dp(activity, 8),
                dp(activity, 12), dp(activity, 8));

        LinearLayout entry = createRow(
                activity,
                "置顶加群设置",
                "运行日志 · 消息推送 · 剩余水量 · 使用说明",
                dark,
                () -> show(activity));
        entry.setTag(ENTRY_TAG);

        wrapper.addView(entry, new LinearLayout.LayoutParams(-1, -2));
        container.addView(wrapper, 0);
    }

    private static void show(Activity activity) {
        boolean dark = isDarkMode(activity);
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(activity, 12);
        content.setPadding(pad, dp(activity, 8), pad, dp(activity, 8));

        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle("置顶加群设置")
                .setView(content)
                .setNegativeButton("关闭", null)
                .create();

        LinearLayout logs = createRow(
                activity,
                "运行日志",
                "查看加群与查证查水日志",
                dark,
                () -> {
                    dialog.dismiss();
                    new LogViewer(activity).onClick(null);
                });
        content.addView(logs, rowParams(activity, 0));

        LinearLayout push = createRow(
                activity,
                "WxPusher 消息推送",
                "标准/极简推送 · 按任务通知",
                dark,
                () -> {
                    dialog.dismiss();
                    new WxPusherSettings(activity).onClick(null);
                });
        content.addView(push, rowParams(activity, 8));

        LinearLayout remainingWater = createRow(
                activity,
                "剩余水量",
                "立即查询当前绑定支付宝的蚂蚁森林水量",
                dark,
                () -> {
                    dialog.dismiss();
                    queryRemainingWater(activity);
                });
        content.addView(remainingWater, rowParams(activity, 8));

        LinearLayout guide = createRow(
                activity,
                "使用说明",
                "功能介绍 · 操作步骤 · 注意事项",
                dark,
                () -> {
                    dialog.dismiss();
                    showUsageGuide(activity);
                });
        content.addView(guide, rowParams(activity, 8));

        dialog.show();
    }

    private static void queryRemainingWater(Activity activity) {
        AlertDialog progress = new AlertDialog.Builder(activity)
                .setTitle("剩余水量")
                .setMessage("正在查询当前绑定的支付宝账户…")
                .setNegativeButton("取消", null)
                .create();
        progress.show();
        RemainingWaterQuery.query(activity, new RemainingWaterQuery.Callback() {
            @Override
            public void onSuccess(long remainingGrams) {
                if (!progress.isShowing()) return;
                progress.dismiss();
                if (activity.isFinishing() || activity.isDestroyed()) return;
                new AlertDialog.Builder(activity)
                        .setTitle("剩余水量")
                        .setMessage("当前绑定支付宝的蚂蚁森林剩余水量："
                                + remainingGrams + "g")
                        .setPositiveButton("知道了", null)
                        .show();
            }

            @Override
            public void onFailure(String reason) {
                if (!progress.isShowing()) return;
                progress.dismiss();
                if (activity.isFinishing() || activity.isDestroyed()) return;
                new AlertDialog.Builder(activity)
                        .setTitle("查询失败")
                        .setMessage(reason)
                        .setPositiveButton("知道了", null)
                        .show();
            }
        });
    }

    private static void showUsageGuide(Activity activity) {
        ScrollView scroll = new ScrollView(activity);
        TextView guide = new TextView(activity);
        int pad = dp(activity, 20);
        guide.setPadding(pad, dp(activity, 8), pad, dp(activity, 20));
        guide.setTextSize(14);
        guide.setLineSpacing(dp(activity, 3), 1f);
        guide.setTextIsSelectable(true);
        guide.setText(
                "一、功能介绍\n\n"
                + "1. 置顶加群\n"
                + "在前台自动打开群置顶卡片并连续进入下一群，适合静默接口失效时备用。执行期间请保持钉钉在前台。\n\n"
                + "2. 静默加群\n"
                + "后台读取当前群置顶卡片中的下一群链接，校验后直接加入目标群，无需模拟点击。可选清除新会话标记、设置消息免打扰，并在加群后自动浇水。\n\n"
                + "3. 查证查水\n"
                + "置顶查证：沿置顶链接连续查询多个群的公益树证书。\n"
                + "本群查证：查询当前群指定日期之后的历史证书。\n"
                + "置顶查水：沿置顶链接查询多个群的日榜，可选查询总榜。\n\n"
                + "4. 提取链接\n"
                + "提取当前群邀请链接并复制到剪贴板。链接是否有效由钉钉服务端状态决定。\n\n"
                + "5. 运行日志\n"
                + "查看加群、查证和查水结果，支持按日期切换、搜索、复制和打开最后一条加群链接。日志默认保留近 7 天。\n\n"
                + "6. WxPusher\n"
                + "支持标准推送（AppToken + UID）和极简推送（SPT）。可分别配置静默加群、加群浇水、置顶查证、本群查证、置顶查水和每日剩余水量等触发条件。一次任务即使同时满足多个条件也只发送一条通知。建议先使用“保存并测试”确认配置。\n\n"
                + "7. 剩余水量\n"
                + "可在全局设置中主动查询当前绑定支付宝的蚂蚁森林剩余水量。在 WxPusher 中开启每日通知并设置时间后，当天成功推送一次后不会再重复发送。\n\n"
                + "二、使用方法\n\n"
                + "1. 在 LSPosed 中启用本模块，作用域勾选钉钉。\n"
                + "2. 强制停止并重新打开钉钉。\n"
                + "3. 进入任意群聊的群设置页，选择置顶加群、静默加群、查证查水或提取链接。\n"
                + "4. 任务开始后可在群设置页查看进度并停止任务。\n"
                + "5. 全局日志和 WxPusher 配置位于：钉钉 → 我的 → 设置 → 置顶加群设置。\n\n"
                + "三、注意事项\n\n"
                + "• 当前主要适配钉钉 7.6.55，钉钉升级后混淆类名变化可能导致部分功能失效。\n"
                + "• 开始任务的群及后续群需要存在可识别的置顶卡片和有效下一群链接。\n"
                + "• 一次只运行一个加群、查证或查水任务，请勿在任务期间重复启动。\n"
                + "• 邀请码过期、需要管理员审批、账号风控或服务端限流时，任务可能停止或等待重试。\n"
                + "• 自动加群和批量查询请控制数量与频率，避免触发钉钉风控。\n"
                + "• WxPusher Token、UID、SPT 仅保存在钉钉本地数据中，请勿通过截图或日志泄露。\n"
                + "• 剩余水量查询需要一个已开通公益树的群作为查询上下文。首次使用前请先打开这样的群并手动查询成功一次。\n"
                + "• 每日水量通知依赖钉钉进程运行；如果设定时间时钉钉未运行，会在当天下次打开或回到钉钉时补发。\n"
                + "• 本项目仅供学习研究使用，完全免费，禁止倒卖。"
        );
        scroll.addView(guide, new ScrollView.LayoutParams(-1, -2));

        new AlertDialog.Builder(activity)
                .setTitle("置顶加群使用说明")
                .setView(scroll)
                .setPositiveButton("知道了", null)
                .show();
    }

    private static LinearLayout createRow(
            Activity activity, String titleText, String subtitleText,
            boolean dark, Runnable action) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(activity, 64));
        row.setClickable(true);
        row.setFocusable(true);
        row.setPadding(dp(activity, 16), dp(activity, 10),
                dp(activity, 12), dp(activity, 10));
        row.setBackground(createRowBackground(activity, dark));

        LinearLayout labels = new LinearLayout(activity);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1f));

        TextView title = new TextView(activity);
        title.setText(titleText);
        title.setTextSize(16);
        title.setTextColor(dark ? 0xFFF2F2F2 : 0xFF222222);
        labels.addView(title);

        TextView subtitle = new TextView(activity);
        subtitle.setText(subtitleText);
        subtitle.setTextSize(13);
        subtitle.setTextColor(dark ? 0xFF9A9A9A : 0xFF777777);
        labels.addView(subtitle);
        row.addView(labels);

        TextView arrow = new TextView(activity);
        arrow.setText("›");
        arrow.setTextSize(24);
        arrow.setTextColor(dark ? 0xFF8A8A8A : 0xFFAAAAAA);
        row.addView(arrow);
        row.setOnClickListener(v -> action.run());
        return row;
    }

    private static LinearLayout.LayoutParams rowParams(Activity activity, int topMargin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(activity, topMargin);
        return params;
    }

    private static ViewGroup findBestContainer(View root) {
        if (root == null) return null;
        ViewGroup recycler = findByClassName(root, "RecyclerView");
        if (recycler != null && recycler.getParent() instanceof ViewGroup) {
            return (ViewGroup) recycler.getParent();
        }
        ViewGroup scroll = findByClassName(root, "ScrollView");
        if (scroll != null) {
            if (scroll.getChildCount() == 1 && scroll.getChildAt(0) instanceof ViewGroup) {
                return (ViewGroup) scroll.getChildAt(0);
            }
            return scroll;
        }
        return findByClassName(root, "LinearLayout");
    }

    private static ViewGroup findByClassName(View root, String name) {
        if (root instanceof ViewGroup && root.getClass().getName().contains(name)) {
            return (ViewGroup) root;
        }
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                ViewGroup found = findByClassName(group.getChildAt(i), name);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static View findTaggedView(View root, String tag) {
        if (root == null) return null;
        if (tag.equals(root.getTag())) return root;
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findTaggedView(group.getChildAt(i), tag);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static StateListDrawable createRowBackground(Activity activity, boolean dark) {
        GradientDrawable normal = new GradientDrawable();
        normal.setCornerRadius(dp(activity, 8));
        normal.setColor(dark ? 0xFF282828 : 0xFFFFFFFF);
        GradientDrawable pressed = new GradientDrawable();
        pressed.setCornerRadius(dp(activity, 8));
        pressed.setColor(dark ? 0xFF383838 : 0xFFF0F0F0);
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed}, pressed);
        states.addState(new int[]{}, normal);
        return states;
    }

    private static boolean isDarkMode(Activity activity) {
        int mode = activity.getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
        return mode == android.content.res.Configuration.UI_MODE_NIGHT_YES;
    }

    private static int dp(Context context, int value) {
        return (int) (value * context.getResources().getDisplayMetrics().density + 0.5f);
    }
}
