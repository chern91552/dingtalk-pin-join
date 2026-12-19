package com.chen91552.dingtalkpinjoin;

import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import de.robv.android.xposed.XposedHelpers;
import com.cwj.dingtalksticker.WxPusher;

public final class ForestAudit {

    public static final int STATUS_IDLE = 0;
    public static final int STATUS_RUNNING = 1;
    public static final int STATUS_COMPLETED = 2;
    public static final int STATUS_STOPPED = 3;
    public static final int STATUS_ERROR = 4;
    static final int CERT_STATUS_GROUP_SHORTAGE = 1;
    static final int CERT_STATUS_CLAIM_SHORTAGE = 2;
    static final int CERT_STATUS_COMPLETE = 3;
    static final int CERT_STATUS_UNKNOWN = 4;
    private static final String DETAIL_URI = "/r/Adaptor/CooperateI/getDetailNew";
    private static final String CERT_LIST_URI =
            "/r/Adaptor/CoPlantCertificateQueryI/queryCertificateList";
    private static final String CERT_DETAIL_URI =
            "/r/Adaptor/CoPlantCertificateQueryI/queryCertificate";
    private static final String WATER_DAILY_RANK_URI =
            "/r/Adaptor/WateringQueryI/wateringDailyRank";
    private static final String WATER_TOTAL_RANK_URI =
            "/r/Adaptor/WateringQueryI/organizaCooperatePlantRankNew";
    private static final long TIMEOUT_MS = 15000L;
    private static final long CERTIFICATE_RETRY_DELAY_MS = 500L;
    private static final long RATE_LIMIT_RETRY_DELAY_MS = 60000L;
    private static final int RATE_LIMIT_RETRY_SECONDS = 60;
    private static final int MAX_CERTIFICATE_RETRIES = 6;
    private static final int MAX_RATE_LIMIT_RETRIES = 3;
    private static final int CACHE_BATCH_SIZE = 500;
    private static final long TERMINAL_STATUS_VISIBLE_MS = 5000L;
    private static final String DEFAULT_EVERGREEN_CUTOFF_DATE = "2026-01-01";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final AtomicLong TASK_SEQUENCE = new AtomicLong();
    private static final Set<String> SEEN_CIDS = new HashSet<>();
    private static final Set<String> SEEN_CODES = new HashSet<>();
    private static final Map<String, Integer> CLAIMED_TREE_COUNTS =
            new LinkedHashMap<>();
    private static final Map<String, String> GROUP_CERTIFICATE_SHORTAGES =
            new LinkedHashMap<>();
    private static final Map<String, String> CLAIM_SHORTAGES =
            new LinkedHashMap<>();
    private static final Map<String, String> CLAIM_UNKNOWNS =
            new LinkedHashMap<>();
    private static final Set<StatusListener> STATUS_LISTENERS =
            new CopyOnWriteArraySet<>();

    private static volatile boolean running;
    private static volatile boolean evergreenMode;
    private static volatile boolean waterRankMode;
    private static volatile boolean queryTotalWaterRank;
    private static volatile long activeTaskId;
    private static volatile int target;
    private static volatile int certificateLimit = 1;
    private static volatile int processed;
    private static volatile int enabledTrees;
    private static volatile int disabledTrees;
    private static volatile int auditFailures;
    private static volatile int certificates;
    private static volatile int noCertificateGroups;
    private static volatile int inspectedCertificates;
    private static volatile int claimed;
    private static volatile int certificateDetailFailures;
    private static volatile int qualifiedGroups;
    private static volatile int certificateProgress;
    private static volatile int certificateTotal;
    private static volatile int historicalCertificateTotal;
    private static volatile int certificateCacheHits;
    private static volatile int certificateNetworkQueries;
    private static volatile String evergreenCutoffDate =
            DEFAULT_EVERGREEN_CUTOFF_DATE;
    private static volatile long evergreenCutoffMillis;
    private static volatile long dailyWaterTotal;
    private static volatile long totalWaterTotal;
    private static volatile int dailyWaterFailures;
    private static volatile int totalWaterFailures;
    private static volatile int status = STATUS_IDLE;
    private static volatile String statusDetail = "";
    private static volatile String currentGroupName = "";
    private static volatile long statusExpiresAt;

    private ForestAudit() {}

    public static void start(String cid, int count) {
        start(cid, count, 1);
    }

    public static void start(
            String cid, int count, int requestedCertificateLimit) {
        startInternal(
                cid, count, requestedCertificateLimit,
                false, false, false, null);
    }

    public static void startEvergreen(String cid) {
        startEvergreen(cid, DEFAULT_EVERGREEN_CUTOFF_DATE);
    }

    public static void startEvergreen(String cid, String cutoffDate) {
        startInternal(cid, 1, 1, true, false, false, cutoffDate);
    }

    public static void startWaterAudit(
            String cid, int count, boolean queryTotalRank) {
        startInternal(cid, count, 1, false, true, queryTotalRank, null);
    }

    private static synchronized void startInternal(
            String cid, int count, int requestedCertificateLimit,
            boolean requestedEvergreenMode, boolean requestedWaterRankMode,
            boolean requestedTotalWaterRank, String requestedCutoffDate) {
        if (running) {
            Toaster.show("已有" + taskName() + "任务正在进行，请先停止");
            return;
        }
        if (JoinLoop.running) {
            Toaster.show("请先停止置顶加群任务");
            return;
        }
        if (SilentJoin.running) {
            Toaster.show("请先停止静默加群任务");
            return;
        }
        activeTaskId = TASK_SEQUENCE.incrementAndGet();
        running = true;
        evergreenMode = requestedEvergreenMode;
        waterRankMode = requestedWaterRankMode;
        queryTotalWaterRank = requestedWaterRankMode && requestedTotalWaterRank;
        evergreenCutoffDate = normalizeCutoffDate(requestedCutoffDate);
        evergreenCutoffMillis = parseCutoffMillis(evergreenCutoffDate);
        status = STATUS_RUNNING;
        statusDetail = "";
        statusExpiresAt = 0L;
        target = evergreenMode ? 1 : Math.max(1, count);
        certificateLimit = Math.max(1, Math.min(10, requestedCertificateLimit));
        processed = 0;
        enabledTrees = 0;
        disabledTrees = 0;
        auditFailures = 0;
        certificates = 0;
        noCertificateGroups = 0;
        inspectedCertificates = 0;
        claimed = 0;
        certificateDetailFailures = 0;
        qualifiedGroups = 0;
        certificateProgress = 0;
        certificateTotal = 0;
        historicalCertificateTotal = 0;
        certificateCacheHits = 0;
        certificateNetworkQueries = 0;
        dailyWaterTotal = 0L;
        totalWaterTotal = 0L;
        dailyWaterFailures = 0;
        totalWaterFailures = 0;
        currentGroupName = conversationTitle(cid);
        SEEN_CIDS.clear();
        SEEN_CODES.clear();
        CLAIMED_TREE_COUNTS.clear();
        GROUP_CERTIFICATE_SHORTAGES.clear();
        CLAIM_SHORTAGES.clear();
        CLAIM_UNKNOWNS.clear();
        notifyStatusChanged();
        if (evergreenMode) {
            summary("🚩 [本群查证] 开始，查证截止日期："
                    + evergreenCutoffDate + "（包含当天）");
            Toaster.show("本群查证开始");
        } else if (waterRankMode) {
            summary("🚩 [置顶查水] 开始，共 " + target + " 个群"
                    + "，查询日榜：" + (queryTotalWaterRank
                    ? "是，总榜：是" : "是，总榜：否"));
            Toaster.show("置顶查水开始，共 " + target + " 个群");
        } else {
            summary("🚩 [置顶查证] 开始，共 " + target + " 个群"
                    + "，每群查询前 " + certificateLimit + " 个证书");
            Toaster.show("置顶查证开始，共 " + target + " 个群");
        }
        inspectGroup(cid, currentGroupName, activeTaskId);
    }

    public static synchronized void stop() {
        if (!running) return;
        running = false;
        activeTaskId = TASK_SEQUENCE.incrementAndGet();
        status = STATUS_STOPPED;
        statusDetail = "已停止 " + processed + "/" + target;
        statusExpiresAt = android.os.SystemClock.elapsedRealtime()
                + TERMINAL_STATUS_VISIBLE_MS;
        summary("⏹ [" + taskName() + "] 已停止，进度 "
                + processed + "/" + target);
        summary(statistics());
        notifyWxPusher(taskName() + "已停止\n" + statistics());
        notifyStatusChanged();
        Toaster.show(taskName() + "已停止");
    }

    public static boolean isRunning() {
        return running;
    }

    public static String taskName() {
        if (evergreenMode) return "本群查证";
        return waterRankMode ? "置顶查水" : "置顶查证";
    }

    static boolean isActive(long taskId) {
        return running && activeTaskId == taskId;
    }

    private static void inspectGroup(String cid, String groupNameHint, long taskId) {
        if (!isActive(taskId)) return;
        synchronized (ForestAudit.class) {
            if (!SEEN_CIDS.add(cid)) {
                finish(taskId, "检测到重复群");
                return;
            }
        }
        String fallbackName = nonEmpty(groupNameHint, conversationTitle(cid));
        currentGroupName = fallbackName;
        notifyStatusChanged();
        try {
            JSONObject request = new JSONObject();
            request.put("conversationId", cid);
            request.put("URLFrom", "");
            call(DETAIL_URI, new JSONArray().put(request).toString(), taskId,
                    response -> handleTreeDetail(cid, fallbackName, response, taskId),
                    error -> handleQueryFailure(
                            cid, fallbackName, "查询公益树失败", error, taskId));
        } catch (Throwable t) {
            handleQueryFailure(
                    cid, fallbackName, "查询公益树失败", String.valueOf(t), taskId);
        }
    }

    private static void handleTreeDetail(String cid, String fallbackName,
                                         JSONObject response, long taskId) {
        if (!isActive(taskId)) return;
        JSONObject result = response.optJSONObject("result");
        if (result == null) {
            log("getDetailNew raw cid=" + cid + ": " + response);
            recordFailureAndContinue(
                    cid, fallbackName, "查询公益树失败", "响应缺少 result", taskId);
            return;
        }

        JSONObject detail = result.optJSONObject("groupDetail");
        final String cooperateBizType;
        final Object entityId;
        if (detail != null) {
            cooperateBizType = "GROUP";
            entityId = parseCid(cid);
        } else {
            detail = result.optJSONObject("orgDetail");
            if (detail == null) {
                log("getDetailNew raw cid=" + cid + ": " + response);
                recordFailureAndContinue(
                        cid, fallbackName, "查询公益树失败",
                        "响应缺少 groupDetail 和 orgDetail", taskId);
                return;
            }
            long orgId = detail.optLong("orgId", 0L);
            if (orgId <= 0L) {
                log("getDetailNew raw cid=" + cid + ": " + response);
                recordFailureAndContinue(
                        cid, fallbackName, "查询公益树失败",
                        "orgDetail 缺少 orgId", taskId);
                return;
            }
            cooperateBizType = "ORG";
            entityId = orgId;
        }

        JSONObject tree = detail.optJSONObject("cooperateDetail");
        if (tree == null || !"NORMAL".equalsIgnoreCase(tree.optString("status"))) {
            disabledTrees++;
            recordAndContinue(
                    cid, fallbackName, "未开通公益树", taskId);
            return;
        }

        enabledTrees++;
        String groupName = fallbackName;
        long cooperateId = tree.optLong("id", 0L);
        if (cooperateId <= 0L) {
            recordFailureAndContinue(
                    cid, groupName, "查询公益树失败",
                    "公益树信息缺少 cooperateId", taskId);
            return;
        }
        if (waterRankMode) {
            queryDailyWaterRank(
                    cid, groupName, cooperateId, cooperateBizType, taskId);
            return;
        }
        try {
            JSONObject request = new JSONObject();
            request.put("entityId", entityId);
            request.put("cooperateBizType", cooperateBizType);
            call(CERT_LIST_URI, new JSONArray().put(request).toString(), taskId,
                    responseValue -> handleCertificateList(
                            cid, groupName, entityId, cooperateBizType,
                            responseValue, taskId),
                    error -> handleQueryFailure(
                            cid, groupName, "证书查询失败", error, taskId));
        } catch (Throwable t) {
            handleQueryFailure(
                    cid, groupName, "证书查询失败", String.valueOf(t), taskId);
        }
    }

    private static void handleCertificateList(
            String cid, String groupName, Object entityId,
            String cooperateBizType, JSONObject response, long taskId) {
        if (!isActive(taskId)) return;
        JSONArray list = response.optJSONArray("result");
        if (list == null) {
            recordFailureAndContinue(
                    cid, groupName, "证书查询失败", "响应缺少 result", taskId);
            return;
        }
        if (list.length() == 0) {
            noCertificateGroups++;
            if (!evergreenMode) {
                recordGroupCertificateShortage(
                        cid, groupName, 0, "无");
            }
            recordAndContinue(
                    cid, groupName,
                    evergreenMode ? "已开通｜无历史证书" : "已开通｜无证书",
                    taskId);
            return;
        }

        certificates++;
        if (evergreenMode) {
            historicalCertificateTotal = list.length();
            JSONArray selected = filterCertificatesFromDate(
                    list, evergreenCutoffMillis);
            int queryCount = selected.length();
            certificateProgress = 0;
            certificateTotal = queryCount;
            statusDetail = "";
            CertificateCache.Session cache =
                    CertificateCache.open(cid, selected);
            log("certificate cache cid=" + cid
                    + " dates=" + cache.cachedDateCount()
                    + " certificates=" + cache.cachedCertificateCount());
            notifyStatusChanged();
            summary("[本群查证] " + nonEmpty(groupName, cid)
                    + "｜已开通｜截止 " + evergreenCutoffDate
                    + "｜范围内 " + queryCount + "张"
                    + "｜历史共 " + historicalCertificateTotal + "张");
            if (queryCount == 0) {
                recordAndContinue(
                        cid, groupName,
                        "完成｜截止日期范围内无证书", taskId);
                return;
            }
            queryCertificateAt(
                    cid, groupName, entityId, cooperateBizType,
                    selected, queryCount,
                    0, new CertificateBatch(cache), taskId);
            return;
        }
        int queryCount = certificateQueryCount(
                list.length(), certificateLimit);
        queryCertificateAt(
                cid, groupName, entityId, cooperateBizType, list, queryCount,
                0, new CertificateBatch(), taskId);
    }

    private static void queryDailyWaterRank(
            String cid, String groupName, long cooperateId,
            String cooperateBizType, long taskId) {
        try {
            JSONObject request = new JSONObject();
            request.put("conversationId", cid);
            request.put("cooperateId", cooperateId);
            request.put("page", 1);
            request.put("pageSize", 20);
            request.put("type", 1);
            request.put("cooperateBizType", cooperateBizType);
            callWaterRank(
                    cid, WATER_DAILY_RANK_URI,
                    new JSONArray().put(request).toString(), taskId,
                    response -> {
                        String error = businessError(response);
                        if (error != null) {
                            dailyWaterFailures++;
                            log("daily water rank failed cid=" + cid + ": " + error);
                            continueWithTotalWaterRank(
                                    cid, groupName, cooperateId,
                                    cooperateBizType, null, error, taskId);
                            return;
                        }
                        long energy = personalWateringEnergy(response);
                        dailyWaterTotal += energy;
                        continueWithTotalWaterRank(
                                cid, groupName, cooperateId,
                                cooperateBizType, energy, null, taskId);
                    },
                    error -> {
                        dailyWaterFailures++;
                        log("daily water rank failed cid=" + cid + ": " + error);
                        continueWithTotalWaterRank(
                                cid, groupName, cooperateId,
                                cooperateBizType, null, error, taskId);
                    });
        } catch (Throwable t) {
            dailyWaterFailures++;
            log("daily water rank build failed cid=" + cid + ": " + t);
            continueWithTotalWaterRank(
                    cid, groupName, cooperateId,
                    cooperateBizType, null, String.valueOf(t), taskId);
        }
    }

    private static void continueWithTotalWaterRank(
            String cid, String groupName, long cooperateId,
            String cooperateBizType, Long dailyEnergy,
            String dailyError, long taskId) {
        if (!isActive(taskId)) return;
        if (!queryTotalWaterRank) {
            completeWaterRankGroup(
                    cid, groupName, dailyEnergy, dailyError,
                    null, null, taskId);
            return;
        }
        try {
            JSONObject request = new JSONObject();
            request.put("conversationId", cid);
            request.put("cooperateId", cooperateId);
            request.put("page", 1);
            request.put("pageSize", 20);
            request.put("cooperateBizType", cooperateBizType);
            callWaterRank(
                    cid, WATER_TOTAL_RANK_URI,
                    new JSONArray().put(request).toString(), taskId,
                    response -> {
                        String error = businessError(response);
                        if (error != null) {
                            totalWaterFailures++;
                            log("total water rank failed cid=" + cid + ": " + error);
                            completeWaterRankGroup(
                                    cid, groupName, dailyEnergy, dailyError,
                                    null, error, taskId);
                            return;
                        }
                        long energy = personalWateringEnergy(response);
                        totalWaterTotal += energy;
                        completeWaterRankGroup(
                                cid, groupName, dailyEnergy, dailyError,
                                energy, null, taskId);
                    },
                    error -> {
                        totalWaterFailures++;
                        log("total water rank failed cid=" + cid + ": " + error);
                        completeWaterRankGroup(
                                cid, groupName, dailyEnergy, dailyError,
                                null, error, taskId);
                    });
        } catch (Throwable t) {
            totalWaterFailures++;
            log("total water rank build failed cid=" + cid + ": " + t);
            completeWaterRankGroup(
                    cid, groupName, dailyEnergy, dailyError,
                    null, String.valueOf(t), taskId);
        }
    }

    private static void completeWaterRankGroup(
            String cid, String groupName,
            Long dailyEnergy, String dailyError,
            Long totalEnergy, String totalError,
            long taskId) {
        if (!isActive(taskId)) return;
        StringBuilder result = new StringBuilder("日榜：");
        result.append(dailyEnergy == null
                ? "查询失败" : dailyEnergy + "g");
        if (queryTotalWaterRank) {
            result.append("｜总榜：")
                    .append(totalEnergy == null
                            ? "查询失败" : totalEnergy + "g");
        }
        recordAndContinue(cid, groupName, result.toString(), taskId);
    }

    private static long personalWateringEnergy(JSONObject response) {
        JSONObject result = response == null
                ? null : response.optJSONObject("result");
        JSONArray details = result == null
                ? null : result.optJSONArray("personalWateringDetails");
        if (details == null || details.length() == 0) return 0L;
        JSONObject personal = details.optJSONObject(0);
        return personal == null
                ? 0L : Math.max(0L, personal.optLong("personalTotalEnergy", 0L));
    }

    private static void callWaterRank(
            String cid, String uri, String body, long taskId,
            JsonSuccess success, StringFailure failure) {
        if (!isActive(taskId)) return;
        MiniAppLwpClient.call(
                cid, uri, body, new MiniAppLwpClient.Callback() {
                    @Override
                    public void onSuccess(JSONObject response) {
                        if (isActive(taskId)) success.onSuccess(response);
                    }

                    @Override
                    public void onFailure(String error) {
                        if (isActive(taskId)) failure.onFailure(error);
                    }
                });
    }

    static int certificateQueryCount(int available, int requested) {
        return Math.min(Math.max(0, available),
                Math.max(1, Math.min(10, requested)));
    }

    private static JSONArray filterCertificatesFromDate(
            JSONArray certificates, long cutoffMillis) {
        JSONArray selected = new JSONArray();
        for (int i = 0; i < certificates.length(); i++) {
            JSONObject certificate = certificates.optJSONObject(i);
            if (certificate == null) continue;
            long createdAt = certificate.optLong("gmtCreate", 0L);
            if (createdAt <= 0L || createdAt >= cutoffMillis) {
                selected.put(certificate);
            }
        }
        return selected;
    }

    private static void queryCertificateAt(
            String cid, String groupName, Object entityId,
            String cooperateBizType, JSONArray list, int queryCount, int index,
            CertificateBatch batch, long taskId) {
        queryCertificateAt(
                cid, groupName, entityId, cooperateBizType, list, queryCount,
                index, 0, 0, batch, taskId);
    }

    private static void queryCertificateAt(
            String cid, String groupName, Object entityId,
            String cooperateBizType, JSONArray list, int queryCount, int index,
            int retryCount, int rateLimitRetryCount,
            CertificateBatch batch, long taskId) {
        if (!isActive(taskId)) return;
        if (evergreenMode) {
            certificateProgress = Math.min(index, queryCount);
            if (retryCount == 0) statusDetail = "";
            notifyStatusChanged();
        }
        if (index >= queryCount) {
            completeCertificateGroup(
                    cid, groupName, list.length(), batch, taskId);
            return;
        }

        if (evergreenMode && batch.cache != null) {
            int nextIndex = consumeCachedBatch(
                    list, queryCount, index, batch);
            if (nextIndex > index) {
                certificateProgress = nextIndex;
                statusDetail = "";
                notifyStatusChanged();
                MAIN.post(() -> queryCertificateAt(
                        cid, groupName, entityId, cooperateBizType,
                        list, queryCount, nextIndex, batch, taskId));
                return;
            }
        }

        JSONObject certificate = list.optJSONObject(index);
        if (certificate == null) {
            batch.addFailure("证书 " + (index + 1) + "：解析失败", "未知");
            queryCertificateAt(
                    cid, groupName, entityId, cooperateBizType, list, queryCount,
                    index + 1, batch, taskId);
            return;
        }
        long certificateId = certificate.optLong("certificateId");
        if (certificateId <= 0L) {
            batch.addFailure(
                    "证书 " + (index + 1) + "：ID无效",
                    treeName(certificate, null));
            queryCertificateAt(
                    cid, groupName, entityId, cooperateBizType, list, queryCount,
                    index + 1, batch, taskId);
            return;
        }
        try {
            JSONObject request = new JSONObject();
            request.put("certificateId", certificateId);
            request.put("entityId", entityId);
            request.put("cooperateBizType", cooperateBizType);
            call(CERT_DETAIL_URI, new JSONArray().put(request).toString(), taskId,
                    response -> {
                        if (!isActive(taskId)) return;
                        JSONObject detail = response.optJSONObject("result");
                        String claimStatus;
                        if (detail == null) {
                            log("certificate detail missing result cid=" + cid
                                    + " index=" + index);
                            claimStatus = "未知（详情为空）";
                        } else {
                            String userName = detail.optString("userName");
                            claimStatus = userName.trim().isEmpty() ? "否" : "是";
                        }
                        if (evergreenMode) certificateNetworkQueries++;
                        batch.add(formatCertificate(
                                index, certificate, detail, claimStatus));
                        queryCertificateAt(
                                cid, groupName, entityId, cooperateBizType,
                                list, queryCount,
                                index + 1, batch, taskId);
                    },
                    error -> {
                        if (isNotMemberError(error)) {
                            if (evergreenMode) {
                                stopCurrentNotJoined(
                                        cid, groupName, batch, taskId);
                                return;
                            }
                            stopNotJoined(cid, groupName, taskId);
                            return;
                        }
                        if (evergreenMode && isRateLimitError(error)) {
                            if (rateLimitRetryCount < MAX_RATE_LIMIT_RETRIES) {
                                scheduleRateLimitRetry(
                                        cid, groupName, entityId, cooperateBizType,
                                        list, queryCount, index, retryCount,
                                        rateLimitRetryCount, batch, taskId, error);
                            } else {
                                log("certificate detail rate limit exhausted cid=" + cid
                                        + " index=" + index + ": " + error);
                                certificateNetworkQueries++;
                                batch.add(formatCertificate(
                                        index, certificate, null,
                                        "未知（持续限流）"));
                                queryCertificateAt(
                                        cid, groupName, entityId, cooperateBizType,
                                        list, queryCount, index + 1, batch, taskId);
                            }
                            return;
                        }
                        if (evergreenMode
                                && isRetryableCertificateError(error)
                                && retryCount < MAX_CERTIFICATE_RETRIES) {
                            scheduleCertificateRetry(
                                    cid, groupName, entityId, cooperateBizType,
                                    list, queryCount, index, retryCount,
                                    rateLimitRetryCount, batch, taskId, error);
                            return;
                        }
                        log("certificate detail failed cid=" + cid
                                + " index=" + index + ": " + error);
                        if (evergreenMode) certificateNetworkQueries++;
                        batch.add(formatCertificate(
                                index, certificate, null,
                                "未知（详情查询失败）"));
                        queryCertificateAt(
                                cid, groupName, entityId, cooperateBizType,
                                list, queryCount,
                                index + 1, batch, taskId);
                    });
        } catch (Throwable t) {
            log("certificate detail failed cid=" + cid
                    + " index=" + index + ": " + t);
            if (evergreenMode) certificateNetworkQueries++;
            batch.add(formatCertificate(
                    index, certificate, null,
                    "未知（详情查询失败）"));
            queryCertificateAt(
                    cid, groupName, entityId, cooperateBizType,
                    list, queryCount,
                    index + 1, batch, taskId);
        }
    }

    private static int consumeCachedBatch(
            JSONArray list, int queryCount, int startIndex,
            CertificateBatch batch) {
        int index = startIndex;
        int consumed = 0;
        while (index < queryCount && consumed < CACHE_BATCH_SIZE) {
            JSONObject certificate = list.optJSONObject(index);
            if (certificate == null) break;
            long certificateId = certificate.optLong("certificateId", 0L);
            if (certificateId <= 0L) break;
            CertificateCache.Entry cached = batch.cache.get(certificateId);
            if (cached == null) break;
            certificateCacheHits++;
            batch.add(cachedCertificate(index, cached));
            index++;
            consumed++;
        }
        return index;
    }

    private static void scheduleCertificateRetry(
            String cid, String groupName, Object entityId,
            String cooperateBizType, JSONArray list, int queryCount, int index,
            int retryCount, int rateLimitRetryCount,
            CertificateBatch batch, long taskId, String error) {
        int nextRetry = retryCount + 1;
        statusDetail = "证书 " + (index + 1) + "/" + queryCount
                + " 限速重试 " + nextRetry + "/" + MAX_CERTIFICATE_RETRIES;
        notifyStatusChanged();
        log("certificate detail retry cid=" + cid
                + " index=" + index + " retry=" + nextRetry
                + " delay=" + CERTIFICATE_RETRY_DELAY_MS + "ms: " + error);
        if (retryCount == 0) {
            Toaster.show("证书查询受限，暂停0.5秒后继续");
        }
        MAIN.postDelayed(() -> {
            if (!isActive(taskId)) return;
            queryCertificateAt(
                    cid, groupName, entityId, cooperateBizType,
                    list, queryCount, index, nextRetry, rateLimitRetryCount,
                    batch, taskId);
        }, CERTIFICATE_RETRY_DELAY_MS);
    }

    private static void scheduleRateLimitRetry(
            String cid, String groupName, Object entityId,
            String cooperateBizType, JSONArray list, int queryCount, int index,
            int retryCount, int rateLimitRetryCount,
            CertificateBatch batch, long taskId, String error) {
        int nextRateLimitRetry = rateLimitRetryCount + 1;
        log("certificate detail rate limited cid=" + cid
                + " index=" + index + " retry=" + nextRateLimitRetry
                + "/" + MAX_RATE_LIMIT_RETRIES + " delay="
                + RATE_LIMIT_RETRY_DELAY_MS + "ms: " + error);
        Toaster.show("证书查询触发限流，等待60s后继续（"
                + nextRateLimitRetry + "/" + MAX_RATE_LIMIT_RETRIES + "）");
        updateCertificateWaitCountdown(
                cid, groupName, entityId, cooperateBizType,
                list, queryCount, index, retryCount, nextRateLimitRetry,
                batch, taskId, RATE_LIMIT_RETRY_SECONDS,
                "限流等待 " + nextRateLimitRetry + "/"
                        + MAX_RATE_LIMIT_RETRIES + " · ");
    }

    private static void updateCertificateWaitCountdown(
            String cid, String groupName, Object entityId,
            String cooperateBizType, JSONArray list, int queryCount, int index,
            int retryCount, int rateLimitRetryCount,
            CertificateBatch batch, long taskId, int remainingSeconds,
            String statusPrefix) {
        if (!isActive(taskId)) return;
        if (remainingSeconds <= 0) {
            statusDetail = "";
            notifyStatusChanged();
            queryCertificateAt(
                    cid, groupName, entityId, cooperateBizType,
                    list, queryCount, index, retryCount, rateLimitRetryCount,
                    batch, taskId);
            return;
        }
        statusDetail = statusPrefix + remainingSeconds + "s";
        notifyStatusChanged();
        MAIN.postDelayed(() -> {
            if (!isActive(taskId)) return;
            updateCertificateWaitCountdown(
                    cid, groupName, entityId, cooperateBizType,
                    list, queryCount, index, retryCount, rateLimitRetryCount,
                    batch, taskId,
                    remainingSeconds - 1, statusPrefix);
        }, 1000L);
    }

    private static boolean isRateLimitError(String error) {
        String text = error == null ? "" : error.toLowerCase(Locale.ROOT);
        return text.contains("code=1000") || text.startsWith("1000 ");
    }

    private static boolean isRetryableCertificateError(String error) {
        String text = error == null ? "" : error.toLowerCase(Locale.ROOT);
        return text.contains("系统繁忙")
                || text.contains("网络")
                || text.contains("timeout")
                || text.contains("超时");
    }

    private static synchronized CertificateResult formatCertificate(
            int index, JSONObject certificate,
            JSONObject detail, String claimStatus) {
        JSONObject source = detail != null ? detail : certificate;
        String number = nonEmpty(
                source.optString("alipayCertificateId"),
                certificate.optString("alipayCertificateId"));
        long createTime = source.optLong(
                "gmtCreate", certificate.optLong("gmtCreate"));
        String treeName = treeName(certificate, detail);
        inspectedCertificates++;
        if ("是".equals(claimStatus)) {
            claimed++;
            Integer count = CLAIMED_TREE_COUNTS.get(treeName);
            CLAIMED_TREE_COUNTS.put(treeName, count == null ? 1 : count + 1);
        }
        boolean unknown = claimStatus.startsWith("未知");
        if (unknown) certificateDetailFailures++;
        String readableClaimStatus = claimStatusText(claimStatus);
        String text = certificateIndexLabel(index + 1)
                + " " + treeName
                + "｜" + readableClaimStatus
                + "｜" + formatTime(createTime)
                + "｜编号 " + nonEmpty(number, "未知");
        return new CertificateResult(
                certificate.optLong("certificateId", 0L),
                text, treeName, "是".equals(claimStatus), unknown,
                formatDate(createTime), readableClaimStatus, false);
    }

    private static synchronized CertificateResult cachedCertificate(
            int index, CertificateCache.Entry cached) {
        inspectedCertificates++;
        if (cached.claimed) {
            claimed++;
            Integer count = CLAIMED_TREE_COUNTS.get(cached.treeName);
            CLAIMED_TREE_COUNTS.put(
                    cached.treeName, count == null ? 1 : count + 1);
        }
        String statusText = cached.claimed ? "已领" : "未领";
        return new CertificateResult(
                cached.certificateId,
                certificateIndexLabel(index + 1) + " "
                        + cached.treeName + "｜" + statusText,
                cached.treeName, cached.claimed, false,
                cached.date, statusText, true);
    }

    private static void completeCertificateGroup(
            String cid, String groupName, int availableCount,
            CertificateBatch batch, long taskId) {
        if (!isActive(taskId)) return;
        if (evergreenMode) {
            completeEvergreenGroup(
                    cid, groupName, availableCount, batch, taskId);
            return;
        }
        int category = certificateGroupCategory(
                availableCount, certificateLimit,
                batch.claimedCount, batch.failureCount);
        String name = nonEmpty(groupName, cid);
        if (category == CERT_STATUS_GROUP_SHORTAGE) {
            recordGroupCertificateShortage(
                    cid, name, availableCount, batch.allTrees());
        } else if (category == CERT_STATUS_CLAIM_SHORTAGE) {
            CLAIM_SHORTAGES.put(cid, name + "｜已领 "
                    + batch.claimedCount + "/" + certificateLimit
                    + "｜已领：" + batch.claimedTrees()
                    + "｜未领：" + batch.unclaimedTrees());
        } else if (category == CERT_STATUS_UNKNOWN) {
            CLAIM_UNKNOWNS.put(cid, name + "｜详情 "
                    + batch.failureCount + "/" + batch.results.size()
                    + " 失败｜树种：" + batch.allTrees());
        } else {
            qualifiedGroups++;
        }

        StringBuilder message = new StringBuilder();
        message.append("已开通｜查询证书 ")
                .append(batch.results.size())
                .append('/')
                .append(availableCount)
                .append("张｜本人已领 ")
                .append(batch.claimedCount)
                .append("张");
        for (String result : batch.results) {
            message.append('\n').append("  ").append(result);
        }
        recordAndContinue(
                cid, groupName, message.toString(), taskId);
    }

    private static void completeEvergreenGroup(
            String cid, String groupName, int availableCount,
            CertificateBatch batch, long taskId) {
        batch.flushEvergreenDate();
        if (batch.cache != null && batch.cache.savedDateCount() > 0) {
            log("certificate cache updated cid=" + cid
                    + " dates=" + batch.cache.savedDateCount()
                    + " certificates=" + batch.cache.savedCertificateCount());
        }
        StringBuilder message = new StringBuilder("完成｜范围内证书 ")
                .append(availableCount)
                .append("张｜历史共 ")
                .append(historicalCertificateTotal)
                .append("张｜本人已领 ")
                .append(batch.claimedCount)
                .append("张");
        if (batch.failureCount > 0) {
            message.append("｜详情失败 ").append(batch.failureCount).append("张");
        }
        String dateStatistics = batch.dateClaimStatistics();
        if (!dateStatistics.isEmpty()) {
            message.append('\n').append(dateStatistics);
        }
        recordAndContinue(cid, groupName, message.toString(), taskId);
    }

    static int certificateGroupCategory(
            int availableCount, int requestedCount,
            int claimedCount, int failureCount) {
        int targetCount = Math.max(1, Math.min(10, requestedCount));
        if (availableCount < targetCount) {
            return CERT_STATUS_GROUP_SHORTAGE;
        }
        if (failureCount > 0) {
            return CERT_STATUS_UNKNOWN;
        }
        if (claimedCount < targetCount) {
            return CERT_STATUS_CLAIM_SHORTAGE;
        }
        return CERT_STATUS_COMPLETE;
    }

    private static void recordGroupCertificateShortage(
            String cid, String groupName, int availableCount, String trees) {
        GROUP_CERTIFICATE_SHORTAGES.put(
                cid, availableCount <= 0
                        ? nonEmpty(groupName, cid) + "｜无证书"
                        : nonEmpty(groupName, cid) + "｜群证书 "
                                + availableCount + "/" + certificateLimit
                                + "｜树种：" + nonEmpty(trees, "未知"));
    }

    private static String treeName(JSONObject certificate, JSONObject detail) {
        JSONObject source = detail != null ? detail : certificate;
        String featureText = nonEmpty(
                source == null ? "" : source.optString("feature"),
                certificate == null ? "" : certificate.optString("feature"));
        try {
            return nonEmpty(
                    new JSONObject(featureText).optString("treeName"), "未知");
        } catch (Throwable ignored) {
            return "未知";
        }
    }

    private static synchronized void recordAndContinue(
            String cid, String groupName, String result, long taskId) {
        if (!isActive(taskId)) return;
        processed++;
        summary("[" + taskName() + "] " + processed + "/" + target + " "
                + nonEmpty(groupName, cid) + "｜" + result);
        currentGroupName = nonEmpty(groupName, cid);
        notifyStatusChanged();
        if (processed >= target) {
            finish(taskId, evergreenMode
                    ? "本群查证完成，截止 " + evergreenCutoffDate
                    : "达到指定数量");
            return;
        }
        resolveNext(cid, taskId);
    }

    private static void recordFailureAndContinue(String cid, String groupName,
                                                 String userMessage, String detail,
                                                 long taskId) {
        auditFailures++;
        log(userMessage + " cid=" + cid + ": " + detail);
        recordAndContinue(
                cid, groupName, "查证失败｜" + userMessage, taskId);
    }

    private static void handleQueryFailure(String cid, String groupName,
                                           String userMessage, String detail,
                                           long taskId) {
        if (isNotMemberError(detail)) {
            stopNotJoined(cid, groupName, taskId);
            return;
        }
        recordFailureAndContinue(cid, groupName, userMessage, detail, taskId);
    }

    private static boolean isNotMemberError(String detail) {
        String text = detail == null ? "" : detail;
        return text.contains("只有群成员")
                || text.contains("不是群成员")
                || text.contains("非群成员")
                || text.toLowerCase(Locale.ROOT).contains("not a member");
    }

    private static void resolveNext(String cid, long taskId) {
        StageToken token = arm(taskId, "解析下一群链接",
                () -> finishFailure(
                        taskId, "解析下一群链接超时", "timeout"));
        ForestAuditNextFetcher.resolve(cid, taskId, new ForestAuditNextFetcher.Callback() {
            @Override
            public void onLink(String link) {
                if (!token.claim() || !isActive(taskId)) return;
                String code = SilentJoin.extractParam(link, "code");
                String origin = SilentJoin.extractParam(link, "origin");
                if (code == null || code.isEmpty()) {
                    finishFailure(
                            taskId, "下一群链接无邀请码", link);
                    return;
                }
                synchronized (ForestAudit.class) {
                    if (!SEEN_CODES.add(code)) {
                        finish(taskId, "检测到重复置顶链接");
                        return;
                    }
                }
                verifyNext(code, origin == null ? "11" : origin, taskId);
            }

            @Override
            public void onFailure(String error) {
                if (!token.claim() || !isActive(taskId)) return;
                finishFailure(taskId, "无法读取下一群链接", error);
            }
        });
    }

    private static void verifyNext(String code, String origin, long taskId) {
        if (!isActive(taskId)) return;
        try {
            ClassLoader cl = MainHook.getClassLoader();
            Class<?> modelClass = XposedHelpers.findClass(
                    "com.alibaba.wukong.idl.im.models.VerifyModel", cl);
            Object model = modelClass.newInstance();
            XposedHelpers.setObjectField(model, "code", code);
            int originValue = 11;
            try {
                originValue = Integer.parseInt(origin);
            } catch (Throwable ignored) {}
            XposedHelpers.setObjectField(model, "origin", originValue);

            Class<?> serviceClass = XposedHelpers.findClass(
                    "com.alibaba.wukong.im.ConversationService", cl);
            Class<?> engineClass = XposedHelpers.findClass(
                    "com.alibaba.wukong.im.IMEngine", cl);
            Object service = XposedHelpers.callStaticMethod(
                    engineClass, "getIMService", serviceClass);
            Class<?> callbackClass = Class.forName(
                    "com.alibaba.wukong.Callback", true, cl);
            StageToken token = arm(
                    taskId, "验证下一群链接",
                    () -> finishFailure(
                            taskId, "验证下一群链接超时", "timeout"));
            Object callback = Proxy.newProxyInstance(
                    cl, new Class<?>[]{callbackClass},
                    new VerifyHandler(taskId, token));
            XposedHelpers.callMethod(service, "verifyCodeV2", callback, model);
        } catch (Throwable t) {
            finishFailure(
                    taskId, "验证下一群链接失败", String.valueOf(t));
        }
    }

    private static final class VerifyHandler implements InvocationHandler {
        private final long taskId;
        private final StageToken token;

        VerifyHandler(long taskId, StageToken token) {
            this.taskId = taskId;
            this.token = token;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            String name = method.getName();
            if ("onSuccess".equals(name)) {
                if (!token.claim() || !isActive(taskId)) return null;
                try {
                    Object card = args != null && args.length > 0 ? args[0] : null;
                    Object conversation = card == null ? null
                            : XposedHelpers.callMethod(card, "getConversation");
                    String cid = conversation == null ? null : (String)
                            XposedHelpers.callMethod(conversation, "conversationId");
                    Object title = conversation == null ? null
                            : XposedHelpers.callMethod(conversation, "title");
                    String groupName = title == null ? null : String.valueOf(title);
                    if (cid == null || cid.isEmpty()) {
                        finish(taskId, "下一群信息为空");
                    } else if (conversationFromMemory(cid) == null) {
                        stopNotJoined(cid, groupName, taskId);
                    } else {
                        inspectGroup(cid, groupName, taskId);
                    }
                } catch (Throwable t) {
                    finishFailure(
                            taskId, "解析下一群失败", String.valueOf(t));
                }
            } else if ("onException".equals(name) || "onFailure".equals(name)) {
                if (!token.claim() || !isActive(taskId)) return null;
                finishFailure(
                        taskId, "验证下一群链接失败",
                        RetryPolicy.describe(args, "验证下一群链接失败"));
            }
            return null;
        }
    }

    private static void call(String uri, String body, long taskId,
                             JsonSuccess success, StringFailure failure) {
        StageToken token = arm(taskId, uri, () -> failure.onFailure("请求超时"));
        LwpClient.call(uri, body, new LwpClient.Callback() {
            @Override
            public void onSuccess(JSONObject response) {
                if (!token.claim() || !isActive(taskId)) return;
                String error = businessError(response);
                if (error == null) {
                    success.onSuccess(response);
                } else {
                    failure.onFailure(error);
                }
            }

            @Override
            public void onFailure(String error) {
                if (token.claim() && isActive(taskId)) failure.onFailure(error);
            }
        });
    }

    private static String businessError(JSONObject response) {
        if (response == null) return "响应为空";
        if (!response.has("success") || response.optBoolean("success")) return null;
        String code = nonEmpty(
                response.optString("errorCode"),
                response.optString("code"));
        String message = nonEmpty(
                response.optString("errorMsg"),
                nonEmpty(response.optString("message"), "业务请求失败"));
        return code.isEmpty() ? message : code + " " + message;
    }

    private static StageToken arm(long taskId, String stage, Runnable timeout) {
        StageToken token = new StageToken();
        MAIN.postDelayed(() -> {
            if (!token.claim() || !isActive(taskId)) return;
            log("timeout stage=" + stage);
            timeout.run();
        }, TIMEOUT_MS);
        return token;
    }

    private static synchronized void finish(long taskId, String reason) {
        if (!isActive(taskId)) return;
        running = false;
        boolean completed = processed >= target;
        status = completed ? STATUS_COMPLETED : STATUS_STOPPED;
        statusDetail = completed
                ? "已完成 " + processed + "/" + target
                : "已结束 " + processed + "/" + target + " · " + reason;
        statusExpiresAt = android.os.SystemClock.elapsedRealtime()
                + TERMINAL_STATUS_VISIBLE_MS;
        summary("🏁 [" + taskName() + "] 结束：" + reason);
        summary(statistics());
        notifyWxPusher(taskName() + "结束：" + reason + "\n" + statistics());
        notifyStatusChanged();
        if (completed) {
            Toaster.show(taskName() + "完成，共查询 " + processed + " 个群");
        } else {
            Toaster.show(taskName() + "结束：" + reason);
        }
    }

    private static synchronized void finishFailure(
            long taskId, String userMessage, String detail) {
        if (!isActive(taskId)) return;
        log(userMessage + ": " + detail);
        running = false;
        status = STATUS_ERROR;
        statusDetail = "异常停止 " + processed + "/" + target + " · " + userMessage;
        statusExpiresAt = android.os.SystemClock.elapsedRealtime()
                + TERMINAL_STATUS_VISIBLE_MS;
        summary("🏁 [" + taskName() + "] 结束：" + userMessage);
        summary(statistics());
        notifyWxPusher(taskName() + "异常停止：" + userMessage
                + "\n" + statistics());
        notifyStatusChanged();
        Toaster.show(taskName() + "异常停止，已查询 " + processed + " 个群");
    }

    private static synchronized void stopCurrentNotJoined(
            String cid, String groupName, CertificateBatch batch, long taskId) {
        if (!isActive(taskId)) return;
        String name = nonEmpty(groupName, cid);
        batch.flushEvergreenDate();
        String dateStatistics = batch.dateClaimStatistics();
        running = false;
        currentGroupName = name;
        status = STATUS_STOPPED;
        statusDetail = "已停止 · 当前群不在群里";
        statusExpiresAt = android.os.SystemClock.elapsedRealtime()
                + TERMINAL_STATUS_VISIBLE_MS;
        summary("[本群查证] 当前群 " + name + "：[不在群里]");
        summary("⏹ [本群查证] 已停止：当前群不在群里");
        if (!dateStatistics.isEmpty()) {
            summary(dateStatistics);
        }
        summary(statistics());
        notifyWxPusher("本群查证已停止：当前群不在群里\n" + statistics());
        log("current group not joined cid=" + cid + " name=" + name);
        notifyStatusChanged();
        Toaster.show("本群查证已停止：当前群不在群里");
    }

    private static synchronized void stopNotJoined(
            String cid, String groupName, long taskId) {
        if (!isActive(taskId)) return;
        String name = nonEmpty(groupName, cid);
        if (evergreenMode) {
            running = false;
            status = STATUS_STOPPED;
            statusDetail = "已停止 · 当前群不在群里";
            statusExpiresAt = android.os.SystemClock.elapsedRealtime()
                    + TERMINAL_STATUS_VISIBLE_MS;
            summary("[本群查证] 当前群 " + name + "：[不在群里]");
            summary("⏹ [本群查证] 已停止：当前群不在群里");
            summary(statistics());
            notifyWxPusher("本群查证已停止：当前群不在群里\n" + statistics());
            log("current group not joined cid=" + cid + " name=" + name);
            notifyStatusChanged();
            Toaster.show("本群查证已停止：当前群不在群里");
            return;
        }
        running = false;
        currentGroupName = name;
        status = STATUS_STOPPED;
        statusDetail = "已停止 " + processed + "/" + target + " · 下一群不在群里";
        statusExpiresAt = android.os.SystemClock.elapsedRealtime()
                + TERMINAL_STATUS_VISIBLE_MS;
        summary("[" + taskName() + "] 下一群 " + name + "：[不在群里]");
        summary("⏹ [" + taskName() + "] 已停止：下一群不在群里");
        summary(statistics());
        notifyWxPusher(taskName() + "已停止：下一群不在群里\n" + statistics());
        log("next group not joined cid=" + cid + " name=" + name);
        notifyStatusChanged();
        Toaster.show(taskName() + "已停止：下一群不在群里");
    }

    public static void addStatusListener(StatusListener listener) {
        if (listener == null) return;
        STATUS_LISTENERS.add(listener);
        dispatchStatus(listener, getStatusSnapshot());
    }

    public static void removeStatusListener(StatusListener listener) {
        STATUS_LISTENERS.remove(listener);
    }

    public static synchronized StatusSnapshot getStatusSnapshot() {
        long remainingMs = 0L;
        if (!running && status != STATUS_IDLE && statusExpiresAt > 0L) {
            remainingMs = statusExpiresAt - android.os.SystemClock.elapsedRealtime();
            if (remainingMs <= 0L) {
                status = STATUS_IDLE;
                statusDetail = "";
                statusExpiresAt = 0L;
                remainingMs = 0L;
            }
        }
        return new StatusSnapshot(
                status, processed, target, currentGroupName, statusDetail,
                remainingMs, evergreenMode, certificateProgress, certificateTotal,
                certificateCacheHits, certificateNetworkQueries);
    }

    private static void notifyStatusChanged() {
        StatusSnapshot snapshot = getStatusSnapshot();
        for (StatusListener listener : STATUS_LISTENERS) {
            dispatchStatus(listener, snapshot);
        }
    }

    private static void dispatchStatus(StatusListener listener, StatusSnapshot snapshot) {
        try {
            MAIN.post(() -> listener.onStatusChanged(snapshot));
        } catch (Throwable ignored) {}
    }

    private static String statistics() {
        int unclaimed = Math.max(
                0, inspectedCertificates - claimed - certificateDetailFailures);
        if (waterRankMode) {
            StringBuilder result = new StringBuilder("[查水统计] 已查 ")
                    .append(processed).append('/').append(target);
            if (enabledTrees > 0) {
                result.append("｜公益树开通 ").append(enabledTrees);
            }
            if (disabledTrees > 0) {
                result.append("｜未开通 ").append(disabledTrees);
            }
            result.append("｜日榜累计 ").append(dailyWaterTotal).append('g');
            if (dailyWaterFailures > 0) {
                result.append("｜日榜失败 ").append(dailyWaterFailures);
            }
            if (queryTotalWaterRank) {
                result.append("｜总榜累计 ").append(totalWaterTotal).append('g');
                if (totalWaterFailures > 0) {
                    result.append("｜总榜失败 ").append(totalWaterFailures);
                }
            }
            return result.toString();
        }
        if (evergreenMode) {
            StringBuilder result = new StringBuilder("[本群统计]");
            if (auditFailures > 0) {
                result.append(" 群数据查询失败 ").append(auditFailures);
            } else if (disabledTrees > 0) {
                result.append(" 未开通公益树");
            } else if (noCertificateGroups > 0) {
                result.append(" 已开通｜无历史证书");
            } else {
                result.append(" 截止 ").append(evergreenCutoffDate)
                        .append("｜范围内证书 ")
                        .append(certificateTotal).append('/')
                        .append(historicalCertificateTotal).append("张")
                        .append("｜已查询 ").append(inspectedCertificates)
                        .append("｜已领 ").append(claimed)
                        .append("｜未领 ").append(unclaimed);
                if (certificateDetailFailures > 0) {
                    result.append("｜详情失败 ")
                            .append(certificateDetailFailures);
                }
            }
            if (!CLAIMED_TREE_COUNTS.isEmpty()) {
                result.append("\n[已领树种] ").append(treeStatistics());
            }
            return result.toString();
        }
        int unprocessed = Math.max(0, target - processed);
        int classifiedGroups = qualifiedGroups
                + GROUP_CERTIFICATE_SHORTAGES.size()
                + CLAIM_SHORTAGES.size()
                + CLAIM_UNKNOWNS.size();
        StringBuilder result = new StringBuilder();
        result.append("[最终统计] 已查 ").append(processed).append('/').append(target);
        if (unprocessed > 0) {
            result.append("｜未查 ").append(unprocessed);
        }
        if (enabledTrees > 0) {
            result.append("｜公益树开通 ").append(enabledTrees);
        }
        if (disabledTrees > 0) {
            result.append("｜未开通 ").append(disabledTrees);
        }
        if (certificates > 0) {
            result.append("｜有证书群 ").append(certificates);
        }
        if (noCertificateGroups > 0) {
            result.append("｜无证书群 ").append(noCertificateGroups);
        }
        if (auditFailures > 0) {
            result.append("｜群数据查询失败 ").append(auditFailures);
        }
        if (classifiedGroups > 0) {
            result.append("\n[证书结果] 已判定 ").append(classifiedGroups).append("群")
                    .append("｜目标每群前").append(certificateLimit).append("张");
            if (qualifiedGroups > 0) {
                result.append("｜完全达标 ").append(qualifiedGroups).append("群");
            }
            if (!GROUP_CERTIFICATE_SHORTAGES.isEmpty()) {
                result.append("｜群证书不足 ")
                        .append(GROUP_CERTIFICATE_SHORTAGES.size()).append("群");
            }
            if (!CLAIM_SHORTAGES.isEmpty()) {
                result.append("｜本人领证不足 ")
                        .append(CLAIM_SHORTAGES.size()).append("群");
            }
            if (!CLAIM_UNKNOWNS.isEmpty()) {
                result.append("｜无法判断 ")
                        .append(CLAIM_UNKNOWNS.size()).append("群");
            }
        }
        if (inspectedCertificates > 0 || certificateDetailFailures > 0) {
            result.append("\n[证书统计] 实际查 ")
                    .append(inspectedCertificates).append("张");
            if (claimed > 0) {
                result.append("｜本人已领 ").append(claimed);
            }
            if (unclaimed > 0) {
                result.append("｜未领 ").append(unclaimed);
            }
            if (certificateDetailFailures > 0) {
                result.append("｜详情失败 ").append(certificateDetailFailures);
            }
        }
        if (!GROUP_CERTIFICATE_SHORTAGES.isEmpty()) {
            result.append('\n').append(groupDetailLines(
                    "群证书不足", GROUP_CERTIFICATE_SHORTAGES));
        }
        if (!CLAIM_SHORTAGES.isEmpty()) {
            result.append('\n').append(groupDetailLines(
                    "本人领证不足", CLAIM_SHORTAGES));
        }
        if (!CLAIM_UNKNOWNS.isEmpty()) {
            result.append('\n').append(groupDetailLines(
                    "无法判断", CLAIM_UNKNOWNS));
        }
        if (!CLAIMED_TREE_COUNTS.isEmpty()) {
            result.append("\n[已领树种] ").append(treeStatistics());
        }
        return result.toString();
    }

    private static String groupDetailLines(
            String label, Map<String, String> groups) {
        StringBuilder result = new StringBuilder();
        result.append('[').append(label).append("] ")
                .append(groups.size()).append("群");
        int index = 0;
        for (String group : groups.values()) {
            index++;
            result.append('\n').append("  ")
                    .append(certificateIndexLabel(index))
                    .append(' ').append(group);
        }
        return result.toString();
    }

    private static String treeStatistics() {
        if (CLAIMED_TREE_COUNTS.isEmpty()) return "无";
        StringBuilder result = new StringBuilder();
        for (Map.Entry<String, Integer> entry : CLAIMED_TREE_COUNTS.entrySet()) {
            if (result.length() > 0) result.append('、');
            result.append(entry.getKey()).append('×').append(entry.getValue());
        }
        return result.toString();
    }

    private static String claimStatusText(String claimStatus) {
        if ("是".equals(claimStatus)) return "已领";
        if ("否".equals(claimStatus)) return "未领";
        return claimStatus;
    }

    private static String certificateIndexLabel(int index) {
        String[] labels = {
                "①", "②", "③", "④", "⑤",
                "⑥", "⑦", "⑧", "⑨", "⑩"
        };
        return index >= 1 && index <= labels.length
                ? labels[index - 1]
                : index + ".";
    }

    private static String conversationTitle(String cid) {
        try {
            Object conversation = conversationFromMemory(cid);
            Object title = conversation == null ? null
                    : XposedHelpers.callMethod(conversation, "title");
            if (title != null && !String.valueOf(title).isEmpty()) {
                return String.valueOf(title);
            }
        } catch (Throwable ignored) {}
        return cid;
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
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object parseCid(String cid) {
        try {
            return Long.parseLong(cid);
        } catch (Throwable ignored) {
            return cid;
        }
    }

    private static String normalizeCutoffDate(String value) {
        String candidate = value == null ? "" : value.trim();
        if (!candidate.matches("\\d{4}-\\d{2}-\\d{2}")) {
            return DEFAULT_EVERGREEN_CUTOFF_DATE;
        }
        try {
            SimpleDateFormat format = new SimpleDateFormat(
                    "yyyy-MM-dd", Locale.ROOT);
            format.setLenient(false);
            format.parse(candidate);
            return candidate;
        } catch (Throwable ignored) {
            return DEFAULT_EVERGREEN_CUTOFF_DATE;
        }
    }

    private static long parseCutoffMillis(String value) {
        try {
            SimpleDateFormat format = new SimpleDateFormat(
                    "yyyy-MM-dd", Locale.ROOT);
            format.setLenient(false);
            Date parsed = format.parse(value);
            return parsed == null ? 0L : parsed.getTime();
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    private static String formatTime(long value) {
        if (value <= 0L) return "未知";
        return new SimpleDateFormat(
                "yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(new Date(value));
    }

    private static String formatDate(long value) {
        if (value <= 0L) return "时间未知";
        return new SimpleDateFormat(
                "yyyy-MM-dd", Locale.ROOT).format(new Date(value));
    }

    private static String nonEmpty(String value, String fallback) {
        return value == null || value.trim().isEmpty() ? fallback : value;
    }

    private static void summary(String message) {
        FileLogger.write(FileLogger.CAT_CERTIFICATE, message);
    }

    private static void notifyWxPusher(String message) {
        WxPusher.notifyForestFinished(message, evergreenMode, waterRankMode);
    }

    private static void log(String message) {
        FileLogger.write(FileLogger.CAT_SYSTEM, "[FOREST_AUDIT] " + message);
    }

    private static final class CertificateResult {
        final long certificateId;
        final String text;
        final String treeName;
        final boolean claimed;
        final boolean unknown;
        final String date;
        final String claimStatus;
        final boolean fromCache;

        CertificateResult(
                long certificateId, String text, String treeName,
                boolean claimed, boolean unknown,
                String date, String claimStatus, boolean fromCache) {
            this.certificateId = certificateId;
            this.text = text;
            this.treeName = treeName;
            this.claimed = claimed;
            this.unknown = unknown;
            this.date = date;
            this.claimStatus = claimStatus;
            this.fromCache = fromCache;
        }
    }

    private static final class CertificateBatch {
        final CertificateCache.Session cache;
        final List<String> results = new ArrayList<>();
        final Map<String, Integer> allTreeCounts = new LinkedHashMap<>();
        final Map<String, Integer> claimedTreeCounts = new LinkedHashMap<>();
        final Map<String, Integer> unclaimedTreeCounts = new LinkedHashMap<>();
        final List<CertificateResult> currentDateCertificates = new ArrayList<>();
        final List<DateClaimSummary> dateClaimSummaries = new ArrayList<>();
        String currentDate;
        int claimedCount;
        int failureCount;

        CertificateBatch() {
            this(null);
        }

        CertificateBatch(CertificateCache.Session cache) {
            this.cache = cache;
        }

        void add(CertificateResult result) {
            results.add(result.text);
            if (evergreenMode) {
                if (currentDate != null && !currentDate.equals(result.date)) {
                    flushEvergreenDate();
                }
                currentDate = result.date;
                currentDateCertificates.add(result);
            }
            addTree(allTreeCounts, result.treeName);
            if (result.unknown) {
                failureCount++;
            } else if (result.claimed) {
                claimedCount++;
                addTree(claimedTreeCounts, result.treeName);
            } else {
                addTree(unclaimedTreeCounts, result.treeName);
            }
        }

        void flushEvergreenDate() {
            if (currentDate == null || currentDateCertificates.isEmpty()) return;
            int claimedCount = 0;
            int unknownCount = 0;
            Map<String, Integer> claimedTrees = new LinkedHashMap<>();
            Map<String, Integer> unclaimedTrees = new LinkedHashMap<>();
            Map<String, Integer> unknownTrees = new LinkedHashMap<>();
            for (CertificateResult certificate : currentDateCertificates) {
                if (certificate.unknown) {
                    unknownCount++;
                    addTree(unknownTrees, certificate.treeName);
                } else if (certificate.claimed) {
                    claimedCount++;
                    addTree(claimedTrees, certificate.treeName);
                } else {
                    addTree(unclaimedTrees, certificate.treeName);
                }
            }
            int unclaimedCount = currentDateCertificates.size()
                    - claimedCount - unknownCount;
            StringBuilder message = new StringBuilder();
            message.append('[').append(currentDate).append("] ")
                    .append(currentDateCertificates.size()).append("张");
            if (claimedCount > 0) {
                message.append("｜已领 ").append(claimedCount);
            }
            if (unclaimedCount > 0) {
                message.append("｜未领 ").append(unclaimedCount);
            }
            if (unknownCount > 0) {
                message.append("｜无法判断 ").append(unknownCount);
            }
            if (!claimedTrees.isEmpty()) {
                message.append("\n  已领：").append(treeCounts(claimedTrees));
            }
            if (!unclaimedTrees.isEmpty()) {
                message.append("\n  未领：").append(treeCounts(unclaimedTrees));
            }
            if (!unknownTrees.isEmpty()) {
                message.append("\n  无法判断：").append(treeCounts(unknownTrees));
            }
            summary(message.toString());
            dateClaimSummaries.add(new DateClaimSummary(
                    currentDate,
                    currentDateCertificates.size(),
                    claimedCount,
                    unknownCount));
            if (cache != null) {
                boolean complete = true;
                boolean allFromCache = true;
                List<CertificateCache.Entry> entries = new ArrayList<>();
                for (CertificateResult certificate : currentDateCertificates) {
                    if (certificate.unknown || certificate.certificateId <= 0L) {
                        complete = false;
                        break;
                    }
                    if (!certificate.fromCache) allFromCache = false;
                    entries.add(new CertificateCache.Entry(
                            certificate.certificateId,
                            certificate.date,
                            certificate.treeName,
                            certificate.claimed));
                }
                if (complete && !allFromCache) {
                    cache.saveDate(currentDate, entries);
                }
            }
            currentDateCertificates.clear();
            currentDate = null;
        }

        String dateClaimStatistics() {
            if (dateClaimSummaries.isEmpty()) return "";
            List<DateClaimSummary> ordered =
                    new ArrayList<>(dateClaimSummaries);
            Collections.sort(ordered, (left, right) ->
                    left.date.compareTo(right.date));

            StringBuilder result = new StringBuilder("[日期领证统计]");
            int i = 0;
            while (i < ordered.size()) {
                DateClaimSummary day = ordered.get(i);
                String status = dateClaimStatus(day);
                int end = i;
                int totalCount = day.totalCount;
                int claimedCount = day.claimedCount;
                int unknownCount = day.unknownCount;
                if ("全部领证".equals(status) || "未领证".equals(status)) {
                    while (end + 1 < ordered.size()
                            && status.equals(dateClaimStatus(
                                    ordered.get(end + 1)))) {
                        end++;
                        DateClaimSummary next = ordered.get(end);
                        totalCount += next.totalCount;
                        claimedCount += next.claimedCount;
                        unknownCount += next.unknownCount;
                    }
                }
                result.append('\n').append("  ")
                        .append(day.date);
                if (end > i) {
                    result.append(" 至 ").append(ordered.get(end).date);
                }
                result.append("｜").append(status)
                        .append("｜").append(claimedCount)
                        .append('/').append(totalCount);
                if (unknownCount > 0) {
                    result.append("｜未知 ").append(unknownCount);
                }
                i = end + 1;
            }
            return result.toString();
        }

        private static String dateClaimStatus(DateClaimSummary day) {
            if (day.unknownCount > 0) return "无法判断";
            if (day.claimedCount == day.totalCount) return "全部领证";
            if (day.claimedCount == 0) return "未领证";
            return "部分领证";
        }

        void addFailure(String text, String treeName) {
            results.add(text);
            failureCount++;
            certificateDetailFailures++;
            addTree(allTreeCounts, treeName);
        }

        String allTrees() {
            return treeCounts(allTreeCounts);
        }

        String claimedTrees() {
            return treeCounts(claimedTreeCounts);
        }

        String unclaimedTrees() {
            return treeCounts(unclaimedTreeCounts);
        }

        private static void addTree(
                Map<String, Integer> counts, String treeName) {
            String name = nonEmpty(treeName, "未知");
            Integer count = counts.get(name);
            counts.put(name, count == null ? 1 : count + 1);
        }

        private static String treeCounts(Map<String, Integer> counts) {
            if (counts.isEmpty()) return "无";
            StringBuilder result = new StringBuilder();
            for (Map.Entry<String, Integer> entry : counts.entrySet()) {
                if (result.length() > 0) result.append('、');
                result.append(entry.getKey());
                if (entry.getValue() > 1) {
                    result.append('×').append(entry.getValue());
                }
            }
            return result.toString();
        }
    }

    private static final class DateClaimSummary {
        final String date;
        final int totalCount;
        final int claimedCount;
        final int unknownCount;

        DateClaimSummary(
                String date, int totalCount,
                int claimedCount, int unknownCount) {
            this.date = date;
            this.totalCount = totalCount;
            this.claimedCount = claimedCount;
            this.unknownCount = unknownCount;
        }
    }

    private interface JsonSuccess {
        void onSuccess(JSONObject response);
    }

    private interface StringFailure {
        void onFailure(String error);
    }

    public interface StatusListener {
        void onStatusChanged(StatusSnapshot snapshot);
    }

    public static final class StatusSnapshot {
        public final int status;
        public final int completed;
        public final int target;
        public final String groupName;
        public final String detail;
        public final long remainingMs;
        public final boolean evergreenMode;
        public final int certificateCompleted;
        public final int certificateTotal;
        public final int certificateCacheHits;
        public final int certificateNetworkQueries;

        StatusSnapshot(int status, int completed, int target, String groupName,
                       String detail, long remainingMs, boolean evergreenMode,
                       int certificateCompleted, int certificateTotal,
                       int certificateCacheHits, int certificateNetworkQueries) {
            this.status = status;
            this.completed = completed;
            this.target = target;
            this.groupName = groupName;
            this.detail = detail;
            this.remainingMs = remainingMs;
            this.evergreenMode = evergreenMode;
            this.certificateCompleted = certificateCompleted;
            this.certificateTotal = certificateTotal;
            this.certificateCacheHits = certificateCacheHits;
            this.certificateNetworkQueries = certificateNetworkQueries;
        }
    }

    private static final class StageToken {
        private final AtomicBoolean claimed = new AtomicBoolean();

        boolean claim() {
            return claimed.compareAndSet(false, true);
        }
    }
}
