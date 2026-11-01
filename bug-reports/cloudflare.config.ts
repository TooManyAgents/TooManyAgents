import { bindings, defineConfig } from "cf/config";

export default defineConfig({
  accountId: "9eb28c0756cfc1de937fb4a2ded322f8",
  worker: {
    name: "tma-bug-reports",
    entrypoint: "./src/index.ts",
    compatibilityDate: "2026-09-20",
    // The custom domain is the only way in.
    workersDev: false,
    domains: ["reports.toomanyagents.net"],
    env: {
      DB: bindings.d1({ id: "c9e89bee-0db9-4d2c-9245-57df6445bb84", name: "tma-bug-reports" }),
      LIMIT: bindings.rateLimit({ namespace: "1001", simple: { limit: 5, period: 60 } }),
    },
  },
});
