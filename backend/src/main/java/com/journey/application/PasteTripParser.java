package com.journey.application;

import com.journey.api.error.BizException;
import com.journey.api.error.ErrorCode;

import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 粘贴文本解析器：把「Day N：A → B → C」转成结构化行程项。
 *
 * <p><b>支持的语法</b>（全角/半角混用均可）：
 * <pre>
 * Day 1：陈家祠 → 沙面 → 永庆坊
 * 第1天：陈家祠 → 沙面
 * 说明：11-30 09:30 陈家祠（预约）
 * 说明：12-01 14:30 白云山
 * </pre>
 *
 * <p><b>规则</b>：
 * <ul>
 *   <li>以「Day N」「第N天」「N日」开头的行开启新的一天，后续 POI 按箭头/顿号/逗号分隔</li>
 *   <li>「说明：」行可指定 {@code requestedStartTime}（HH:mm）与预约标记（{@code （预约）}）</li>
 *   <li><b>只解析用户输入</b>：{@code requestedStartTime} / {@code declaredCommuteMin} /
 *       {@code transportMode} 一律来自文本，<b>不得由模型生成</b></li>
 *   <li>逐行定位错误：{@code 第 N 行：无法识别字段 X}</li>
 * </ul>
 */
public final class PasteTripParser {

    /** 上限（与契约 ImportReq 一致）。 */
    public static final int MAX_TEXT_LENGTH = 5000;
    public static final int MAX_DAYS = 7;
    public static final int MAX_ITEMS_PER_DAY = 10;
    public static final int MAX_ITEMS_TOTAL = 70;

    /** 天标记：Day 1 / day1 / 第1天 / 1日 / D1。 */
    private static final Pattern DAY_HEADER = Pattern.compile(
            "^\\s*(?:Day|day|DAY|D)\\s*(\\d{1,2})\\s*[：:、.．]?\\s*(.*)$"
                    + "|^\\s*第\\s*(\\d{1,2})\\s*天\\s*[：:、.．]?\\s*(.*)$"
                    + "|^\\s*(\\d{1,2})\\s*日\\s*[：:、.．]?\\s*(.*)$");

    /** 说明行：说明：11-30 09:30 陈家祠（预约）。 */
    private static final Pattern NOTE_LINE = Pattern.compile(
            "^\\s*(?:说明|备注|note|Note)\\s*[：:]\\s*(.*)$");

    /** 说明行内的日期时刻：MM-DD HH:mm。 */
    private static final Pattern NOTE_DATETIME = Pattern.compile(
            "(\\d{1,2}-\\d{1,2})\\s+(\\d{1,2}:\\d{2})");

    /** 说明行内的时刻：HH:mm。 */
    private static final Pattern NOTE_TIME = Pattern.compile("\\b(\\d{1,2}:\\d{2})\\b");

    /** 预约标记。 */
    private static final Pattern BOOKING = Pattern.compile("[（(]\\s*预约\\s*[)）]|预约");

    /**
     * 声明通勤：{@code 通勤25分} / {@code 通勤 25 分} / {@code 通勤25分钟} / {@code commute 25min}。
     *
     * <p>用于 R2.1（声明通勤偏差）比对，写入 {@code declaredCommuteMin}。
     */
    /**
     * 声明通勤：{@code 通勤25分} / {@code 车程 25 分钟} / {@code commute 25min}。
     *
     * <p><b>歧义已消除</b>：{@code 公交} / {@code 地铁} 等交通方式词<b>不再</b>被当作通勤声明，
     * 它们只影响 {@code transportMode}（见 {@link #TRANSPORT}）。
     * 只有带数字的「通勤/车程/commute N 分」才写 {@code declaredCommuteMin}。
     */
    private static final Pattern COMMUTE = Pattern.compile(
            "(?:通勤|车程|commute)\\s*(\\d{1,3})\\s*(?:分钟|分|min)?",
            Pattern.CASE_INSENSITIVE);

    /**
     * 交通方式：{@code 交通:TRANSIT} / {@code 交通：步行} / {@code 打车} / {@code 地铁}。
     *
     * <p>映射到契约三值 TRANSIT / WALKING / DRIVING；未声明时由调用方沿用行程级设置。
     */
    private static final Pattern TRANSPORT = Pattern.compile(
            "(?:(?:交通|方式|transport)\\s*[:：]?\\s*)?"
                    + "(TRANSIT|WALKING|DRIVING|自驾|步行|走路|打车|驾车|开车|地铁|公交)",
            Pattern.CASE_INSENSITIVE);

    /** POI 分隔符：箭头、顿号、逗号、分号、加号。 */
    private static final Pattern SEPARATOR = Pattern.compile("\\s*(?:→|->|—>|>|、|,|，|;|；|\\+)\\s*");

    /** 名称长度上限（与 CandidateItem / ItemInput 一致）。 */
    private static final int MAX_NAME_LENGTH = 128;

    /** 声明通勤分钟上限（与 ItemInput.declaredCommuteMin 的 @Max 一致）。 */
    private static final int MAX_COMMUTE_MIN = 600;

    private PasteTripParser() {
    }

    /**
     * 解析粘贴文本（默认单日上限 10 项）。
     *
     * @param text 粘贴文本，≤5000 字
     * @return 按天分组的行程项
     * @throws BizException 40001（超长/空）或 42201（语法错误，message 含行号与字段）
     */
    public static ParsedTrip parse(String text) {
        return parse(text, MAX_ITEMS_PER_DAY);
    }

    /**
     * 解析粘贴文本，单日项目上限由调用方按当前配置传入（阶段五 5.3
     * {@code rules.max-items-per-day}；默认 10）。
     */
    public static ParsedTrip parse(String text, int maxItemsPerDay) {
        if (text == null || text.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "第 1 行：文本为空");
        }
        if (text.length() > MAX_TEXT_LENGTH) {
            throw new BizException(ErrorCode.BAD_REQUEST,
                    "文本超过 " + MAX_TEXT_LENGTH + " 字上限（实际 " + text.length() + " 字）");
        }

        String[] lines = text.split("\\r?\\n", -1);
        List<ParsedDay> days = new ArrayList<>();
        ParsedDay current = null;
        int total = 0;
        int maxPerDay = Math.max(1, maxItemsPerDay);

        for (int i = 0; i < lines.length; i++) {
            int lineNo = i + 1;
            String raw = lines[i].trim();
            if (raw.isEmpty()) {
                continue;
            }

            Matcher note = NOTE_LINE.matcher(raw);
            if (note.matches()) {
                if (current == null) {
                    throw new BizException(ErrorCode.UNPROCESSABLE,
                            "第 " + lineNo + " 行：无法识别字段「说明」（尚未出现 Day 标记）");
                }
                applyNote(current, note.group(1), lineNo);
                continue;
            }

            Matcher header = DAY_HEADER.matcher(raw);
            if (header.matches()) {
                String dayText = firstNonNull(header.group(1), header.group(3), header.group(5));
                String rest = firstNonNull(header.group(2), header.group(4), header.group(6));
                int dayNo;
                try {
                    dayNo = Integer.parseInt(dayText);
                } catch (NumberFormatException ex) {
                    throw new BizException(ErrorCode.UNPROCESSABLE,
                            "第 " + lineNo + " 行：无法识别字段「天序号」");
                }
                if (dayNo < 1 || dayNo > MAX_DAYS) {
                    throw new BizException(ErrorCode.UNPROCESSABLE,
                            "第 " + lineNo + " 行：天序号 " + dayNo + " 超出范围 1–" + MAX_DAYS);
                }
                if (findDay(days, dayNo) != null) {
                    throw new BizException(ErrorCode.UNPROCESSABLE,
                            "第 " + lineNo + " 行：天序号 " + dayNo + " 重复出现");
                }
                current = new ParsedDay(dayNo);
                days.add(current);
                if (rest != null && !rest.isBlank()) {
                    total = addItems(current, rest, lineNo, total, maxPerDay);
                }
                continue;
            }

            // 没有 Day 标记的行：若已有 current，则视为当前天的续行；否则报错
            if (current == null) {
                throw new BizException(ErrorCode.UNPROCESSABLE,
                        "第 " + lineNo + " 行：无法识别字段「" + abbreviate(raw)
                                + "」（缺少 Day 标记，示例：Day 1：陈家祠 → 沙面）");
            }
            total = addItems(current, raw, lineNo, total, maxPerDay);
        }

        if (days.isEmpty()) {
            throw new BizException(ErrorCode.UNPROCESSABLE,
                    "第 1 行：无法识别字段「Day」（未找到任何 Day 标记）");
        }
        for (ParsedDay day : days) {
            if (day.items().isEmpty()) {
                throw new BizException(ErrorCode.UNPROCESSABLE,
                        "第 1 行：无法识别字段「景点」（第 " + day.dayNo() + " 天没有景点）");
            }
        }
        return new ParsedTrip(List.copyOf(days));
    }

    // ------------------------------------------------------------ 内部

    private static int addItems(ParsedDay day, String segment, int lineNo, int total,
                                int maxPerDay) {
        String[] parts = SEPARATOR.split(segment);
        int runningTotal = total;
        for (String part : parts) {
            String name = part.trim();
            if (name.isEmpty()) {
                continue;
            }
            // 去掉可能混入的预约标记（该标记由说明行承担）
            name = BOOKING.matcher(name).replaceAll("").trim();
            if (name.isEmpty()) {
                continue;
            }
            if (name.length() > MAX_NAME_LENGTH) {
                throw new BizException(ErrorCode.UNPROCESSABLE,
                        "第 " + lineNo + " 行：无法识别字段「景点名称」（超过 "
                                + MAX_NAME_LENGTH + " 字）");
            }
            if (day.items().size() >= maxPerDay) {
                throw new BizException(ErrorCode.UNPROCESSABLE,
                        "第 " + lineNo + " 行：第 " + day.dayNo() + " 天超过 "
                                + maxPerDay + " 项");
            }
            runningTotal++;
            if (runningTotal > MAX_ITEMS_TOTAL) {
                throw new BizException(ErrorCode.UNPROCESSABLE,
                        "第 " + lineNo + " 行：行程项总数超过 " + MAX_ITEMS_TOTAL);
            }
            day.items().add(new ParsedItem(day.dayNo(), day.items().size() + 1, name,
                    null, null, null, null));
        }
        return runningTotal;
    }

    /**
     * 应用说明行：给当天最后一个未指定的项补时刻与预约标记。
     *
     * <p>说明行的名称若与某项匹配，则作用于该项；否则作用于当天最后一项。
     */
    private static void applyNote(ParsedDay day, String body, int lineNo) {
        if (day.items().isEmpty()) {
            throw new BizException(ErrorCode.UNPROCESSABLE,
                    "第 " + lineNo + " 行：无法识别字段「说明」（当天还没有景点）");
        }
        String content = body.trim();
        LocalTime time = null;
        boolean booking = BOOKING.matcher(content).find();
        Integer declaredCommute = null;
        String transportMode = null;

        Matcher transportMatcher = TRANSPORT.matcher(content);
        if (transportMatcher.find()) {
            transportMode = mapTransport(transportMatcher.group(1));
            content = content.replace(transportMatcher.group(0), "").trim();
        }

        Matcher commuteMatcher = COMMUTE.matcher(content);
        if (commuteMatcher.find()) {
            try {
                declaredCommute = Integer.parseInt(commuteMatcher.group(1));
            } catch (NumberFormatException ex) {
                declaredCommute = null;
            }
            if (declaredCommute != null
                    && (declaredCommute < 0 || declaredCommute > MAX_COMMUTE_MIN)) {
                throw new BizException(ErrorCode.UNPROCESSABLE,
                        "第 " + lineNo + " 行：无法识别字段「通勤」（" + declaredCommute
                                + " 分超出 0–" + MAX_COMMUTE_MIN + " 范围）");
            }
            content = content.replace(commuteMatcher.group(0), "").trim();
        }

        Matcher dateTime = NOTE_DATETIME.matcher(content);
        if (dateTime.find()) {
            time = parseTime(dateTime.group(2));
            content = content.replace(dateTime.group(0), "").trim();
        } else {
            Matcher timeOnly = NOTE_TIME.matcher(content);
            if (timeOnly.find()) {
                time = parseTime(timeOnly.group(1));
                content = content.replace(timeOnly.group(1), "").trim();
            }
        }
        if (time == null && !booking && declaredCommute == null && transportMode == null) {
            throw new BizException(ErrorCode.UNPROCESSABLE,
                    "第 " + lineNo + " 行：无法识别字段「说明」"
                            + "（需包含 HH:mm 时刻、（预约）、「通勤 N 分」或交通方式）");
        }
        content = BOOKING.matcher(content).replaceAll("").trim();

        // 定位目标项：按名称匹配，否则取最后一项
        int target = day.items().size() - 1;
        if (!content.isEmpty()) {
            for (int i = 0; i < day.items().size(); i++) {
                if (day.items().get(i).name().contains(content)
                        || content.contains(day.items().get(i).name())) {
                    target = i;
                    break;
                }
            }
        }
        ParsedItem old = day.items().get(target);
        day.items().set(target, new ParsedItem(old.dayNo(), old.orderNo(), old.name(),
                time != null ? time : old.requestedStartTime(),
                booking ? Boolean.TRUE : old.fixedBooking(),
                declaredCommute != null ? declaredCommute : old.declaredCommuteMin(),
                transportMode != null ? transportMode : old.transportMode()));
    }

    /** 中文/英文交通写法映射到契约三值。 */
    static String mapTransport(String raw) {
        if (raw == null) {
            return null;
        }
        String v = raw.trim().toUpperCase(java.util.Locale.ROOT);
        return switch (v) {
            case "TRANSIT", "地铁", "公交" -> "TRANSIT";
            case "WALKING", "步行", "走路" -> "WALKING";
            case "DRIVING", "打车", "驾车", "开车", "自驾" -> "DRIVING";
            default -> null;
        };
    }

    private static LocalTime parseTime(String raw) {
        String value = raw.trim();
        int colon = value.indexOf(':');
        String hh = value.substring(0, colon);
        String mm = value.substring(colon + 1);
        int hour;
        int minute;
        try {
            hour = Integer.parseInt(hh);
            minute = Integer.parseInt(mm);
        } catch (NumberFormatException ex) {
            return null;
        }
        if (hour < 0 || hour > 23 || minute < 0 || minute > 59) {
            return null;
        }
        return LocalTime.of(hour, minute);
    }

    private static ParsedDay findDay(List<ParsedDay> days, int dayNo) {
        for (ParsedDay day : days) {
            if (day.dayNo() == dayNo) {
                return day;
            }
        }
        return null;
    }

    private static String firstNonNull(String... values) {
        for (String value : values) {
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private static String abbreviate(String raw) {
        return raw.length() <= 20 ? raw : raw.substring(0, 20) + "…";
    }

    // ------------------------------------------------------------ 结果类型

    /** 解析结果。 */
    public record ParsedTrip(List<ParsedDay> days) {

        /** 展开为扁平项列表（按 dayNo, orderNo 排序）。 */
        public List<ParsedItem> flatItems() {
            List<ParsedItem> all = new ArrayList<>();
            for (ParsedDay day : days) {
                all.addAll(day.items());
            }
            return all;
        }
    }

    /** 一天。 */
    public record ParsedDay(int dayNo, List<ParsedItem> items) {
        ParsedDay(int dayNo) {
            this(dayNo, new ArrayList<>());
        }
    }

    /**
     * 一个行程项：只保留用户输入字段。
     *
     * @param requestedStartTime 来自说明行，可为 null
     * @param fixedBooking       来自「（预约）」标记，可为 null
     * @param declaredCommuteMin 阶段三语法暂不支持，保留字段
     */
    public record ParsedItem(
            int dayNo,
            int orderNo,
            String name,
            LocalTime requestedStartTime,
            Boolean fixedBooking,
            Integer declaredCommuteMin,
            String transportMode
    ) {
    }
}