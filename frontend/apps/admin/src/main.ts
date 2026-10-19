import { createApp } from "vue";
import { createPinia } from "pinia";
import ElementPlus from "element-plus";
import zhCn from "element-plus/es/locale/lang/zh-cn";
import "element-plus/dist/index.css";
import App from "./App.vue";
import { router } from "./router";
import "./styles.css";
import brandMark from "@vimix/brand/mark.svg";

const favicon = document.querySelector<HTMLLinkElement>("#vimix-favicon");
if (favicon) favicon.href = brandMark;

createApp(App).use(createPinia()).use(router).use(ElementPlus, { locale: zhCn }).mount("#app");
