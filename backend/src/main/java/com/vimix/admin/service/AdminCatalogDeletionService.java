package com.vimix.admin.service;

import com.vimix.admin.mapper.AdminCatalogDeletionMapper;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 只物理删除未被业务记录引用的目录条目，不改写历史订单、权益或计费数据。 */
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
        String checkedReason = reason(reason);
        try {
            var target = mapper.lockModel(id).orElseThrow(BusinessException::notFound);
            if (target.isDefault()) conflict("该模型是当前默认模型，请先将同类型的其他可用模型设为默认，再删除");
            var refs = mapper.modelReferences(id, target.code());
            if (refs.authorizations() || refs.usages() || refs.media()) {
                conflict("该模型已有计费或使用记录，不能删除；可停用以停止新的使用");
            }
            if (refs.tasks() || refs.steps() || refs.analyses()) {
                conflict("该模型已有任务或分析记录，不能删除；可停用以停止新的使用");
            }
            if (refs.projects()) conflict("有创作项目仍在使用该模型，请先在项目中更换模型，再删除");
            if (refs.repeats()) conflict("有重复任务配置仍在使用该模型，请先更换配置中的模型，再删除");
            int preferences = mapper.deleteModelPreferences(id);
            int prices = mapper.deleteModelPrices(id);
            changed(mapper.deleteModel(id));
            audit.audit(admin.adminId(), "MODEL_DELETE", "model", Long.toString(id), checkedReason,
                    target.name() + "；清理未使用价格 " + prices + " 条、用户偏好 " + preferences + " 条");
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
