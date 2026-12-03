package games.brennan.tradeeverything.trade;

import games.brennan.tradeeverything.compat.Costs;
import games.brennan.tradeeverything.config.TradeEverythingConfig;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;

import java.util.Optional;

/**
 * The single pricing path for the synthetic row: stack in → offer out.
 *
 * <p>Shared by the two places that need it — repricing when an item is put in
 * the slot ({@code MerchantContainerMixin}) and the held-item preview
 * ({@link PlaceholderIconCycle}) — so both quote a given item identically.</p>
 */
public final class OfferQuoter {

    private OfferQuoter() {}

    /**
     * The offer this input deserves, or {@link Optional#empty()} if it can't be
     * traded (empty, exempt, or worth too little to price).
     */
    public static Optional<MerchantOffer> quote(AbstractVillager villager, ItemStack input, MerchantOffers offers) {
        double demand = VillagerDemands.priceFraction(villager, input);
        return quoteAtDemand(villager, input, offers, demand)
            .map(offer -> SyntheticOfferFactory.withDemandPercent(offer, demand));
    }

    private static Optional<MerchantOffer> quoteAtDemand(AbstractVillager villager, ItemStack input,
                                                               MerchantOffers offers, double demand) {
        if (input.isEmpty() || TradeExemptions.isExempt(input, offers)) return Optional.empty();
        TradeEverythingConfig config = TradeEverythingConfig.get();
        Item preferred = ItemValuation.selectBuyItem(villager, offers);
        // A villager that has already bought plenty of this item pays less for more —
        // in a smaller currency once it can't afford one unit of the usual one.
        Item payout = TradePricer.payoutForDemand(input,
            TradePricer.payoutFor(input, preferred, offers, config), preferred, offers, config, demand);
        int payoutValue = TradePricer.payoutValueUnits(payout, offers);
        Optional<MerchantOffer> goods = TradePricer.quote(input, payout, payoutValue, config, demand)
            .map(quote -> SyntheticOfferFactory.priced(input, quote.costCount(), payout, quote.resultCount()));
        // No quote in the villager's goods (an item crafted from one of them caps at zero): pay emeralds.
        Optional<MerchantOffer> valued = EmeraldFallback.orEmeralds(goods, payout == Items.EMERALD,
            () -> emeraldQuote(input, offers, config, demand));
        if (goods.isEmpty() && valued.isPresent()) payoutValue = TradePricer.payoutValueUnits(Items.EMERALD, offers);
        // The villager's own stock buys back at 10% under its live price — a
        // ceiling, not the price: an item valued below that sells for its value.
        Optional<MerchantOffer> buyback = BuybackPricer.buybackOffer(input, offers, demand);
        if (buyback.isEmpty()) return valued;
        if (valued.isEmpty()) return buyback;
        return paysLess(valued.get(), payoutValue, buyback.get(), offers) ? valued : buyback;
    }

    /** The same input quoted for emeralds: the fallback when the villager's goods can't pay. */
    private static Optional<MerchantOffer> emeraldQuote(ItemStack input, MerchantOffers offers,
                                                        TradeEverythingConfig config, double demand) {
        int emeraldValue = TradePricer.payoutValueUnits(Items.EMERALD, offers);
        return TradePricer.quote(input, Items.EMERALD, emeraldValue, config, demand)
            .map(quote -> SyntheticOfferFactory.priced(input, quote.costCount(), Items.EMERALD, quote.resultCount()));
    }

    /** Whether the valuation quote pays less per input item than the buy-back. */
    private static boolean paysLess(MerchantOffer valued, int valuedUnitValue,
                                    MerchantOffer buyback, MerchantOffers offers) {
        int buybackUnitValue = TradePricer.payoutValueUnits(buyback.getResult().getItem(), offers);
        return PayoutComparison.paysLess(
            Costs.countA(valued), valued.getResult().getCount(), valuedUnitValue,
            Costs.countA(buyback), buyback.getResult().getCount(), buybackUnitValue);
    }

    /**
     * As {@link #quote}, falling back to the placeholder row — what the slot
     * shows when the input is absent or untradeable.
     */
    public static MerchantOffer quoteOrPlaceholder(AbstractVillager villager, ItemStack input, MerchantOffers offers) {
        return quote(villager, input, offers).orElseGet(() -> {
            Item preferred = ItemValuation.selectBuyItem(villager, offers);
            Item payout = input.isEmpty() ? preferred
                : TradePricer.payoutFor(input, preferred, offers, TradeEverythingConfig.get());
            return SyntheticOfferFactory.placeholder(payout);
        });
    }
}
