package com.vimix.credit.service;

import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.credit.mapper.OrderMapper;
import com.vimix.credit.model.OrderRows.OrderRow;
import com.vimix.credit.model.OrderRows.PackageRow;
import com.vimix.credit.model.OrderRows.PaymentChannelRow;
import com.vimix.membership.model.MembershipRows.PlanVersionRow;
import com.vimix.membership.service.MembershipService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 积分包与会员下单；到账只由已验签的支付回调完成，前端返回不算到账。 */
@Service
public class OrderService {

    public static final String CHANNEL = "ONLINE";
    private static final DateTimeFormatter ORDER_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(ZoneOffset.UTC);

    /** provider：DEV_SANDBOX／EPAY；payTypes 为可选支付方式（易支付）。 */
    public record PaymentStatus(boolean available, boolean devSandbox, String reason, String provider, List<String> payTypes) {
    }

    public record PayStart(String orderNo, String payUrl) {
    }

    private final OrderMapper mapper;
    private final MembershipService membershipService;
    private final VimixProperties properties;
    private final Clock clock;
    private final EpayService epay;
    private final PaymentCallbackService callbacks;
    private final java.util.Map<String, Instant> lastQuery = new java.util.concurrent.ConcurrentHashMap<>();

    public OrderService(OrderMapper mapper, MembershipService membershipService, VimixProperties properties, Clock clock,
            EpayService epay, PaymentCallbackService callbacks) {
        this.epay = epay;
        this.callbacks = callbacks;
        this.mapper = mapper;
        this.membershipService = membershipService;
        this.properties = properties;
        this.clock = clock;
    }

    public List<PackageRow> packages() {
        return mapper.currentPackages();
    }

    public PaymentStatus paymentStatus() {
        PaymentChannelRow channel = mapper.channel(CHANNEL).orElse(null);
        if (channel == null || !channel.active()) {
            return new PaymentStatus(false, false, "支付通道未配置，暂不能在线购买", null, List.of());
        }
        if (channel.isDevSandbox() && !properties.isLocal()) {
            return new PaymentStatus(false, false, "开发沙箱通道仅限本机环境", null, List.of());
        }
        if (channel.isEpay()) {
            try {
                epay.requireConfigured(channel);
                return new PaymentStatus(true, false, null, "EPAY", epay.payTypes(channel));
            } catch (BusinessException ex) {
                return new PaymentStatus(false, false, "支付配置暂不可用，请联系管理员", "EPAY", List.of());
            }
        }
        return new PaymentStatus(true, channel.isDevSandbox(), null, channel.provider(), List.of());
    }

    @Transactional
    public OrderRow createPackageOrder(long userId, long packageVersionId, String returnContext) {
        PaymentChannelRow channel = requireChannel();
        PackageRow pkg = mapper.packageVersion(packageVersionId).filter(PackageRow::enabled)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "积分包不存在或已下架"));
        return insert(userId, "CREDIT_PACKAGE", pkg.id(), pkg.name(), pkg.priceMinor(), pkg.currency(),
                pkg.creditMicro(), channel, returnContext);
    }

    @Transactional
    public OrderRow createMembershipOrder(long userId, long planVersionId, String returnContext) {
        PaymentChannelRow channel = requireChannel();
        PlanVersionRow plan = membershipService.planVersion(planVersionId);
        if (plan.isBase() || !plan.purchasable() || !plan.enabled()) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "该会员套餐不可购买");
        }
        return insert(userId, "MEMBERSHIP", plan.id(), plan.planName(), plan.priceMinor(), plan.currency(), 0,
                channel, returnContext);
    }

    public OrderRow order(long userId, String orderNo) {
        return mapper.byOrderNo(orderNo).filter(o -> o.userId() == userId).orElseThrow(BusinessException::notFound);
    }

    public List<OrderRow> recent(long userId) {
        return mapper.recent(userId, 20);
    }

    @Transactional
    public void markPaying(long userId, String orderNo) {
        OrderRow order = order(userId, orderNo);
        mapper.transition(order.id(), "CREATED", "PAYING", null, null, null, clock.instant());
    }

    /** 发起易支付：生成跳转地址并标记支付中；客户端在系统浏览器打开并轮询订单。 */
    @Transactional
    public PayStart startPayment(long userId, String orderNo, String type) {
        OrderRow order = order(userId, orderNo);
        if (!List.of("CREATED", "PAYING").contains(order.status())) {
            throw new BusinessException(ErrorCode.CONFLICT, "订单已结束，请重新下单");
        }
        PaymentChannelRow channel = requireChannel();
        if (!channel.isEpay()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "当前支付通道不需要跳转支付");
        }
        String url = epay.payUrl(channel, order, type);
        mapper.transition(order.id(), "CREATED", "PAYING", null, null, null, clock.instant());
        return new PayStart(order.orderNo(), url);
    }

    /** 查询订单时顺带向易支付确认（同一订单最多每 5 秒一次），无公网回调时也能到账。 */
    public OrderRow refresh(long userId, String orderNo) {
        OrderRow order = order(userId, orderNo);
        if (!order.isDev() && List.of("CREATED", "PAYING", "CLOSED").contains(order.status())) {
            Instant now = clock.instant();
            Instant last = lastQuery.get(orderNo);
            if (last == null || last.plusSeconds(5).isBefore(now)) {
                lastQuery.put(orderNo, now);
                try {
                    callbacks.confirmByQuery(CHANNEL, orderNo);
                } catch (BusinessException ex) {
                    // 查询核对失败（如金额不符）已记入回调日志，订单保持原状
                }
                order = order(userId, orderNo);
            }
        }
        return order;
    }

    /** 后台定时确认近 3 小时未到账的易支付订单。 */
    @Scheduled(fixedDelay = 120_000L, initialDelay = 90_000L)
    public void confirmPendingPayments() {
        PaymentChannelRow channel = mapper.channel(CHANNEL).filter(c -> c.active() && c.isEpay()).orElse(null);
        if (channel == null) {
            return;
        }
        for (OrderRow o : mapper.pendingForQuery(CHANNEL, channel.merchantId(), clock.instant().minus(Duration.ofHours(3)), 50)) {
            try {
                callbacks.confirmByQuery(CHANNEL, o.orderNo());
            } catch (BusinessException ex) {
                // 已记入回调日志，交由对账处理
            }
        }
        if (lastQuery.size() > 5000) {
            lastQuery.clear();
        }
    }

    @Scheduled(fixedDelay = 60_000L, initialDelay = 45_000L)
    public void closeExpiredOrders() {
        mapper.closeExpired(clock.instant());
    }

    private PaymentChannelRow requireChannel() {
        PaymentStatus status = paymentStatus();
        if (!status.available()) {
            throw new BusinessException(ErrorCode.PAYMENT_UNCONFIGURED, status.reason());
        }
        return mapper.channel(CHANNEL).orElseThrow();
    }

    private OrderRow insert(long userId, String type, long skuVersionId, String skuName, long amountMinor,
            String currency, long creditMicro, PaymentChannelRow channel, String returnContext) {
        Instant now = clock.instant();
        String orderNo = "VX" + ORDER_TIME.format(now) + String.format("%06d", ThreadLocalRandom.current().nextInt(1_000_000));
        String context = returnContext == null ? null : returnContext.substring(0, Math.min(returnContext.length(), 200));
        OrderRow draft = new OrderRow(0, orderNo, userId, type, skuVersionId, skuName, amountMinor, currency, creditMicro,
                CHANNEL, channel.merchantId(), null, "CREATED", context, channel.isDevSandbox(),
                now.plus(Duration.ofMinutes(30)), null, null, now);
        mapper.insert(new GeneratedId(), draft, now);
        return mapper.byOrderNo(orderNo).orElseThrow();
    }
}
