package games.brennan.tradeeverything.trade;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecipeSolverTest {

    /** A common item, in the solver's 256ths of an emerald. */
    private static final int COMMON = 16;

    private record Made(String result, RecipeSolver.Recipe<String> recipe) {}

    /** {@code count} × {@code result} from {@code slots}; "a|b" is a slot taking either. */
    private static Made made(int count, String result, String... slots) {
        List<List<String>> options = new ArrayList<>();
        for (String slot : slots) options.add(List.of(slot.split("\\|")));
        return new Made(result, new RecipeSolver.Recipe<>(options, count));
    }

    private static String[] nine(String item) {
        return Collections.nCopies(9, item).toArray(String[]::new);
    }

    private static Map<String, Integer> solve(Map<String, Integer> overrides, List<Made> recipes) {
        Map<String, List<RecipeSolver.Recipe<String>>> index = new LinkedHashMap<>();
        for (Made m : recipes) index.computeIfAbsent(m.result(), k -> new ArrayList<>()).add(m.recipe());
        return new RecipeSolver<String>(index,
            item -> overrides.containsKey(item) ? OptionalInt.of(overrides.get(item)) : OptionalInt.empty(),
            item -> COMMON, item -> item.endsWith("_nugget"), Comparator.naturalOrder()).solve();
    }

    private static Map<String, Integer> solve(Made... recipes) {
        return solve(Map.of(), List.of(recipes));
    }

    @Test
    void plainRecipesPriceAtTheirIngredients() {
        Map<String, Integer> v = solve(made(4, "planks", "log"), made(4, "stick", "planks", "planks"));
        assertEquals(4, v.get("planks"));
        assertEquals(2, v.get("stick"));
    }

    @Test
    void torchesCostAQuarterOfTheirCoal() {
        Map<String, Integer> v = solve(Map.of("stick", 2), List.of(
            made(1, "coal_block", nine("coal")), made(9, "coal", "coal_block"),
            made(1, "charcoal_block", nine("charcoal")), made(9, "charcoal", "charcoal_block"),
            made(4, "torch", "coal|charcoal", "stick")));
        assertEquals(COMMON, v.get("coal"));
        assertEquals(COMMON, v.get("coal_block"), "capped at the flat price, not nine coal");
        assertEquals(4, v.get("torch"));
    }

    @Test
    void planksFromALogThatCraftsIntoBark() {
        Map<String, Integer> v = solve(
            made(3, "bark", "log", "log", "log", "log"), made(4, "log", "bark", "bark", "bark"),
            made(4, "planks", "log|bark"),
            made(6, "slab", "planks", "planks", "planks"), made(1, "planks", "slab", "slab"));
        assertEquals(COMMON, v.get("log"));
        assertEquals(4, v.get("planks"));
        assertEquals(2, v.get("slab"));
    }

    @Test
    void anIngotIsTheBaseOfItsNuggetAndBlock() {
        Map<String, Integer> v = solve(
            made(9, "tin_nugget", "tin_ingot"), made(1, "tin_ingot", nine("tin_nugget")),
            made(1, "tin_block", nine("tin_ingot")), made(9, "tin_ingot", "tin_block"));
        assertEquals(COMMON, v.get("tin_ingot"));
        assertEquals(1, v.get("tin_nugget"));
        assertEquals(COMMON, v.get("tin_block"));
    }

    @Test
    void aTemplateThatOnlyCopiesItselfKeepsItsFlatPrice() {
        assertEquals(COMMON, solve(made(2, "template", "template", "diamond")).get("template"));
    }

    @Test
    void aCircleBehindAnotherCircleIsPricedFromIt() {
        Map<String, Integer> v = solve(
            made(1, "coal_block", nine("coal")), made(9, "coal", "coal_block"),
            made(8, "brick", "coal"), made(1, "wall", "brick", "tile"), made(1, "tile", "wall"),
            made(1, "tile", "brick"));
        assertEquals(2, v.get("brick"));
        assertEquals(2, v.get("tile"));
        assertEquals(4, v.get("wall"));
    }

    @Test
    void randomRecipesNeverPriceAboveBeforeAndIgnoreRecipeOrder() {
        for (int seed = 0; seed < 500; seed++) {
            Random random = new Random(seed);
            List<Made> recipes = new ArrayList<>();
            for (int i = 0; i < 25; i++) {
                String[] slots = new String[1 + random.nextInt(4)];
                for (int s = 0; s < slots.length; s++) slots[s] = "i" + random.nextInt(20);
                recipes.add(made(1 + random.nextInt(9), "i" + random.nextInt(20), slots));
            }
            Map<String, Integer> after = solve(Map.of(), recipes);
            Map<String, Integer> before = oldPrices(recipes);
            for (Made m : recipes) {
                String item = m.result();
                assertTrue(after.containsKey(item), "unpriced " + item + ", seed " + seed);
                assertTrue(after.get(item) <= before.getOrDefault(item, COMMON), item + " went up, seed " + seed);
            }
            List<Made> shuffled = new ArrayList<>(recipes);
            Collections.shuffle(shuffled, random);
            assertEquals(after, solve(Map.of(), shuffled), "recipe order matters, seed " + seed);
        }
    }

    /** The solve before circles were broken: whatever never resolves is absent, and sold at the flat price. */
    private static Map<String, Integer> oldPrices(List<Made> recipes) {
        Map<String, Integer> values = new LinkedHashMap<>();
        for (boolean changed = true; changed; ) {
            changed = false;
            for (Made m : recipes) {
                int cost = 0;
                for (List<String> slot : m.recipe().slots()) {
                    String item = slot.get(0);
                    boolean craftable = recipes.stream().anyMatch(o -> o.result().equals(item));
                    Integer value = craftable ? values.get(item) : Integer.valueOf(COMMON);
                    cost = value == null || cost < 0 ? -1 : cost + value;
                }
                if (cost < 0) continue;
                int each = Math.max(1, cost / m.recipe().resultCount());
                if (each < values.getOrDefault(m.result(), Integer.MAX_VALUE)) {
                    values.put(m.result(), each);
                    changed = true;
                }
            }
        }
        return values;
    }
}
