package toomanyagents.ui;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import toomanyagents.TooManyAgentsClientSettings;

/**
 * The models and efforts the summoning bow charges through, up to eight per provider and the same in every world. A
 * provider has none until you add them, and a bow without any summons what BB would choose. A model without efforts is
 * one slot with a blank effort.
 */
final class BowSlots {
    static final int MOST = 8;

    /** One slot: what it spawns and how it reads. */
    record Slot(String model, String effort, String modelLabel) {
        String label() { return effort.isEmpty() ? modelLabel : modelLabel + " " + effort; }
    }

    /**
     * A catalog model: how it reads, its efforts lowest first (none for a model without them), the one it starts on, and
     * whether BB knows its efforts yet.
     */
    record Model(String label, List<String> efforts, String usual, boolean known) {
        /** What a slot's effort can be: one of these, or blank for a model without any. */
        List<String> choices() { return efforts.isEmpty() ? List.of("") : efforts; }
        /** Whether a slot can have this effort. One BB hasn't looked up yet keeps whatever was chosen for it. */
        boolean offers(String effort) { return !known || choices().contains(effort); }
    }

    private BowSlots() {}

    /** The provider's models in its catalog's order. */
    static Map<String, Model> models(JsonObject catalog) {
        var result = new LinkedHashMap<String, Model>();
        for (var item : AgentModels.array(catalog, "models")) {
            var model = item.getAsJsonObject();
            var efforts = new ArrayList<String>();
            for (var effort : AgentModels.array(model, "supportedReasoningEfforts")) efforts.add(AgentModels.text(effort.getAsJsonObject(), "reasoningEffort"));
            String id = AgentModels.text(model, "model"), label = AgentModels.text(model, "displayName");
            String usual = AgentModels.text(model, "defaultReasoningEffort");
            boolean known = !"unknown".equals(AgentModels.text(model, "reasoningDiscovery"));
            if (!id.isBlank()) result.put(id, new Model(label.isBlank() ? id : label, efforts, efforts.isEmpty() ? "" : efforts.contains(usual) ? usual : efforts.getFirst(), known));
        }
        return result;
    }

    /** The provider's slots in order. One set to a model the catalog no longer offers drops out. */
    static List<Slot> of(String providerId, JsonObject catalog) {
        var models = models(catalog);
        var slots = new ArrayList<Slot>();
        for (var saved : TooManyAgentsClientSettings.get().bowSlots(providerId))
            if (saved instanceof JsonObject chosen && slots.size() < MOST) {
                var slot = slot(models, AgentModels.text(chosen, "model"), AgentModels.text(chosen, "effort"));
                if (slot != null) slots.add(slot);
            }
        return slots;
    }

    static void set(String providerId, JsonObject catalog, int index, String model, String effort) {
        var slots = of(providerId, catalog);
        var slot = slot(models(catalog), model, effort);
        if (slot != null && index < slots.size()) slots.set(index, slot);
        save(providerId, slots);
    }

    /** Adds the first of the provider's models and efforts that isn't a slot yet, starting from its default model at its usual effort. */
    static void add(String providerId, JsonObject catalog) {
        var slots = of(providerId, catalog);
        if (slots.size() >= MOST) return;
        var models = models(catalog);
        var order = new ArrayList<String>(models.keySet());
        String first = AgentModels.defaultModel(catalog);
        if (order.remove(first)) order.addFirst(first);
        for (String model : order)
            for (String effort : model.equals(first) ? usualFirst(models.get(model)) : models.get(model).choices())
                if (slots.stream().noneMatch(slot -> slot.model().equals(model) && slot.effort().equals(effort))) {
                    slots.add(slot(models, model, effort));
                    save(providerId, slots);
                    return;
                }
    }

    static void remove(String providerId, JsonObject catalog, int index) {
        var slots = of(providerId, catalog);
        if (index < slots.size()) slots.remove(index);
        save(providerId, slots);
    }

    private static void save(String providerId, List<Slot> slots) {
        var saved = new JsonArray();
        for (var slot : slots) {
            var chosen = new JsonObject();
            chosen.addProperty("model", slot.model());
            chosen.addProperty("effort", slot.effort());
            saved.add(chosen);
        }
        TooManyAgentsClientSettings.get().setBowSlots(providerId, saved);
    }

    private static List<String> usualFirst(Model model) {
        var efforts = new ArrayList<String>(model.choices());
        if (efforts.remove(model.usual())) efforts.addFirst(model.usual());
        return efforts;
    }

    private static Slot slot(Map<String, Model> models, String model, String effort) {
        var offered = models.get(model);
        return offered == null || !offered.offers(effort) ? null : new Slot(model, effort, offered.label());
    }
}
