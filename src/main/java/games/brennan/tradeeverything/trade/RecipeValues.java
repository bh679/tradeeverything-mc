package games.brennan.tradeeverything.trade;

import games.brennan.tradeeverything.config.TradeEverythingConfig;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
//? if >=1.20.2
import net.minecraft.world.item.crafting.RecipeHolder;
//? if >=1.21.11 {
/*import net.minecraft.util.context.ContextMap;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.display.SlotDisplayContext;
*///?} else {
import games.brennan.tradeeverything.mixin.SmithingTransformRecipeAccessor;
import net.minecraft.core.NonNullList;
//?}
//? if <1.20.2 {
/*import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.SmithingRecipe;
*///?}
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SmithingTransformRecipe;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;

/**
 * Recipe-derived item values: a craftable item is worth its cheapest recipe —
 * the sum of its ingredients' values divided by the output count. Cheapest-
 * recipe pricing is arbitrage-free: crafting then selling never beats selling
 * the materials.
 *
 * <p>ALL values are solved up front by fixed-point iteration whenever the
 * recipe index rebuilds (world load, {@code /reload}, config reload): each
 * pass prices every recipe whose ingredients are already resolved
 * (override → previously derived → rarity for uncraftable items), keeping
 * the minimum, until stable; {@link RecipeSolver} then prices items that
 * craft into each other. Runtime lookups are a map get. A recursive
 * per-lookup derivation is deliberately avoided — without full memoisation
 * it explodes combinatorially on ingredient families like dyes/planks/wool
 * (froze the server thread for minutes on first valuation).</p>
 */
public final class RecipeValues {

    /** ingredients (as option arrays) + output count for one recipe. */
    private record IndexedRecipe(List<ItemStack[]> ingredientOptions, int resultCount) {}

    private static final Logger LOGGER = LoggerFactory.getLogger("TradeEverything");
    /** How nuggets are named, in vanilla and the mods that follow it. */
    private static final String NUGGET_SUFFIX = "_nugget";

    private static volatile RecipeManager indexedManager;
    private static volatile TradeEverythingConfig indexedConfig;
    private static volatile Map<Item, Integer> derivedValues = Map.of();
    /** result item → ingredient item → {mandatoryCount, resultCount} of its cheapest-in-that-ingredient recipe. */
    private static volatile Map<Item, Map<Item, int[]>> ingredientCounts = Map.of();

    private RecipeValues() {}

    /** Rebuilds index + value table if recipes or config changed. Cheap when unchanged. */
    public static void ensureIndexed(MinecraftServer server) {
        RecipeManager manager = server.getRecipeManager();
        TradeEverythingConfig config = TradeEverythingConfig.get();
        if (manager == indexedManager && config == indexedConfig) return;
        synchronized (RecipeValues.class) {
            if (manager == indexedManager && config == indexedConfig) return;
            long start = System.nanoTime();
            try {
                Map<Item, List<IndexedRecipe>> index = buildIndex(server, manager);
                derivedValues = solve(index);
                ingredientCounts = buildIngredientCounts(index);
                LOGGER.info("[TradeEverything] derived {} item values from {} craftable items in {} ms",
                    derivedValues.size(), index.size(), (System.nanoTime() - start) / 1_000_000);
            } catch (Throwable t) {
                // Memoize the failure too — retrying a broken index on every
                // payment-slot click would hammer the server thread and rethrow
                // inside packet handling. Rarity fallback covers valuation.
                derivedValues = Map.of();
                ingredientCounts = Map.of();
                LOGGER.error("[TradeEverything] recipe value derivation failed — using rarity fallback", t);
            }
            indexedManager = manager;
            indexedConfig = config;
        }
    }

    /** Solved value in sixteenths, or empty if the item has no priceable recipe. */
    public static OptionalInt derivedValue(Item item) {
        Integer value = derivedValues.get(item);
        return value != null ? OptionalInt.of(value) : OptionalInt.empty();
    }

    /**
     * Largest payout of {@code ingredient} for {@code inputCount} of a crafted
     * {@code result} that stays strictly cheaper than crafting them — i.e. the
     * synthetic slot must never hand back as much of an item's own material as
     * the recipe consumes. Without this, a discounted villager buy-rate can make
     * an item sell for more of its material than it takes to make (an iron block
     * paid out 13 iron ingots at a weaponsmith, yet crafts from only 9), a free
     * material printer. Empty when {@code ingredient} is not a mandatory
     * ingredient of any recipe for {@code result} (no cap applies).
     */
    public static OptionalInt maxMaterialPayout(Item result, Item ingredient, int inputCount) {
        Map<Item, int[]> perResult = ingredientCounts.get(result);
        if (perResult == null) return OptionalInt.empty();
        int[] pair = perResult.get(ingredient);
        if (pair == null) return OptionalInt.empty();
        long mandatoryCount = pair[0];
        long resultCount = pair[1];
        // Largest M with M * resultCount < inputCount * mandatoryCount, so the
        // payout is always at least one unit under the crafting cost.
        long cap = ((long) inputCount * mandatoryCount - 1) / resultCount;
        return OptionalInt.of((int) Math.max(0, cap));
    }

    private static Map<Item, List<IndexedRecipe>> buildIndex(MinecraftServer server, RecipeManager manager) {
        Map<Item, List<IndexedRecipe>> index = new HashMap<>();
        int broken = 0;
        //? if >=1.21.11 {
        /*ContextMap display = SlotDisplayContext.fromLevel(server.overworld());
        for (RecipeHolder<?> holder : manager.getRecipes()) {
            // One malformed modded recipe must not void the whole table.
            try {
                Recipe<?> recipe = holder.value();
                List<Ingredient> ingredients;
                if (recipe instanceof SmithingTransformRecipe smithing) {
                    // Netherite gear: template + base + addition, all consumed.
                    ingredients = new ArrayList<>();
                    smithing.templateIngredient().ifPresent(ingredients::add);
                    ingredients.add(smithing.baseIngredient());
                    smithing.additionIngredient().ifPresent(ingredients::add);
                } else if (recipe.getType() == RecipeType.CRAFTING) {
                    ingredients = recipe.placementInfo().ingredients();
                } else {
                    continue;
                }
                if (ingredients.isEmpty() || recipe.display().isEmpty()) continue;
                ItemStack result = recipe.display().get(0).result().resolveForFirstStack(display);
                if (result.isEmpty()) continue;
                addRecipe(index, result, ingredients);
            } catch (Throwable t) {
                broken++;
            }
        }
        *///?} else if >=1.20.2 {
        for (RecipeHolder<?> holder : manager.getAllRecipesFor(RecipeType.CRAFTING)) {
            // One malformed modded recipe must not void the whole table.
            try {
                ItemStack result = holder.value().getResultItem(server.registryAccess());
                if (result.isEmpty()) continue;
                NonNullList<Ingredient> ingredients = holder.value().getIngredients();
                if (ingredients.isEmpty()) continue;
                addRecipe(index, result, ingredients);
            } catch (Throwable t) {
                broken++;
            }
        }
        // Smithing transforms (netherite gear): template + base + addition,
        // all consumed — without these a netherite sword prices as COMMON.
        for (RecipeHolder<?> holder : manager.getAllRecipesFor(RecipeType.SMITHING)) {
            try {
                if (!(holder.value() instanceof SmithingTransformRecipe smithing)) continue;
                ItemStack result = smithing.getResultItem(server.registryAccess());
                if (result.isEmpty()) continue;
                SmithingTransformRecipeAccessor accessor = (SmithingTransformRecipeAccessor) smithing;
                addRecipe(index, result, List.of(
                    accessor.tradeeverything$template(),
                    accessor.tradeeverything$base(),
                    accessor.tradeeverything$addition()
                ));
            } catch (Throwable t) {
                broken++;
            }
        }
        //?} else {
        /*for (CraftingRecipe recipe : manager.getAllRecipesFor(RecipeType.CRAFTING)) {
            // One malformed modded recipe must not void the whole table.
            try {
                ItemStack result = recipe.getResultItem(server.registryAccess());
                if (result.isEmpty()) continue;
                NonNullList<Ingredient> ingredients = recipe.getIngredients();
                if (ingredients.isEmpty()) continue;
                addRecipe(index, result, ingredients);
            } catch (Throwable t) {
                broken++;
            }
        }
        // Smithing transforms (netherite gear): template + base + addition,
        // all consumed — without these a netherite sword prices as COMMON.
        for (SmithingRecipe recipe : manager.getAllRecipesFor(RecipeType.SMITHING)) {
            try {
                if (!(recipe instanceof SmithingTransformRecipe smithing)) continue;
                ItemStack result = smithing.getResultItem(server.registryAccess());
                if (result.isEmpty()) continue;
                SmithingTransformRecipeAccessor accessor = (SmithingTransformRecipeAccessor) smithing;
                addRecipe(index, result, List.of(
                    accessor.tradeeverything$template(),
                    accessor.tradeeverything$base(),
                    accessor.tradeeverything$addition()
                ));
            } catch (Throwable t) {
                broken++;
            }
        }
        *///?}
        if (broken > 0) {
            LOGGER.warn("[TradeEverything] skipped {} unreadable recipes during value indexing", broken);
        }
        return index;
    }

    private static void addRecipe(Map<Item, List<IndexedRecipe>> index, ItemStack result, List<Ingredient> ingredients) {
        List<ItemStack[]> options = new ArrayList<>();
        for (Ingredient ingredient : ingredients) {
            //? if >=1.21.11 {
            /*ItemStack[] items = ingredient.items().map(item -> new ItemStack(item.value())).toArray(ItemStack[]::new);
            *///?} else {
            ItemStack[] items = ingredient.getItems();
            //?}
            if (items.length > 0) options.add(items);
        }
        if (options.isEmpty()) return;
        index.computeIfAbsent(result.getItem(), k -> new ArrayList<>())
            .add(new IndexedRecipe(options, result.getCount()));
    }

    /**
     * Prices every craftable item ({@link RecipeSolver}). The result is deliberately
     * NOT floored at the item's rarity value. A floor breaks the arbitrage-free
     * property this table exists for: with planks and sticks both floored up to a
     * COMMON item's value, one log crafted into 8 sticks was worth 8 logs.
     * Sub-sixteenth precision ({@link ItemValuation#PRECISION}) is what leaves room
     * under the floor: a stick prices at a quarter of a plank, a plank at a quarter
     * of a log.
     */
    private static Map<Item, Integer> solve(Map<Item, List<IndexedRecipe>> index) {
        Map<Item, List<RecipeSolver.Recipe<Item>>> recipes = new HashMap<>();
        index.forEach((item, list) -> recipes.put(item, list.stream().map(RecipeValues::toSolverRecipe).toList()));
        return new RecipeSolver<>(recipes,
            item -> ItemValuation.overrideValue(new ItemStack(item)),
            item -> ItemValuation.rarityValue(new ItemStack(item)),
            item -> BuiltInRegistries.ITEM.getKey(item).getPath().endsWith(NUGGET_SUFFIX),
            Comparator.comparing(item -> BuiltInRegistries.ITEM.getKey(item).toString())).solve();
    }

    private static RecipeSolver.Recipe<Item> toSolverRecipe(IndexedRecipe recipe) {
        List<List<Item>> slots = recipe.ingredientOptions().stream()
            .map(options -> Arrays.stream(options).map(ItemStack::getItem).distinct().toList())
            .toList();
        return new RecipeSolver.Recipe<>(slots, recipe.resultCount());
    }

    /**
     * Per (result, ingredient), the recipe consuming the FEWEST of that
     * ingredient per output — the cheapest crafting path a player could exploit,
     * so it bounds the arbitrage-free payout. Only mandatory slots count (an
     * ingredient with alternatives can be substituted away, so it never forces
     * that material). Comparison is on the ratio {@code mandatoryCount/resultCount}.
     */
    private static Map<Item, Map<Item, int[]>> buildIngredientCounts(Map<Item, List<IndexedRecipe>> index) {
        Map<Item, Map<Item, int[]>> out = new HashMap<>();
        for (Map.Entry<Item, List<IndexedRecipe>> entry : index.entrySet()) {
            Item result = entry.getKey();
            Map<Item, int[]> perResult = new HashMap<>();
            for (IndexedRecipe recipe : entry.getValue()) {
                Map<Item, Integer> mandatory = new HashMap<>();
                for (ItemStack[] options : recipe.ingredientOptions()) {
                    Item only = soleItem(options);
                    if (only != null && only != result) mandatory.merge(only, 1, Integer::sum);
                }
                int resultCount = recipe.resultCount();
                for (Map.Entry<Item, Integer> m : mandatory.entrySet()) {
                    int mandatoryCount = m.getValue();
                    int[] current = perResult.get(m.getKey());
                    // Keep the smallest mandatoryCount/resultCount ratio (cross-multiply).
                    if (current == null
                        || (long) mandatoryCount * current[1] < (long) current[0] * resultCount) {
                        perResult.put(m.getKey(), new int[]{mandatoryCount, resultCount});
                    }
                }
            }
            if (!perResult.isEmpty()) out.put(result, Map.copyOf(perResult));
        }
        return Map.copyOf(out);
    }

    /** The single item every option in this slot resolves to, or null if the slot admits alternatives. */
    private static Item soleItem(ItemStack[] options) {
        Item first = options[0].getItem();
        for (ItemStack option : options) {
            if (option.getItem() != first) return null;
        }
        return first;
    }
}
