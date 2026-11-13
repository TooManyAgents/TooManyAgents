package toomanyagents;

import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import java.util.LinkedHashSet;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;

/**
 * The server's crafting recipes as scripts read them, datapacks' included: shaped and shapeless recipes with a fixed
 * result, each ingredient as the item ids it accepts. Special recipes, and ingredients that aren't a list of items, are left out.
 */
final class ScriptRecipes {
    private ScriptRecipes() {}

    /** Server thread. Shaped: {id, result, shape: rows top first of cells [item ids] or null}; shapeless: {id, result, ingredients: [[item ids]]}. */
    static JsonArray snapshot(MinecraftServer server) {
        var result = new JsonArray();
        for (var holder : server.getRecipeManager().getAllRecipesFor(RecipeType.CRAFTING)) {
            var recipe = holder.value();
            if (recipe.isSpecial()) continue;
            var made = recipe.getResultItem(server.registryAccess());
            if (made.isEmpty()) continue;
            var row = JsonState.object("id", holder.id().toString(),
                "result", JsonState.object("item", id(made), "count", made.getCount()));
            if (recipe instanceof ShapedRecipe shaped) {
                var shape = new JsonArray();
                var ingredients = shaped.getIngredients();
                boolean listable = true;
                for (int y = 0; y < shaped.getHeight() && listable; y++) {
                    var cells = new JsonArray();
                    for (int x = 0; x < shaped.getWidth(); x++) {
                        var ingredient = ingredients.get(y * shaped.getWidth() + x);
                        if (ingredient.isEmpty()) { cells.add(JsonNull.INSTANCE); continue; }
                        var items = items(ingredient);
                        if (items == null) { listable = false; break; }
                        cells.add(items);
                    }
                    shape.add(cells);
                }
                if (!listable) continue;
                row.add("shape", shape);
            } else if (recipe instanceof ShapelessRecipe shapeless) {
                var list = new JsonArray();
                boolean listable = true;
                for (var ingredient : shapeless.getIngredients()) {
                    if (ingredient.isEmpty()) continue;
                    var items = items(ingredient);
                    if (items == null) { listable = false; break; }
                    list.add(items);
                }
                if (!listable || list.isEmpty()) continue;
                row.add("ingredients", list);
            } else continue;
            result.add(row);
        }
        return result;
    }

    /** The item ids an ingredient accepts, or null when it can't be told as items: by components, or an empty tag. */
    private static JsonArray items(Ingredient ingredient) {
        if (!ingredient.isSimple() || ingredient.hasNoItems()) return null;
        var ids = new LinkedHashSet<String>();
        for (var stack : ingredient.getItems()) ids.add(id(stack));
        var result = new JsonArray();
        ids.forEach(result::add);
        return result;
    }

    private static String id(ItemStack stack) { return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(); }
}
