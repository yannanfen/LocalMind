package com.localmind.bootstrap.web;

import com.localmind.common.api.ApiResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 冒烟接口：确认服务、模块与版本已装配。
 */
@RestController
@RequestMapping("/api/system")
public class SystemController {

    private final String applicationName;
    private final String version;

    public SystemController(@Value("${spring.application.name:localmind}") String applicationName,
                            @Value("${info.app.version:dev}") String version) {
        this.applicationName = applicationName;
        this.version = version;
    }

    @GetMapping("/info")
    public ApiResponse<Map<String, String>> info() {
        return ApiResponse.ok(Map.of(
                "name", applicationName,
                "version", version,
                "modules", "common,trade,ai,admin"
        ));
    }
}
