package com.willian.cacadorprecos.work

import android.content.Context
import com.willian.cacadorprecos.data.AlertItem
import com.willian.cacadorprecos.data.Fmt
import com.willian.cacadorprecos.data.PricePoint
import com.willian.cacadorprecos.data.Product
import com.willian.cacadorprecos.data.Repo
import com.willian.cacadorprecos.data.Resultado
import com.willian.cacadorprecos.data.resultadoDe
import com.willian.cacadorprecos.net.Matcher
import com.willian.cacadorprecos.net.Nivel
import com.willian.cacadorprecos.net.PriceFetcher
import java.util.Calendar

/** Roda a verificação de preços, atualiza o histórico e dispara os alertas. */
object Checker {

    suspend fun runAll(ctx: Context) {
        Repo.update { it.copy(checking = true) }
        try {
            val ids = Repo.state.value.products.filter { !it.paused }
                .sortedBy { it.lastCheck } // se o Android interromper, os que faltaram vão primeiro na próxima
                .map { it.id }
            val tipos = ids.mapNotNull { pesquisar(ctx, it)?.kind }
            if (tipos.isNotEmpty()) {
                val novos = tipos.count { it == "queda" || it == "alta" || it == "voltou" || it == "primeiro" }
                Repo.avisar(
                    "Pesquisa concluída em " + tipos.size + (if (tipos.size == 1) " produto: " else " produtos: ") +
                        when (novos) {
                            0 -> "nenhum preço mudou"
                            1 -> "1 com preço novo"
                            else -> "$novos com preço novo"
                        }
                )
            }
        } finally {
            Repo.update { s ->
                s.copy(checking = false, settings = s.settings.copy(lastRun = System.currentTimeMillis()))
            }
        }
    }

    suspend fun runOne(ctx: Context, id: String) {
        Repo.update { it.copy(checking = true) }
        try {
            pesquisar(ctx, id)?.let { Repo.avisar(it.text) }
        } finally {
            Repo.update { it.copy(checking = false) }
        }
    }

    /** Pesquisa um produto, marcando-o como "em andamento", e guarda a mensagem do resultado. */
    private suspend fun pesquisar(ctx: Context, id: String): Resultado? {
        Repo.update { it.copy(checkingIds = it.checkingIds + id) }
        try {
            val r = checkOne(ctx, id) ?: return null
            Repo.editProduct(id) { it.copy(resultMsg = r.text, resultKind = r.kind) }
            return r
        } finally {
            Repo.update { it.copy(checkingIds = it.checkingIds - id) }
        }
    }

    private suspend fun checkOne(ctx: Context, id: String): Resultado? {
        // leituras antigas que a regra atual não aceitaria (peça, outro modelo) saem do histórico
        Repo.state.value.products.firstOrNull { it.id == id }?.let { p ->
            val m = Matcher(p.name, p.model, p.codes)
            Repo.descartar(id) {
                it.how != "link" && it.how != "manual" && it.title.isNotBlank() && p.links.none { l -> l.url == it.url } &&
                    m.avaliar(it.title).nivel == Nivel.NAO
            }
        }
        val before = Repo.state.value
        val p0 = before.products.firstOrNull { it.id == id } ?: return null
        val res = PriceFetcher.fetch(p0, before.settings)
        val now = System.currentTimeMillis()
        // o menor preço entre os anúncios com a maior certeza (código/link, depois descrição, depois parecido)
        val certeza = res.quotes.maxOfOrNull { it.certeza } ?: 0
        val best = res.quotes.filter { it.certeza == certeza }.minByOrNull { it.price }
        // preço lido por você na página da loja vale por 3 dias, se a busca automática não trouxe outro dela
        val lojasLidas = res.quotes.map { it.store }.toSet()
        val manuais = Repo.state.value.products.firstOrNull { it.id == id }?.offers.orEmpty()
            .filter { it.how == "manual" && now - it.time < (if (it.store in res.indisponiveis) 12 * 3_600_000L else 3 * 86_400_000L) && it.store !in lojasLidas }
        // um preço por loja (o menor de cada), do mais barato para o mais caro
        val ofertas = res.quotes.groupBy { if (it.url.isNotBlank()) it.url else it.store }
            .map { (_, qs) -> qs.minBy { it.price } }
            .sortedBy { it.price }
            .map { PricePoint(now, it.price, it.store, it.url, it.title, it.como) }
            .plus(manuais).sortedBy { it.price }
        var fired: AlertItem? = null

        val falhas = res.status.entries.filter { !it.value.ok }
            .joinToString("; ") { it.key + ": " + it.value.message }

        Repo.update { st ->
            val p = st.products.firstOrNull { it.id == id } ?: return@update st
            val status = st.status + res.status
            // nenhuma leitura automática, ou a manual continua sendo a mais barata: mantém o histórico como está
            val manual = manuais.minByOrNull { it.price }
            if (manual != null && (best == null || manual.price <= best.price)) {
                return@update st.copy(
                    status = status,
                    products = st.products.map {
                        if (it.id == id) it.copy(lastCheck = now, lastError = falhas.ifBlank { null }, offers = ofertas, linkMsgs = res.linkMsgs) else it
                    }
                )
            }
            // sem internet não dá para dizer que o produto acabou: mantém as ofertas que já existiam
            if (best == null && res.semRede) {
                return@update st.copy(
                    status = status,
                    products = st.products.map { if (it.id == id) it.copy(lastError = "Sem internet na última tentativa. " + falhas, linkMsgs = res.linkMsgs) else it }
                )
            }
            if (best == null) {
                val err = if (res.status.isEmpty()) "Nenhuma fonte ativa (confira se há link cadastrado e a loja está ligada em Fontes)"
                else (if (res.indisponiveis.isNotEmpty()) "Indisponível em: " + res.indisponiveis.sorted().joinToString(", ") + ". " else "Nenhum preço encontrado. ") +
                    res.status.entries.filter { !it.value.ok && it.key !in res.indisponiveis }.joinToString("; ") { it.key + ": " + it.value.message }
                return@update st.copy(
                    status = status,
                    products = st.products.map { if (it.id == id) it.copy(lastCheck = now, lastError = err, offers = emptyList(), linkMsgs = res.linkMsgs) else it }
                )
            }
            val (np0, alert) = record(p, best, now)
            val np = np0.copy(
                offers = ofertas,
                linkMsgs = res.linkMsgs,
                lastError = if (ofertas.size < 3 && falhas.isNotEmpty()) falhas else null
            )
            fired = alert
            st.copy(
                status = status,
                products = st.products.map { if (it.id == id) np else it },
                alerts = if (alert != null) (listOf(alert) + st.alerts).take(60) else st.alerts
            )
        }

        val a = fired
        if (a != null) notifyIfAllowed(ctx, a)
        val depois = Repo.state.value.products.firstOrNull { it.id == id } ?: return null
        return resultadoDe(p0, depois, res.semRede, res.indisponiveis.isNotEmpty())
    }

    /** Registra um preço que o usuário leu abrindo a página da loja dentro do app. */
    fun registrarManual(ctx: Context, id: String, loja: String, preco: Double, url: String, titulo: String) {
        val now = System.currentTimeMillis()
        val q = PriceFetcher.Quote(loja, preco, url, titulo, "manual")
        var fired: AlertItem? = null
        Repo.update { st ->
            val p = st.products.firstOrNull { it.id == id } ?: return@update st
            val ofertas = (p.offers.filter { it.store != loja } + PricePoint(now, preco, loja, url, titulo, "manual")).sortedBy { it.price }
            // só entra no histórico se for o melhor preço do momento
            val (np0, alert) = if (ofertas.first().store == loja) record(p, q, now) else Pair(p, null)
            fired = alert
            st.copy(
                products = st.products.map { if (it.id == id) np0.copy(offers = ofertas, linkMsgs = p.linkMsgs - url) else it },
                alerts = if (alert != null) (listOf(alert) + st.alerts).take(60) else st.alerts
            )
        }
        val a = fired
        if (a != null) notifyIfAllowed(ctx, a)
    }

    private fun refLabel(compare: String): String = when (compare) {
        "media" -> "média"
        "menor" -> "menor do período"
        else -> "antes"
    }

    /**
     * Grava a leitura no histórico (período escolhido no cadastro) e atualiza o menor valor.
     * Se o preço e a loja forem iguais aos da última leitura, só atualiza o horário dela.
     */
    private fun record(p: Product, q: PriceFetcher.Quote, now: Long): Pair<Product, AlertItem?> {
        val hist = p.history
        val last = hist.lastOrNull()
        val base: Double? = when (p.compare) {
            "media" -> if (hist.isEmpty()) null else hist.map { it.price }.average()
            "menor" -> if (hist.isEmpty()) null else hist.minOf { it.price }
            else -> last?.price
        }

        val comNovo: List<PricePoint> =
            if (last != null && last.price == q.price && last.store == q.store) {
                hist.dropLast(1) + last.copy(time = now, url = q.url, title = q.title, how = q.como)
            } else {
                hist + PricePoint(now, q.price, q.store, q.url, q.title, q.como)
            }
        // guarda só o período escolhido no cadastro (o menor valor histórico fica à parte)
        val limite = now - p.keepDays * 86_400_000L
        var newHist = comNovo.filter { it.time >= limite }
        if (newHist.isEmpty()) newHist = comNovo.takeLast(1)
        newHist = newHist.takeLast(500)

        val oldLow = p.lowest
        val isNewLow = oldLow == null || q.price < oldLow.price
        val low: PricePoint? = if (isNewLow) PricePoint(now, q.price, q.store, q.url, q.title, q.como) else oldLow

        val drop = base != null && q.price < base && q.price <= base * (1 - p.alertPct / 100.0)
        val alvo = p.targetPrice
        val target = alvo != null && q.price <= alvo
        val fresh = p.lastAlertPrice == null || p.lastAlertPrice != q.price

        var alert: AlertItem? = null
        var lastAlert = p.lastAlertPrice
        if (!q.similar && fresh && (drop || target || (isNewLow && hist.isNotEmpty()))) {
            val kind: String
            val title: String
            val text: String
            if (drop && base != null) {
                val pct = (base - q.price) / base * 100.0
                kind = "queda"
                title = p.name + " caiu " + Fmt.pctPlain(pct)
                text = q.store + " · " + Fmt.money(q.price) + " (" + refLabel(p.compare) + " " + Fmt.money(base) + ")"
            } else if (target && alvo != null) {
                kind = "alvo"
                title = p.name + " atingiu o preço-alvo"
                text = q.store + " · " + Fmt.money(q.price) + " (alvo " + Fmt.money(alvo) + ")"
            } else {
                kind = "menor"
                title = p.name + " no menor preço registrado"
                text = q.store + " · " + Fmt.money(q.price)
            }
            alert = AlertItem(Repo.newId(), now, p.id, title, text, kind, true)
            lastAlert = q.price
        }

        val np = p.copy(
            history = newHist,
            lowest = low,
            lastAlertPrice = lastAlert,
            lastCheck = now,
            lastError = null
        )
        return Pair(np, alert)
    }

    private fun notifyIfAllowed(ctx: Context, a: AlertItem) {
        val s = Repo.state.value.settings
        if (!s.notifications) return
        if (s.quiet) {
            val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
            if (h >= 22 || h < 7) return
        }
        Notifier.show(ctx, a)
    }
}
