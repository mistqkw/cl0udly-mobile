package app.ocmobile.ui.screens

import android.content.Intent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.ocmobile.Graph
import app.ocmobile.data.Chain
import app.ocmobile.data.I18n
import app.ocmobile.data.WalletAddress
import app.ocmobile.data.WalletApi
import app.ocmobile.data.WalletLogic
import app.ocmobile.ui.Nav
import app.ocmobile.ui.components.Ico
import app.ocmobile.ui.components.IconBtn
import app.ocmobile.ui.components.OcDialog
import app.ocmobile.ui.components.OcTextField
import app.ocmobile.ui.components.PixelCloud
import app.ocmobile.ui.components.Spinner
import app.ocmobile.ui.components.TopBar
import app.ocmobile.ui.components.Txt
import app.ocmobile.ui.components.copiedNote
import app.ocmobile.ui.components.tap
import app.ocmobile.ui.openIn
import app.ocmobile.ui.openLink
import app.ocmobile.ui.theme.Ic
import app.ocmobile.ui.theme.Oc
import app.ocmobile.ui.theme.screenBackdrop
import java.math.BigDecimal
import kotlinx.coroutines.launch

private val SOL_COLOR = Color(0xFF14F195)
private val BTC_COLOR = Color(0xFFF7931A)
private val ETH_COLOR = Color(0xFF627EEA)

private fun chainColor(chain: Chain): Color = when (chain) {
    Chain.Solana -> SOL_COLOR
    Chain.Bitcoin -> BTC_COLOR
    Chain.Ethereum -> ETH_COLOR
}

/**
 * The wallet under the mini games: watch-only. Public addresses, live balances,
 * copy / share / explorer to receive. No seed phrase, no private key, no sending —
 * the screen says so where people add an address, and the form refuses anything else.
 */
@Composable
fun WalletScreen(nav: Nav) {
    var addresses by remember { mutableStateOf(WalletLogic.decode(Graph.prefs.walletAddresses)) }
    var balances by remember { mutableStateOf<Map<WalletAddress, BigDecimal?>>(emptyMap()) }
    var prices by remember { mutableStateOf<Map<Chain, BigDecimal>>(emptyMap()) }
    var loading by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<WalletAddress?>(null) }
    val scope = rememberCoroutineScope()

    fun save(next: List<WalletAddress>) {
        addresses = next
        Graph.prefs.walletAddresses = WalletLogic.encode(next)
    }
    fun refresh() {
        if (addresses.isEmpty()) { balances = emptyMap(); return }
        loading = true
        scope.launch {
            val (loaded, loadedPrices) = WalletApi.refresh(addresses)
            balances = loaded
            if (loadedPrices.isNotEmpty()) prices = loadedPrices
            loading = false
        }
    }
    LaunchedEffect(addresses) { refresh() }

    Column(Modifier.fillMaxSize().screenBackdrop("Wallet")) { // i18n-ignore
        TopBar(
            "Wallet",
            left = { IconBtn(Ic.Back, { nav.pop() }) },
            right = {
                if (loading) Spinner(20.dp)
                else IconBtn(Ic.Refresh, { refresh() })
                IconBtn(Ic.Plus, { adding = true })
            },
        )
        WalletContent(
            addresses = addresses,
            balances = balances,
            prices = prices,
            loading = loading,
            onAdd = { adding = true },
            onRemove = { removing = it },
        )
    }

    if (adding) app.ocmobile.ui.components.OcSheet({ adding = false }, "Add address", skipHalf = false) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            AddAddressForm(existing = addresses) { added ->
                save(addresses + added)
                adding = false
            }
        }
    }
    removing?.let { gone ->
        OcDialog(
            "Remove address?",
            onDismiss = { removing = null },
            confirmText = "Remove",
            danger = true,
            onConfirm = { save(addresses - gone); removing = null },
        ) {
            Txt(gone.short, size = 15.sp, color = Oc.c.textDim, raw = true)
        }
    }
}

@Composable
internal fun WalletContent(
    addresses: List<WalletAddress>,
    balances: Map<WalletAddress, BigDecimal?>,
    prices: Map<Chain, BigDecimal>,
    loading: Boolean,
    onAdd: () -> Unit,
    onRemove: (WalletAddress) -> Unit,
) {
    val c = Oc.c
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding()
            .padding(horizontal = 16.dp).padding(bottom = 24.dp),
    ) {
        // what this wallet is, before anything else: watch-only, receive only
        Row(
            Modifier.fillMaxWidth().clip(Oc.round(16.dp)).background(c.surface).border(1.dp, c.border, Oc.round(16.dp))
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Ico(Ic.Shield, tint = c.accent, size = 22.dp)
            Spacer(Modifier.width(10.dp))
            Txt(
                "Watch-only: add a public address to follow its balance and receive. Never enter a seed phrase or private key — this wallet cannot send funds.",
                size = 13.sp, color = c.textDim, lineHeight = 18.sp, modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(14.dp))

        if (addresses.isEmpty()) {
            Column(
                Modifier.fillMaxWidth().padding(top = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                PixelCloud(Modifier.size(width = 160.dp, height = 109.dp))
                Spacer(Modifier.height(18.dp))
                Txt("No addresses yet", size = 18.sp, weight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                Txt(
                    "Add a Solana, Bitcoin or Ethereum address and cl0udly will watch its balance for you.",
                    size = 14.sp, color = c.textDim, lineHeight = 20.sp,
                )
                Spacer(Modifier.height(18.dp))
                Box(
                    Modifier.clip(Oc.round(14.dp)).background(c.accent).tap { onAdd() }
                        .padding(horizontal = 22.dp, vertical = 13.dp),
                    contentAlignment = Alignment.Center,
                ) { Txt("Add address", size = 15.sp, color = c.bg, weight = FontWeight.SemiBold) }
            }
            return@Column
        }

        val total = WalletLogic.totalUsd(balances, prices)
        Column(
            Modifier.fillMaxWidth().clip(Oc.round(16.dp)).background(c.surface).border(1.dp, c.border, Oc.round(16.dp))
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Txt("Total", size = 13.sp, color = c.textDim)
            Spacer(Modifier.height(2.dp))
            Txt(
                if (total != null) WalletLogic.formatUsd(total) else "—", // i18n-ignore
                size = 30.sp, weight = FontWeight.SemiBold, raw = true,
            )
            if (total == null && !loading) {
                Spacer(Modifier.height(2.dp))
                Txt("Couldn't load prices", size = 12.sp, color = c.textDim)
            }
        }
        Spacer(Modifier.height(14.dp))

        addresses.forEach { address ->
            WalletCard(address, balances[address], prices[address.chain], loading, onRemove = { onRemove(address) })
            Spacer(Modifier.height(10.dp))
        }

        Box(
            Modifier.fillMaxWidth().clip(Oc.round(14.dp)).border(1.dp, c.border, Oc.round(14.dp)).tap { onAdd() }
                .padding(vertical = 13.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Ico(Ic.Plus, tint = c.text, size = 18.dp)
                Spacer(Modifier.width(6.dp))
                Txt("Add address", size = 15.sp)
            }
        }
    }
}

@Composable
private fun WalletCard(
    address: WalletAddress,
    balance: BigDecimal?,
    price: BigDecimal?,
    loading: Boolean,
    onRemove: () -> Unit,
) {
    val c = Oc.c
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var copied by remember(address.key) { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().clip(Oc.round(16.dp)).background(c.surface).border(1.dp, c.border, Oc.round(16.dp))
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ChainBadge(address.chain)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Txt(address.label.ifBlank { address.chain.title }, size = 16.sp, weight = FontWeight.Medium, raw = address.label.isNotBlank(), maxLines = 1)
                Txt(address.short, size = 12.sp, color = c.textDim, family = FontFamily.Monospace, raw = true, maxLines = 1)
            }
            Column(horizontalAlignment = Alignment.End) {
                when {
                    balance != null -> {
                        Txt(
                            WalletLogic.formatAmount(balance) + " " + address.chain.ticker, // i18n-ignore
                            size = 16.sp, weight = FontWeight.SemiBold, raw = true, maxLines = 1,
                        )
                        Txt(
                            if (price != null) WalletLogic.formatUsd(balance.multiply(price)) else "—", // i18n-ignore
                            size = 12.sp, color = c.textDim, raw = true,
                        )
                    }
                    loading -> Spinner(18.dp)
                    else -> Txt("Couldn't load the balance", size = 12.sp, color = c.danger)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            WalletAction(if (copied) Ic.Check else Ic.Copy, if (copied) "Copied" else "Copy") {
                clipboard.setText(AnnotatedString(address.address))
                copiedNote()
                copied = true
            }
            WalletAction(Ic.Share, "Share") {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain") // i18n-ignore
                    .putExtra(Intent.EXTRA_TEXT, address.address)
                context.openIn(Intent.createChooser(send, null))
            }
            WalletAction(Ic.External, "Block explorer") { context.openLink(address.chain.explorer(address.address)) }
            Spacer(Modifier.weight(1f))
            WalletAction(Ic.Trash, "Remove", danger = true, onClick = onRemove)
        }
    }
}

@Composable
private fun WalletAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, danger: Boolean = false, onClick: () -> Unit) {
    val c = Oc.c
    Row(
        Modifier.clip(Oc.round(10.dp)).background(c.surfaceHigh).tap(scale = 0.97f, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Ico(icon, tint = if (danger) c.danger else c.text, size = 15.dp)
        Spacer(Modifier.width(5.dp))
        Txt(label, size = 12.sp, color = if (danger) c.danger else c.text)
    }
}

/** A coin badge drawn on the spot: a ring in the chain color with its letter. No logos to fetch. */
@Composable
internal fun ChainBadge(chain: Chain) {
    val color = chainColor(chain)
    Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(color.copy(alpha = 0.16f), radius = size.minDimension / 2)
            drawCircle(color, radius = size.minDimension / 2 - 1.dp.toPx(), style = Stroke(1.5.dp.toPx()))
        }
        Txt(chain.ticker.take(1), size = 16.sp, color = color, weight = FontWeight.Bold, raw = true)
    }
}

/** The room's wallet preview: three coin rings, like the game previews next to it. */
@Composable
internal fun WalletPreview() {
    val colors = listOf(SOL_COLOR, BTC_COLOR, ETH_COLOR)
    Canvas(Modifier.fillMaxSize()) {
        val r = size.height * 0.30f
        colors.forEachIndexed { i, color ->
            val center = Offset(size.width * (0.30f + 0.20f * i), size.height / 2)
            drawCircle(color.copy(alpha = 0.18f), r, center)
            drawCircle(color, r - 1.dp.toPx(), center, style = Stroke(1.5.dp.toPx()))
            drawRoundRect(
                color, Offset(center.x - r * 0.35f, center.y - 1.dp.toPx()),
                Size(r * 0.7f, 2.dp.toPx()), CornerRadius(1.dp.toPx()),
            )
        }
    }
}

@Composable
internal fun AddAddressForm(existing: List<WalletAddress>, onAdd: (WalletAddress) -> Unit) {
    val c = Oc.c
    var chain by remember { mutableStateOf(Chain.Solana) }
    var address by remember { mutableStateOf("") }
    var label by remember { mutableStateOf("") }
    val valid = WalletLogic.valid(chain, address)
    val duplicate = valid != null && existing.any { it.chain == chain && it.address.equals(valid, ignoreCase = true) }
    val looksLikeSecret = address.trim().contains(' ') || address.trim().length > 70

    Column {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Chain.entries.forEach { option ->
                val on = option == chain
                Row(
                    Modifier.clip(Oc.round(12.dp))
                        .then(if (on) Modifier.background(c.accent) else Modifier.border(1.dp, c.border, Oc.round(12.dp)))
                        .tap(scale = 0.97f) { chain = option }
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(8.dp).clip(androidx.compose.foundation.shape.CircleShape).background(chainColor(option)))
                    Spacer(Modifier.width(7.dp))
                    Txt(option.title, size = 14.sp, color = if (on) c.bg else c.text, weight = if (on) FontWeight.SemiBold else null)
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        OcTextField(address, { address = it }, placeholder = "Public address", mono = true)
        Spacer(Modifier.height(10.dp))
        OcTextField(label, { label = it.take(40) }, placeholder = "Label (optional)")
        Spacer(Modifier.height(10.dp))
        when {
            looksLikeSecret -> Txt(
                "Never enter a seed phrase or private key. Only a public address goes here.",
                size = 13.sp, color = c.danger, lineHeight = 18.sp,
            )
            duplicate -> Txt("This address is already in the wallet", size = 13.sp, color = c.danger)
            address.isNotBlank() && valid == null -> Txt(
                I18n.t("That doesn't look like a %s address").format(chain.title),
                size = 13.sp, color = c.danger, raw = true,
            )
            else -> Txt(
                "Watch-only: cl0udly follows the balance and helps you receive. It cannot send funds.",
                size = 13.sp, color = c.textDim, lineHeight = 18.sp,
            )
        }
        Spacer(Modifier.height(16.dp))
        val ready = valid != null && !duplicate
        Box(
            Modifier.fillMaxWidth().clip(Oc.round(14.dp))
                .background(if (ready) c.accent else c.surfaceHigh)
                .then(if (ready) Modifier.tap { onAdd(WalletAddress(chain, valid!!, label.trim())) } else Modifier)
                .padding(vertical = 13.dp),
            contentAlignment = Alignment.Center,
        ) {
            Txt("Add address", size = 15.sp, color = if (ready) c.bg else c.textDim, weight = FontWeight.SemiBold)
        }
    }
}
