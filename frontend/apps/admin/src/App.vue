<script setup lang="ts">
import { useRouter } from "vue-router";
import { onMounted, onScopeDispose } from "vue";
import { setUnauthorizedHandler } from "./api";
import { useAdmin } from "./session";
import { TOKEN_KEY } from "./http/token";
import AdminPageView from "./components/AdminPageView.vue";

const admin = useAdmin();
const router = useRouter();
setUnauthorizedHandler(() => {
  const redirect = router.currentRoute.value.fullPath;
  admin.clear();
  if (router.currentRoute.value.path !== "/login") void router.replace({ path: "/login", query: { redirect } });
});

function synchronizeSession(event: StorageEvent): void {
  if (event.storageArea !== localStorage || (event.key !== TOKEN_KEY && event.key !== null)) return;
  if (!admin.synchronizeToken()) return;
  if (!admin.token) {
    const redirect = router.currentRoute.value.fullPath;
    void router.replace({ path: "/login", query: { redirect } });
  } else if (router.currentRoute.value.path === "/login") {
    void router.replace("/");
  }
}
onMounted(() => window.addEventListener("storage", synchronizeSession));
onScopeDispose(() => window.removeEventListener("storage", synchronizeSession));
</script>

<template>
  <el-config-provider :dialog="{ transition: { name: 'admin-fade', duration: { enter: 180, leave: 120 } } }">
    <AdminPageView top-level />
  </el-config-provider>
</template>
