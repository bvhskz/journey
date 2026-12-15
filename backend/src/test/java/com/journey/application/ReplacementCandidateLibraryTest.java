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
        // B-4.6 补修：museum_art 候选 tags=[博物馆]
        assertThat(chenjiaci.get(0).tags()).containsExactly("博物馆");

        List<RepairCandidate> byName = library.candidatesFor(item(null, "白云山"));
        assertThat(byName).hasSize(2);
        assertThat(byName.get(0).poiName()).isEqualTo("流花湖公园");
        // garden_park 候选 tags=[自然风光]
        assertThat(byName.get(0).tags()).containsExactly("自然风光");
    }

    /** B-4.6 补修：loader 从 candidate.tags 读取，四类取值与 tag_mapping 策略一致。 */
    @Test
    void readsCandidateTagsFromB46Library() {
        ReplacementCandidateLibrary library =
                new ReplacementCandidateLibrary(JsonMapper.builder().build());

        // 石室圣心 / 六榕寺（temple_tower）：[历史建筑, 宗教]
        List<RepairCandidate> tower = library.candidatesFor(item("B00140WBI1", "广州塔"));
        assertThat(tower).hasSize(2);
        assertThat(tower).extracting(RepairCandidate::tags)
                .containsExactly(List.of("历史建筑", "宗教"), List.of("历史建筑", "宗教"));

        // 荔枝湾 / 新河浦（historic_street）：[历史街区]
        List<RepairCandidate> yongqingfang =
                library.candidatesFor(item("B0IUPDSJHU", "永庆坊"));
        assertThat(yongqingfang).hasSize(2);
        assertThat(yongqingfang).extracting(RepairCandidate::tags)
                .containsExactly(List.of("历史街区"), List.of("历史街区"));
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
    void parseTagsFallsBackToEmptyForMissingNullOrNonArray() throws Exception {
        JsonMapper mapper = JsonMapper.builder().build();
        assertThat(ReplacementCandidateLibrary.parseTags(mapper.createObjectNode())).isEmpty();
        assertThat(ReplacementCandidateLibrary.parseTags(mapper.readTree("{\"tags\":null}"))).isEmpty();
        assertThat(ReplacementCandidateLibrary.parseTags(mapper.readTree("{\"tags\":\"x\"}"))).isEmpty();
        assertThat(ReplacementCandidateLibrary.parseTags(mapper.readTree("{\"tags\":[]}"))).isEmpty();
        // 带空白的字符串去空白；非字符串元素跳过
        assertThat(ReplacementCandidateLibrary.parseTags(
                mapper.readTree("{\"tags\":[\" 博物馆 \",123,\"宗教\"]}")))
                .containsExactly("博物馆", "宗教");
    }

    @Test
    void unknownPoiReturnsEmptyList() {
        ReplacementCandidateLibrary library =
                new ReplacementCandidateLibrary(JsonMapper.builder().build());
        assertThat(library.candidatesFor(item("UNKNOWN_ID", "不存在的地点"))).isEmpty();
        assertThat(library.candidatesFor(null)).isEmpty();
    }
}
