package com.vimix.admin.service;

import com.vimix.admin.mapper.AdminCatalogDeletionMapper;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 目录执行物理删除；模型历史身份与价格独立保留，不删除历史账务与任务。 */
@Service
public class AdminCatalogDeletionService {
    private final AdminCatalogDeletionMapper mapper;
    private final AdminAuthService audit;

    public AdminCatalogDeletionService(AdminCatalogDeletionMapper mapper, AdminAuthService audit) {
        this.mapper = mapper;
        this.audit = audit;
    }

    @Transactional
    public void deletePlanVersion(AdminPrincipal admin, long id, String reason) {
        admin.require("plans");
        String checkedReason = reason(reason);
        try {
            mapper.lockBasePlans();
            var target = mapper.lockPlan(id).orElseThrow(BusinessException::notFound);
            var refs = mapper.planReferences(id);
            if (refs.orders()) conflict("该套餐版本已有订单，不能删除；可停用以停止出售");
            if (refs.entitlements()) conflict("该套餐版本已有会员权益记录，不能删除；可停用以停止出售");
            if (refs.works()) conflict("该套餐版本已用于作品保留规则，不能删除；可停用以停止出售");
            if (target.isBase() && target.enabled() && mapper.otherEnabledBaseVersions(id) == 0) {
                conflict("基础套餐必须保留一个启用版本，请先新增并启用替代版本");
            }
            changed(mapper.deletePlanVersion(id));
            audit.audit(admin.adminId(), "PLAN_DELETE", "plan_version", Long.toString(id), checkedReason,
                    target.name() + " v" + target.versionNo());
        } catch (DataIntegrityViolationException ex) {
            throw new BusinessException(ErrorCode.CONFLICT, "该套餐版本仍有关联记录，不能删除，请刷新后查看");
        } catch (PessimisticLockingFailureException ex) {
            throw concurrent();
        }
    }

    @Transactional
    public void deletePackageVersion(AdminPrincipal admin, long id, String reason) {
        admin.require("plans");
        String checkedReason = reason(reason);
        try {
            var target = mapper.lockPackage(id).orElseThrow(BusinessException::notFound);
            if (mapper.packageHasOrders(id)) conflict("该积分包版本已有订单，不能删除；可停用以停止出售");
            changed(mapper.deletePackageVersion(id));
            audit.audit(admin.adminId(), "PACKAGE_DELETE", "package_version", Long.toString(id), checkedReason,
                    target.name() + " v" + target.versionNo());
        } catch (DataIntegrityViolationException ex) {
            throw new BusinessException(ErrorCode.CONFLICT, "该积分包版本仍有关联记录，不能删除，请刷新后查看");
        } catch (PessimisticLockingFailureException ex) {
            throw concurrent();
        }
    }

    @Transactional
    public void deleteModel(AdminPrincipal admin, long id, String reason) {
        admin.require("models");
        try {
            var target = mapper.lockModel(id).orElseThrow(BusinessException::notFound);
            if (mapper.modelHasActiveWork(id)) {
                conflict("该模型仍有正在执行的任务，请待任务结束后删除");
            }
            if (mapper.modelHasRecoverableUnknownWork(id)) {
                conflict("该模型有已取得供应商任务号、结果尚待核实的媒体任务，需保留原配置查询结果；请完成核实后删除");
            }
            if (mapper.modelHasUnconfirmedAgentWork(id)) {
                conflict("该模型的原 Agent 单元超时后尚未确认结束，请确认原单元结束后删除");
            }
            changed(mapper.preserveModelIdentity(id));
            int repeats = mapper.disableRepeatModels(id);
            changed(mapper.deleteModel(id));
            audit.audit(admin.adminId(), "MODEL_DELETE", "model", Long.toString(id), "管理员删除模型配置",
                    target.name() + "；保留历史账单和价格，原选择标记为不可用，停用重复配置 " + repeats + " 条");
        } catch (DataIntegrityViolationException ex) {
            throw new BusinessException(ErrorCode.CONFLICT, "该模型仍有关联记录，不能删除，请刷新后查看");
        } catch (PessimisticLockingFailureException ex) {
            throw concurrent();
        }
    }

    private static String reason(String value) {
        String result = value == null ? "" : value.strip();
        if (result.isEmpty() || result.length() > 500) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请填写 1 至 500 字的删除原因");
        }
        return result;
    }

    private static void changed(int rows) {
        if (rows != 1) conflict("该记录已发生变化，请刷新后重试");
    }

    private static void conflict(String message) { throw new BusinessException(ErrorCode.CONFLICT, message); }

    private static BusinessException concurrent() {
        return new BusinessException(ErrorCode.CONFLICT, "关联数据正在更新，请稍后刷新重试删除");
    }
}
