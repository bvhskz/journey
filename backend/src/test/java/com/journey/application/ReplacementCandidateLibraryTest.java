package com.journey.application;

import com.journey.domain.validation.model.PlanItem;
import com.journey.domain.validation.repair.RepairCandidate;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ReplacementCandidateLibraryTest {

    private static PlanItem item(String amapPoiId, String poiName) {
        return new PlanItem(null, 1, amapPoiId, poiName, null, null, null, null, null,
                null, null, null, null, null, null, "TRANSIT", false, false, List.of());
    }

    @Test
    void loadsCandidatesFromB46LibraryByPoiIdOrName() {
        ReplacementCandidateLibrary library =
                new ReplacementCandidateLibrary(JsonMapper.builder().build());

        assertThat(library.available()).isTrue();

        List<RepairCandidate> chenjiaci = library.candidatesFor(item("B00140B59N", "陈家祠"));
        assertThat(chenjiaci).hasSize(2);
        assertThat(chenjiaci.get(0).amapPoiId()).isEqualTo("B00140BDXJ");
        assertThat(chenjiaci.get(0).poiName()).isEqualTo("广东美术馆");
        assertThat(chenjiaci.get(0).replaceable()).isTrue();
        assertThat(chenjiaci.get(0).preverified()).isTrue();
        assertThat(chenjiaci.get(0).lng()).isNotNull();
        assertThat(chenjiaci.get(0).lat()).isNotNull();

        List<RepairCandidate> byName = library.candidatesFor(item(null, "白云山"));
        assertThat(byName).hasSize(2);
        assertThat(byName.get(0).poiName()).isEqualTo("流花湖公园");
    }

    @Test
    void fixedBookingTargetCandidatesAreNotReplaceable() {
        ReplacementCandidateLibrary library =
                new ReplacementCandidateLibrary(JsonMapper.builder().build());
        List<RepairCandidate> tower = library.candidatesFor(item("B00140WBI1", "广州塔"));
        assertThat(tower).hasSize(2);
        assertThat(tower).allMatch(c -> !c.replaceable());
    }

    @Test
    void unknownPoiReturnsEmptyList() {
        ReplacementCandidateLibrary library =
                new ReplacementCandidateLibrary(JsonMapper.builder().build());
        assertThat(library.candidatesFor(item("UNKNOWN_ID", "不存在的地点"))).isEmpty();
        assertThat(library.candidatesFor(null)).isEmpty();
    }
}
