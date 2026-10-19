package com.vimix.admin.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.admin.mapper.AdminCatalogDeletionMapper;
import com.vimix.admin.mapper.AdminCatalogDeletionMapper.ModelReferences;
import com.vimix.admin.mapper.AdminCatalogDeletionMapper.ModelTarget;
import com.vimix.admin.mapper.AdminCatalogDeletionMapper.PackageTarget;
import com.vimix.admin.mapper.AdminCatalogDeletionMapper.PlanReferences;
import com.vimix.admin.mapper.AdminCatalogDeletionMapper.PlanTarget;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;

class AdminCatalogDeletionServiceTest {
    private final AdminCatalogDeletionMapper mapper = mock(AdminCatalogDeletionMapper.class);
    private final AdminAuthService audit = mock(AdminAuthService.class);
    private final AdminCatalogDeletionService service = new AdminCatalogDeletionService(mapper, audit);
    private final AdminPrincipal admin = new AdminPrincipal(1, "管理员", Set.of("plans", "models"));

    private void plan(boolean base) {
        when(mapper.lockPlan(7)).thenReturn(Optional.of(new PlanTarget(7, 3, "月度会员", 2, base, true)));
        when(mapper.planReferences(7)).thenReturn(new PlanReferences(false, false, false));
    }

    private void model() {
        when(mapper.lockModel(7)).thenReturn(Optional.of(new ModelTarget(7, "image-demo", "图片模型", false)));
        when(mapper.modelReferences(7, "image-demo")).thenReturn(new ModelReferences(false, false, false, false,
                false, false, false, false));
    }

    private BusinessException conflict(Runnable action) {
        BusinessException error = assertThrows(BusinessException.class, action::run);
        assertEquals(ErrorCode.CONFLICT, error.code());
        return error;
    }

    @Test
    void permissionsAndReasonAreRequiredBeforeAnyDatabaseAccess() {
        var noPermission = new AdminPrincipal(2, "无权限", Set.of());
        assertEquals(ErrorCode.FORBIDDEN, assertThrows(BusinessException.class,
                () -> service.deletePlanVersion(noPermission, 7, "清理")).code());
        for (String reason : new String[] { null, "  ", "删".repeat(501) }) {
            assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BusinessException.class,
                    () -> service.deletePlanVersion(admin, 7, reason)).code());
            assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BusinessException.class,
                    () -> service.deletePackageVersion(admin, 7, reason)).code());
            assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BusinessException.class,
                    () -> service.deleteModel(admin, 7, reason)).code());
        }
        verifyNoInteractions(mapper, audit);
    }

    @Test
    void missingTargetsReturn404WithoutAudit() {
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BusinessException.class,
                () -> service.deletePlanVersion(admin, 7, "清理")).code());
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BusinessException.class,
                () -> service.deletePackageVersion(admin, 7, "清理")).code());
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BusinessException.class,
                () -> service.deleteModel(admin, 7, "清理")).code());
        verifyNoInteractions(audit);
    }

    @Test
    void deletingPlanOnlyDeletesTheSelectedVersionAndRecordsReason() {
        plan(false);
        when(mapper.deletePlanVersion(7)).thenReturn(1);
        service.deletePlanVersion(admin, 7, "  清理误建套餐  ");
        verify(mapper).deletePlanVersion(7);
        verify(audit).audit(1L, "PLAN_DELETE", "plan_version", "7", "清理误建套餐", "月度会员 v2");
        verify(mapper, never()).otherEnabledBaseVersions(anyLong());
    }

    @Test
    void everyPlanHistoryCategoryBlocksPhysicalDeletion() {
        plan(false);
        for (PlanReferences refs : new PlanReferences[] { new PlanReferences(true, false, false),
                new PlanReferences(false, true, false), new PlanReferences(false, false, true) }) {
            when(mapper.planReferences(7)).thenReturn(refs);
            conflict(() -> service.deletePlanVersion(admin, 7, "清理"));
        }
        verify(mapper, never()).deletePlanVersion(anyLong());
        verifyNoInteractions(audit);
    }

    @Test
    void lastEnabledBaseVersionCannotBeDeletedButUnusedOldVersionCan() {
        plan(true);
        assertTrue(conflict(() -> service.deletePlanVersion(admin, 7, "清理")).getMessage().contains("基础套餐"));
        verify(mapper, never()).deletePlanVersion(anyLong());
        when(mapper.otherEnabledBaseVersions(7)).thenReturn(1);
        when(mapper.deletePlanVersion(7)).thenReturn(1);
        service.deletePlanVersion(admin, 7, "已有替代基础版本");
        verify(mapper).deletePlanVersion(7);
    }

    @Test
    void packageOrdersOfAnyStateBlockDeletion() {
        when(mapper.lockPackage(7)).thenReturn(Optional.of(new PackageTarget(7, 3, "积分包", 2)));
        when(mapper.packageHasOrders(7)).thenReturn(true);
        assertTrue(conflict(() -> service.deletePackageVersion(admin, 7, "清理")).getMessage().contains("订单"));
        verify(mapper, never()).deletePackageVersion(anyLong());
    }

    @Test
    void unusedPackageCanBeDeletedWithAudit() {
        when(mapper.lockPackage(7)).thenReturn(Optional.of(new PackageTarget(7, 3, "积分包", 2)));
        when(mapper.deletePackageVersion(7)).thenReturn(1);
        service.deletePackageVersion(admin, 7, "误建");
        verify(audit).audit(1L, "PACKAGE_DELETE", "package_version", "7", "误建", "积分包 v2");
    }

    @Test
    void currentDefaultModelRequiresExplicitReplacement() {
        when(mapper.lockModel(7)).thenReturn(Optional.of(new ModelTarget(7, "demo", "默认模型", true)));
        assertTrue(conflict(() -> service.deleteModel(admin, 7, "清理")).getMessage().contains("先将同类型"));
        verify(mapper, never()).deleteModel(anyLong());
        verifyNoInteractions(audit);
    }

    @Test
    void everyHistoricalOrProjectModelReferenceBlocksDeletion() {
        model();
        for (int field = 0; field < 8; field++) {
            when(mapper.modelReferences(7, "image-demo")).thenReturn(new ModelReferences(field == 0, field == 1,
                    field == 2, field == 3, field == 4, field == 5, field == 6, field == 7));
            conflict(() -> service.deleteModel(admin, 7, "清理"));
        }
        verify(mapper, never()).deleteModelPreferences(anyLong());
        verify(mapper, never()).deleteModelPrices(anyLong());
        verify(mapper, never()).deleteModel(anyLong());
        verifyNoInteractions(audit);
    }

    @Test
    void unusedModelDeletesDependentConfigurationBeforeParentAndAudits() {
        model();
        when(mapper.deleteModelPreferences(7)).thenReturn(2);
        when(mapper.deleteModelPrices(7)).thenReturn(3);
        when(mapper.deleteModel(7)).thenReturn(1);
        service.deleteModel(admin, 7, "误建模型");
        var ordered = inOrder(mapper, audit);
        ordered.verify(mapper).lockModel(7);
        ordered.verify(mapper).modelReferences(7, "image-demo");
        ordered.verify(mapper).deleteModelPreferences(7);
        ordered.verify(mapper).deleteModelPrices(7);
        ordered.verify(mapper).deleteModel(7);
        ordered.verify(audit).audit(1L, "MODEL_DELETE", "model", "7", "误建模型", "图片模型；清理未使用价格 3 条、用户偏好 2 条");
    }

    @Test
    void integrityAndConcurrentLockConflictsHaveChinese409Responses() {
        plan(false);
        when(mapper.deletePlanVersion(7)).thenThrow(new DataIntegrityViolationException("private sql"));
        assertFalse(conflict(() -> service.deletePlanVersion(admin, 7, "清理")).getMessage().contains("private sql"));
        when(mapper.lockPackage(7)).thenThrow(new CannotAcquireLockException("private sql"));
        assertTrue(conflict(() -> service.deletePackageVersion(admin, 7, "清理")).getMessage().contains("正在更新"));
        model();
        when(mapper.deleteModel(7)).thenThrow(new DataIntegrityViolationException("private sql"));
        assertTrue(conflict(() -> service.deleteModel(admin, 7, "清理")).getMessage().contains("关联记录"));
        verifyNoInteractions(audit);
    }
}
