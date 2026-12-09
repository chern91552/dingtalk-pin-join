package com.chen91552.dingtalkpinjoin;

import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Mini-app LWP client matching DingTalk's full Request.requestLwp contract.
 */
final class MiniAppLwpClient {

    private static final String REQUEST_CLASS =
            "com.alibaba.lightapp.runtime.plugin.internal.Request";
    private static final String CACHE_STRATEGY_CLASS =
            "com.alibaba.lightapp.runtime.cache.request.RequestCacheStrategy";
    private static final String APP_ID = "2019092567798650";
    private static final String REFERER =
            "https://corplant-tree-h5.dingtalk.com/40plan/corplant-tree-h5/index.html";
    private static final String PAGE_URL =
            REFERER + "?showmenu=false&cid=%s&width=360&height=704"
                    + "&sf=toolbar&from=&lwfrom=&cooperateBizType=";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ConcurrentHashMap<String, Callback> PENDING =
            new ConcurrentHashMap<>();

    private static volatile Object requestInstance;
    private static volatile Method requestMethod;
    private static volatile boolean initialized;

    interface Callback {
        void onSuccess(JSONObject response);
        void onFailure(String error);
    }

    private MiniAppLwpClient() {}

    static synchronized void init(ClassLoader classLoader) {
        if (initialized) return;
        try {
            Class<?> requestClass = XposedHelpers.findClass(
                    REQUEST_CLASS, classLoader);
            Class<?> cacheStrategyClass = Class.forName(
                    CACHE_STRATEGY_CLASS, false, classLoader);
            requestInstance = XposedHelpers.newInstance(requestClass);
            requestMethod = requestClass.getDeclaredMethod(
                    "requestLwp",
                    String.class,
                    String.class,
                    String.class,
                    long.class,
                    boolean.class,
                    String.class,
                    String.class,
                    Map.class,
                    cacheStrategyClass);
            requestMethod.setAccessible(true);

            Method successMethod = findSuccessMethod(requestClass);
            if (successMethod == null) {
                throw new NoSuchMethodException(
                        "Plugin.success(JSONObject, String)");
            }
            successMethod.setAccessible(true);
            XposedBridge.hookMethod(
                    successMethod, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.args == null || param.args.length < 2) return;
                            String requestId = String.valueOf(param.args[1]);
                            Callback callback = PENDING.remove(requestId);
                            if (callback == null) return;
                            log("response id=" + requestId);
                            try {
                                JSONObject envelope = param.args[0] instanceof JSONObject
                                        ? (JSONObject) param.args[0]
                                        : new JSONObject(String.valueOf(param.args[0]));
                                String responseText = envelope.optString("responseText");
                                callback.onSuccess(responseText.isEmpty()
                                        ? envelope : new JSONObject(responseText));
                            } catch (Throwable t) {
                                callback.onFailure("解析 LWP 响应失败：" + t);
                            }
                        }
                    });
            initialized = true;
            log("initialized");
        } catch (Throwable t) {
            requestInstance = null;
            requestMethod = null;
            log("init failed: " + t);
        }
    }

    static void call(String cid, String uri, String body, Callback callback) {
        if (!initialized) init(MainHook.getClassLoader());
        Object instance = requestInstance;
        Method method = requestMethod;
        if (instance == null || method == null) {
            callback.onFailure("完整 LWP 通道未就绪");
            return;
        }

        String requestId = System.currentTimeMillis() + "."
                + UUID.randomUUID().toString().replace("-", "");
        HashMap<String, String> headers = new HashMap<>();
        headers.put("referer", REFERER);
        PENDING.put(requestId, callback);
        MAIN.postDelayed(() -> {
            Callback pending = PENDING.remove(requestId);
            if (pending != null) {
                log("timeout uri=" + uri + " id=" + requestId);
                pending.onFailure("LWP 请求超时");
            }
        }, 6000L);
        try {
            log("request uri=" + uri + " id=" + requestId);
            method.invoke(
                    instance,
                    String.format(PAGE_URL, cid),
                    uri,
                    requestId,
                    System.currentTimeMillis(),
                    true,
                    APP_ID,
                    body,
                    headers,
                    null);
        } catch (Throwable t) {
            PENDING.remove(requestId);
            callback.onFailure("LWP 请求失败：" + t);
        }
    }

    private static Method findSuccessMethod(Class<?> requestClass) {
        Class<?> type = requestClass;
        while (type != null && type != Object.class) {
            try {
                return type.getDeclaredMethod(
                        "success", JSONObject.class, String.class);
            } catch (NoSuchMethodException ignored) {
                type = type.getSuperclass();
            }
        }
        return null;
    }

    private static void log(String message) {
        FileLogger.write(
                FileLogger.CAT_SYSTEM, "[MINI_LWP] " + message);
    }
}
