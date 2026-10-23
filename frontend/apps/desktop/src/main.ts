import { createApp } from "vue";
import { createPinia } from "pinia";
import App from "./App.vue";
import { router } from "./router";
import { initApiBase, onUnauthorized } from "./api/http";
import { useSession } from "./stores/session";
import { applyTheme, readTheme } from "./stores/theme";
import "./styles/theme.css";

applyTheme(readTheme());
await initApiBase();
const app = createApp(App);
app.use(createPinia());
app.use(router);
onUnauthorized(() => {
  useSession().clear();
  if (router.currentRoute.value.path !== "/login") void router.replace("/login");
});
app.mount("#app");
