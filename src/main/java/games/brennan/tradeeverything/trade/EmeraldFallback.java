package games.brennan.tradeeverything.trade;

import java.util.Optional;
import java.util.function.Supplier;

/**
 * Pays in emeralds when the villager's own goods can't be quoted at all.
 *
 * <p>The usual case is the material cap in {@link TradePricer#quote}: an item is
 * never bought for as much of one of its own ingredients as the recipe uses, so an
 * item crafted from a single unit of the payout item (a saddle made with one iron
 * ingot, at a toolsmith paying in iron) caps at zero and gets no offer. Emeralds
 * aren't that ingredient, so the trade still goes through, at the item's value.
 * An item crafted from one emerald stays untradeable: that cap guards against
 * printing emeralds.</p>
 *
 * <p>Pure, so it can be tested without a Minecraft bootstrap.</p>
 */
public final class EmeraldFallback {

    private EmeraldFallback() {}

    /**
     * {@code goodsQuote} if it has an offer; otherwise, unless the payout already
     * was emeralds, whatever {@code emeraldQuote} gives.
     */
    public static <T> Optional<T> orEmeralds(Optional<T> goodsQuote, boolean payoutIsEmerald,
                                             Supplier<Optional<T>> emeraldQuote) {
        if (goodsQuote.isPresent() || payoutIsEmerald) return goodsQuote;
        return emeraldQuote.get();
    }
}
