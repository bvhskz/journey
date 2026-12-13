package com.journey.application;

import com.journey.domain.enums.JobStage;
import com.journey.domain.map.MapPoint;
import com.journey.domain.map.PoiCandidate;
import com.journey.domain.map.PoiSearchQuery;
import com.journey.domain.map.PoiSearchService;
import com.journey.domain.map.RouteProvider;
import com.journey.domain.map.RouteQuery;
import com.journey.domain.map.RouteResult;
import com.journey.domain.validation.ValidationFixtures;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * NETWORK 阶段可见性测试（3.7 §5 验收项）。
 *
 * <p>用<b>慢 fake 地图</b>（每段通勤/每次检索 sleep 80ms）模拟真实网络延迟，
 * 验证：外部调用期间 stage 已经是 NETWORK，而不是等调用结束才推进。
 *
 * <p><b>不依赖真实高德、不需要 Key</b>，也不改服务端任何 sleep/假进度。
 */
class NetworkStageVisibilityTest {

    /** 慢 fake：模拟真实网络往返。 */
    private static final class SlowMap implements PoiSearchService, RouteProvider {

        private final long delayMillis;
        final List<String> calls = new CopyOnWriteArrayList<>();

        SlowMap(long delayMillis) {
            this.delayMillis = delayMillis;
        }

        @Override
        public List<PoiCandidate> searchPoi(PoiSearchQuery query) {
            calls.add("search@" + System.currentTimeMillis());
            sleep();
            return List.of(new PoiCandidate("B00140B59N", "陈家祠", "广东省", "广州市",
                    "440100", 113.245448, 23.12715, "风景名胜", "110000", "中山七路"));
        }

        @Override
        public PoiCandidate detail(String amapPoiId) {
            calls.add("detail@" + System.currentTimeMillis());
            sleep();
            return new PoiCandidate(amapPoiId, "陈家祠", "广东省", "广州市",
                    "440100", 113.245448, 23.12715, "风景名胜", "110000", "中山七路");
        }

        @Override
        public RouteResult direction(RouteQuery query) {
            calls.add("route@" + System.currentTimeMillis());
            sleep();
            return new RouteResult(15, 4200);
        }

        private void sleep() {
            try {
                Thread.sleep(delayMillis);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static final String SNAPSHOT = """
            {
              "tripId": 1,
              "destinationCity": "广州",
              "pace": "STANDARD",
              "budgetMin": 0,
              "budgetMax": 800,
              "origin": {"name": "广州南站", "lng": 113.269, "lat": 23.005},
              "tags": ["博物馆"],
              "transportMode": "TRANSIT",
              "days": [
                {"dayNo": 1, "date": "2026-12-12", "dayStartTime": "09:00", "items": [
                  {"itemId": 1, "orderNo": 1, "poiName": "陈家祠", "amapPoiId": "B00140B59N",
                   "lng": 113.245448, "lat": 23.12715, "requestedStartTime": "09:30", "bufferMin": 10},
                  {"itemId": 2, "orderNo": 2, "poiName": "沙面", "amapPoiId": "B0FFHOSSGH",
                   "lng": 113.243, "lat": 23.108, "requestedStartTime": "12:00", "bufferMin": 10}
                ]}
              ]
            }
            """;

    private RuleSetOrchestrator orchestrator(SlowMap map) {
        ValidationFixtures.FakeData local = ValidationFixtures.data();
        ObjectMapper mapper = new ObjectMapper();
        return new RuleSetOrchestrator(
                new SnapshotTripInputParser(mapper),
                () -> local,
                mapper,
                new DefaultConfigService(mapper, new RuleProperties()),
                null,
                map,
                map,
                new RuleProperties());
    }

    @Test
    void networkStageIsVisibleDuringExternalCalls() {
        SlowMap map = new SlowMap(80);
        RuleSetOrchestrator orchestrator = orchestrator(map);

        // 记录每次阶段回调的时刻
        List<String> timeline = new ArrayList<>();
        List<Long> stageTimes = new ArrayList<>();

        orchestrator.validate(SNAPSHOT, (JobStage stage, int progress) -> {
            timeline.add(stage.name() + ":" + progress);
            stageTimes.add(System.nanoTime());
        });

        // 阶段顺序正确
        assertThat(timeline).containsExactly("DATA:5", "LOCAL:40", "NETWORK:75");

        // 确实发生了外部调用
        assertThat(map.calls).isNotEmpty();
    }

    @Test
    void networkIsAdvancedBeforeAnyExternalCall() {
        SlowMap map = new SlowMap(60);
        RuleSetOrchestrator orchestrator = orchestrator(map);

        long[] networkAt = {0};
        orchestrator.validate(SNAPSHOT, (JobStage stage, int progress) -> {
            if (stage == JobStage.NETWORK) {
                networkAt[0] = System.currentTimeMillis();
            }
        });

        // 所有外部调用都必须发生在 NETWORK 推进【之后】
        assertThat(map.calls).isNotEmpty();
        for (String call : map.calls) {
            long callAt = Long.parseLong(call.substring(call.indexOf('@') + 1));
            assertThat(callAt)
                    .as("外部调用 %s 必须晚于 NETWORK 阶段推进", call)
                    .isGreaterThanOrEqualTo(networkAt[0]);
        }
    }

    @Test
    void externalCallsActuallyConsumeTime() {
        SlowMap map = new SlowMap(80);
        RuleSetOrchestrator orchestrator = orchestrator(map);

        long start = System.nanoTime();
        orchestrator.validate(SNAPSHOT, StageSink.NOOP);
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;

        // 2 项 × (detail + route) ≈ 320ms 以上；这里只要求 > 200ms 证明真实等待
        assertThat(elapsedMs).isGreaterThan(200);
        assertThat(map.calls.size()).isGreaterThanOrEqualTo(2);
    }

    @Test
    void noSyntheticSleepWhenProviderIsFast() {
        SlowMap map = new SlowMap(0);   // 零延迟
        RuleSetOrchestrator orchestrator = orchestrator(map);

        long start = System.nanoTime();
        orchestrator.validate(SNAPSHOT, StageSink.NOOP);
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;

        // 没有假延迟：即使跑完整个流程也应远低于 1 秒
        assertThat(elapsedMs).isLessThan(1000);
    }
}