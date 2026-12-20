package com.whoisthegambleking.backend.controller;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.response.AdminStatisticsResponse;
import com.whoisthegambleking.backend.dto.response.ApiResponse;
import com.whoisthegambleking.backend.enums.AdminStatisticsPeriod;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.service.AdminStatisticsService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/statistics")
@PreAuthorize("hasRole('ADMIN')")
public class AdminStatisticsController {
    private static final Set<String> PARAMETERS = Set.of("period", "ruleSetId");
    private static final Pattern UUID_SHAPE = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private final AdminStatisticsService statistics;

    public AdminStatisticsController(AdminStatisticsService statistics) { this.statistics = statistics; }

    @GetMapping
    public ResponseEntity<ApiResponse<AdminStatisticsResponse>> get(@AuthenticationPrincipal PlayerPrincipal principal,
            @RequestParam(required = false) UUID ruleSetId, @RequestParam(required = false) AdminStatisticsPeriod period,
            HttpServletRequest request) {
        validateQuery(request);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(statistics.get(principal, ruleSetId, period)));
    }

    private void validateQuery(HttpServletRequest request) {
        for (var entry : request.getParameterMap().entrySet()) {
            String key = entry.getKey();
            if (!PARAMETERS.contains(key) || entry.getValue().length != 1) throw new AppException(ErrorCode.INVALID_FILTER);
            String value = entry.getValue()[0];
            boolean uuid = key.equals("ruleSetId");
            if (value.isBlank() || !value.equals(value.strip()) || value.length() > (uuid ? 36 : 8)
                    || (uuid && !UUID_SHAPE.matcher(value).matches())) {
                throw new AppException(ErrorCode.INVALID_FILTER);
            }
        }
    }
}
