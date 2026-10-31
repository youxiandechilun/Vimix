import { fileURLToPath, URL } from "node:url";
import { defineConfig } from "vite";
import vue from "@vitejs/plugin-vue";

export default defineConfig({
  base: "./",
  plugins: [vue()],
  resolve: { alias: { "@": fileURLToPath(new URL("./src", import.meta.url)) } },
  server: { host: "127.0.0.1" },
  build: { outDir: "dist", emptyOutDir: true, target: "esnext", chunkSizeWarningLimit: 900,
    rollupOptions: { output: { onlyExplicitManualChunks: true, manualChunks(id) {
      // Original pure engines change separately from UI; retain their browser cache across interface updates.
      const path = id.replace(/\\/g, "/");
      if (path.includes("/src/creation/") && path.endsWith(".js")) return "studio-engines";
    } } },
  },
  esbuild: { target: "esnext" },
});
