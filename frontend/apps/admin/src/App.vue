<script setup lang="ts">
import { useRouter } from "vue-router";
import { setUnauthorizedHandler } from "./api";
import { useAdmin } from "./session";

const admin = useAdmin();
const router = useRouter();
setUnauthorizedHandler(() => {
  admin.clear();
  void router.replace("/login");
});
</script>

<template>
  <RouterView />
</template>
