package com.journey.api;

import com.journey.api.dto.PoiSearchResponse;
import com.journey.api.error.BizException;
import com.journey.application.PoiSearchAppService;
import com.journey.domain.enums.UnknownReason;
import com.journey.domain.map.MapServiceException;
import com.journey.domain.map.PoiCandidate;
import com.journey.domain.map.PoiSearchQuery;
import com.journey.domain.map.PoiSearchService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * poi/search 代理（阶段五 5.3，契约 v5.0.0）。
 *
 * <p>评审 PR #48 指出「poi/search 零测试」，这里补齐：
 * <ul>
 *   <li><b>参数校验</b>：keyword 必填/长度、center 成对、radius/page/size/city 范围</li>
 *   <li><b>默认值</b>：size 默认 <b>20</b>（契约，PR #48 阻塞项 6）</li>
 *   <li><b>成功映射</b>：字段齐全、空结果也是 200</li>
 *   <li><b>错误映射</b>：RATE_LIMITED→42901、其它→50201</li>
 *   <li><b>复用链路</b>：必须调用注入的 PoiSearchService（即带缓存/限流的装饰器），不绕过</li>
 * </ul>
 */
class PoiSearchProxyTest {

    private final PoiSearchService service = mock(PoiSearchService.class);
    private final PoiSearchAppService app = new PoiSearchAppService(service);

    // ------------------------------------------------------------ 参数校验

    @Test
    void keywordRequired() {
        assertThatThrownBy(() -> app.search(null, null, null, null, null, null, null, null))
                .isInstanceOf(BizException.class);
        verify(service, never()).searchPoi(any());
    }

    @Test
    void keywordBlankRejected() {
        assertThatThrownBy(() -> app.search("   ", null, null, null, null, null, null, null))
                .isInstanceOf(BizException.class);
    }

    @Test
    void keywordTooLongRejected() {
        String longKeyword = "a".repeat(101);
        assertThatThrownBy(() -> app.search(longKeyword, null, null, null, null, null, null, null))
                .isInstanceOf(BizException.class);
    }

    @Test
    void centerLngWithoutLatRejected() {
        assertThatThrownBy(() -> app.search("公园", 113.25, null, null, null, null, null, null))
                .isInstanceOf(BizException.class);
        verify(service, never()).searchPoi(any());
    }

    @Test
    void centerLatWithoutLngRejected() {
        assertThatThrownBy(() -> app.search("公园", null, 23.12, null, null, null, null, null))
                .isInstanceOf(BizException.class);
        verify(service, never()).searchPoi(any());
    }

    @Test
    void radiusOutOfRangeRejected() {
        assertThatThrownBy(() -> app.search("公园", 113.25, 23.12, 0, null, null, null, null))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> app.search("公园", 113.25, 23.12, 50001, null, null, null, null))
                .isInstanceOf(BizException.class);
    }

    @Test
    void pageBelowOneRejected() {
        assertThatThrownBy(() -> app.search("公园", null, null, null, 0, null, null, null))
                .isInstanceOf(BizException.class);
    }

    @Test
    void sizeOutOfRangeRejected() {
        assertThatThrownBy(() -> app.search("公园", null, null, null, 1, 0, null, null))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> app.search("公园", null, null, null, 1, 101, null, null))
                .isInstanceOf(BizException.class);
    }

    @Test
    void cityTooLongRejected() {
        assertThatThrownBy(() -> app.search("公园", null, null, null, null, null,
                "城".repeat(65), null))
                .isInstanceOf(BizException.class);
    }

    // ------------------------------------------------------------ 默认值

    @Test
    void sizeDefaultsTo20() {
        when(service.searchPoi(any())).thenReturn(List.of());
        ArgumentCaptor<PoiSearchQuery> captor = ArgumentCaptor.forClass(PoiSearchQuery.class);

        app.search("公园", null, null, null, null, null, null, null);

        verify(service).searchPoi(captor.capture());
        assertThat(captor.getValue().limit())
                .as("契约规定 size 默认 20（PR #48 阻塞项 6）")
                .isEqualTo(20);
    }

    @Test
    void pageDefaultsToOne() {
        when(service.searchPoi(any())).thenReturn(List.of());
        ArgumentCaptor<PoiSearchQuery> captor = ArgumentCaptor.forClass(PoiSearchQuery.class);

        app.search("公园", null, null, null, null, null, null, null);

        verify(service).searchPoi(captor.capture());
        assertThat(captor.getValue().page()).isEqualTo(1);
    }

    // ------------------------------------------------------------ 成功映射

    @Test
    void mapsCandidateFields() {
        when(service.searchPoi(any())).thenReturn(List.of(
                new PoiCandidate("B001", "越秀公园", "广东省", "广州市", "440104",
                        113.26, 23.14, "公园", "110101", "解放北路")));

        PoiSearchResponse resp = app.search("公园", 113.25, 23.12, 5000, 1, 20, "广州", null);

        assertThat(resp.items()).hasSize(1);
        PoiSearchResponse.PoiSearchItem item = resp.items().get(0);
        assertThat(item.amapPoiId()).isEqualTo("B001");
        assertThat(item.name()).isEqualTo("越秀公园");
        assertThat(item.lng()).isEqualTo(113.26);
        assertThat(item.lat()).isEqualTo(23.14);
        assertThat(item.city()).isEqualTo("广州市");
    }

    @Test
    void emptyResultIsOkWithEmptyItems() {
        when(service.searchPoi(any())).thenReturn(List.of());

        PoiSearchResponse resp = app.search("不存在的地方", null, null, null, null, null, null, null);

        assertThat(resp.items()).isEmpty();
        assertThat(resp.page()).isEqualTo(1);
        assertThat(resp.size()).isEqualTo(20);
    }

    // ------------------------------------------------------------ 错误映射

    @Test
    void rateLimitedMapsTo42901() {
        when(service.searchPoi(any()))
                .thenThrow(new MapServiceException(UnknownReason.RATE_LIMITED, null));

        assertThatThrownBy(() -> app.search("公园", null, null, null, null, null, null, null))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode())
                        .as("限流必须映射 42901")
                        .isEqualTo(com.journey.api.error.ErrorCode.TOO_MANY_REQUESTS));
    }

    @Test
    void upstreamErrorMapsTo50201() {
        when(service.searchPoi(any()))
                .thenThrow(new MapServiceException(UnknownReason.AMAP_TIMEOUT, null));

        assertThatThrownBy(() -> app.search("公园", null, null, null, null, null, null, null))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode())
                        .as("上游故障必须映射 50201")
                        .isEqualTo(com.journey.api.error.ErrorCode.BAD_GATEWAY));
    }

    // ------------------------------------------------------------ 复用链路

    @Test
    void usesInjectedServiceNotDirectAmap() {
        // 注入的 PoiSearchService 是带缓存/限流的装饰器（CachedMapDecorator）；
        // 只要它被调用，就证明走了缓存与 3QPS 出站限流，没有绕过直连高德。
        when(service.searchPoi(any())).thenReturn(List.of());

        app.search("公园", null, null, null, null, null, null, null);

        verify(service).searchPoi(any());
    }

    // ------------------------------------------------------------ 敏感信息

    @Test
    void errorMessageNeverContainsKey() {
        when(service.searchPoi(any()))
                .thenThrow(new MapServiceException(UnknownReason.AMAP_TIMEOUT, null));

        assertThatThrownBy(() -> app.search("公园", null, null, null, null, null, null, null))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(String.valueOf(e.getMessage()))
                        .as("错误信息不得包含高德 Key")
                        .doesNotContain("key")
                        .doesNotContain("AMAP_KEY"));
    }

    // ------------------------------------------------------------ types 解析

    @Test
    void typesParsedFromCommaSeparated() {
        when(service.searchPoi(any())).thenReturn(List.of());
        ArgumentCaptor<PoiSearchQuery> captor = ArgumentCaptor.forClass(PoiSearchQuery.class);

        app.search("公园", null, null, null, null, null, null, "110000,110100");

        verify(service).searchPoi(captor.capture());
        assertThat(captor.getValue().types())
                .as("types 逗号分隔应拆成列表")
                .containsExactly("110000", "110100");
    }
}