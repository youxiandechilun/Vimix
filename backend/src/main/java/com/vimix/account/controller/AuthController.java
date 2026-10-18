package com.vimix.account.controller;

import com.vimix.account.model.AuthModels.Channel;
import com.vimix.account.model.AuthModels.Purpose;
import com.vimix.account.service.AuthService;
import com.vimix.account.service.AuthService.AuthOptions;
import com.vimix.account.service.AuthService.LoginResult;
import com.vimix.account.service.VerificationService.SendResult;
import com.vimix.common.web.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 公开的注册、登录、找回接口（不需要登录）。 */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    public record SendCodeRequest(@NotNull Channel channel, @NotBlank @Size(max = 190) String target,
            @NotNull Purpose purpose) {
    }

    public record PasswordRegisterRequest(@NotBlank @Size(max = 32) String accountName,
            @NotBlank @Size(max = 64) String password, @Size(max = 32) String nickname) {
    }

    public record CodeRegisterRequest(@NotNull Channel channel, @NotBlank String target, @NotBlank String code,
            @Size(max = 64) String password, @Size(max = 32) String nickname) {
    }

    public record PasswordLoginRequest(@NotBlank @Size(max = 190) String identifier,
            @NotBlank @Size(max = 64) String password) {
    }

    public record CodeLoginRequest(@NotNull Channel channel, @NotBlank String target, @NotBlank String code) {
    }

    public record RecoverRequest(@NotNull Channel channel, @NotBlank String target, @NotBlank String code,
            @NotBlank @Size(max = 64) String newPassword) {
    }

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @GetMapping("/options")
    public ApiResponse<AuthOptions> options() {
        return ApiResponse.ok(authService.options());
    }

    @PostMapping("/codes")
    public ApiResponse<SendResult> sendCode(@Valid @RequestBody SendCodeRequest request) {
        return ApiResponse.ok(authService.sendCode(request.channel(), request.target(), request.purpose()));
    }

    @PostMapping("/register/password")
    public ApiResponse<LoginResult> registerPassword(@Valid @RequestBody PasswordRegisterRequest request) {
        return ApiResponse.ok(authService.registerPassword(request.accountName(), request.password(), request.nickname()));
    }

    @PostMapping("/register/code")
    public ApiResponse<LoginResult> registerCode(@Valid @RequestBody CodeRegisterRequest request) {
        return ApiResponse.ok(authService.registerWithCode(request.channel(), request.target(), request.code(),
                request.password(), request.nickname()));
    }

    @PostMapping("/login/password")
    public ApiResponse<LoginResult> loginPassword(@Valid @RequestBody PasswordLoginRequest request) {
        return ApiResponse.ok(authService.loginPassword(request.identifier(), request.password()));
    }

    @PostMapping("/login/code")
    public ApiResponse<LoginResult> loginCode(@Valid @RequestBody CodeLoginRequest request) {
        return ApiResponse.ok(authService.loginWithCode(request.channel(), request.target(), request.code()));
    }

    @PostMapping("/recover")
    public ApiResponse<Void> recover(@Valid @RequestBody RecoverRequest request) {
        authService.recover(request.channel(), request.target(), request.code(), request.newPassword());
        return ApiResponse.ok(null);
    }
}
