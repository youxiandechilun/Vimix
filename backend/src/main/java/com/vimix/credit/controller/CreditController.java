package com.vimix.credit.controller;

import com.vimix.common.auth.CurrentUser;
import com.vimix.common.web.ApiResponse;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.PageResult;
import com.vimix.credit.model.CreditModels.LedgerRow;
import com.vimix.credit.model.OrderRows.OrderRow;
import com.vimix.credit.model.OrderRows.PackageRow;
import com.vimix.credit.service.CreditAccountService;
import com.vimix.credit.service.CreditAccountService.CreditSummary;
import com.vimix.credit.service.OrderService;
import com.vimix.credit.service.OrderService.PaymentStatus;
import com.vimix.credit.service.PaymentCallbackService;
import com.vimix.credit.service.PaymentCallbackService.CallbackPayload;
import com.vimix.credit.service.PaymentCallbackService.CallbackResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 积分余额、流水、积分包与订单。到账以服务端回调为准，客户端轮询订单状态。 */
@RestController
@RequestMapping("/api/v1")
public class CreditController {

    public record CreditOverview(CreditSummary summary, List<PackageRow> packages, PaymentStatus payment,
            List<OrderRow> recentOrders) {
    }

    public record OrderRequest(@NotNull Long skuVersionId, @Size(max = 200) String returnContext) {
    }

    private final CreditAccountService creditAccountService;
    private final OrderService orderService;
    private final PaymentCallbackService callbackService;

    public CreditController(CreditAccountService creditAccountService, OrderService orderService,
            PaymentCallbackService callbackService) {
        this.creditAccountService = creditAccountService;
        this.orderService = orderService;
        this.callbackService = callbackService;
    }

    @GetMapping("/credits")
    public ApiResponse<CreditOverview> overview(CurrentUser user) {
        return ApiResponse.ok(new CreditOverview(creditAccountService.summary(user.userId()), orderService.packages(),
                orderService.paymentStatus(), orderService.recent(user.userId())));
    }

    @GetMapping("/credits/ledger")
    public ApiResponse<PageResult<LedgerRow>> ledger(CurrentUser user, @RequestParam(required = false) List<String> types,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResponse.ok(creditAccountService.ledger(user.userId(), types, page, pageSize));
    }

    @PostMapping("/orders/credit-package")
    public ApiResponse<OrderRow> buyPackage(CurrentUser user, @Valid @RequestBody OrderRequest request) {
        return ApiResponse.ok(orderService.createPackageOrder(user.userId(), request.skuVersionId(), request.returnContext()));
    }

    @PostMapping("/orders/membership")
    public ApiResponse<OrderRow> buyMembership(CurrentUser user, @Valid @RequestBody OrderRequest request) {
        return ApiResponse.ok(orderService.createMembershipOrder(user.userId(), request.skuVersionId(), request.returnContext()));
    }

    @GetMapping("/orders/{orderNo}")
    public ApiResponse<OrderRow> order(CurrentUser user, @PathVariable String orderNo) {
        return ApiResponse.ok(orderService.refresh(user.userId(), orderNo));
    }

    public record PayRequest(@NotNull @Size(max = 16) String type) {
    }

    /** 易支付：返回跳转支付地址，由客户端在系统浏览器打开；到账以服务端回调或主动查询为准。 */
    @PostMapping("/orders/{orderNo}/pay")
    public ApiResponse<OrderService.PayStart> pay(CurrentUser user, @PathVariable String orderNo,
            @Valid @RequestBody PayRequest request) {
        return ApiResponse.ok(orderService.startPayment(user.userId(), orderNo, request.type()));
    }

    /** 易支付异步通知（公开路径，GET／POST 均可，必须验签）；按协议应答纯文本 success／fail。 */
    @RequestMapping(value = "/payments/callback/epay/notify", method = {RequestMethod.GET, RequestMethod.POST},
            produces = MediaType.TEXT_PLAIN_VALUE)
    public String epayNotify(@RequestParam Map<String, String> params) {
        try {
            callbackService.handleEpay(OrderService.CHANNEL, params);
            return "success";
        } catch (BusinessException ex) {
            return "fail";
        }
    }

    /** 开发沙箱支付：仅 local 环境，生成签名回调并走真实回调处理路径。 */
    @PostMapping("/orders/{orderNo}/dev-sandbox-pay")
    public ApiResponse<CallbackResult> devPay(CurrentUser user, @PathVariable String orderNo) {
        OrderRow order = orderService.order(user.userId(), orderNo);
        orderService.markPaying(user.userId(), orderNo);
        CallbackPayload payload = callbackService.devSandboxPayload(order);
        return ApiResponse.ok(callbackService.handle(OrderService.CHANNEL, payload));
    }

    /** 支付平台回调入口（公开路径，必须验签）。 */
    @PostMapping("/payments/callback/{channel}")
    public ApiResponse<CallbackResult> callback(@PathVariable String channel, @RequestBody CallbackPayload payload) {
        return ApiResponse.ok(callbackService.handle(channel, payload));
    }
}
