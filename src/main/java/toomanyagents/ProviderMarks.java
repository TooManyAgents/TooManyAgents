package toomanyagents;

import java.util.List;
import java.util.Map;

/** The providers drawn with a mark of their own; any other provider gets the generic "other" mark. */
public final class ProviderMarks {
    private ProviderMarks() {}

    /** Mark names in the order of the summoning rod's head layers. Textures are textures/gui/provider[_outlined]/NAME.png and item/summoning_rod/head_NAME. */
    public static final List<String> NAMES = List.of("claude", "openai", "cursor", "grok", "hermes", "pi", "opencode", "omp",
        "amp", "antigravity", "devin", "gemini", "glm", "kimi", "copilot");

    /** BB provider ids: built in, added from the ACP registry (acp-...), or from a provider plugin such as bb-plugin-antigravity. */
    private static final Map<String, String> BY_PROVIDER = Map.ofEntries(
        Map.entry("claude-code", "claude"), Map.entry("codex", "openai"), Map.entry("acp-cursor", "cursor"), Map.entry("acp-grok", "grok"),
        Map.entry("acp-hermes-agent", "hermes"), Map.entry("pi", "pi"), Map.entry("acp-opencode", "opencode"), Map.entry("acp-omp", "omp"),
        Map.entry("acp-amp-acp", "amp"), Map.entry("acp-antigravity-acp", "antigravity"), Map.entry("antigravity", "antigravity"), Map.entry("acp-devin", "devin"),
        Map.entry("acp-gemini", "gemini"), Map.entry("acp-glm-acp-agent", "glm"), Map.entry("acp-kimi", "kimi"),
        Map.entry("acp-kimi-code", "kimi"), Map.entry("acp-github-copilot-cli", "copilot"));

    /** The provider's own mark, or null. */
    public static String of(String providerId) { return BY_PROVIDER.get(providerId); }

    /** The provider's mark, or "other" for any provider without one. */
    public static String mark(String providerId) {
        String own = of(providerId);
        return own == null ? "other" : own;
    }

    /** Where a provider sorts among others: marked ones in NAMES order, then the rest. */
    public static int order(String providerId) {
        String own = of(providerId);
        return own == null ? NAMES.size() : NAMES.indexOf(own);
    }
}
