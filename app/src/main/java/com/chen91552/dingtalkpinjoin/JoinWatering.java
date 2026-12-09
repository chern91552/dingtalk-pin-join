package com.chen91552.dingtalkpinjoin;

import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.XposedHelpers;

/**
 * Runs the watering chain after JoinLoop has entered a group.
 */
final class JoinWatering {

    private static final String DETAIL_URI = "/r/Adaptor/CooperateI/getDetailNew";
    private static final String ENERGY_URI =
            "/r/Adaptor/WateringQueryI/queryAvailableAndBalanceEvergy";
    private static final String WATER_URI = "/r/Adaptor/WateringI/watering";
    private static final String VERIFY_URI =
            "/r/Adaptor/WateringQueryI/queryWateringResult";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final long REQUEST_TIMEOUT_MS = 15000L;
    private static final long MEMBER_POLL_MS = 500L;
    private static final int MAX_MEMBER_POLLS = 12;
    private static final int MAX_QUERY_RETRIES = 2;

    interface Callback {
        void onJoinedConfirmed();
        void onAdjusted(int requestedGrams, int actualGrams);
        void onSkipped(String reason);
        void onSuccess(int grams, long remainingEnergy);
        void onFailure(String reason);
    }

    private JoinWatering() {}

    static void start(String cid, String groupName, int grams,
                      long taskId, Callback callback) {
        new Operation(cid, groupName, grams, taskId, callback).pollMembership(0);
    }

    private static final class Operation {
        private final String cid;
        private final String groupName;
        private final int grams;
        private final long taskId;
        private final Callback callback;
        private final AtomicBoolean completed = new AtomicBoolean();
        private boolean membershipReported;

        Operation(String cid, String groupName, int grams,
                  long taskId, Callback callback) {
            this.cid = cid;
            this.groupName = groupName;
            this.grams = grams;
            this.taskId = taskId;
            this.callback = callback;
        }

        void pollMembership(int attempt) {
            if (!active()) return;
            if (conversationFromMemory(cid) != null) {
                reportMembershipAndQuery();
                return;
            }
            if (attempt + 1 >= MAX_MEMBER_POLLS) {
                fail("加群结果未确认");
                return;
            }
            MAIN.postDelayed(
                    () -> pollMembership(attempt + 1), MEMBER_POLL_MS);
        }

        private void reportMembershipAndQuery() {
            if (membershipReported || !active()) return;
            membershipReported = true;
            MAIN.post(() -> {
                if (!active()) return;
                callback.onJoinedConfirmed();
                if (active()) queryTree(0);
            });
        }

        private void queryTree(int retryCount) {
            try {
                JSONObject request = new JSONObject();
                request.put("conversationId", cid);
                request.put("URLFrom", "");
                call(DETAIL_URI, new JSONArray().put(request).toString(),
                        "查询公益树", response -> {
                            String error = businessError(response);
                            if (error != null) {
                                retryQuery("查询公益树", error, retryCount,
                                        () -> queryTree(retryCount + 1));
                                return;
                            }
                            JSONObject result = response.optJSONObject("result");
                            JSONObject group = result == null
                                    ? null : result.optJSONObject("groupDetail");
                            JSONObject tree = group == null
                                    ? null : group.optJSONObject("cooperateDetail");
                            if (tree == null
                                    || !"NORMAL".equalsIgnoreCase(
                                    tree.optString("status"))) {
                                retryQuery(
                                        "查询公益树",
                                        "群未开通公益树或公益树已关闭",
                                        retryCount,
                                        () -> queryTree(retryCount + 1));
                                return;
                            }
                            long cooperateId = tree.optLong("id", 0L);
                            if (cooperateId <= 0L) {
                                retryQuery("查询公益树", "公益树信息不完整",
                                        retryCount,
                                        () -> queryTree(retryCount + 1));
                                return;
                            }
                            int detailMinimum = parseMinimum(tree.opt("feature"));
                            log("tree cid=" + cid + " cooperateId=" + cooperateId
                                    + " minimum=" + detailMinimum);
                            queryEnergy(cooperateId, detailMinimum, 0);
                        }, error -> retryQuery(
                                "查询公益树", error, retryCount,
                                () -> queryTree(retryCount + 1)));
            } catch (Throwable t) {
                log("query tree build failed: " + t);
                retryQuery("查询公益树", String.valueOf(t), retryCount,
                        () -> queryTree(retryCount + 1));
            }
        }

        private void queryEnergy(
                long cooperateId, int detailMinimum, int retryCount) {
            try {
                JSONObject request = new JSONObject();
                request.put("conversationId", cid);
                request.put("cooperateId", cooperateId);
                request.put("cooperateBizType", "GROUP");
                call(ENERGY_URI, new JSONArray().put(request).toString(),
                        "查询蚂蚁森林水量", response -> {
                            String error = businessError(response);
                            if (error != null) {
                                retryQuery(
                                        "查询蚂蚁森林水量", error, retryCount,
                                        () -> queryEnergy(
                                                cooperateId, detailMinimum,
                                                retryCount + 1));
                                return;
                            }
                            JSONObject result = response.optJSONObject("result");
                            if (result == null) {
                                retryQuery(
                                        "查询蚂蚁森林水量", "响应为空", retryCount,
                                        () -> queryEnergy(
                                                cooperateId, detailMinimum,
                                                retryCount + 1));
                                return;
                            }
                            long balance = result.optLong("balanceEnergy", -1L);
                            int minimum = result.has("leastWateringEnergy")
                                    ? result.optInt("leastWateringEnergy", 0)
                                    : Math.max(0, detailMinimum);
                            int available = result.optInt("availableEnergy", -1);
                            log("energy cid=" + cid + " available=" + available
                                    + " balance=" + balance + " minimum=" + minimum);
                            if (balance < 0L || available < 0) {
                                retryQuery(
                                        "查询蚂蚁森林水量", "浇水信息不完整", retryCount,
                                        () -> queryEnergy(
                                                cooperateId, detailMinimum,
                                                retryCount + 1));
                                return;
                            }
                            if (grams < minimum) {
                                fail("设置的 " + grams
                                        + "g 低于最低可浇水克数 " + minimum + "g");
                                return;
                            }
                            if (available == 0) {
                                skip("今日已浇满500g");
                                return;
                            }
                            int actualGrams = Math.min(grams, available);
                            if (actualGrams < minimum) {
                                skip("今日剩余可浇 " + actualGrams
                                        + "g，低于最低可浇水克数 " + minimum + "g");
                                return;
                            }
                            if (balance < actualGrams) {
                                fail("蚂蚁森林水量不足，当前 "
                                        + balance + "g，需要 " + actualGrams + "g");
                                return;
                            }
                            if (actualGrams != grams) {
                                MAIN.post(() -> {
                                    if (!active()) return;
                                    callback.onAdjusted(grams, actualGrams);
                                    if (active()) {
                                        water(cooperateId, balance, actualGrams);
                                    }
                                });
                                return;
                            }
                            water(cooperateId, balance, actualGrams);
                        }, error -> retryQuery(
                                "查询蚂蚁森林水量", error, retryCount,
                                () -> queryEnergy(
                                        cooperateId, detailMinimum,
                                        retryCount + 1)));
            } catch (Throwable t) {
                log("query energy build failed: " + t);
                retryQuery(
                        "查询蚂蚁森林水量", String.valueOf(t), retryCount,
                        () -> queryEnergy(
                                cooperateId, detailMinimum, retryCount + 1));
            }
        }

        private int parseMinimum(Object featureValue) {
            if (featureValue instanceof JSONObject) {
                return ((JSONObject) featureValue)
                        .optInt("leastWateringEnergy", -1);
            }
            if (featureValue instanceof String) {
                String text = ((String) featureValue).trim();
                if (!text.isEmpty()) {
                    try {
                        return new JSONObject(text)
                                .optInt("leastWateringEnergy", -1);
                    } catch (Throwable t) {
                        log("parse tree feature failed cid=" + cid + ": " + t);
                    }
                }
            }
            return -1;
        }

        private void water(long cooperateId, long balance, int actualGrams) {
            try {
                JSONObject request = new JSONObject();
                request.put("conversationId", cid);
                request.put("cooperateId", cooperateId);
                request.put("currentWateringEnergy", actualGrams);
                request.put("cooperateBizType", "GROUP");
                call(WATER_URI, new JSONArray().put(request).toString(),
                        "执行浇水", response -> {
                            if (response.optBoolean("success")) {
                                long wateringId = response.optLong("result", 0L);
                                if (wateringId <= 0L) {
                                    fail("浇水成功但结果 ID 无效");
                                    return;
                                }
                                verifyWatering(
                                        wateringId, cooperateId,
                                        actualGrams, balance);
                                return;
                            }
                            String error = errorDetail(response);
                            fail(error);
                        }, error -> fail("执行浇水失败：" + error));
            } catch (Throwable t) {
                fail("执行浇水失败");
                log("watering build failed: " + t);
            }
        }

        private void retryQuery(
                String stage, String reason,
                int retryCount, Runnable retryAction) {
            if (!active()) return;
            if (retryCount < MAX_QUERY_RETRIES) {
                int next = retryCount + 1;
                long delay = next * 1000L;
                log(stage + " failed, retry " + next + "/"
                        + MAX_QUERY_RETRIES + " after " + delay
                        + "ms: " + reason);
                MAIN.postDelayed(() -> {
                    if (active()) retryAction.run();
                }, delay);
                return;
            }
            fail(stage + "重试两次后仍失败：" + reason);
        }

        private void verifyWatering(
                long wateringId, long cooperateId,
                int actualGrams, long balance) {
            try {
                JSONObject request = new JSONObject();
                request.put("id", wateringId);
                request.put("conversationId", cid);
                request.put("cooperateId", cooperateId);
                request.put("cooperateBizType", "GROUP");
                call(VERIFY_URI, new JSONArray().put(request).toString(),
                        "验证浇水结果", response -> {
                            if (response.optBoolean("success")) {
                                succeed(actualGrams,
                                        Math.max(0L, balance - actualGrams));
                                return;
                            }
                            String error = errorDetail(response);
                            if (error.toUpperCase(Locale.ROOT)
                                    .contains("AUTH_CANCEL_ALIPAY")) {
                                fail("公益树绑定失效，请手动重新绑定");
                            } else {
                                fail("浇水结果验证失败：" + error);
                            }
                        }, error -> fail("验证浇水结果失败：" + error));
            } catch (Throwable t) {
                fail("验证浇水结果失败");
                log("verify watering build failed: " + t);
            }
        }

        private void call(String uri, String body, String stage,
                          JsonCallback success, ErrorCallback failure) {
            if (!active()) return;
            AtomicBoolean settled = new AtomicBoolean();
            MAIN.postDelayed(() -> {
                if (settled.compareAndSet(false, true) && active()) {
                    failure.onFailure(stage + "超时");
                }
            }, REQUEST_TIMEOUT_MS);
            MiniAppLwpClient.call(cid, uri, body, new MiniAppLwpClient.Callback() {
                @Override
                public void onSuccess(JSONObject response) {
                    if (!settled.compareAndSet(false, true) || !active()) return;
                    success.onResult(response);
                }

                @Override
                public void onFailure(String error) {
                    if (!settled.compareAndSet(false, true) || !active()) return;
                    log(stage + " failed: " + error);
                    failure.onFailure(stage + "失败：" + error);
                }
            });
        }

        private boolean active() {
            return !completed.get() && SilentJoin.isActive(taskId);
        }

        private void skip(String reason) {
            if (!completed.compareAndSet(false, true)
                    || !SilentJoin.isActive(taskId)) {
                return;
            }
            log("skipped cid=" + cid + " name=" + groupName + ": " + reason);
            MAIN.post(() -> callback.onSkipped(reason));
        }

        private void succeed(int actualGrams, long remainingEnergy) {
            if (!completed.compareAndSet(false, true)
                    || !SilentJoin.isActive(taskId)) {
                return;
            }
            log("success cid=" + cid + " grams=" + actualGrams
                    + " remaining=" + remainingEnergy);
            MAIN.post(() -> callback.onSuccess(actualGrams, remainingEnergy));
        }

        private void fail(String reason) {
            if (!completed.compareAndSet(false, true)
                    || !SilentJoin.isActive(taskId)) {
                return;
            }
            String message = reason == null || reason.trim().isEmpty()
                    ? "浇水失败" : reason;
            log("failed cid=" + cid + " name=" + groupName + ": " + message);
            MAIN.post(() -> callback.onFailure(message));
        }
    }

    private static String businessError(JSONObject response) {
        if (response == null) return "响应为空";
        if (!response.has("success") || response.optBoolean("success")) return null;
        return errorDetail(response);
    }

    private static String errorDetail(JSONObject response) {
        if (response == null) return "响应为空";
        String code = firstNonEmpty(
                response.optString("errorCode"), response.optString("code"));
        String message = firstNonEmpty(
                response.optString("errorMsg"),
                firstNonEmpty(response.optString("message"), "业务请求失败"));
        return code.isEmpty() ? message : code + " " + message;
    }

    private static Object conversationFromMemory(String cid) {
        try {
            ClassLoader cl = MainHook.getClassLoader();
            Class<?> serviceClass = XposedHelpers.findClass(
                    "com.alibaba.wukong.im.ConversationService", cl);
            Class<?> engineClass = XposedHelpers.findClass(
                    "com.alibaba.wukong.im.IMEngine", cl);
            Object service = XposedHelpers.callStaticMethod(
                    engineClass, "getIMService", serviceClass);
            return XposedHelpers.callMethod(
                    service, "getConversationFromMemory", cid);
        } catch (Throwable t) {
            log("get conversation failed cid=" + cid + ": " + t);
            return null;
        }
    }

    private static String firstNonEmpty(String value, String fallback) {
        return value == null || value.trim().isEmpty() ? fallback : value;
    }

    private static void log(String message) {
        FileLogger.write(
                FileLogger.CAT_SYSTEM, "[JOIN_WATERING] " + message);
    }

    private interface JsonCallback {
        void onResult(JSONObject response);
    }

    private interface ErrorCallback {
        void onFailure(String error);
    }
}
