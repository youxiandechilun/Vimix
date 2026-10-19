import { onBeforeRouteLeave, onBeforeRouteUpdate } from "vue-router";
import { useBeforeUnload } from "@/composables/use-before-unload";
import { useAdmin } from "@/session";
import { createUserDetailView } from "./user-detail-state";

/** 关联列表共用同一用户详情入口；写入期间保护当前查看对象及页面。 */
export function useUserDetail() {
  const admin = useAdmin();
  const view = createUserDetailView(() => admin.can("users"));
  useBeforeUnload(() => view.busy.value);
  onBeforeRouteLeave(() => !view.busy.value);
  onBeforeRouteUpdate(() => !view.busy.value);
  return view;
}
