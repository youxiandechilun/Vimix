package com.vimix.account.controller;

import com.vimix.account.model.AuthModels.Channel;
import com.vimix.account.model.UserSettingRow;
import com.vimix.account.service.AccountService;
import com.vimix.account.service.AccountService.Profile;
import com.vimix.account.service.SessionService;
import com.vimix.account.service.VerificationService.SendResult;
import com.vimix.common.auth.CurrentUser;
import com.vimix.common.web.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/me")
public class AccountController {

    public record NicknameRequest(@NotBlank @Size(max = 32) String nickname) {
    }

    public record BindCodeRequest(@NotNull Channel channel, @NotBlank String target) {
    }

    public record BindRequest(@NotNull Channel channel, @NotBlank String target, @NotBlank String code) {
    }

    public record PasswordRequest(String oldPassword, @NotBlank @Size(max = 64) String newPassword) {
    }

    private final AccountService accountService;
    private final SessionService sessionService;

    public AccountController(AccountService accountService, SessionService sessionService) {
        this.accountService = accountService;
        this.sessionService = sessionService;
    }

    @GetMapping
    public ApiResponse<Profile> profile(CurrentUser user) {
        return ApiResponse.ok(accountService.profile(user.userId()));
    }

    @PutMapping("/nickname")
    public ApiResponse<Profile> nickname(CurrentUser user, @Valid @RequestBody NicknameRequest request) {
        return ApiResponse.ok(accountService.updateNickname(user.userId(), request.nickname()));
    }

    @PostMapping("/avatar")
    public ApiResponse<Profile> avatar(CurrentUser user, @RequestParam("file") MultipartFile file) throws IOException {
        return ApiResponse.ok(accountService.updateAvatar(user.userId(), file.getInputStream()));
    }

    @PostMapping("/bindings/codes")
    public ApiResponse<SendResult> bindCode(CurrentUser user, @Valid @RequestBody BindCodeRequest request) {
        return ApiResponse.ok(accountService.sendBindCode(user.userId(), request.channel(), request.target()));
    }

    @PostMapping("/bindings")
    public ApiResponse<Profile> bind(CurrentUser user, @Valid @RequestBody BindRequest request) {
        return ApiResponse.ok(accountService.bind(user.userId(), request.channel(), request.target(), request.code()));
    }

    @DeleteMapping("/bindings/{channel}")
    public ApiResponse<Profile> unbind(CurrentUser user, @PathVariable Channel channel) {
        return ApiResponse.ok(accountService.unbind(user.userId(), channel));
    }

    @PutMapping("/password")
    public ApiResponse<Void> password(CurrentUser user, @Valid @RequestBody PasswordRequest request) {
        accountService.changePassword(user.userId(), request.oldPassword(), request.newPassword());
        return ApiResponse.ok(null);
    }

    @GetMapping("/settings")
    public ApiResponse<UserSettingRow> settings(CurrentUser user) {
        return ApiResponse.ok(accountService.settings(user.userId()));
    }

    @PutMapping("/settings")
    public ApiResponse<UserSettingRow> updateSettings(CurrentUser user, @RequestBody UserSettingRow request) {
        return ApiResponse.ok(accountService.updateSettings(user.userId(), request));
    }

    @PostMapping("/logout")
    public ApiResponse<Void> logout(HttpServletRequest request) {
        sessionService.close(token(request));
        return ApiResponse.ok(null);
    }

    @PostMapping("/logout-others")
    public ApiResponse<Void> logoutOthers(CurrentUser user, HttpServletRequest request) {
        sessionService.closeOthers(user.userId(), token(request));
        return ApiResponse.ok(null);
    }

    private static String token(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        return header == null ? "" : header.substring(Math.min(header.length(), 7)).trim();
    }
}
