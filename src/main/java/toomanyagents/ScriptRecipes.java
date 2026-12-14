package toomanyagents;

import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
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
        //? if >=1.21.2 {
        var context = net.minecraft.world.item.crafting.display.SlotDisplayContext.fromLevel(server.overworld());
        for (var holder : server.getRecipeManager().recipeMap().byType(RecipeType.CRAFTING)) {
        //?} else
        //for (var holder : server.getRecipeManager().getAllRecipesFor(RecipeType.CRAFTING)) {
            var recipe = holder.value();
            if (recipe.isSpecial()) continue;
            //? if >=1.21.2 {
            // Only shaped and shapeless recipes are kept, with the result the recipe book shows: assembling one makes it from
            // a grid, which a mod's recipe may read.
            var made = recipe instanceof ShapedRecipe || recipe instanceof ShapelessRecipe
                ? recipe.display().stream().findFirst().map(display -> display.result().resolveForFirstStack(context)).orElse(ItemStack.EMPTY)
                : ItemStack.EMPTY;
            //?} else
            //var made = recipe.getResultItem(server.registryAccess());
            if (made.isEmpty()) continue;
            var row = JsonState.object("id", /*? if >=1.21.2 {*/ holder.id().identifier().toString() /*?} else {*/ /*holder.id().toString()*//*?}*/,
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
                        var items = items(ingredient/*? if >=1.21.2 {*/.get()/*?}*/);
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
                //? if >=1.21.2 {
                for (var ingredient : shapeless.placementInfo().ingredients()) {
                //?} else
                //for (var ingredient : shapeless.getIngredients()) {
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
        var ids = new LinkedHashSet<String>();
        //? if >=1.21.2 {
        if (!ingredient.isSimple() || ingredient.isEmpty()) return null;
        ingredient.items().forEach(item -> ids.add(BuiltInRegistries.ITEM.getKey(item.value()).toString()));
        //?} else {
        /*if (!ingredient.isSimple() || ingredient.hasNoItems()) return null;
        for (var stack : ingredient.getItems()) ids.add(id(stack));
        *///?}
        var result = new JsonArray();
        ids.forEach(result::add);
        return result;
    }

    private static String id(ItemStack stack) { return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(); }
}
