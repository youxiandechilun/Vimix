package com.vimix.membership.controller;

import com.vimix.asset.service.CapacityService;
import com.vimix.asset.service.CapacityService.Usage;
import com.vimix.common.auth.CurrentUser;
import com.vimix.common.web.ApiResponse;
import com.vimix.membership.model.MembershipRows.CycleRow;
import com.vimix.membership.model.MembershipRows.EntitlementRow;
import com.vimix.membership.model.MembershipRows.PlanVersionRow;
import com.vimix.membership.service.MembershipService;
import com.vimix.membership.service.MembershipService.Effective;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/membership")
public class MembershipController {

    public record MembershipView(PlanVersionRow plan, EntitlementRow entitlement, EntitlementRow queued,
            List<CycleRow> cycles, Usage usage, List<PlanVersionRow> plans) {
    }

    private final MembershipService membershipService;
    private final CapacityService capacityService;

    public MembershipController(MembershipService membershipService, CapacityService capacityService) {
        this.membershipService = membershipService;
        this.capacityService = capacityService;
    }

    @GetMapping
    public ApiResponse<MembershipView> current(CurrentUser user) {
        Effective effective = membershipService.effective(user.userId());
        List<CycleRow> cycles = effective.isMember() ? membershipService.cycles(effective.entitlement().id()) : List.of();
        return ApiResponse.ok(new MembershipView(effective.plan(), effective.entitlement(), effective.queued(), cycles,
                capacityService.usage(user.userId()), membershipService.purchasablePlans()));
    }
}
