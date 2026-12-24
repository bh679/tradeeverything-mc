package games.brennan.tradeeverything.trade;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;

/**
 * Prices every craftable item at its cheapest recipe: the ingredients' values
 * summed and divided by the output count, solved by fixed-point iteration.
 *
 * <p>Items that craft into each other (coal and its block, a log and its bark)
 * never resolve that way, and nor does anything made from them. Those used to
 * fall back to their flat price one by one, so four planks cost four times the
 * log they came from. Each such circle now gets one member pinned at its flat
 * price, and the rest follow from their recipes ({@link #pickBase}).</p>
 *
 * <p>Whatever a circle held up is capped at its flat price, so breaking circles
 * only ever lowers a price: nine coal don't turn the block into something nine
 * times dearer than it was.</p>
 *
 * <p>No Minecraft types, so it can be tested without a bootstrap.</p>
 *
 * @param <T> the item
 */
public final class RecipeSolver<T> {

    /** Each slot's accepted items (never empty), and how many the recipe makes. */
    public record Recipe<T>(List<List<T>> slots, int resultCount) {}

    private static final int MAX_PASSES = 64;
    /** Bases tried per circle; real circles have two or three members. */
    private static final int MAX_CANDIDATES = 32;

    private final Map<T, List<Recipe<T>>> index;
    private final Function<T, OptionalInt> override;
    private final ToIntFunction<T> flatPrice;
    private final Predicate<T> smallChange;
    private final Comparator<T> order;

    /**
     * @param index       result item → its recipes
     * @param override    a hand-set price, which always wins as an ingredient
     * @param flatPrice   the price of an item no recipe prices
     * @param smallChange items worth a fraction of what they come from (nuggets): never
     *                    a circle's base, or the ingot would price as nine common items
     * @param order       any total order, so ties never depend on recipe load order
     */
    public RecipeSolver(Map<T, List<Recipe<T>>> index, Function<T, OptionalInt> override,
                        ToIntFunction<T> flatPrice, Predicate<T> smallChange, Comparator<T> order) {
        this.index = index;
        this.override = override;
        this.flatPrice = flatPrice;
        this.smallChange = smallChange;
        this.order = order;
    }

    /** A price for every craftable item. */
    public Map<T, Integer> solve() {
        Map<T, Integer> withoutCircles = price(index.keySet(), Map.of(), Map.of());
        Map<T, Integer> bases = new HashMap<>();
        Map<T, Integer> values = withoutCircles;
        while (values.size() < index.size()) {
            // Every round pins at least one item, so this ends.
            for (List<T> circle : openCircles(values)) {
                T base = pickBase(circle, values);
                bases.put(base, flatPrice.applyAsInt(base));
            }
            values = price(index.keySet(), bases, Map.of());
        }
        Map<T, Integer> capped = new HashMap<>(values);
        capped.replaceAll((item, value) -> withoutCircles.containsKey(item)
            ? value : Integer.valueOf(Math.min(value, flatPrice.applyAsInt(item))));
        return Map.copyOf(capped);
    }

    /**
     * Fixed-point pass over {@code items}. A recipe prices once every slot has a
     * priced option; an item keeps its cheapest. Values only ever decrease, so it
     * settles. {@code pinned} items keep their value; {@code known} prices items
     * outside {@code items}. Items left unpriced are absent from the result.
     */
    private Map<T, Integer> price(Iterable<T> items, Map<T, Integer> pinned, Map<T, Integer> known) {
        Map<T, Integer> values = new HashMap<>(known);
        values.putAll(pinned);
        for (int pass = 0; pass < MAX_PASSES; pass++) {
            boolean changed = false;
            for (T item : items) {
                if (pinned.containsKey(item)) continue;
                long best = Long.MAX_VALUE;
                for (Recipe<T> recipe : index.get(item)) {
                    long cost = recipeCost(recipe, values);
                    if (cost >= 0) best = Math.min(best, cost / recipe.resultCount());
                }
                if (best == Long.MAX_VALUE) continue;
                int floored = (int) Math.min(Integer.MAX_VALUE, Math.max(1, best));
                Integer current = values.get(item);
                if (current == null || floored < current) {
                    values.put(item, floored);
                    changed = true;
                }
            }
            if (!changed) break;
        }
        return values;
    }

    /** Total ingredient cost, or -1 if a slot has no priced option yet. */
    private long recipeCost(Recipe<T> recipe, Map<T, Integer> values) {
        long cost = 0;
        for (List<T> options : recipe.slots()) {
            int cheapest = Integer.MAX_VALUE;
            for (T option : options) {
                int value = ingredientValue(option, values);
                if (value >= 0) cheapest = Math.min(cheapest, value);
            }
            if (cheapest == Integer.MAX_VALUE) return -1;
            cost += cheapest;
        }
        return cost;
    }

    /** Override → solved so far → flat price for the uncraftable; -1 if not priced yet. */
    private int ingredientValue(T item, Map<T, Integer> values) {
        OptionalInt fixed = override.apply(item);
        if (fixed.isPresent()) return fixed.getAsInt();
        Integer solved = values.get(item);
        if (solved != null) return solved;
        return index.containsKey(item) ? -1 : flatPrice.applyAsInt(item);
    }

    /**
     * The member to pin at its flat price: the one that leaves the cheapest other
     * member worth the most, measured against that member's own flat price. Coal
     * (its block then costs nine) beats the block (coal would drop to a ninth).
     */
    private T pickBase(List<T> circle, Map<T, Integer> values) {
        List<T> candidates = circle.stream().filter(smallChange.negate()).sorted(order).limit(MAX_CANDIDATES).toList();
        if (candidates.isEmpty()) candidates = circle.stream().sorted(order).limit(MAX_CANDIDATES).toList();
        T best = candidates.get(0);
        int bestPriced = -1;
        double bestWorth = -1;
        if (candidates.size() == 1) return best;
        for (T candidate : candidates) {
            Map<T, Integer> tried = price(circle, Map.of(candidate, flatPrice.applyAsInt(candidate)), values);
            int priced = 0;
            double worth = Double.MAX_VALUE;
            for (T member : circle) {
                Integer value = tried.get(member);
                if (value == null) continue;
                priced++;
                if (!smallChange.test(member)) worth = Math.min(worth, value / (double) flatPrice.applyAsInt(member));
            }
            if (priced > bestPriced || (priced == bestPriced && worth > bestWorth)) {
                best = candidate;
                bestPriced = priced;
                bestWorth = worth;
            }
        }
        return best;
    }

    /**
     * The circles holding everything else up: groups of unpriced items that craft
     * into each other and need no unpriced item from outside the group.
     */
    private List<List<T>> openCircles(Map<T, Integer> values) {
        Map<T, Set<T>> needs = new HashMap<>();
        for (Map.Entry<T, List<Recipe<T>>> entry : index.entrySet()) {
            if (values.containsKey(entry.getKey())) continue;
            Set<T> unpriced = new HashSet<>();
            for (Recipe<T> recipe : entry.getValue()) {
                for (List<T> options : recipe.slots()) {
                    for (T option : options) {
                        if (ingredientValue(option, values) < 0) unpriced.add(option);
                    }
                }
            }
            needs.put(entry.getKey(), unpriced);
        }
        List<List<T>> open = new ArrayList<>();
        for (List<T> group : groups(needs)) {
            Set<T> members = new HashSet<>(group);
            if (group.stream().allMatch(item -> members.containsAll(needs.get(item)))) open.add(group);
        }
        return open;
    }

    /** Strongly connected groups of {@code graph} (Tarjan), iterative so a long chain can't overflow the stack. */
    private static <T> List<List<T>> groups(Map<T, Set<T>> graph) {
        Map<T, Integer> found = new HashMap<>();
        Map<T, Integer> low = new HashMap<>();
        Set<T> onStack = new HashSet<>();
        Deque<T> stack = new ArrayDeque<>();
        List<List<T>> groups = new ArrayList<>();
        record Visit<T>(T item, java.util.Iterator<T> next) {}
        for (T root : graph.keySet()) {
            if (found.containsKey(root)) continue;
            Deque<Visit<T>> visits = new ArrayDeque<>();
            T entering = root;
            while (entering != null || !visits.isEmpty()) {
                if (entering != null) {
                    found.put(entering, found.size());
                    low.put(entering, found.get(entering));
                    stack.push(entering);
                    onStack.add(entering);
                    visits.push(new Visit<>(entering, graph.get(entering).iterator()));
                    entering = null;
                }
                Visit<T> visit = visits.peek();
                T item = visit.item();
                while (entering == null && visit.next().hasNext()) {
                    T needed = visit.next().next();
                    if (!found.containsKey(needed)) entering = needed;
                    else if (onStack.contains(needed)) low.merge(item, found.get(needed), Math::min);
                }
                if (entering != null) continue;
                visits.pop();
                if (!visits.isEmpty()) low.merge(visits.peek().item(), low.get(item), Math::min);
                if (!low.get(item).equals(found.get(item))) continue;
                List<T> group = new ArrayList<>();
                T member;
                do {
                    member = stack.pop();
                    onStack.remove(member);
                    group.add(member);
                } while (!member.equals(item));
                groups.add(group);
            }
        }
        return groups;
    }
}
