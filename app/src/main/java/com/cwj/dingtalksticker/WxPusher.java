package com.cwj.dingtalksticker;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * WxPusher standard and simple-message client.
 *
 * Completely free. Resale is prohibited.
 * Project: https://github.com/chern91552/dingtalk-pin-join
 */
public final class WxPusher {
    static final String PREFS = "sen_wxpusher";
    static final String KEY_ENABLED = "enabled";
    static final String KEY_MODE = "mode";
    static final String KEY_APP_TOKEN = "app_token";
    static final String KEY_UID = "uid";
    static final String KEY_SPT = "spt";
    static final String MODE_STANDARD = "standard";
    static final String MODE_SIMPLE = "simple";
    static final String TASK_DAILY_WATER = "daily_water";
    static final String TASK_SINGLE_WATER = "single_water";
    static final String TASK_AUTO_STICKER = "auto_sticker";
    static final String TASK_STATISTICS = "statistics";
    static final String TASK_CHARITY_TREE = "charity_tree";
    static final String TASK_JOIN_GROUP = "join_group";
    static final String TASK_GROUP_OPS = "group_ops";
    private static final String CONFIG_SECTION = "wxPusher";
    private static final String CONFIG_TASKS = "tasks";
    private static final String[] TASK_KEYS = {
            TASK_DAILY_WATER, TASK_SINGLE_WATER, TASK_AUTO_STICKER,
            TASK_STATISTICS, TASK_CHARITY_TREE, TASK_JOIN_GROUP, TASK_GROUP_OPS
    };

    private static final String TAG = "DingSticker";
    private static final String LOG_TAG = "WxPusher";
    private static final String STANDARD_API = "https://wxpusher.zjiecode.com/api/send/message";
    private static final String SIMPLE_API = "https://wxpusher.zjiecode.com/api/send/message/";
    private static final Object DAILY_WATER_LOCK = new Object();
    private static final StringBuilder dailyWaterDetails = new StringBuilder();
    private static final Object DETAIL_LOCK = new Object();
    private static final Map<String, StringBuilder> detailBuffers = new HashMap<>();
    private static final Set<String> activeTasks = new HashSet<>();
    private static final int MAX_DETAIL_BUFFER = 12000;
    private static volatile boolean configReady;
    private static boolean dailyWaterActive;
    private static boolean dailyWaterHadFailure;

    private WxPusher() {}

    public static void onTaskLog(String content) {
        if (content == null) return;

        if (!configReady) {
            Context context = currentContext();
            if (context != null) preferences(context);
        }

        String task = null;
        if (content.contains("每日浇水开始")) {
            synchronized (DAILY_WATER_LOCK) {
                dailyWaterDetails.setLength(0);
                dailyWaterActive = true;
                dailyWaterHadFailure = false;
            }
            return;
        }
        if (content.contains("单次浇水开始")) startDetails(TASK_SINGLE_WATER);
        if (content.contains("自动贴贴开始执行")) startDetails(TASK_AUTO_STICKER);
        if (content.contains("开始加群，共")) startDetails(TASK_JOIN_GROUP);
        if (isStatisticsStart(content)) startDetails(TASK_STATISTICS);
        if (isCharityStart(content)) startDetails(TASK_CHARITY_TREE);

        String detail = extractWaterDetail(content);
        if (detail != null) {
            synchronized (DAILY_WATER_LOCK) {
                if (dailyWaterActive) {
                    if (dailyWaterDetails.length() > 0) dailyWaterDetails.append("<br>");
                    dailyWaterDetails.append(detail);
                    if (isWaterFailure(content)) dailyWaterHadFailure = true;
                }
            }
            appendDetail(TASK_SINGLE_WATER, detail);
        }
        if (isStatisticsDetail(content)) appendDetail(TASK_STATISTICS, cleanDetail(content));
        if (isCharityDetail(content)) appendDetail(TASK_CHARITY_TREE, cleanDetail(content));
        if (isGroupOpsDetail(content)) appendDetail(TASK_GROUP_OPS, cleanDetail(content));
        if (isJoinDetail(content)) appendDetail(TASK_JOIN_GROUP, cleanDetail(content));

        if (content.contains("每日浇水结束")) {
            if (extractWaterAmount(content) <= 0 && !hasDailyWaterFailure()) {
                finishDailyWaterDetails(content, false);
                return;
            }
            task = TASK_DAILY_WATER;
            content = finishDailyWaterDetails(content, true);
        } else if (content.contains("单次浇水结束")) {
            task = TASK_SINGLE_WATER;
            content = finishDetails(task, content);
        } else if (content.contains("[贴贴群列表] 自动任务完成")) {
            task = TASK_AUTO_STICKER;
            content = finishDetails(task, content);
        } else if (content.contains("贴贴群统计结束")
                || content.contains("参与人数统计结束")
                || content.contains("怼水统计结束")
                || content.contains("群查水结束")
                || content.contains("获取浇水动态结束")
                || content.contains("查底水结束")) {
            task = TASK_STATISTICS;
            content = finishDetails(task, content);
        } else if (content.contains("种树统计:")
                || content.contains("本群种树结束")
                || content.contains("群开树结束")) {
            task = TASK_CHARITY_TREE;
            content = finishDetails(task, content);
        } else if (content.contains("公益树管理执行完毕")) {
            task = TASK_CHARITY_TREE;
            content = finishDetails(task, content);
        } else if (content.contains("加群完成")
                || content.contains("加群结束")
                || content.contains("加群异常终止")) {
            task = TASK_JOIN_GROUP;
            content = finishDetails(task, content);
        } else if (content.contains("清理群聊完成")
                || content.contains("退群完成:")
                || content.contains("置顶完成:")
                || content.contains("开启免打扰完成:")
                || content.contains("关闭免打扰完成:")
                || content.contains("群管理执行完毕")
                || content.contains("设置置顶链接: 执行完毕")) {
            task = TASK_GROUP_OPS;
            content = finishDetails(task, content);
        }
        if (task != null) sendAsync(task, content);
    }

    private static String finishDailyWaterDetails(String summary, boolean includeDetails) {
        synchronized (DAILY_WATER_LOCK) {
            String result = summary;
            if (includeDetails && dailyWaterDetails.length() > 0) {
                result += "<br>浇水明细：<br>" + dailyWaterDetails;
            }
            dailyWaterDetails.setLength(0);
            dailyWaterActive = false;
            dailyWaterHadFailure = false;
            return result;
        }
    }

    private static boolean hasDailyWaterFailure() {
        synchronized (DAILY_WATER_LOCK) {
            return dailyWaterHadFailure;
        }
    }

    public static void recordStickerMessage(Object message) {
        if (message == null || !isTaskActive(TASK_AUTO_STICKER)) return;
        try {
            Object cidValue = message.getClass().getMethod("conversationId").invoke(message);
            Object senderValue = message.getClass().getMethod("senderName").invoke(message);
            String cid = cidValue == null ? "" : cidValue.toString();
            String sender = senderValue == null ? "" : senderValue.toString();
            if (sender.isEmpty()) {
                Object uid = message.getClass().getMethod("senderId").invoke(message);
                sender = uid == null ? "未知成员" : uid.toString();
            }
            String group = cid;
            try {
                Class<?> groups = Class.forName("com.cwj.dingtalksticker.IIIllIIlI");
                Object name = groups.getMethod("IIIIlllII", String.class).invoke(null, cid);
                if (name != null && !name.toString().isEmpty()) group = name.toString();
            } catch (Throwable ignored) {
            }
            appendDetail(TASK_AUTO_STICKER, group + " -> " + sender);
        } catch (Throwable ignored) {
        }
    }

    public static void completeGroupOperation(String summary) {
        if (summary == null || summary.isEmpty()) return;
        sendAsync(TASK_GROUP_OPS, finishDetails(TASK_GROUP_OPS, summary));
    }

    public static void beginCharityManagement() {
        startDetails(TASK_CHARITY_TREE);
    }

    private static void startDetails(String task) {
        synchronized (DETAIL_LOCK) {
            StringBuilder details = detailBuffers.get(task);
            if (details == null) {
                details = new StringBuilder();
                detailBuffers.put(task, details);
            }
            details.setLength(0);
            activeTasks.add(task);
        }
    }

    private static boolean isTaskActive(String task) {
        synchronized (DETAIL_LOCK) {
            return activeTasks.contains(task);
        }
    }

    private static void appendDetail(String task, String detail) {
        if (detail == null || detail.isEmpty()) return;
        synchronized (DETAIL_LOCK) {
            if (!activeTasks.contains(task) && !TASK_GROUP_OPS.equals(task)
                    && !TASK_JOIN_GROUP.equals(task)) {
                return;
            }
            StringBuilder details = detailBuffers.get(task);
            if (details == null) {
                details = new StringBuilder();
                detailBuffers.put(task, details);
            }
            if (details.length() >= MAX_DETAIL_BUFFER) return;
            if (details.length() > 0) details.append("<br>");
            details.append(detail);
        }
    }

    private static String finishDetails(String task, String summary) {
        synchronized (DETAIL_LOCK) {
            StringBuilder details = detailBuffers.remove(task);
            activeTasks.remove(task);
            if (details == null || details.length() == 0) return summary;
            return cleanDetail(summary) + "<br>任务明细：<br>" + details;
        }
    }

    private static String cleanDetail(String content) {
        String result = content.trim();
        int firstSpace = result.indexOf(' ');
        if (firstSpace > 0 && firstSpace <= 16 && result.substring(0, firstSpace).contains(":")) {
            result = result.substring(firstSpace + 1);
        }
        return result.replace("\r\n", "<br>")
                .replace("\n", "<br>")
                .replace("\r", "<br>");
    }

    private static boolean isStatisticsStart(String content) {
        return content.contains("贴贴群统计开始")
                || content.contains("参与人数统计开始")
                || content.contains("怼水统计开始")
                || content.contains("群查水开始")
                || content.contains("获取浇水动态开始")
                || content.contains("查底水开始");
    }

    private static boolean isStatisticsDetail(String content) {
        return content.contains("]#本群有效消息")
                || content.contains("]#统计到有效消息")
                || content.contains("怼水统计:")
                || content.contains("今日本群怼水")
                || content.contains("]#未浇水")
                || content.contains("]#今日全员满水")
                || content.contains("]#浇水名单如下")
                || content.contains("底水[");
    }

    private static boolean isCharityStart(String content) {
        return content.contains("开始种树:")
                || content.contains("群开树开始")
                || content.contains("本群种树:");
    }

    private static boolean isCharityDetail(String content) {
        return content.contains("本棵种树成功")
                || content.contains("种树成功")
                || content.contains("种树统计-")
                || content.contains("开公益树[")
                || content.contains("已有公益树[")
                || content.contains("最低水量修改")
                || content.contains("最低水量已改为")
                || content.contains("公益树名已改为")
                || content.contains("能量不足")
                || content.contains("非群主")
                || content.contains("无苗")
                || content.contains("种树失败");
    }

    private static boolean isGroupOpsDetail(String content) {
        return content.contains("清理非成员群聊[")
                || content.contains("退群成功[")
                || content.contains("移除群成员[")
                || content.contains("添加群成员[")
                || content.contains("群管理操作[")
                || content.contains("群头像已更换")
                || content.contains("群链接[")
                || (content.contains("设置置顶链接:")
                    && !content.contains("执行完毕"));
    }

    private static boolean isJoinDetail(String content) {
        return content.contains("[JOIN_LOOP]")
                || content.contains("[JOIN_NEXT]")
                || content.contains("[AUTO_CONFIRM]")
                || content.contains("已加入群：");
    }

    private static String extractWaterDetail(String content) {
        int nameStart = content.indexOf("浇水[");
        if (nameStart >= 0) {
            nameStart += 3;
            int separator = content.indexOf("]#", nameStart);
            if (separator > nameStart) {
                int amountStart = separator + 2;
                while (amountStart < content.length()
                        && content.charAt(amountStart) == ' ') {
                    amountStart++;
                }
                int amountEnd = amountStart;
                while (amountEnd < content.length()) {
                    char current = content.charAt(amountEnd);
                    if (current < '0' || current > '9') break;
                    amountEnd++;
                }
                if (amountEnd > amountStart && amountEnd < content.length()
                        && content.charAt(amountEnd) == 'g') {
                    long amount;
                    try {
                        amount = Long.parseLong(content.substring(amountStart, amountEnd));
                    } catch (NumberFormatException ignored) {
                        return null;
                    }
                    if (amount > 0) {
                        return content.substring(nameStart, separator) + ": 成功 "
                                + amount + "g";
                    }
                }
                String reason = trimReason(content.substring(separator + 2));
                if (reason.startsWith("已到设置总浇水量")) {
                    return content.substring(nameStart, separator) + ": 跳过 - " + reason;
                }
            }
        }

        String detail = bracketWaterDetail(content, "浇水失败[", "失败");
        if (detail != null) return detail;
        detail = bracketWaterDetail(content, "浇水已满[", "跳过");
        if (detail != null) return detail;
        detail = bracketWaterDetail(content, "单次浇水异常[", "异常");
        if (detail != null) return detail;
        detail = bracketWaterDetail(content, "浇水验证[", "验证失败");
        if (detail != null) return detail;
        detail = bracketWaterDetail(content, "查询失败[", "查询失败");
        if (detail != null) return detail;

        int failure = content.indexOf("浇水失败#");
        if (failure >= 0) {
            return "未知群: 失败 - " + trimReason(content.substring(failure + 5))
                    + "（原日志未包含群名）";
        }
        int stopped = content.indexOf("单次浇水停止#");
        if (stopped >= 0) {
            return "任务停止: " + trimReason(content.substring(stopped + 7));
        }
        if (content.contains("公益树似乎掉绑")
                || content.contains("未发起合种公益树")
                || content.contains("公益树被关闭")) {
            return cleanDetail(content);
        }
        return null;
    }

    private static String bracketWaterDetail(
            String content, String marker, String status) {
        int markerStart = content.indexOf(marker);
        if (markerStart < 0) return null;
        int nameStart = markerStart + marker.length();
        int nameEnd = content.indexOf(']', nameStart);
        if (nameEnd <= nameStart) return null;
        String reason = trimReason(content.substring(nameEnd + 1));
        return content.substring(nameStart, nameEnd) + ": " + status
                + (reason.isEmpty() ? "" : " - " + reason);
    }

    private static String trimReason(String reason) {
        int start = 0;
        while (start < reason.length()) {
            char current = reason.charAt(start);
            if (current != '#' && current != ':' && current != '：'
                    && !Character.isWhitespace(current)) break;
            start++;
        }
        return cleanDetail(reason.substring(start));
    }

    private static boolean isWaterFailure(String content) {
        return content.contains("浇水失败")
                || content.contains("单次浇水异常")
                || content.contains("单次浇水停止")
                || content.contains("浇水验证")
                || content.contains("查询失败[")
                || content.contains("公益树似乎掉绑")
                || content.contains("未发起合种公益树")
                || content.contains("公益树被关闭");
    }

    private static long extractWaterAmount(String content) {
        int marker = content.indexOf("本次浇水");
        if (marker < 0) marker = content.indexOf("本次共浇水");
        if (marker < 0) return -1;

        long amount = 0;
        boolean foundDigit = false;
        for (int i = marker; i < content.length(); i++) {
            char current = content.charAt(i);
            if (current >= '0' && current <= '9') {
                foundDigit = true;
                amount = amount * 10 + current - '0';
            } else if (foundDigit) {
                return amount;
            }
        }
        return foundDigit ? amount : -1;
    }

    static SharedPreferences preferences(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        synchronized (WxPusher.class) {
            JSONObject root = readModuleConfig();
            if (root == null) return prefs;
            configReady = true;

            JSONObject config = root.optJSONObject(CONFIG_SECTION);
            if (config == null) {
                savePreferencesToConfig(prefs, root);
                return prefs;
            }

            String mode = config.optString(KEY_MODE,
                    prefs.getString(KEY_MODE, MODE_STANDARD));
            if (!MODE_SIMPLE.equals(mode)) mode = MODE_STANDARD;

            SharedPreferences.Editor editor = prefs.edit()
                    .putBoolean(KEY_ENABLED,
                            config.optBoolean(KEY_ENABLED,
                                    prefs.getBoolean(KEY_ENABLED, false)))
                    .putString(KEY_MODE, mode)
                    .putString(KEY_APP_TOKEN,
                            config.optString("appToken",
                                    prefs.getString(KEY_APP_TOKEN, "")))
                    .putString(KEY_UID,
                            config.optString(KEY_UID, prefs.getString(KEY_UID, "")))
                    .putString(KEY_SPT,
                            config.optString(KEY_SPT, prefs.getString(KEY_SPT, "")));

            JSONObject tasks = config.optJSONObject(CONFIG_TASKS);
            if (tasks != null) {
                for (String task : TASK_KEYS) {
                    editor.putBoolean("task_" + task,
                            tasks.optBoolean(task,
                                    prefs.getBoolean("task_" + task, false)));
                }
            }
            editor.apply();
        }
        return prefs;
    }

    static boolean savePreferencesToConfig(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        synchronized (WxPusher.class) {
            JSONObject root = readModuleConfig();
            return root != null && savePreferencesToConfig(prefs, root);
        }
    }

    private static boolean savePreferencesToConfig(
            SharedPreferences prefs, JSONObject root) {
        try {
            JSONObject config = new JSONObject();
            config.put(KEY_ENABLED, prefs.getBoolean(KEY_ENABLED, false));
            config.put(KEY_MODE, prefs.getString(KEY_MODE, MODE_STANDARD));
            config.put("appToken", prefs.getString(KEY_APP_TOKEN, ""));
            config.put(KEY_UID, prefs.getString(KEY_UID, ""));
            config.put(KEY_SPT, prefs.getString(KEY_SPT, ""));

            JSONObject tasks = new JSONObject();
            for (String task : TASK_KEYS) {
                tasks.put(task, prefs.getBoolean("task_" + task, false));
            }
            config.put(CONFIG_TASKS, tasks);
            root.put(CONFIG_SECTION, config);
            return writeModuleConfig(root);
        } catch (Throwable error) {
            log("配置文件保存失败: " + error.getClass().getSimpleName());
            return false;
        }
    }

    private static JSONObject readModuleConfig() {
        try {
            Object config = moduleConfig();
            if (config == null) return null;
            Method read = config.getClass().getMethod("llIlIlIIl");
            String json = (String) read.invoke(config);
            return json == null || json.trim().isEmpty()
                    ? new JSONObject() : new JSONObject(json);
        } catch (Throwable error) {
            Log.w(TAG, "[WXPUSHER] 配置文件读取失败: "
                    + error.getClass().getSimpleName());
            return null;
        }
    }

    private static boolean writeModuleConfig(JSONObject root) {
        try {
            Object config = moduleConfig();
            if (config == null) return false;
            Method write = config.getClass().getMethod("n", String.class);
            write.invoke(config, root.toString(2));
            log("配置已同步到 config.json");
            return true;
        } catch (Throwable error) {
            log("配置文件保存失败: " + error.getClass().getSimpleName());
            return false;
        }
    }

    private static Object moduleConfig() {
        try {
            Class<?> mainHook = Class.forName("com.cwj.dingtalksticker.MainHook");
            return mainHook.getMethod("getConfig").invoke(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static void sendAsync(final String task, final String content) {
        sendAsync(task, content, false);
    }

    public static void sendTestAsync(final String content) {
        sendAsync("", content, true);
    }

    private static void sendAsync(final String task, final String content, boolean force) {
        if (content == null || content.trim().isEmpty()) return;

        final Context context = currentContext();
        if (context == null) {
            log("skip: application unavailable");
            return;
        }

        SharedPreferences prefs = preferences(context);
        if (!force && !prefs.getBoolean(KEY_ENABLED, false)) return;
        if (!force && !prefs.getBoolean("task_" + task, false)) return;

        final String mode = prefs.getString(KEY_MODE, MODE_STANDARD);
        final String taskName = force ? "测试推送" : taskLabel(task);
        if (MODE_SIMPLE.equals(mode)) {
            final String spt = prefs.getString(KEY_SPT, "");
            if (spt == null || spt.trim().isEmpty()) {
                log("通知未发送: 极简推送 SPT 未配置");
                return;
            }
            final String payload = limitContent(content, 500);
            log("开始发送通知: 模式=极简, 任务=" + taskName);
            new Thread(() -> sendSimple(spt.trim(), payload), "sen-wxpusher").start();
            return;
        }

        final String appToken = prefs.getString(KEY_APP_TOKEN, "");
        final String uid = prefs.getString(KEY_UID, "");
        if (appToken == null || uid == null
                || appToken.trim().isEmpty() || uid.trim().isEmpty()) {
            log("通知未发送: 标准推送 AppToken 或 UID 未配置");
            return;
        }
        final String payload = limitContent(content, 8000);
        log("开始发送通知: 模式=标准, 任务=" + taskName);
        new Thread(() -> sendStandard(appToken.trim(), uid.trim(), payload),
                "sen-wxpusher").start();
    }

    private static void sendStandard(String appToken, String uid, String content) {
        HttpURLConnection connection = null;
        try {
            JSONObject body = new JSONObject();
            body.put("appToken", appToken);
            body.put("content", content);
            body.put("contentType", 1);
            body.put("uids", new JSONArray().put(uid));

            byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
            connection = (HttpURLConnection) new URL(STANDARD_API).openConnection();
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(15000);
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            connection.setFixedLengthStreamingMode(bytes.length);

            try (OutputStream output = connection.getOutputStream()) {
                output.write(bytes);
            }

            int httpCode = connection.getResponseCode();
            InputStream stream = httpCode >= 200 && httpCode < 300
                    ? connection.getInputStream() : connection.getErrorStream();
            String response = readBody(stream);
            boolean success = httpCode >= 200 && httpCode < 300;
            if (success && !response.isEmpty()) {
                JSONObject result = new JSONObject(response);
                success = result.optInt("code", -1) == 1000
                        || result.optBoolean("success", false);
            }
            log(success ? "通知发送成功: 模式=标准"
                    : "通知发送失败: 模式=标准, HTTP=" + httpCode);
        } catch (Throwable error) {
            log("通知发送失败: 模式=标准, " + error.getClass().getSimpleName() + ": "
                    + String.valueOf(error.getMessage()));
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static void sendSimple(String spt, String content) {
        HttpURLConnection connection = null;
        try {
            String encoded = URLEncoder.encode(content, StandardCharsets.UTF_8.name())
                    .replace("+", "%20");
            connection = (HttpURLConnection) new URL(SIMPLE_API + spt + "/" + encoded)
                    .openConnection();
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(15000);

            int httpCode = connection.getResponseCode();
            InputStream stream = httpCode >= 200 && httpCode < 300
                    ? connection.getInputStream() : connection.getErrorStream();
            String response = readBody(stream);
            boolean success = httpCode >= 200 && httpCode < 300;
            if (success && !response.isEmpty()) {
                JSONObject result = new JSONObject(response);
                success = result.optInt("code", -1) == 1000
                        || result.optBoolean("success", false);
            }
            log(success ? "通知发送成功: 模式=极简"
                    : "通知发送失败: 模式=极简, HTTP=" + httpCode);
        } catch (Throwable error) {
            log("通知发送失败: 模式=极简, " + error.getClass().getSimpleName() + ": "
                    + String.valueOf(error.getMessage()));
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static String readBody(InputStream stream) {
        if (stream == null) return "";
        StringBuilder result = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) result.append(line);
        } catch (Throwable ignored) {
            return "";
        }
        return result.toString();
    }

    private static String limitContent(String content, int maxLength) {
        if (content.length() <= maxLength) return content;
        String suffix = "<br>……内容过长，已截断";
        int end = Math.max(0, maxLength - suffix.length());
        int lastBreak = content.lastIndexOf("<br>", end);
        if (lastBreak >= end / 2) end = lastBreak;
        if (end > 0 && Character.isHighSurrogate(content.charAt(end - 1))) end--;
        return content.substring(0, end) + suffix;
    }

    private static Context currentContext() {
        try {
            Class<?> mainHook = Class.forName("com.cwj.dingtalksticker.MainHook");
            Field field = mainHook.getDeclaredField("appContext");
            field.setAccessible(true);
            Context context = (Context) field.get(null);
            if (context != null) return context;
        } catch (Throwable ignored) {
        }
        try {
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            return (Context) activityThread.getMethod("currentApplication").invoke(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String taskLabel(String task) {
        if (TASK_DAILY_WATER.equals(task)) return "每日浇水";
        if (TASK_SINGLE_WATER.equals(task)) return "单次浇水";
        if (TASK_AUTO_STICKER.equals(task)) return "自动贴贴";
        if (TASK_STATISTICS.equals(task)) return "统计与查水";
        if (TASK_CHARITY_TREE.equals(task)) return "公益树";
        if (TASK_JOIN_GROUP.equals(task)) return "置顶加群";
        if (TASK_GROUP_OPS.equals(task)) return "群管理";
        return task;
    }

    private static void log(String message) {
        Log.i(TAG, "[WXPUSHER] " + message);
        try {
            Class<?> fileLogger = Class.forName("com.cwj.dingtalksticker.FileLogger");
            fileLogger.getMethod("i", String.class, String.class)
                    .invoke(null, LOG_TAG, "[WXPUSHER] " + message);
        } catch (Throwable ignored) {
        }
    }
}
