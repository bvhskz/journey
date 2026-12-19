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
 * Day 1：陈家祠(09:30) → 广州塔 [16:00-18:00] → 永庆坊[声明通勤 25 分钟]
 * Day 1：陈家祠 [说明: 10: 00-11: 00] → 广州塔（预约）
 * 说明：11-30 09:30 陈家祠（预约）
 * 说明：12-01 14:30 白云山
 * </pre>
 *
 * <p><b>规则</b>：
 * <ul>
 *   <li>以「Day N」「第N天」「N日」开头的行开启新的一天，后续 POI 按箭头/顿号/逗号分隔</li>
 *   <li>项后的括号标注（{@code (...)} / {@code （...）} / {@code [...]} / {@code 【...】}）
 *       可写请求时刻（单个 HH:mm 或 HH:mm-HH:mm 区间，取开始时刻）、（预约）、
 *       「通勤 N 分」与交通方式；非指令括号（如「南越王博物院(王宫展区)」）原样保留在名称中</li>
 *   <li>独立「说明：」行可指定 {@code requestedStartTime}（HH:mm）、预约标记、声明通勤与交通方式</li>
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

    /** 行内标注括号：保留括号内文本供 {@link #parseDirective} 判断是否为指令。 */
    private static final Pattern INLINE_NOTE = Pattern.compile(
            "[（(\\[【]([^）)\\]】]*)[）)\\]】]");

    /** 标注内容开头的「说明/备注/note:」前缀。 */
    private static final Pattern NOTE_LABEL = Pattern.compile(
            "^(?:说明|备注|note|Note)\\s*[：:]\\s*");

    /** 说明/标注内的日期时刻：MM-DD HH:mm。 */
    private static final Pattern NOTE_DATETIME = Pattern.compile(
            "(\\d{1,2})\\s*-\\s*(\\d{1,2})\\s+(\\d{1,2})\\s*[:：]\\s*(\\d{2})");

    /** 时刻区间：HH:mm-HH:mm（取开始时刻）。 */
    private static final Pattern NOTE_TIME_RANGE = Pattern.compile(
            "(\\d{1,2})\\s*[:：]\\s*(\\d{2})\\s*[-~～–—至到]\\s*(\\d{1,2})\\s*[:：]\\s*(\\d{2})");

    /** 单个时刻：HH:mm（允许冒号两侧空白，兼容全角冒号）。 */
    private static final Pattern NOTE_TIME = Pattern.compile(
            "(?<![\\d:])(\\d{1,2})\\s*[:：]\\s*(\\d{2})(?![\\d:])");

    /** 预约标记。 */
    private static final Pattern BOOKING = Pattern.compile("[（(]\\s*预约\\s*[)）]|预约");

    /** 必去标记。 */
    private static final Pattern MUST_VISIT = Pattern.compile("[（(]\\s*必去\\s*[)）]|必去");

    /**
     * 声明通勤：{@code 通勤25分} / {@code 车程 25 分钟} / {@code commute 25min}。
     *
     * <p><b>歧义已消除</b>：{@code 公交} / {@code 地铁} 等交通方式词<b>不再</b>被当作通勤声明，
     * 它们只影响 {@code transportMode}（见 {@link #TRANSPORT}）。
     * 只有带数字的「通勤/车程/commute N 分」才写 {@code declaredCommuteMin}。
     */
    private static final Pattern COMMUTE = Pattern.compile(
            "(?:声明)?(?:通勤|车程|commute)\\s*(\\d{1,3})\\s*(?:分钟|分|min)?",
            Pattern.CASE_INSENSITIVE);

    /**
     * 交通方式：{@code 交通:TRANSIT} / {@code 交通：步行} / {@code 打车} / {@code 地铁}。
     *
     * <p>尾部要求空白、标点或结尾，避免把 POI 名称里的「步行街」误识别为步行方式。
     */
    private static final Pattern TRANSPORT = Pattern.compile(
            "(?:(?:交通|方式|transport)\\s*[:：]\\s*)?"
                    + "(TRANSIT|WALKING|DRIVING|自驾|步行|走路|打车|驾车|开车|地铁|公交)"
                    + "(?=\\s|$|[，,。；;、）)\\]】])",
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
            String rawPart = part.trim();
            if (rawPart.isEmpty()) {
                continue;
            }
            Directive directive = new Directive();
            String name = extractInlineDirectives(rawPart, directive, lineNo);
            // 兜底：去掉可能残留的预约标记（旧格式或未带括号）
            if (!directive.booking && BOOKING.matcher(name).find()) {
                directive.booking = true;
            }
            if (directive.booking) {
                name = BOOKING.matcher(name).replaceAll("").trim();
            }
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
                    directive.time,
                    directive.booking ? Boolean.TRUE : null,
                    directive.mustVisit ? Boolean.TRUE : null,
                    directive.commute,
                    directive.transport));
        }
        return runningTotal;
    }

    /**
     * 提取行内指令标注：只有内容是时间/预约/通勤/交通指令时才剥离；
     * 普通括号（如「南越王博物院(王宫展区)」）保留在名称中。
     */
    private static String extractInlineDirectives(String raw, Directive target, int lineNo) {
        Matcher matcher = INLINE_NOTE.matcher(raw);
        StringBuilder cleaned = new StringBuilder();
        int last = 0;
        while (matcher.find()) {
            Directive parsed = parseDirective(matcher.group(1), lineNo);
            if (parsed == null) {
                continue;
            }
            target.merge(parsed);
            cleaned.append(raw, last, matcher.start());
            last = matcher.end();
        }
        cleaned.append(raw, last, raw.length());
        return cleaned.toString().trim();
    }

    /**
     * 应用说明行：给当天匹配名称（否则最后一项）的项补时刻、预约、通勤与交通方式。
     */
    private static void applyNote(ParsedDay day, String body, int lineNo) {
        if (day.items().isEmpty()) {
            throw new BizException(ErrorCode.UNPROCESSABLE,
                    "第 " + lineNo + " 行：无法识别字段「说明」（当天还没有景点）");
        }
        Directive directive = parseDirective(body, lineNo);
        if (directive == null) {
            throw new BizException(ErrorCode.UNPROCESSABLE,
                    "第 " + lineNo + " 行：无法识别字段「说明」"
                            + "（需包含 HH:mm 时刻、（预约）、「通勤 N 分」或交通方式）");
        }

        String content = directive.remaining;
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
                directive.time != null ? directive.time : old.requestedStartTime(),
                directive.booking ? Boolean.TRUE : old.fixedBooking(),
                directive.mustVisit ? Boolean.TRUE : old.mustVisit(),
                directive.commute != null ? directive.commute : old.declaredCommuteMin(),
                directive.transport != null ? directive.transport : old.transportMode()));
    }

    /**
     * 解析一段标注文本（行内括号内容或独立说明行内容）。
     *
     * @return 无任何可识别指令时返回 {@code null}（行内括号保留原样）
     */
    private static Directive parseDirective(String body, int lineNo) {
        if (body == null) {
            return null;
        }
        String content = body.trim();
        content = NOTE_LABEL.matcher(content).replaceFirst("").trim();
        Directive directive = new Directive();
        boolean timeSeen = false;

        Matcher dateTime = NOTE_DATETIME.matcher(content);
        if (dateTime.find()) {
            timeSeen = true;
            directive.time = parseTime(dateTime.group(3), dateTime.group(4), lineNo, body);
            content = remove(content, dateTime.group(0));
        } else {
            Matcher range = NOTE_TIME_RANGE.matcher(content);
            if (range.find()) {
                timeSeen = true;
                directive.time = parseTime(range.group(1), range.group(2), lineNo, body);
                content = remove(content, range.group(0));
            } else {
                Matcher timeOnly = NOTE_TIME.matcher(content);
                if (timeOnly.find()) {
                    timeSeen = true;
                    directive.time = parseTime(timeOnly.group(1), timeOnly.group(2), lineNo, body);
                    content = remove(content, timeOnly.group(0));
                }
            }
        }

        Matcher booking = BOOKING.matcher(content);
        if (booking.find()) {
            directive.booking = true;
            content = booking.replaceAll("").trim();
        }

        Matcher mustVisit = MUST_VISIT.matcher(content);
        if (mustVisit.find()) {
            directive.mustVisit = true;
            content = mustVisit.replaceAll("").trim();
        }

        Matcher transportMatcher = TRANSPORT.matcher(content);
        if (transportMatcher.find()) {
            directive.transport = mapTransport(transportMatcher.group(1));
            content = remove(content, transportMatcher.group(0));
        }

        Matcher commuteMatcher = COMMUTE.matcher(content);
        if (commuteMatcher.find()) {
            int declaredCommute;
            try {
                declaredCommute = Integer.parseInt(commuteMatcher.group(1));
            } catch (NumberFormatException ex) {
                declaredCommute = -1;
            }
            if (declaredCommute < 0 || declaredCommute > MAX_COMMUTE_MIN) {
                throw new BizException(ErrorCode.UNPROCESSABLE,
                        "第 " + lineNo + " 行：无法识别字段「通勤」（" + commuteMatcher.group(1)
                                + " 分超出 0–" + MAX_COMMUTE_MIN + " 范围）");
            }
            directive.commute = declaredCommute;
            content = remove(content, commuteMatcher.group(0));
        }

        directive.remaining = content.trim();
        boolean recognized = timeSeen || directive.booking || directive.mustVisit
                || directive.transport != null || directive.commute != null;
        if (!recognized) {
            return null;
        }
        if (timeSeen && directive.time == null) {
            throw new BizException(ErrorCode.UNPROCESSABLE,
                    "第 " + lineNo + " 行：无法识别字段「时刻」（" + abbreviate(body.trim()) + "）");
        }
        return directive;
    }

    private static String remove(String content, String matched) {
        return content.replace(matched, "").trim();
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

    private static LocalTime parseTime(String rawHour, String rawMinute, int lineNo, String body) {
        int hour;
        int minute;
        try {
            hour = Integer.parseInt(rawHour.trim());
            minute = Integer.parseInt(rawMinute.trim());
        } catch (NumberFormatException ex) {
            throw new BizException(ErrorCode.UNPROCESSABLE,
                    "第 " + lineNo + " 行：无法识别字段「时刻」（" + abbreviate(body.trim()) + "）");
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

    /** 一段标注解析出的指令字段。 */
    private static final class Directive {
        LocalTime time;
        boolean booking;
        boolean mustVisit;
        Integer commute;
        String transport;
        String remaining = "";

        void merge(Directive other) {
            if (other == null) {
                return;
            }
            if (time == null && other.time != null) {
                time = other.time;
            }
            booking = booking || other.booking;
            mustVisit = mustVisit || other.mustVisit;
            if (commute == null && other.commute != null) {
                commute = other.commute;
            }
            if (transport == null && other.transport != null) {
                transport = other.transport;
            }
        }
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
     * @param requestedStartTime 来自行内标注或说明行，可为 null
     * @param fixedBooking       来自「预约」标记，可为 null
     * @param mustVisit          来自「必去」标记，可为 null
     * @param declaredCommuteMin 来自「通勤 N 分」，可为 null
     * @param transportMode      来自交通方式标注，可为 null
     */
    public record ParsedItem(
            int dayNo,
            int orderNo,
            String name,
            LocalTime requestedStartTime,
            Boolean fixedBooking,
            Boolean mustVisit,
            Integer declaredCommuteMin,
            String transportMode
    ) {
    }
}
