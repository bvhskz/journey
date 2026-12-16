package com.journey.api;

import com.journey.api.common.ApiResponse;
import com.journey.api.dto.AdminConfigResp;
import com.journey.api.dto.AdminDtos.AdminReloadResp;
import com.journey.api.dto.AdminDtos.AdminRuleStatsResp;
import com.journey.application.AdminService;
import com.journey.application.ConfigService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/**
 * 管理接口（阶段五 5.3，契约 v5.0.0）。
 *
 * <h2>安全</h2>
 * <p><b>所有方法（含 GET）都要求 {@code X-Invite-Code}</b>：
 * {@code InviteCodeFilter} 对 {@code /api/admin/**} 不做方法区分，缺头 40101、错码 40301。
 * 这一点与写接口不同——管理接口即使只读也不允许匿名访问。
 *
 * <h2>脱敏</h2>
 * <p>响应中<b>不含</b>邀请码、高德 Key、大模型 Key 的任何原值，
 * 只有 {@code inviteConfigured} / {@code configured} 布尔。
 *
 * <h2>错误码</h2>
 * <ul>
 *   <li>40001：{@code rule-stats} 日期格式非法或 {@code from > to}</li>
 *   <li>40101 / 40301：邀请码缺失 / 错误（由过滤器产生）</li>
 *   <li>50001：{@code reload} 时配置读取或校验失败（<b>旧配置保留</b>）</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/admin")
public class AdminController {

    private static final Logger log = LoggerFactory.getLogger(AdminController.class);

    private final AdminService adminService;

    public AdminController(AdminService adminService) {
        this.adminService = adminService;
    }

    /**
     * 当前生效配置（七组）。
     *
     * <p>返回的阈值/开关/上限/缓存 TTL/外部参数<b>都是真正生效的值</b>——
     * 与 {@code RuleSetOrchestrator}、{@code RepairEngine}、{@code ScoringPolicy}
     * 等消费点读的是同一份 {@code ConfigService.effective()}。
     */
    @GetMapping("/config")
    public ApiResponse<AdminConfigResp> config() {
        return ApiResponse.ok(adminService.currentConfig());
    }

    /**
     * 重载配置。
     *
     * <p>重新读取配置源 → 校验 → <b>原子切换</b>。
     * 失败时抛 {@link com.journey.application.DefaultConfigService.ConfigLoadException}，
     * 由全局异常处理映射为 50001，<b>旧配置与旧 configHash 保持不变</b>。
     *
     * <p>生效时机：下一次 validate / repair 开始时读取新配置；
     * 已开始的任务用开始时的快照；历史报告读各自 run 的快照，不受影响。
     */
    @PostMapping("/config/reload")
    public ApiResponse<AdminReloadResp> reload() {
        ConfigService.ReloadResult r = adminService.reload();
        log.info("Admin config reloaded: hash={} changed={}", r.configHash(), r.changed());
        return ApiResponse.ok(new AdminReloadResp(
                r.configHash(),
                r.rulesetVersion(),
                r.loadedAt().atZone(java.time.ZoneId.systemDefault()).toOffsetDateTime(),
                r.changed()));
    }

    /**
     * 规则命中统计。
     *
     * @param from     起始日期（含），缺省为「to 往前 6 天」即近 7 天
     * @param to       结束日期（含），缺省今天
     * @param ruleCode 规则码过滤（如 {@code R2.3}），缺省全部
     */
    @GetMapping("/rule-stats")
    public ApiResponse<AdminRuleStatsResp> ruleStats(
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String ruleCode) {
        // 收 String 再在 Service 里按契约值解析：直接把枚举挂在 @RequestParam 上时，
        // 前端按契约传 "R2.3" 会被 Spring 按枚举名(R2_3)匹配而失败（500 而非 40001）。
        return ApiResponse.ok(adminService.ruleStats(from, to, ruleCode));
    }
}