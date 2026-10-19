package com.vimix.creator.controller;

import com.vimix.common.auth.CurrentUser;
import com.vimix.common.web.ApiResponse;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.creator.service.SourceConnectionService;
import com.vimix.creator.service.SourceConnectionService.*;
import com.vimix.creator.service.SourceClient;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/source-accounts")
public class SourceAccountController {
    public record CreateRequest(@Size(max=64) String label) {}
    public record EditRequest(@NotBlank @Size(max=64) String label, boolean enabled) {}
    public record SessionRequest(@NotBlank @Size(max=16000) String cookie,@Size(max=300) String userAgent) {}
    public record PolicyRequest(@NotBlank String strategy,Long preferredAccountId) {}
    public record VerificationRequest(@NotBlank @Size(max=4000) String url) {}
    private final SourceConnectionService accounts;
    private final SourceClient source;
    public SourceAccountController(SourceConnectionService accounts,SourceClient source) { this.accounts=accounts; this.source=source; }

    @GetMapping public ApiResponse<AccountPool> list(CurrentUser user) { return ApiResponse.ok(accounts.accounts(user.userId())); }
    @GetMapping("/{id}") public ApiResponse<AccountView> get(CurrentUser user,@PathVariable long id) { return ApiResponse.ok(accounts.account(user.userId(),id)); }
    @PostMapping public ApiResponse<AccountView> create(CurrentUser user,@Valid @RequestBody CreateRequest body) { return ApiResponse.ok(accounts.create(user.userId(),body.label())); }
    @PutMapping("/policy") public ApiResponse<PolicyView> policy(CurrentUser user,@Valid @RequestBody PolicyRequest body) { return ApiResponse.ok(accounts.policy(user.userId(),body.strategy(),body.preferredAccountId())); }
    @PutMapping("/{id}") public ApiResponse<AccountView> edit(CurrentUser user,@PathVariable long id,@Valid @RequestBody EditRequest body) { return ApiResponse.ok(accounts.edit(user.userId(),id,body.label(),body.enabled())); }
    /** 会话只由本机 Electron 主进程交接，所有读接口均不返回凭据。 */
    @PostMapping("/{id}/session") public ApiResponse<AccountView> session(CurrentUser user,@PathVariable long id,@Valid @RequestBody SessionRequest body) { return ApiResponse.ok(accounts.saveSession(user.userId(),id,body.cookie(),body.userAgent())); }
    @PostMapping("/{id}/verification") public ApiResponse<AccountView> verification(CurrentUser user,@PathVariable long id,@Valid @RequestBody VerificationRequest body) {
        accounts.verification(user.userId(),id,body.url()); return ApiResponse.ok(accounts.account(user.userId(),id));
    }
    @PostMapping("/{id}/check") public ApiResponse<AccountView> check(CurrentUser user,@PathVariable long id) {
        try {
            var checked=source.checkSession(accounts.accountSession(user.userId(),id));
            if(checked.loggedIn()) accounts.verified(user.userId(),id);
            else throw new BusinessException(ErrorCode.SOURCE_UNAVAILABLE,"抖音未确认登录状态，请打开官方窗口重新登录");
        } catch(SourceClient.SourceFailure ex) { throw new BusinessException(ErrorCode.SOURCE_UNAVAILABLE,ex.getMessage()); }
        return ApiResponse.ok(accounts.account(user.userId(),id));
    }
    @DeleteMapping("/{id}") public ApiResponse<Void> remove(CurrentUser user,@PathVariable long id) { accounts.revoke(user.userId(),id); return ApiResponse.ok(null); }
}
