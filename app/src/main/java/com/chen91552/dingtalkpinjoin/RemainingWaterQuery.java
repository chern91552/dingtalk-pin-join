package com.chen91552.dingtalkpinjoin;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.concurrent.atomic.AtomicBoolean;

/** Queries the Alipay forest balance through a known DingTalk charity-tree group. */
public final class RemainingWaterQuery {

    private static final String PREFS = "pinjoin_remaining_water";
    private static final String KEY_PROBE_CID = "probe_cid";
    private static final String DETAIL_URI = "/r/Adaptor/CooperateI/getDetailNew";
    private static final String ENERGY_URI =
            "/r/Adaptor/WateringQueryI/queryAvailableAndBalanceEvergy";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    public interface Callback {
        void onSuccess(long remainingGrams);
        void onFailure(String reason);
    }

    private RemainingWaterQuery() {}

    /**
     * Uses the current/most recently opened group first, then falls back to the
     * last group that successfully returned a charity-tree balance.
     */
    public static void query(Context context, Callback callback) {
        if (context == null || callback == null) return;
        Context app = context.getApplicationContext();
        String currentCid = clean(MainHook.curCid);
        String savedCid = preferences(app).getString(KEY_PROBE_CID, "");
        if (!currentCid.isEmpty()) {
            queryCid(app, currentCid, new Callback() {
                @Override
                public void onSuccess(long remainingGrams) {
                    callback.onSuccess(remainingGrams);
                }

                @Override
                public void onFailure(String reason) {
                    if (!savedCid.isEmpty() && !savedCid.equals(currentCid)) {
                        queryCid(app, savedCid, callback);
                    } else {
                        callback.onFailure(reason);
                    }
                }
            });
            return;
        }
        if (!savedCid.isEmpty()) {
            queryCid(app, savedCid, callback);
            return;
        }
        MAIN.post(() -> callback.onFailure(
                "还没有可用于查询的公益树群，请先打开一个已开通公益树的群后重试"));
    }

    private static void queryCid(Context context, String cid, Callback callback) {
        AtomicBoolean completed = new AtomicBoolean();
        try {
            JSONObject request = new JSONObject();
            request.put("conversationId", cid);
            request.put("URLFrom", "");
            MiniAppLwpClient.call(
                    cid, DETAIL_URI, new JSONArray().put(request).toString(),
                    new MiniAppLwpClient.Callback() {
                        @Override
                        public void onSuccess(JSONObject response) {
                            String error = businessError(response);
                            if (error != null) {
                                fail(completed, callback, "查询公益树失败：" + error);
                                return;
                            }
                            JSONObject result = response.optJSONObject("result");
                            JSONObject group = result == null
                                    ? null : result.optJSONObject("groupDetail");
                            JSONObject tree = group == null
                                    ? null : group.optJSONObject("cooperateDetail");
                            if (tree == null || !"NORMAL".equalsIgnoreCase(
                                    tree.optString("status"))) {
                                fail(completed, callback, "当前群未开通公益树或公益树已关闭");
                                return;
                            }
                            long cooperateId = tree.optLong("id", 0L);
                            if (cooperateId <= 0L) {
                                fail(completed, callback, "公益树信息不完整");
                                return;
                            }
                            queryEnergy(context, cid, cooperateId, completed, callback);
                        }

                        @Override
                        public void onFailure(String error) {
                            fail(completed, callback, "查询公益树失败：" + error);
                        }
                    });
        } catch (Throwable error) {
            fail(completed, callback, "查询公益树失败：" + error.getMessage());
        }
    }

    private static void queryEnergy(
            Context context, String cid, long cooperateId,
            AtomicBoolean completed, Callback callback) {
        try {
            JSONObject request = new JSONObject();
            request.put("conversationId", cid);
            request.put("cooperateId", cooperateId);
            request.put("cooperateBizType", "GROUP");
            MiniAppLwpClient.call(
                    cid, ENERGY_URI, new JSONArray().put(request).toString(),
                    new MiniAppLwpClient.Callback() {
                        @Override
                        public void onSuccess(JSONObject response) {
                            String error = businessError(response);
                            if (error != null) {
                                fail(completed, callback, "查询剩余水量失败：" + error);
                                return;
                            }
                            JSONObject result = response.optJSONObject("result");
                            long balance = result == null
                                    ? -1L : result.optLong("balanceEnergy", -1L);
                            if (balance < 0L) {
                                fail(completed, callback, "查询结果中没有剩余水量");
                                return;
                            }
                            if (!completed.compareAndSet(false, true)) return;
                            preferences(context).edit()
                                    .putString(KEY_PROBE_CID, cid).apply();
                            log("success cid=" + cid + " remaining=" + balance);
                            MAIN.post(() -> callback.onSuccess(balance));
                        }

                        @Override
                        public void onFailure(String error) {
                            fail(completed, callback, "查询剩余水量失败：" + error);
                        }
                    });
        } catch (Throwable error) {
            fail(completed, callback, "查询剩余水量失败：" + error.getMessage());
        }
    }

    private static void fail(
            AtomicBoolean completed, Callback callback, String reason) {
        if (!completed.compareAndSet(false, true)) return;
        String message = clean(reason);
        if (message.isEmpty()) message = "查询剩余水量失败";
        log("failed: " + message);
        String finalMessage = message;
        MAIN.post(() -> callback.onFailure(finalMessage));
    }

    private static String businessError(JSONObject response) {
        if (response == null) return "响应为空";
        if (!response.has("success") || response.optBoolean("success")) return null;
        String code = clean(response.optString("errorCode"));
        if (code.isEmpty()) code = clean(response.optString("code"));
        String message = clean(response.optString("errorMsg"));
        if (message.isEmpty()) message = clean(response.optString("message"));
        if (message.isEmpty()) message = "业务请求失败";
        return code.isEmpty() ? message : code + " " + message;
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }

    private static void log(String message) {
        FileLogger.write(FileLogger.CAT_SYSTEM, "[REMAINING_WATER] " + message);
    }
}
