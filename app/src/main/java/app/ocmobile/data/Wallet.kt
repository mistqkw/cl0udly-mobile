package app.ocmobile.data

import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * The wallet under the mini games: watch-only on purpose. It keeps public addresses,
 * follows their balances and helps receive (copy / share / explorer). It never asks for,
 * stores or accepts a seed phrase or a private key, and it cannot send or sign anything,
 * so there is nothing here worth stealing.
 */
enum class Chain(val id: String, val title: String, val ticker: String, val coinGecko: String) {
    Solana("solana", "Solana", "SOL", "solana"), // i18n-ignore
    Bitcoin("bitcoin", "Bitcoin", "BTC", "bitcoin"), // i18n-ignore
    Ethereum("ethereum", "Ethereum", "ETH", "ethereum"), // i18n-ignore
    ;

    fun explorer(address: String): String = when (this) {
        Solana -> "https://solscan.io/account/$address" // i18n-ignore
        Bitcoin -> "https://blockstream.info/address/$address" // i18n-ignore
        Ethereum -> "https://etherscan.io/address/$address" // i18n-ignore
    }

    companion object {
        fun of(id: String): Chain? = entries.firstOrNull { it.id == id }
    }
}

data class WalletAddress(val chain: Chain, val address: String, val label: String = "") {
    val key: String get() = chain.id + ":" + address.lowercase() // i18n-ignore
    val short: String get() = if (address.length > 14) address.take(6) + "…" + address.takeLast(6) else address
}

object WalletLogic {
    private const val BASE58 = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz" // i18n-ignore

    /**
     * A public address for [chain], or null. Anything with spaces in it (a seed phrase),
     * anything shaped like a private key, and anything malformed is refused.
     */
    fun valid(chain: Chain, raw: String): String? {
        val a = raw.trim()
        if (a.isEmpty() || a.any { it.isWhitespace() }) return null
        return when (chain) {
            Chain.Solana -> a.takeIf { it.length in 32..44 && base58Decode(it)?.size == 32 }
            Chain.Ethereum -> a.takeIf { it.length == 42 && it.startsWith("0x") && it.drop(2).all { c -> c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F' } } // i18n-ignore
            Chain.Bitcoin -> a.takeIf { validBitcoin(it) }
        }
    }

    private fun validBitcoin(a: String): Boolean {
        if (a.startsWith("bc1")) { // i18n-ignore
            // bech32 / bech32m: bc1q… (42) or bc1p… (62), lowercase, bech32 charset
            val charset = "qpzry9x8gf2tvdw0s3jn54khce6mua7l" // i18n-ignore
            return (a.length == 42 || a.length == 62) && a[3] in "qp" && a.drop(3).all { it in charset } // i18n-ignore
        }
        if (a.firstOrNull() !in listOf('1', '3') || a.length !in 26..35) return false
        val bytes = base58Decode(a) ?: return false
        if (bytes.size != 25) return false
        // base58check: the last 4 bytes are the start of the double SHA-256 of the rest
        val digest = MessageDigest.getInstance("SHA-256") // i18n-ignore
        val check = digest.digest(digest.digest(bytes.copyOfRange(0, 21)))
        return check.copyOfRange(0, 4).contentEquals(bytes.copyOfRange(21, 25))
    }

    internal fun base58Decode(s: String): ByteArray? {
        if (s.isEmpty() || s.any { it !in BASE58 }) return null
        var n = BigInteger.ZERO
        for (ch in s) n = n.multiply(BigInteger.valueOf(58)).add(BigInteger.valueOf(BASE58.indexOf(ch).toLong()))
        val zeros = s.takeWhile { it == '1' }.length
        val body = if (n == BigInteger.ZERO) ByteArray(0) else n.toByteArray().dropWhile { it == 0.toByte() }.toByteArray()
        return ByteArray(zeros) + body
    }

    // ---- balances: parse what the public APIs answer, never invent a number ----

    /** Solana JSON-RPC getBalance: {"result":{"value":<lamports>}} */
    fun solanaBalance(json: String): BigDecimal? = runCatching {
        val value = Json.parseToJsonElement(json).jsonObject["result"]?.jsonObject?.get("value")?.jsonPrimitive?.longOrNull // i18n-ignore
        value?.let { BigDecimal(it).movePointLeft(9) }
    }.getOrNull()

    /** Blockstream address: chain_stats funded_txo_sum - spent_txo_sum, in satoshis. */
    fun bitcoinBalance(json: String): BigDecimal? = runCatching {
        val stats = Json.parseToJsonElement(json).jsonObject["chain_stats"]?.jsonObject ?: return null // i18n-ignore
        val funded = stats["funded_txo_sum"]?.jsonPrimitive?.longOrNull ?: return null // i18n-ignore
        val spent = stats["spent_txo_sum"]?.jsonPrimitive?.longOrNull ?: return null // i18n-ignore
        BigDecimal(funded - spent).movePointLeft(8)
    }.getOrNull()

    /** Ethereum JSON-RPC eth_getBalance: {"result":"0x<wei hex>"} */
    fun ethereumBalance(json: String): BigDecimal? = runCatching {
        val hex = Json.parseToJsonElement(json).jsonObject["result"]?.jsonPrimitive?.contentOrNull ?: return null // i18n-ignore
        if (!hex.startsWith("0x")) return null // i18n-ignore
        BigDecimal(BigInteger(hex.drop(2).ifEmpty { "0" }, 16)).movePointLeft(18) // i18n-ignore
    }.getOrNull()

    /** CoinGecko simple/price: {"solana":{"usd":123.4}, …} — a missing coin stays missing. */
    fun prices(json: String): Map<Chain, BigDecimal> = runCatching {
        val root = Json.parseToJsonElement(json).jsonObject
        Chain.entries.mapNotNull { chain ->
            val usd = root[chain.coinGecko]?.jsonObject?.get("usd")?.jsonPrimitive?.contentOrNull // i18n-ignore
            usd?.toBigDecimalOrNull()?.let { chain to it }
        }.toMap()
    }.getOrDefault(emptyMap())

    /** The USD total of the balances we actually loaded and could price; null when none. */
    fun totalUsd(balances: Map<WalletAddress, BigDecimal?>, prices: Map<Chain, BigDecimal>): BigDecimal? {
        var total: BigDecimal? = null
        for ((address, amount) in balances) {
            val price = prices[address.chain] ?: continue
            if (amount == null) continue
            total = (total ?: BigDecimal.ZERO) + amount.multiply(price)
        }
        return total
    }

    /** 1.5 SOL, 0.00012345 BTC, 0 ETH: plain, no grouping surprises, trailing zeros gone. */
    fun formatAmount(amount: BigDecimal): String =
        amount.setScale(8, RoundingMode.DOWN).stripTrailingZeros().toPlainString()

    fun formatUsd(usd: BigDecimal): String =
        "$" + usd.setScale(2, RoundingMode.HALF_UP).toPlainString() // i18n-ignore

    // ---- storage: one JSON list in prefs, public addresses only ----

    fun encode(addresses: List<WalletAddress>): String = buildJsonArray {
        for (a in addresses) add(buildJsonObject {
            put("chain", a.chain.id) // i18n-ignore
            put("address", a.address) // i18n-ignore
            put("label", a.label) // i18n-ignore
        })
    }.toString()

    fun decode(json: String): List<WalletAddress> = runCatching {
        (Json.parseToJsonElement(json) as? JsonArray).orEmpty().mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val chain = Chain.of(o["chain"]?.jsonPrimitive?.contentOrNull.orEmpty()) ?: return@mapNotNull null // i18n-ignore
            val address = valid(chain, o["address"]?.jsonPrimitive?.contentOrNull.orEmpty()) ?: return@mapNotNull null // i18n-ignore
            WalletAddress(chain, address, o["label"]?.jsonPrimitive?.contentOrNull.orEmpty().take(40)) // i18n-ignore
        }.distinctBy { it.key }
    }.getOrDefault(emptyList())
}

/** Free public endpoints, no key: balances from each chain, prices from CoinGecko. */
object WalletApi {
    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()

    private fun get(url: String): String? = runCatching {
        http.newCall(Request.Builder().url(url).header("Accept", "application/json").build()).execute().use { r -> // i18n-ignore
            if (r.isSuccessful) r.body?.string() else null
        }
    }.getOrNull()

    private fun post(url: String, body: String): String? = runCatching {
        val request = Request.Builder().url(url)
            .post(body.toRequestBody("application/json".toMediaType())) // i18n-ignore
            .build()
        http.newCall(request).execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
    }.getOrNull()

    private fun balance(a: WalletAddress): BigDecimal? = when (a.chain) {
        Chain.Solana -> post(
            "https://api.mainnet-beta.solana.com", // i18n-ignore
            """{"jsonrpc":"2.0","id":1,"method":"getBalance","params":["${a.address}"]}""", // i18n-ignore
        )?.let { WalletLogic.solanaBalance(it) }
        Chain.Bitcoin -> get("https://blockstream.info/api/address/${a.address}")?.let { WalletLogic.bitcoinBalance(it) } // i18n-ignore
        Chain.Ethereum -> post(
            "https://ethereum-rpc.publicnode.com", // i18n-ignore
            """{"jsonrpc":"2.0","id":1,"method":"eth_getBalance","params":["${a.address}","latest"]}""", // i18n-ignore
        )?.let { WalletLogic.ethereumBalance(it) }
    }

    /**
     * Every balance (null = that one could not load) and the prices we could get,
     * fetched side by side. A failure degrades to "—" on screen, never to a made-up number.
     */
    suspend fun refresh(addresses: List<WalletAddress>): Pair<Map<WalletAddress, BigDecimal?>, Map<Chain, BigDecimal>> =
        withContext(Dispatchers.IO) {
            coroutineScope {
                val balances = addresses.map { a -> async { a to balance(a) } }
                val prices = async {
                    get("https://api.coingecko.com/api/v3/simple/price?ids=solana,bitcoin,ethereum&vs_currencies=usd") // i18n-ignore
                        ?.let { WalletLogic.prices(it) } ?: emptyMap()
                }
                balances.awaitAll().toMap() to prices.await()
            }
        }
}
