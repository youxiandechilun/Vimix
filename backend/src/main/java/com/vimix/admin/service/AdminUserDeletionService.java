package com.vimix.admin.service;

import com.vimix.admin.mapper.AdminUserDeletionMapper;
import com.vimix.admin.mapper.AdminUserDeletionMapper.References;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** 删除未产生业务历史的用户；订单、财务与创作记录必须保留。 */
@Service
public class AdminUserDeletionService {
    private static final Logger log = LoggerFactory.getLogger(AdminUserDeletionService.class);
    private final AdminUserDeletionMapper mapper;
    private final AdminAuthService audit;
    private final TransactionTemplate transactions;

    public AdminUserDeletionService(AdminUserDeletionMapper mapper, AdminAuthService audit,
            TransactionTemplate transactions) {
        this.mapper = mapper;
        this.audit = audit;
        this.transactions = transactions;
    }

    public void delete(AdminPrincipal admin, long userId, String reason) {
        admin.require("users");
        if (userId <= 0) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请选择要删除的用户");
        }
        if (reason == null || reason.isBlank() || reason.length() > 500) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请填写删除原因（500 字以内）");
        }
        try {
            transactions.executeWithoutResult(status -> {
                mapper.lockUser(userId).orElseThrow(BusinessException::notFound);
                var account = mapper.lockCreditAccount(userId);
                List<String> blockers = blockers(mapper.references(userId));
                if (account.isPresent() && account.get().hasFunds()) {
                    blockers.add("积分余额、预占或冻结资金");
                }
                if (!blockers.isEmpty()) {
                    throw new BusinessException(ErrorCode.CONFLICT, "该用户存在" + String.join("、", blockers)
                            + "，无法删除。请先处理可清理的关联数据；订单、账本和计费历史需保留，可改为停用用户。");
                }
                if (account.isPresent() && mapper.deleteEmptyCreditAccount(userId) != 1) {
                    throw changed();
                }
                mapper.deleteSourcePolicy(userId);
                mapper.deleteSourceConnections(userId);
                mapper.deleteVerificationCodes(userId);
                mapper.deleteNotifications(userId);
                mapper.deleteCreatorTags(userId);
                // 登录会话、通用设置及模型偏好由已有外键在同一事务级联清理。
                if (mapper.deleteUser(userId) != 1) {
                    throw changed();
                }
                audit.audit(admin.adminId(), "USER_DELETE", "user", String.valueOf(userId), reason.trim(),
                        "物理删除用户及专属登录设置；无订单、财务或创作历史");
            });
        } catch (DataIntegrityViolationException | ConcurrencyFailureException ex) {
            log.warn("用户删除事务未完成 userId={} type={}", userId, ex.getClass().getSimpleName());
            throw changed();
        }
    }

    private static List<String> blockers(References references) {
        List<String> result = new ArrayList<>();
        if (references.orders()) result.add("订单记录");
        if (references.membership()) result.add("会员权益记录");
        if (references.creditHistory()) result.add("积分批次或账本记录");
        if (references.billing()) result.add("计费使用记录");
        if (references.works()) result.add("作品、创作项目或任务记录");
        if (references.materials()) result.add("素材、文件或上传记录");
        if (references.references()) result.add("博主、参考视频或同步记录");
        return result;
    }

    private static BusinessException changed() {
        return new BusinessException(ErrorCode.CONFLICT,
                "删除未完成，用户关联数据可能已发生变化。请刷新后重试；存在需保留的业务记录时可停用用户。");
    }
}
