package app.ocmobile

import app.ocmobile.data.Chain
import app.ocmobile.data.WalletAddress
import app.ocmobile.data.WalletLogic
import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The watch-only wallet: address shapes, balance parsing and totals. */
class WalletTest {
    @Test fun solanaAddresses() {
        assertEquals("11111111111111111111111111111111", WalletLogic.valid(Chain.Solana, "11111111111111111111111111111111"))
        assertEquals(
            "EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v",
            WalletLogic.valid(Chain.Solana, " EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v "),
        )
        assertNull(WalletLogic.valid(Chain.Solana, "1111111111111111111111111111111")) // too short
        assertNull(WalletLogic.valid(Chain.Solana, "0OIl1111111111111111111111111111")) // not base58
        assertNull(WalletLogic.valid(Chain.Solana, "EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1vEPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v")) // key-shaped
    }

    @Test fun bitcoinAddresses() {
        // the genesis address, base58check and all
        assertEquals("1A1zP1eP5QGefi2DMPTfTL5SLmv7DivfNa", WalletLogic.valid(Chain.Bitcoin, "1A1zP1eP5QGefi2DMPTfTL5SLmv7DivfNa"))
        assertEquals("3J98t1WpEZ73CNmQviecrnyiWrnqRhWNLy", WalletLogic.valid(Chain.Bitcoin, "3J98t1WpEZ73CNmQviecrnyiWrnqRhWNLy"))
        assertEquals(
            "bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdq",
            WalletLogic.valid(Chain.Bitcoin, "bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdq"),
        )
        assertEquals(
            "bc1p5d7rjq7g6rdk2yhzks9smlaqtedr4dekq08ge8ztwac72sfr9rusxg3297",
            WalletLogic.valid(Chain.Bitcoin, "bc1p5d7rjq7g6rdk2yhzks9smlaqtedr4dekq08ge8ztwac72sfr9rusxg3297"),
        )
        assertNull(WalletLogic.valid(Chain.Bitcoin, "1A1zP1eP5QGefi2DMPTfTL5SLmv7DivfNb")) // broken checksum
        assertNull(WalletLogic.valid(Chain.Bitcoin, "bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5md")) // short bech32
        assertNull(WalletLogic.valid(Chain.Bitcoin, "bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdq".uppercase()))
        assertNull(WalletLogic.valid(Chain.Bitcoin, "EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v")) // a Solana address
    }

    @Test fun ethereumAddresses() {
        assertEquals(
            "0x0000000000000000000000000000000000000000",
            WalletLogic.valid(Chain.Ethereum, "0x0000000000000000000000000000000000000000"),
        )
        assertEquals(
            "0xde0B295669a9FD93d5F28D9Ec85E40f4cb697BAe",
            WalletLogic.valid(Chain.Ethereum, "0xde0B295669a9FD93d5F28D9Ec85E40f4cb697BAe"),
        )
        assertNull(WalletLogic.valid(Chain.Ethereum, "de0B295669a9FD93d5F28D9Ec85E40f4cb697BAe")) // no 0x
        assertNull(WalletLogic.valid(Chain.Ethereum, "0xde0B295669a9FD93d5F28D9Ec85E40f4cb697BA")) // short
        assertNull(WalletLogic.valid(Chain.Ethereum, "0xZZ0B295669a9FD93d5F28D9Ec85E40f4cb697BAe")) // not hex
    }

    @Test fun seedPhrasesAndKeysAreRefused() {
        val phrase = "legal winner thank year wave sausage worth useful legal winner thank yellow"
        for (chain in Chain.entries) assertNull(WalletLogic.valid(chain, phrase))
        // a 64-hex private key is not an address on any chain
        val key = "a".repeat(64)
        for (chain in Chain.entries) assertNull(WalletLogic.valid(chain, key))
        assertNull(WalletLogic.valid(Chain.Ethereum, "0x" + key))
    }

    @Test fun balancesParse() {
        assertTrue(BigDecimal("1.5").compareTo(WalletLogic.solanaBalance("""{"jsonrpc":"2.0","result":{"context":{"slot":1},"value":1500000000},"id":1}""")) == 0)
        assertTrue(BigDecimal.ZERO.compareTo(WalletLogic.solanaBalance("""{"result":{"value":0}}""")) == 0)
        assertNull(WalletLogic.solanaBalance("""{"error":{"code":-32602}}"""))
        assertNull(WalletLogic.solanaBalance("not json"))

        assertTrue(
            BigDecimal("0.5").compareTo(WalletLogic.bitcoinBalance("""{"chain_stats":{"funded_txo_sum":75000000,"spent_txo_sum":25000000}}""")) == 0
        )
        assertNull(WalletLogic.bitcoinBalance("""{"chain_stats":{}}"""))

        // 1 ETH in wei, hex
        assertTrue(BigDecimal.ONE.compareTo(WalletLogic.ethereumBalance("""{"jsonrpc":"2.0","id":1,"result":"0xde0b6b3a7640000"}""")) == 0)
        assertTrue(BigDecimal.ZERO.compareTo(WalletLogic.ethereumBalance("""{"result":"0x0"}""")) == 0)
        assertNull(WalletLogic.ethereumBalance("""{"result":"123"}"""))
    }

    @Test fun pricesAndTotal() {
        val prices = WalletLogic.prices("""{"solana":{"usd":200.5},"bitcoin":{"usd":100000},"ethereum":{"usd":3000}}""")
        assertEquals(BigDecimal("200.5"), prices[Chain.Solana])
        assertTrue(WalletLogic.prices("{}").isEmpty())
        assertTrue(WalletLogic.prices("nope").isEmpty())

        val sol = WalletAddress(Chain.Solana, "11111111111111111111111111111111")
        val btc = WalletAddress(Chain.Bitcoin, "1A1zP1eP5QGefi2DMPTfTL5SLmv7DivfNa")
        val eth = WalletAddress(Chain.Ethereum, "0x0000000000000000000000000000000000000000")
        // the failed balance and the unpriced one stay out of the total
        val total = WalletLogic.totalUsd(
            mapOf(sol to BigDecimal("2"), btc to null, eth to BigDecimal("1")),
            mapOf(Chain.Solana to BigDecimal("200"), Chain.Bitcoin to BigDecimal("100000")),
        )
        assertEquals(BigDecimal("400"), total)
        assertNull(WalletLogic.totalUsd(mapOf(sol to null), prices))
        assertNull(WalletLogic.totalUsd(emptyMap(), prices))
    }

    @Test fun formatting() {
        assertEquals("1.5", WalletLogic.formatAmount(BigDecimal("1.500000000")))
        assertEquals("0", WalletLogic.formatAmount(BigDecimal.ZERO))
        assertEquals("0.00012345", WalletLogic.formatAmount(BigDecimal("0.000123456789")))
        assertEquals("$1234.50", WalletLogic.formatUsd(BigDecimal("1234.5")))
        assertEquals("$0.01", WalletLogic.formatUsd(BigDecimal("0.005")))
    }

    @Test fun storageRoundTripDropsJunk() {
        val list = listOf(
            WalletAddress(Chain.Solana, "11111111111111111111111111111111", "Savings"),
            WalletAddress(Chain.Bitcoin, "1A1zP1eP5QGefi2DMPTfTL5SLmv7DivfNa"),
        )
        assertEquals(list, WalletLogic.decode(WalletLogic.encode(list)))
        assertEquals(emptyList<WalletAddress>(), WalletLogic.decode("[]"))
        assertEquals(emptyList<WalletAddress>(), WalletLogic.decode("garbage"))
        // a hand-edited prefs file cannot smuggle a seed phrase in
        val smuggled = """[{"chain":"solana","address":"legal winner thank year wave sausage worth useful legal winner thank yellow","label":"x"}]"""
        assertEquals(emptyList<WalletAddress>(), WalletLogic.decode(smuggled))
    }
}
