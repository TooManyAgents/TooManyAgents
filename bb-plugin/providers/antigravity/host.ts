// Our plugin's host side: BB's ACP bridge runs Antigravity's `agy acp` on each machine, and its quota feeds Usage.
import { experimental_registerAcpDialect } from "@get-bb/plugin-sdk/provider-bridge/acp";
import { usage } from "./usage.js";

export { experimental_acpProviderBridge as experimental_providerBridge } from "@get-bb/plugin-sdk/provider-bridge/acp";

experimental_registerAcpDialect({
  id: "antigravity",
  maintenance: {
    loginCommand: "agy",
    installer: () => ({
      command: "/bin/sh",
      args: ["-c", "curl -fsSL https://antigravity.google/cli/install.sh | bash"],
      displayCommand: "curl -fsSL https://antigravity.google/cli/install.sh | bash",
    }),
    // Health runs often; the only sign-in check agy has is its usage report, so a missing sign-in shows in Usage.
    async readAccount() {
      return { email: null };
    },
    async readUsage() {
      return { supported: true, usage: await usage() };
    },
  },
});
