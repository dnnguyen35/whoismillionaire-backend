package com.whoisthegambleking.backend.controller;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.AccountStatusRequest;
import com.whoisthegambleking.backend.dto.response.AccountStatusResponse;
import com.whoisthegambleking.backend.dto.response.ApiResponse;
import com.whoisthegambleking.backend.service.AccountAdministrationService;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import java.util.UUID;

@RestController
public class AccountAdministrationController {
    private final AccountAdministrationService accounts;
    public AccountAdministrationController(AccountAdministrationService accounts) { this.accounts = accounts; }

    @PatchMapping(value = "/api/admin/accounts/{accountId}/status", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<AccountStatusResponse> changeStatus(@AuthenticationPrincipal PlayerPrincipal principal,
            @PathVariable UUID accountId, @Valid @RequestBody AccountStatusRequest body) {
        return ApiResponse.success(accounts.changeStatus(principal, accountId, body.status()));
    }
}
