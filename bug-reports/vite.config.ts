import { defineConfig } from "vite";
import { cloudflare } from "@cloudflare/vite-plugin";

export default defineConfig({
  plugins: [cloudflare({ inspectorPort: false })],
  server: { host: "127.0.0.1" },
});
