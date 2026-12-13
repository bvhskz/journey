package com.journey.domain.map;

import com.journey.domain.validation.util.GeoUtil;
import com.journey.domain.validation.util.NameUtil;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;

/**
 * 缓存键的<b>唯一拼接入口</b>（3.7 §1）。
 *
 * <p>口径来源：{@code data/cache_policy.json} 与《缓存前缀与键统一口径》。
 * <b>适配器与装饰器一律调用本类，禁止手写前缀或分隔符。</b>
 *
 * <p><b>六前缀，只有六个</b>：{@code search / around / poi / route / weather / regeo}。
 *
 * <p>键格式（分隔符 {@code |}，列表分隔符 {@code ,}，空值 {@code -}）：
 * <pre>
 * search|city|keyword_norm|types|radius|page
 * around|lng|lat|radius|keyword_norm|types|page
 * poi|amap_poi_id
 * route|MODE|origin|destination[|city]
 * weather|city|date
 * regeo|lng|lat
 * </pre>
 *
 * <p>规范化规则：
 * <ul>
 *   <li>{@code keyword_norm} 用 {@link NameUtil#normalize}（全角空格→半角、压缩空白、去首尾、小写）</li>
 *   <li>{@code types} 去重后<b>升序</b>再以 {@code ,} 连接，保证顺序无关</li>
 *   <li>坐标先 {@link GeoUtil#round} 到 6 位，再固定 6 位小数</li>
 *   <li>{@code page} 默认 1；{@code mode} 大写；<b>TRANSIT 必须带 city</b>，否则参数错误</li>
 * </ul>
 */
public final class CacheKey {

    // ---- 六前缀（唯一允许的取值，测试断言没有第七个）----
    public static final String SEARCH = "search";
    public static final String AROUND = "around";
    public static final String POI = "poi";
    public static final String ROUTE = "route";
    public static final String WEATHER = "weather";
    public static final String REGEO = "regeo";

    /** 全部前缀（顺序即口径文件顺序）。 */
    public static final List<String> PREFIXES =
            List.of(SEARCH, AROUND, POI, ROUTE, WEATHER, REGEO);

    public static final String SEPARATOR = "|";
    public static final String LIST_SEPARATOR = ",";
    /** 空值占位符。 */
    public static final String EMPTY = "-";
    public static final int DEFAULT_PAGE = 1;
    /** 坐标保留小数位。 */
    public static final int COORD_SCALE = 6;

    private CacheKey() {
    }

    // ---------------------------------------------------------------- search

    /**
     * 纯文本检索键：{@code search|city|keyword_norm|types|radius|page}。
     *
     * <p>{@code radius} 仅在有中心点时使用；无中心点写 {@code -}。
     */
    public static String search(String city, String keyword, List<String> types,
                                Integer radiusMeters, Integer page) {
        return shorten(String.join(SEPARATOR,
                SEARCH,
                orEmpty(city),
                normalizeKeyword(keyword),
                normalizeTypes(types),
                radiusMeters == null ? EMPTY : String.valueOf(radiusMeters),
                String.valueOf(page == null || page < 1 ? DEFAULT_PAGE : page)));
    }

    /** 由检索条件生成键；有中心点 + 半径时自动走 around 前缀。 */
    public static String of(PoiSearchQuery query) {
        if (query == null) {
            throw new IllegalArgumentException("查询条件不能为空");
        }
        boolean around = query.center() != null
                && query.center().lng() != null && query.center().lat() != null
                && query.radiusMeters() != null;
        if (around) {
            return around(query.center().lng(), query.center().lat(), query.radiusMeters(),
                    query.keyword(), query.types(), query.page());
        }
        return search(query.city(), query.keyword(), query.types(), query.radiusMeters(), query.page());
    }

    // ---------------------------------------------------------------- around

    /**
     * 周边检索键：{@code around|lng|lat|radius|keyword_norm|types|page}。
     *
     * <p><b>keyword 参与键</b>：高德 around API 支持 keywords，
     * 同中心/半径/类型、不同关键词是不同结果，不能串缓存。
     */
    public static String around(Double lng, Double lat, Integer radiusMeters,
                                String keyword, List<String> types, Integer page) {
        return shorten(String.join(SEPARATOR,
                AROUND,
                coord(lng),
                coord(lat),
                radiusMeters == null ? EMPTY : String.valueOf(radiusMeters),
                normalizeKeyword(keyword),
                normalizeTypes(types),
                String.valueOf(page == null || page < 1 ? DEFAULT_PAGE : page)));
    }

    // ---------------------------------------------------------------- poi

    /** POI 详情键：{@code poi|amap_poi_id}。 */
    public static String poi(String amapPoiId) {
        return shorten(String.join(SEPARATOR, POI, orEmpty(amapPoiId)));
    }

    // ---------------------------------------------------------------- route

    /**
     * 路径键：{@code route|MODE|origin|destination}，TRANSIT 追加 {@code |city}。
     *
     * @throws IllegalArgumentException TRANSIT 缺少 city
     */
    public static String route(RouteQuery query) {
        if (query == null) {
            throw new IllegalArgumentException("路径条件不能为空");
        }
        return route(query.transportMode(), query.origin(), query.destination(), query.city());
    }

    /** 路径键（显式参数版）。 */
    public static String route(String mode, MapPoint origin, MapPoint destination, String city) {
        String normalizedMode = mode == null || mode.isBlank()
                ? RouteQuery.DEFAULT_TRANSPORT_MODE
                : mode.trim().toUpperCase(Locale.ROOT);
        if (origin == null || origin.lng() == null || origin.lat() == null
                || destination == null || destination.lng() == null || destination.lat() == null) {
            throw new IllegalArgumentException("路径起终点坐标不能为空");
        }
        List<String> parts = new ArrayList<>(6);
        parts.add(ROUTE);
        parts.add(normalizedMode);
        parts.add(point(origin));
        parts.add(point(destination));
        if ("TRANSIT".equals(normalizedMode)) {
            if (city == null || city.isBlank()) {
                throw new IllegalArgumentException("TRANSIT 路径必须提供城市");
            }
            parts.add(city.trim());
        }
        return shorten(String.join(SEPARATOR, parts));
    }

    // ---------------------------------------------------------------- 供仓储落库用的成分

    /** 起点坐标文本 {@code lng,lat}（6 位小数），供 route_cache 落库。 */
    public static String routeOrigin(MapPoint point) {
        return point == null ? EMPTY : pointOf(point);
    }

    /** 终点坐标文本 {@code lng,lat}（6 位小数），供 route_cache 落库。 */
    public static String routeDestination(MapPoint point) {
        return point == null ? EMPTY : pointOf(point);
    }

    /** 逗号分隔的类型文本，供 poi_search_cache 落库（与键内顺序一致）。 */
    public static String typesCsv(List<String> types) {
        String normalized = normalizeTypes(types);
        return EMPTY.equals(normalized) ? null : normalized;
    }

    private static String pointOf(MapPoint point) {
        return coord(point.lng()) + LIST_SEPARATOR + coord(point.lat());
    }
    // ---------------------------------------------------------------- weather / regeo

    /** 天气键：{@code weather|city|date}（本轮不实现调用，保留规范）。 */
    public static String weather(String city, String date) {
        return shorten(String.join(SEPARATOR, WEATHER, orEmpty(city), orEmpty(date)));
    }

    /** 逆地理键：{@code regeo|lng|lat}（本轮不实现调用，保留规范）。 */
    public static String regeo(Double lng, Double lat) {
        return shorten(String.join(SEPARATOR, REGEO, coord(lng), coord(lat)));
    }

    // ---------------------------------------------------------------- 规范化工具

    /** 前缀（用于判断 L2 落哪张表）。 */
    /** 数据库列 {@code cache_key} 的最大长度（V1 建表口径）。 */
    public static final int MAX_KEY_LENGTH = 128;

    /** 超长时保留的前缀长度（保证可读、可定位前缀）。 */
    private static final int SHORTEN_KEEP = 100;

    /**
     * 把超长键收敛到数据库列长度：保留前 {@value #SHORTEN_KEEP} 字符 + {@code #} + SHA-256 前 16 位。
     *
     * <p>长关键词 + 多类型 + 城市可能把键推到 200+ 字符，直接写库会因 {@code VARCHAR(128)}
     * 报 SQL 错误。哈希截断既保证不超长，也让不同长键几乎不会碰撞（2^64 空间）。
     */
    static String shorten(String key) {
        if (key == null || key.length() <= MAX_KEY_LENGTH) {
            return key;
        }
        String head = key.substring(0, SHORTEN_KEEP);
        return head + "#" + sha256Hex(key).substring(0, 16);
    }

    private static String sha256Hex(String value) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException ex) {
            // SHA-256 在所有 JVM 上必然存在；兜底截断
            return Integer.toHexString(value.hashCode());
        }
    }

    public static String prefixOf(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        int idx = key.indexOf(SEPARATOR);
        return idx < 0 ? key : key.substring(0, idx);
    }

    /**
     * 关键词规范化：先走 {@link NameUtil#normalize}（A 的统一口径），再<b>去掉全部空白</b>。
     *
     * <p>NameUtil 把连续空白压成单个半角空格，而缓存键要求更严：
     * 「陈 家 祠」与「陈家祠」在检索上是同一查询，必须落同一个键，否则命中率骤降。
     */
    static String normalizeKeyword(String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return EMPTY;
        }
        String normalized = NameUtil.normalize(keyword);
        if (normalized == null) {
            return EMPTY;
        }
        String compact = normalized.replace(" ", "");
        return compact.isEmpty() ? EMPTY : compact;
    }

    /** 类型列表：去重 + 升序 + {@code ,} 连接；空写占位符。 */
    static String normalizeTypes(List<String> types) {
        if (types == null || types.isEmpty()) {
            return EMPTY;
        }
        TreeSet<String> sorted = new TreeSet<>();
        for (String type : types) {
            if (type != null && !type.isBlank()) {
                sorted.add(type.trim());
            }
        }
        return sorted.isEmpty() ? EMPTY : String.join(LIST_SEPARATOR, sorted);
    }

    /** 坐标：round 到 6 位后固定 6 位小数；空写占位符。 */
    static String coord(Double value) {
        if (value == null) {
            return EMPTY;
        }
        return String.format(Locale.ROOT, "%.6f", GeoUtil.round(value, COORD_SCALE));
    }

    /** 点坐标：{@code lng,lat}。 */
    static String point(MapPoint point) {
        return coord(point.lng()) + LIST_SEPARATOR + coord(point.lat());
    }

    private static String orEmpty(String value) {
        return value == null || value.isBlank() ? EMPTY : value.trim();
    }
}