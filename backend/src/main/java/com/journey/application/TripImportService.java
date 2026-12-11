package com.journey.application;

import com.journey.api.dto.TripDto;
import com.journey.api.dto.TripItemsUpdateReq;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 粘贴导入（{@code POST /api/trips/{id}/import}）。
 *
 * <p>流程：{@link PasteTripParser} 解析文本 → 转成 {@link TripItemsUpdateReq} →
 * 复用 {@link TripItemAppService#updateItems} 的覆盖式保存（含 409 运行中任务、404 不存在、
 * 固定预约保护、类别规则补齐）。
 *
 * <p><b>用户输入优先</b>：{@code requestedStartTime} / {@code fixedBooking} / {@code declaredCommuteMin}
 * 全部来自粘贴文本，<b>不由模型生成</b>。
 */
@Service
public class TripImportService {

    private static final Logger log = LoggerFactory.getLogger(TripImportService.class);

    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");

    private final TripItemAppService tripItemAppService;

    public TripImportService(TripItemAppService tripItemAppService) {
        this.tripItemAppService = tripItemAppService;
    }

    /**
     * 导入粘贴文本，覆盖行程的未锁定编辑集。
     *
     * @param tripId 行程 id
     * @param text   粘贴文本，≤5000 字
     * @return 更新后的行程投影
     * @throws com.journey.api.error.BizException 40001（超长）/ 42201（语法错误）/
     *                                            40401（不存在）/ 40901（运行中任务）
     */
    public TripDto importText(Long tripId, String text) {
        PasteTripParser.ParsedTrip parsed = PasteTripParser.parse(text);
        TripItemsUpdateReq req = toUpdateReq(parsed);
        log.info("Import parsed: tripId={}, days={}, items={}",
                tripId, parsed.days().size(), parsed.flatItems().size());
        // 复用现有保存逻辑：409 / 404 / 固定预约保护 / 类别规则补齐都在里面
        return tripItemAppService.updateItems(tripId, req);
    }

    /**
     * 解析结果 → 覆盖式保存请求。
     *
     * <p>{@code lock=true}：用户主动粘贴导入视为确认输入，行程置 READY
     * （与「确认并锁定」语义一致）。
     */
    TripItemsUpdateReq toUpdateReq(PasteTripParser.ParsedTrip parsed) {
        List<TripItemsUpdateReq.DayInput> days = new ArrayList<>();
        Set<Integer> seenDays = new LinkedHashSet<>();
        for (PasteTripParser.ParsedDay day : parsed.days()) {
            seenDays.add(day.dayNo());
            days.add(new TripItemsUpdateReq.DayInput(day.dayNo(), null));
        }
        // 补齐缺失的中间天（如只写了 Day 1 和 Day 3，Day 2 也要占位）
        int maxDay = days.stream().mapToInt(TripItemsUpdateReq.DayInput::dayNo).max().orElse(1);
        for (int d = 1; d <= maxDay; d++) {
            if (!seenDays.contains(d)) {
                days.add(new TripItemsUpdateReq.DayInput(d, null));
            }
        }
        days.sort(java.util.Comparator.comparing(TripItemsUpdateReq.DayInput::dayNo));

        List<TripItemsUpdateReq.ItemInput> items = new ArrayList<>();
        for (PasteTripParser.ParsedItem item : parsed.flatItems()) {
            items.add(new TripItemsUpdateReq.ItemInput(
                    item.dayNo(),
                    item.orderNo(),
                    null,                                    // amapPoiId：由后续 POI 检索补齐
                    item.name(),
                    null,                                    // lng
                    null,                                    // lat
                    item.requestedStartTime() == null
                            ? null : item.requestedStartTime().format(HH_MM),
                    item.declaredCommuteMin(),
                    null,                                    // transportMode：沿用行程设置
                    item.fixedBooking(),
                    Boolean.FALSE));                         // mustVisit：粘贴语法暂不支持
        }
        return new TripItemsUpdateReq(days, items, Boolean.TRUE);
    }
}