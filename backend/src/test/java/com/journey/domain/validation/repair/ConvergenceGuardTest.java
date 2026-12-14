package com.journey.domain.validation.repair;

import com.journey.domain.validation.model.DayPlan;
import com.journey.domain.validation.model.PlanItem;
import com.journey.domain.validation.model.TripInput;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class ConvergenceGuardTest {

    private final ConvergenceGuard guard = new ConvergenceGuard();

    @Test
    void acceptUsesStrictLexicographicOrder() {
        // fail 数减少即接受，即使加权惩罚变高
        assertThat(guard.accept(
                new RepairMetrics(2, 10, 10, 90),
                new RepairMetrics(1, 20, 20, 80))).isTrue();
        // fail 相同，未封顶惩罚和减少才接受
        assertThat(guard.accept(
                new RepairMetrics(1, 20, 20, 80),
                new RepairMetrics(1, 19, 30, 70))).isTrue();
        // 前两项相同，score 提高才接受
        assertThat(guard.accept(
                new RepairMetrics(1, 20, 20, 80),
                new RepairMetrics(1, 20, 18, 82))).isTrue();
        // 完全相等不构成严格改善 → 回滚
        assertThat(guard.accept(
                new RepairMetrics(1, 20, 20, 80),
                new RepairMetrics(1, 20, 20, 80))).isFalse();
        // 变差不接受
        assertThat(guard.accept(
                new RepairMetrics(1, 20, 20, 80),
                new RepairMetrics(2, 10, 10, 90))).isFalse();
        assertThat(guard.accept(
                new RepairMetrics(1, 20, 20, 80),
                new RepairMetrics(1, 21, 10, 90))).isFalse();
        assertThat(guard.accept(
                new RepairMetrics(1, 20, 20, 80),
                new RepairMetrics(1, 20, 20, 79))).isFalse();
    }

    @Test
    void stateHashMatchesCanonicalSpecAndSortsByDayAndOrder() {
        PlanItem p2 = item(2, "P2", null, "TRANSIT");
        PlanItem p1 = item(1, "P1", LocalTime.of(9, 30), "TRANSIT");
        PlanItem p3 = item(1, "P3", null, "WALKING");
        TripInput trip = new TripInput(
                1L, "广州", "STANDARD", 100, 300, List.of(), null, "TRANSIT",
                List.of(
                        day(2, LocalDate.of(2026, 12, 13), List.of(p3)),
                        day(1, LocalDate.of(2026, 12, 12), List.of(p2, p1))));

        String expectedJson = "["
                + "{\"dayNo\":1,\"orderNo\":1,\"amapPoiId\":\"P1\",\"requestedStartTime\":\"09:30\",\"transportMode\":\"TRANSIT\"},"
                + "{\"dayNo\":1,\"orderNo\":2,\"amapPoiId\":\"P2\",\"requestedStartTime\":null,\"transportMode\":\"TRANSIT\"},"
                + "{\"dayNo\":2,\"orderNo\":1,\"amapPoiId\":\"P3\",\"requestedStartTime\":null,\"transportMode\":\"WALKING\"}"
                + "]";
        assertThat(ConvergenceGuard.canonicalJson(trip)).isEqualTo(expectedJson);
        assertThat(ConvergenceGuard.stateHash(trip)).isEqualTo(sha256(expectedJson));
    }

    @Test
    void stateHashChangesWithEachKeyField() {
        PlanItem base = item(1, "P1", null, "TRANSIT");
        TripInput baseTrip = tripOf(base);
        String hash = ConvergenceGuard.stateHash(baseTrip);

        assertThat(ConvergenceGuard.stateHash(tripOf(item(1, "P2", null, "TRANSIT"))))
                .isNotEqualTo(hash);
        assertThat(ConvergenceGuard.stateHash(tripOf(item(2, "P1", null, "TRANSIT"))))
                .isNotEqualTo(hash);
        assertThat(ConvergenceGuard.stateHash(tripOf(item(1, "P1", LocalTime.of(10, 0), "TRANSIT"))))
                .isNotEqualTo(hash);
        assertThat(ConvergenceGuard.stateHash(tripOf(item(1, "P1", null, "WALKING"))))
                .isNotEqualTo(hash);
        TripInput movedDay = new TripInput(1L, "广州", "STANDARD", 100, 300,
                List.of(), null, "TRANSIT",
                List.of(day(2, LocalDate.of(2026, 12, 13), List.of(base))));
        assertThat(ConvergenceGuard.stateHash(movedDay)).isNotEqualTo(hash);
    }

    @Test
    void repeatedStateHashSimulatesOscillationRollback() {
        TripInput baseline = tripOf(item(1, "P1", null, "TRANSIT"));
        String baseHash = ConvergenceGuard.stateHash(baseline);
        Set<String> seen = new java.util.HashSet<>();
        seen.add(baseHash);

        // 第一次动作改变状态：未重复、可接受
        TripInput changed = tripOf(item(1, "P2", null, "TRANSIT"));
        String changedHash = ConvergenceGuard.stateHash(changed);
        assertThat(guard.isRepeated(seen, changedHash)).isFalse();
        seen.add(changedHash);

        // 第二次动作回到基线状态：命中已见集合 → 回滚并停止
        assertThat(guard.isRepeated(seen, baseHash)).isTrue();
        // 再次到达已接受状态同样视为重复
        assertThat(guard.isRepeated(seen, changedHash)).isTrue();
    }

    @Test
    void emptyTripHashIsSha256OfEmptyArray() {
        TripInput empty = new TripInput(1L, "广州", "STANDARD", 100, 300,
                List.of(), null, "TRANSIT", List.of());
        assertThat(ConvergenceGuard.stateHash(empty)).isEqualTo(sha256("[]"));
    }

    @Test
    void isRepeatedOnlyMatchesSeenHashes() {
        Set<String> seen = Set.of("aaa");
        assertThat(guard.isRepeated(seen, "aaa")).isTrue();
        assertThat(guard.isRepeated(seen, "bbb")).isFalse();
        assertThat(guard.isRepeated(seen, null)).isFalse();
    }

    private static PlanItem item(int orderNo, String amapPoiId, LocalTime requested, String mode) {
        return new PlanItem(null, orderNo, amapPoiId, amapPoiId, null, null, null, null, null,
                null, null, null, requested, null, null, mode, null, null, List.of());
    }

    private static DayPlan day(int dayNo, LocalDate date, List<PlanItem> items) {
        return new DayPlan(dayNo, date, LocalTime.of(9, 0), items);
    }

    private static TripInput tripOf(PlanItem item) {
        return new TripInput(1L, "广州", "STANDARD", 100, 300, List.of(), null, "TRANSIT",
                List.of(day(1, LocalDate.of(2026, 12, 12), List.of(item))));
    }

    private static String sha256(String value) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
