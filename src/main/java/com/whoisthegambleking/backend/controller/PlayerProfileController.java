package com.whoisthegambleking.backend.controller;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.PlayerProfileUpdateRequest;
import com.whoisthegambleking.backend.dto.response.ApiResponse;
import com.whoisthegambleking.backend.dto.response.PlayerProfileResponse;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.service.PlayerProfileService;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/players/me")
public class PlayerProfileController {
    private final PlayerProfileService profiles;

    public PlayerProfileController(PlayerProfileService profiles) {
        this.profiles = profiles;
    }

    @GetMapping
    public ApiResponse<PlayerProfileResponse> get(@AuthenticationPrincipal PlayerPrincipal principal) {
        return ApiResponse.success(profiles.getCurrent(principal));
    }

    @PatchMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<PlayerProfileResponse> update(@AuthenticationPrincipal PlayerPrincipal principal,
                                                    @Valid @RequestBody PlayerProfileUpdateRequest body) {
        return ApiResponse.success(profiles.updateCurrent(principal, body));
    }

    @GetMapping("/avatar-options")
    public ApiResponse<List<AvatarCode>> avatarOptions(@AuthenticationPrincipal PlayerPrincipal principal) {
        return ApiResponse.success(profiles.avatarOptions(principal));
    }
}
