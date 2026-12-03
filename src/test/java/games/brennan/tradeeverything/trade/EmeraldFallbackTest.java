package games.brennan.tradeeverything.trade;

import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class EmeraldFallbackTest {

    @Test
    void aGoodsQuoteIsKeptAndEmeraldsAreNeverAsked() {
        assertEquals(Optional.of("1 saddle -> 48 rotten flesh"),
            EmeraldFallback.orEmeralds(Optional.of("1 saddle -> 48 rotten flesh"), false,
                () -> fail("emeralds asked although goods quoted")));
    }

    @Test
    void noGoodsQuoteFallsBackToEmeralds() {
        // Saddle (3 leather + 1 iron) at a toolsmith: the iron payout caps at zero.
        assertEquals(Optional.of("1 saddle -> 3 emerald"),
            EmeraldFallback.orEmeralds(Optional.empty(), false, () -> Optional.of("1 saddle -> 3 emerald")));
    }

    @Test
    void anEmeraldPayoutThatFailedIsNotRetried() {
        assertTrue(EmeraldFallback.orEmeralds(Optional.<String>empty(), true,
            () -> fail("emeralds retried")).isEmpty());
    }

    @Test
    void anEmeraldQuoteThatAlsoFailsStaysEmpty() {
        assertTrue(EmeraldFallback.orEmeralds(Optional.<String>empty(), false, Optional::empty).isEmpty());
    }
}
