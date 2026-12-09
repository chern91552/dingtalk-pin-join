package com.chen91552.dingtalkpinjoin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;

import android.os.Handler;

import org.json.JSONObject;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import de.robv.android.xposed.XposedHelpers;

class JoinWateringTest {

    private static final long TASK_ID = 42L;
    private static MockedConstruction<Handler> handlerConstruction;

    @BeforeAll
    static void initializeAndroidScheduler() throws Exception {
        handlerConstruction = mockConstruction(Handler.class, (handler, context) -> {
            doAnswer(invocation -> {
                ((Runnable) invocation.getArgument(0)).run();
                return true;
            }).when(handler).post(any(Runnable.class));
            doAnswer(invocation -> {
                long delay = invocation.getArgument(1);
                if (delay <= 2000L) {
                    ((Runnable) invocation.getArgument(0)).run();
                }
                return true;
            }).when(handler).postDelayed(any(Runnable.class), anyLong());
        });
        Class.forName(JoinWatering.class.getName(), true,
                JoinWateringTest.class.getClassLoader());
    }

    @AfterAll
    static void closeAndroidScheduler() {
        if (handlerConstruction != null) handlerConstruction.close();
    }

    @BeforeEach
    void resetAndroidScheduler() throws Exception {
        Field field = JoinWatering.class.getDeclaredField("MAIN");
        field.setAccessible(true);
        stubHandler((Handler) field.get(null));
    }

    @AfterEach
    void resetJoinLoopState() {
        JoinLoop.running = false;
        JoinLoop.advanced = false;
        JoinLoop.remaining = 0;
        JoinLoop.totalJoined = 0;
        SilentJoin.running = false;
        SilentJoin.resetWateringStatistics();
        MainHook.curName = null;
        MainHook.setTopActivity(null);
    }

    @Test
    void testStart_successfulWatering_reportsRemainingEnergy() throws Exception {
        Scenario scenario = new Scenario();
        scenario.balance = 100L;
        scenario.minimum = 10;
        scenario.waterResponses.add(successResponse(9001L));
        scenario.verifyResponse = successResponse(1L);

        Result result = runScenario(scenario, 20);

        assertEquals(1, result.joinedCount.get());
        assertEquals(1, result.successCount.get());
        assertEquals(20, result.wateredGrams);
        assertEquals(80L, result.remainingEnergy);
        assertNull(result.failure.get());
        assertEquals(1, scenario.waterCalls.get());
        assertEquals(1, scenario.verifyCalls.get());
    }

    @Test
    void testStart_balanceBelowConfigured_stopsBeforeWatering() throws Exception {
        Scenario scenario = new Scenario();
        scenario.balance = 9L;
        scenario.minimum = 1;

        Result result = runScenario(scenario, 10);

        assertEquals(1, result.joinedCount.get());
        assertEquals(0, result.successCount.get());
        assertTrue(result.failure.get().contains("水量不足"));
        assertEquals(0, scenario.waterCalls.get());
    }

    @Test
    void testStart_gramsBelowMinimum_stopsBeforeWatering() throws Exception {
        Scenario scenario = new Scenario();
        scenario.balance = 100L;
        scenario.minimum = 20;

        Result result = runScenario(scenario, 10);

        assertTrue(result.failure.get().contains("最低可浇水克数 20g"));
        assertEquals(0, scenario.waterCalls.get());
    }

    @Test
    void testStart_missingEnergyMinimum_usesTreeFeature() throws Exception {
        Scenario scenario = new Scenario();
        scenario.energyHasMinimum = false;
        scenario.detailMinimum = 20;

        Result result = runScenario(scenario, 10);

        assertTrue(result.failure.get().contains("最低可浇水克数 20g"));
        assertEquals(0, scenario.waterCalls.get());
    }

    @Test
    void testStart_missingMinimumEverywhere_usesRunSenDefault()
            throws Exception {
        Scenario scenario = successfulScenario();
        scenario.energyHasMinimum = false;
        scenario.detailMinimum = -1;

        Result result = runScenario(scenario, 10);

        assertEquals(1, result.successCount.get());
        assertNull(result.failure.get());
        assertEquals(1, scenario.waterCalls.get());
    }

    @Test
    void testStart_treeQueryFailure_retriesTwiceThenContinues() throws Exception {
        Scenario scenario = successfulScenario();
        scenario.detailFailures = 2;

        Result result = runScenario(scenario, 10);

        assertEquals(3, scenario.detailCalls.get());
        assertEquals(1, result.successCount.get());
        assertNull(result.failure.get());
    }

    @Test
    void testStart_energyQueryFailure_retriesTwiceThenContinues() throws Exception {
        Scenario scenario = successfulScenario();
        scenario.energyFailures = 2;

        Result result = runScenario(scenario, 10);

        assertEquals(3, scenario.energyCalls.get());
        assertEquals(1, result.successCount.get());
        assertNull(result.failure.get());
    }

    @Test
    void testStart_wateringFailure_stopsWithoutRetry() throws Exception {
        Scenario scenario = new Scenario();
        scenario.waterResponses.add(failureResponse("SYSTEM_BUSY", "系统繁忙"));

        Result result = runScenario(scenario, 10);

        assertEquals(1, scenario.waterCalls.get());
        assertTrue(result.failure.get().contains("SYSTEM_BUSY"));
        assertEquals(0, result.successCount.get());
    }

    @Test
    void testStart_energyNotEnough_doesNotRetry() throws Exception {
        Scenario scenario = new Scenario();
        scenario.waterResponses.add(
                failureResponse("ENERGY_NOT_ENOUGH", "蚂蚁森林水量不足"));

        Result result = runScenario(scenario, 10);

        assertEquals(1, scenario.waterCalls.get());
        assertTrue(result.failure.get().contains("ENERGY_NOT_ENOUGH"));
    }

    @Test
    void testStart_successWithoutWateringId_doesNotReplayMutation()
            throws Exception {
        Scenario scenario = new Scenario();
        scenario.waterResponses.add(successResponse(0L));

        Result result = runScenario(scenario, 10);

        assertEquals(1, scenario.waterCalls.get(),
                "success=true 已表示写请求被接受，缺少校验 ID 时不得重放浇水");
        assertTrue(result.failure.get().contains("结果 ID 无效"));
    }

    @Test
    void testStart_availableEnergyZero_skipsCurrentGroup() throws Exception {
        Scenario scenario = new Scenario();
        scenario.available = 0;

        Result result = runScenario(scenario, 10);

        assertEquals("今日已浇满500g", result.skipped.get());
        assertEquals(0, scenario.waterCalls.get());
        assertNull(result.failure.get());
    }

    @Test
    void testStart_requestedAboveAvailable_adjustsWateringAmount()
            throws Exception {
        Scenario scenario = successfulScenario();
        scenario.available = 6;
        scenario.minimum = 1;

        Result result = runScenario(scenario, 10);

        assertEquals(10, result.requestedGrams);
        assertEquals(6, result.actualGrams);
        assertEquals(6, scenario.lastWaterRequestGrams);
        assertEquals(6, result.wateredGrams);
        assertEquals(94L, result.remainingEnergy);
    }

    @Test
    void testStart_balanceCoversAdjustedAmount_allowsWatering()
            throws Exception {
        Scenario scenario = successfulScenario();
        scenario.balance = 50L;
        scenario.available = 50;
        scenario.minimum = 10;

        Result result = runScenario(scenario, 100);

        assertEquals(100, result.requestedGrams);
        assertEquals(50, result.actualGrams);
        assertEquals(50, scenario.lastWaterRequestGrams);
        assertEquals(1, result.successCount.get());
        assertNull(result.failure.get());
    }

    @Test
    void testStart_adjustedAmountBelowMinimum_skipsWatering()
            throws Exception {
        Scenario scenario = successfulScenario();
        scenario.balance = 100L;
        scenario.available = 10;
        scenario.minimum = 20;

        Result result = runScenario(scenario, 100);

        assertTrue(result.skipped.get().contains("低于最低可浇水克数 20g"));
        assertEquals(0, scenario.waterCalls.get());
        assertEquals(0, result.successCount.get());
        assertNull(result.failure.get());
    }

    @Test
    void testWateringStatistics_groupsAmountsTotalAndRemainingEnergy() {
        SilentJoin.resetWateringStatistics();
        SilentJoin.recordWateringSuccess(10, 90L);
        SilentJoin.recordWateringSuccess(10, 80L);
        SilentJoin.recordWateringSuccess(6, 74L);

        assertEquals(
                "[浇水统计] 成功 3 个群｜克数 10g×2群、6g×1群"
                        + "｜总计 26g｜剩余水量 74g",
                SilentJoin.buildWateringStatistics());
    }

    @Test
    void testCertificateQueryCount_capsRequestedRangeAndAvailableCount() {
        assertEquals(3, ForestAudit.certificateQueryCount(8, 3));
        assertEquals(2, ForestAudit.certificateQueryCount(2, 8));
        assertEquals(1, ForestAudit.certificateQueryCount(8, 0));
        assertEquals(10, ForestAudit.certificateQueryCount(20, 20));
        assertEquals(0, ForestAudit.certificateQueryCount(0, 5));
    }

    @Test
    void testCertificateGroupCategory_distinguishesGroupAndClaimShortage() {
        assertEquals(ForestAudit.CERT_STATUS_GROUP_SHORTAGE,
                ForestAudit.certificateGroupCategory(1, 2, 1, 0));
        assertEquals(ForestAudit.CERT_STATUS_CLAIM_SHORTAGE,
                ForestAudit.certificateGroupCategory(2, 2, 1, 0));
        assertEquals(ForestAudit.CERT_STATUS_COMPLETE,
                ForestAudit.certificateGroupCategory(2, 2, 2, 0));
        assertEquals(ForestAudit.CERT_STATUS_UNKNOWN,
                ForestAudit.certificateGroupCategory(2, 2, 1, 1));
        assertEquals(ForestAudit.CERT_STATUS_GROUP_SHORTAGE,
                ForestAudit.certificateGroupCategory(1, 2, 0, 1));
    }

    @Test
    void testOnJoined_withoutWatering_finishesLastGroup() throws Exception {
        JoinLoop.running = true;
        JoinLoop.advanced = false;
        JoinLoop.remaining = 1;
        JoinLoop.totalJoined = 0;
        MainHook.curName = "测试群";

        JoinLoop.onJoined("123");

        assertEquals(1, JoinLoop.totalJoined);
        assertEquals(0, JoinLoop.remaining);
        assertFalse(JoinLoop.running);
        assertTrue(JoinLoop.advanced);
    }

    private Result runScenario(Scenario scenario, int grams) throws Exception {
        Result result = new Result();
        Object service = new Object();
        Object conversation = new Object();
        ClassLoader classLoader = getClass().getClassLoader();

        try (MockedStatic<SilentJoin> silentJoin = mockStatic(SilentJoin.class);
             MockedStatic<MainHook> mainHook = mockStatic(MainHook.class);
             MockedStatic<XposedHelpers> xposed = mockStatic(XposedHelpers.class);
             MockedStatic<MiniAppLwpClient> lwp =
                     mockStatic(MiniAppLwpClient.class)) {
            silentJoin.when(() -> SilentJoin.isActive(TASK_ID)).thenReturn(true);
            mainHook.when(MainHook::getClassLoader).thenReturn(classLoader);
            xposed.when(() -> XposedHelpers.findClass(
                    "com.alibaba.wukong.im.ConversationService", classLoader))
                    .thenReturn(Object.class);
            xposed.when(() -> XposedHelpers.findClass(
                    "com.alibaba.wukong.im.IMEngine", classLoader))
                    .thenReturn(Object.class);
            xposed.when(() -> XposedHelpers.callStaticMethod(
                    Object.class, "getIMService", Object.class))
                    .thenReturn(service);
            xposed.when(() -> XposedHelpers.callMethod(
                    service, "getConversationFromMemory", "123"))
                    .thenReturn(conversation);

            lwp.when(() -> MiniAppLwpClient.call(
                    anyString(), anyString(), anyString(),
                    any(MiniAppLwpClient.Callback.class)))
                    .thenAnswer(invocation -> {
                        String uri = invocation.getArgument(1);
                        MiniAppLwpClient.Callback callback =
                                invocation.getArgument(3);
                        if (uri.contains("getDetailNew")) {
                            int call = scenario.detailCalls.incrementAndGet();
                            callback.onSuccess(call <= scenario.detailFailures
                                    ? failureResponse("SYSTEM_BUSY", "系统繁忙")
                                    : detailResponse(scenario.detailMinimum));
                        } else if (uri.contains("queryAvailableAndBalanceEvergy")) {
                            int call = scenario.energyCalls.incrementAndGet();
                            callback.onSuccess(call <= scenario.energyFailures
                                    ? failureResponse("SYSTEM_BUSY", "系统繁忙")
                                    : energyResponse(
                                            scenario.balance,
                                            scenario.minimum,
                                            scenario.available,
                                            scenario.energyHasMinimum));
                        } else if (uri.contains("queryWateringResult")) {
                            scenario.verifyCalls.incrementAndGet();
                            callback.onSuccess(scenario.verifyResponse);
                        } else if (uri.contains("WateringI/watering")) {
                            String body = invocation.getArgument(2);
                            scenario.lastWaterRequestGrams = new org.json.JSONArray(body)
                                    .getJSONObject(0)
                                    .getInt("currentWateringEnergy");
                            int call = scenario.waterCalls.getAndIncrement();
                            int index = Math.min(
                                    call, scenario.waterResponses.size() - 1);
                            callback.onSuccess(scenario.waterResponses.get(index));
                        }
                        return null;
                    });

            JoinWatering.start("123", "测试群", grams, TASK_ID,
                    new JoinWatering.Callback() {
                        @Override
                        public void onJoinedConfirmed() {
                            result.joinedCount.incrementAndGet();
                        }

                        @Override
                        public void onAdjusted(int requestedGrams, int actualGrams) {
                            result.requestedGrams = requestedGrams;
                            result.actualGrams = actualGrams;
                        }

                        @Override
                        public void onSkipped(String reason) {
                            result.skipped.set(reason);
                        }

                        @Override
                        public void onSuccess(int wateredGrams, long remainingEnergy) {
                            result.successCount.incrementAndGet();
                            result.wateredGrams = wateredGrams;
                            result.remainingEnergy = remainingEnergy;
                        }

                        @Override
                        public void onFailure(String reason) {
                            result.failure.set(reason);
                        }
                    });
        }
        return result;
    }

    private static JSONObject detailResponse(int minimum) throws Exception {
        JSONObject tree = new JSONObject()
                .put("status", "NORMAL")
                .put("id", 77L);
        if (minimum >= 0) {
            tree.put("feature", new JSONObject()
                    .put("leastWateringEnergy", minimum));
        }
        JSONObject group = new JSONObject()
                .put("cooperateDetail", tree);
        JSONObject result = new JSONObject()
                .put("groupDetail", group);
        return new JSONObject()
                .put("success", true)
                .put("result", result);
    }

    private static JSONObject energyResponse(
            long balance, int minimum, int available, boolean includeMinimum)
            throws Exception {
        JSONObject result = new JSONObject()
                .put("balanceEnergy", balance)
                .put("availableEnergy", available);
        if (includeMinimum) {
            result.put("leastWateringEnergy", minimum);
        }
        return new JSONObject()
                .put("success", true)
                .put("result", result);
    }

    private static JSONObject successResponse(long result) throws Exception {
        return new JSONObject()
                .put("success", true)
                .put("result", result);
    }

    private static JSONObject failureResponse(String code, String message)
            throws Exception {
        return new JSONObject()
                .put("success", false)
                .put("errorCode", code)
                .put("errorMsg", message);
    }

    private static void stubHandler(Handler handler) {
        doAnswer(invocation -> {
            ((Runnable) invocation.getArgument(0)).run();
            return true;
        }).when(handler).post(any(Runnable.class));
        doAnswer(invocation -> {
            long delay = invocation.getArgument(1);
            if (delay <= 2000L) {
                ((Runnable) invocation.getArgument(0)).run();
            }
            return true;
        }).when(handler).postDelayed(any(Runnable.class), anyLong());
    }

    private static Scenario successfulScenario() throws Exception {
        Scenario scenario = new Scenario();
        scenario.waterResponses.add(successResponse(9001L));
        return scenario;
    }

    private static final class Scenario {
        long balance = 100L;
        int minimum = 10;
        int available = 500;
        int detailMinimum = -1;
        boolean energyHasMinimum = true;
        int detailFailures;
        int energyFailures;
        int lastWaterRequestGrams;
        final List<JSONObject> waterResponses = new ArrayList<>();
        JSONObject verifyResponse;
        final AtomicInteger detailCalls = new AtomicInteger();
        final AtomicInteger energyCalls = new AtomicInteger();
        final AtomicInteger waterCalls = new AtomicInteger();
        final AtomicInteger verifyCalls = new AtomicInteger();

        Scenario() throws Exception {
            verifyResponse = successResponse(1L);
        }
    }

    private static final class Result {
        final AtomicInteger joinedCount = new AtomicInteger();
        final AtomicInteger successCount = new AtomicInteger();
        final AtomicReference<String> failure = new AtomicReference<>();
        final AtomicReference<String> skipped = new AtomicReference<>();
        int requestedGrams;
        int actualGrams;
        int wateredGrams;
        long remainingEnergy;
    }
}
