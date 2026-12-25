package com.willian.cacadorprecos.net

import com.willian.cacadorprecos.data.Product
import com.willian.cacadorprecos.data.Settings
import com.willian.cacadorprecos.data.StoreDef
import com.willian.cacadorprecos.data.StoreStatus
import com.willian.cacadorprecos.data.Stores
import com.willian.cacadorprecos.data.Txt
import com.willian.cacadorprecos.data.Fmt
import com.willian.cacadorprecos.data.certezaDe
import com.willian.cacadorprecos.data.chaveAnuncio
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Busca os preços de um produto em três frentes: links cadastrados, busca nas lojas da lista
 * e busca livre na web (só em grandes lojas). Todo anúncio passa pelo [Matcher].
 */
object PriceFetcher {

    /** [como] = "link", "manual", "codigo", "pagina", "descricao" ou "parecido". */
    data class Quote(
        val store: String,
        val price: Double,
        val url: String,
        val title: String,
        val como: String
    ) {
        val similar: Boolean get() = como == "parecido"
        /** Certeza de que é o produto: 3 = código ou link, 2 = descrição, 1 = parecido. */
        val certeza: Int get() = certezaDe(como)
    }

    data class Result(
        val quotes: List<Quote>,
        val status: Map<String, StoreStatus>,
        val linkMsgs: Map<String, String> = emptyMap()
    ) {
        /** Lojas em que o produto foi encontrado, mas está sem estoque. */
        val indisponiveis: Set<String> get() = status.filter { !it.value.ok && it.value.message.startsWith(INDISPONIVEL) }.keys
        /** Nenhuma página abriu: falta de internet, e não falta do produto. */
        val semRede: Boolean get() = quotes.isEmpty() && status.isNotEmpty() && status.values.all {
            it.message.contains("Sem internet") || it.message.contains("não abriu no celular")
        }
    }

    const val INDISPONIVEL = "Produto indisponível"

    /** Resultado de uma loja: as ofertas aceitas e o que mostrar na tela Fontes. */
    private class Leitura(val quotes: List<Quote>, val status: StoreStatus)

    private class Indisponivel : IOException("$INDISPONIVEL nesta loja")

    private class Bloqueada : IOException("A loja bloqueou a leitura automática")

    /** O navegador oculto é pesado: uma página por vez. */
    private val navegador = Mutex()

    suspend fun fetch(p: Product, s: Settings): Result = withContext(Dispatchers.IO) {
        val m = Matcher.de(p)
        val status = HashMap<String, StoreStatus>()
        val linkMsgs = HashMap<String, String>()
        val quotes = ArrayList<Quote>()
        val comLink = HashSet<String>()

        // Frente 1: links cadastrados
        if (p.searchRegistered) {
            for (l in p.links) {
                if (l.store in s.disabledStores) continue
                comLink.add(l.store)
                val now = System.currentTimeMillis()
                try {
                    val (preco, titulo) = lerLink(l.store, l.url, m)
                    quotes.add(Quote(l.store, preco, l.url, titulo, "link"))
                    if (status[l.store]?.ok != false) status[l.store] = StoreStatus(true, now, "OK")
                    linkMsgs[l.url] = "ok"
                } catch (e: Exception) {
                    if (e is CancellationException && e !is TimeoutCancellationException) throw e
                    status[l.store] = StoreStatus(false, now, erro(e))
                    linkMsgs[l.url] = if (e is Indisponivel) erro(e) + " no momento" else "falhou: " + erro(e)
                }
                delay(400)
            }
        }

        // Frente 2: busca nas lojas da lista, três por vez
        if (s.openSearch && p.searchOpen) {
            val lojas = Stores.ALL.filter { !it.web && p.tipo in it.tipos && it.name !in s.disabledStores && it.name !in comLink }
            val vagas = Semaphore(3)
            coroutineScope {
                lojas.map { st ->
                    async { vagas.withPermit { st.name to protegido { buscarNaLoja(st, p, s, m) } } }
                }.awaitAll()
            }.forEach { (nome, r) ->
                status[nome] = r.status
                quotes.addAll(r.quotes)
            }

            // Frente 3: busca livre, para as lojas que ainda não responderam
            val web = Stores.ALL.firstOrNull { it.web && it.name !in s.disabledStores }
            if (web != null) {
                val jaTem = quotes.filter { it.certeza >= 2 }.map { it.store }.toSet() + comLink +
                    p.links.map { Stores.nameFor(it.url) } + s.disabledStores
                val r = protegido { buscaLivre(web, s, m, jaTem, p.openWeb) }
                status[web.name] = r.status
                quotes.addAll(r.quotes)
            }
        }

        val aceitos = quotes.filter { (!it.similar || p.allowSimilar) && (it.como == "link" || chaveAnuncio(it.url, it.title) !in p.recusados) }
        // genérico aparece identificado ao lado da loja
        val marcados = aceitos.map {
            if (p.tipo == Categorias.REMEDIO && Txt.norm(it.title).contains("generico")) it.copy(store = it.store + " (genérico)") else it
        }
        val bons = semDestoantes(marcados, p)
        for (q in marcados - bons.toSet()) {
            status[q.store] = StoreStatus(false, System.currentTimeMillis(), Fmt.money(q.price) + " ignorado, baixo demais para este produto: \"" + q.title.take(60) + "\"")
        }
        Result(bons, status, linkMsgs)
    }

    private suspend fun protegido(bloco: suspend () -> Leitura): Leitura =
        try {
            bloco()
        } catch (e: Exception) {
            if (e is CancellationException && e !is TimeoutCancellationException) throw e
            Leitura(emptyList(), StoreStatus(false, System.currentTimeMillis(), erro(e)))
        }

    // ---------- busca em uma loja ----------

    private suspend fun buscarNaLoja(st: StoreDef, p: Product, s: Settings, m: Matcher): Leitura {
        val vistos = LinkedHashMap<String, PriceParser.Hit>()
        val quotes = ArrayList<Quote>()
        var bloqueio = false
        var ultimaFalha: Exception? = null
        var esgotado = false

        for (q in m.consultas()) {
            val hits = try {
                lerBusca(st, s, q).filter { chaveAnuncio(it.url, it.title) !in p.recusados }
            } catch (e: Bloqueada) {
                bloqueio = true
                break // insistir em outra pesquisa não adianta
            } catch (e: Exception) {
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
                ultimaFalha = e
                continue
            }
            hits.forEach { vistos.putIfAbsent(it.url + "|" + it.title, it) }

            val exatos = hits.filter { m.avaliar(it.title, it.card).nivel == Nivel.CODIGO }
            // abre a página do escolhido para confirmar que ainda está à venda; se não estiver, tenta o próximo
            var restam = exatos
            for (vez in 0 until 3) {
                val h = menorConfiavel(restam) ?: break
                val pg = if (h.url.startsWith("http") && !h.url.startsWith(Stores.searchUrl(st, s, q)))
                    tentar { PriceParser.lerPagina(Http.get(h.url), m) } else null
                if (pg != null && pg.indisponivel) {
                    esgotado = true
                    restam = restam.filter { it.url != h.url }
                    continue
                }
                quotes.add(Quote(st.name, h.price, h.url, h.title, "codigo"))
                break
            }
            if (quotes.isNotEmpty() || esgotado) break
            delay(400)
        }

        if (quotes.isEmpty() && !esgotado && vistos.isNotEmpty()) quotes.addAll(pelaDescricao(st, vistos.values.toList(), m))

        val now = System.currentTimeMillis()
        val melhor = quotes.maxOfOrNull { it.certeza } ?: 0
        val st0 = when {
            melhor == 3 -> StoreStatus(true, now, "OK")
            melhor == 2 -> StoreStatus(true, now, "Pela descrição")
            melhor == 1 && p.allowSimilar -> StoreStatus(true, now, "Só anúncio parecido")
            esgotado -> StoreStatus(false, now, "$INDISPONIVEL nesta loja")
            vistos.isNotEmpty() -> {
                val perto = vistos.values.maxByOrNull { m.nota(it.title) }!!
                val motivo = m.avaliar(perto.title, perto.card).motivo.ifBlank { "código não confirmado" }
                StoreStatus(false, now, vistos.size.toString() + " anúncios, nenhum é o produto. Mais próximo: \"" + perto.title.take(60) + "\" (" + motivo + ")")
            }
            bloqueio -> StoreStatus(false, now, "A loja bloqueou a leitura automática")
            ultimaFalha != null -> StoreStatus(false, now, erro(ultimaFalha))
            else -> StoreStatus(false, now, "A pesquisa não trouxe nenhum anúncio")
        }
        return Leitura(quotes, st0)
    }

    /**
     * Nenhum título trouxe o código. Abre a página dos anúncios que mais batem com a descrição e
     * procura o código na ficha técnica. Sem código em lugar nenhum, a descrição quase idêntica ainda vale.
     */
    private suspend fun pelaDescricao(st: StoreDef, hits: List<PriceParser.Hit>, m: Matcher): List<Quote> {
        val cand = hits.map { it to m.avaliar(it.title, it.card) }
            .filter { it.second.nivel != Nivel.NAO }
            .sortedWith(compareBy<Pair<PriceParser.Hit, Avaliacao>> { it.second.nivel.ordinal }.thenByDescending { it.second.nota }.thenBy { it.first.price })
        val confirmados = ArrayList<Quote>()
        val porDescricao = ArrayList<PriceParser.Hit>()
        val parecidos = ArrayList<PriceParser.Hit>()

        cand.forEachIndexed { i, (h, a) ->
            var veredito = Conferencia.INCONCLUSIVO
            var preco = h.price
            if (m.temCodigo && i < 4 && confirmados.isEmpty() && h.url.startsWith("http")) {
                val pg = abrirProduto(h.url, m) { conferir(it, m) == Conferencia.INCONCLUSIVO }
                if (pg != null) {
                    veredito = conferir(pg, m)
                    if (pg.indisponivel) veredito = Conferencia.OUTRO
                    if (pg.preco != null) preco = pg.preco
                }
                delay(300)
            }
            when {
                veredito == Conferencia.E_ELE -> confirmados.add(Quote(st.name, preco, h.url, h.title, "pagina"))
                veredito == Conferencia.OUTRO -> Unit
                a.nivel == Nivel.DESCRICAO -> porDescricao.add(h)
                else -> parecidos.add(h)
            }
        }
        if (confirmados.isNotEmpty()) return confirmados.take(1)
        menorConfiavel(porDescricao)?.let { return listOf(Quote(st.name, it.price, it.url, it.title, "descricao")) }
        menorConfiavel(parecidos)?.let { return listOf(Quote(st.name, it.price, it.url, it.title, "parecido")) }
        return emptyList()
    }

    private suspend fun lerBusca(st: StoreDef, s: Settings, q: String): List<PriceParser.Hit> {
        // Catálogo da própria loja em JSON, quando existe: traz referência, EAN e estoque
        val api = st.apiUrl?.invoke(q)
        if (api != null) {
            val r = tentar { PriceParser.parseJson(Http.get(api), "https://" + st.host) }
            if (!r.isNullOrEmpty()) return r
        }
        val url = Stores.searchUrl(st, s, q)
        var falha: Exception? = null
        try {
            val html = Http.get(url)
            val r = PriceParser.parseSearch(html, url, st)
            if (r.isNotEmpty()) return r
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            falha = e
        }
        // sem anúncios ou com erro: a página pode ser montada por JavaScript
        val html = try {
            naveg(url)
        } catch (e: IOException) {
            throw falha ?: e
        }
        val r = PriceParser.parseSearch(html, url, st)
        if (r.isEmpty() && PriceParser.ehBloqueio(html)) throw Bloqueada()
        return r
    }

    // ---------- busca livre ----------

    /** Pesquisa na web e abre só páginas de grandes lojas (lista em [Stores.CONFIAVEIS]). */
    private suspend fun buscaLivre(st: StoreDef, s: Settings, m: Matcher, jaTem: Set<String>, qualquer: Boolean): Leitura {
        val links = LinkedHashMap<String, String>() // loja -> endereço
        for (q in m.consultas().take(2)) {
            val url = Stores.searchUrl(st, s, "$q preço comprar")
            var achados = tentar { WebSearch.links(Http.get(url), url) } ?: emptyList()
            if (achados.isEmpty()) achados = tentar { val u = WebSearch.reserva("$q preço comprar"); WebSearch.links(naveg(u), u) } ?: emptyList()
            for (u in achados) {
                // com a busca aberta, loja desconhecida também entra (marcada como não verificada na tela)
                val loja = Stores.confiavel(u) ?: (if (qualquer && !Stores.verificada(u)) Stores.aberta(u) else null)?.let { if (Stores.verificada(u) || Stores.confiavel(u) != null) it else "$it (não verificada)" } ?: continue
                if (loja !in jaTem) links.putIfAbsent(loja, u)
            }
            if (links.size >= (if (qualquer) 10 else 6)) break
            delay(500)
        }
        val quotes = ArrayList<Quote>()
        for ((loja, u) in links.entries.take(if (qualquer) 10 else 7)) {
            val pg = abrirProduto(u, m) { it.preco == null } ?: continue
            val preco = pg.preco ?: continue
            if (pg.indisponivel) continue
            val a = m.avaliar(pg.titulo)
            val como = when {
                conferir(pg, m) == Conferencia.OUTRO -> null
                a.nivel == Nivel.CODIGO -> "codigo"
                conferir(pg, m) == Conferencia.E_ELE && a.nivel != Nivel.NAO -> "pagina"
                a.nivel == Nivel.DESCRICAO -> "descricao"
                a.nivel == Nivel.PARECIDO -> "parecido"
                else -> null
            } ?: continue
            quotes.add(Quote(loja, preco, u, pg.titulo, como))
            delay(300)
        }
        val now = System.currentTimeMillis()
        val bons = quotes.count { !it.similar }
        return Leitura(
            quotes,
            when {
                bons > 0 -> StoreStatus(true, now, "OK")
                links.isEmpty() -> StoreStatus(false, now, if (qualquer) "Nenhuma página nova encontrada" else "Nenhuma página nova de grande loja encontrada")
                else -> StoreStatus(false, now, links.size.toString() + " páginas abertas, nenhuma confirmada com preço")
            }
        )
    }

    // ---------- páginas de produto ----------

    private enum class Conferencia { E_ELE, OUTRO, INCONCLUSIVO }

    /** O código aparece no título, na ficha técnica ou nos códigos da página? */
    private fun conferir(pg: PriceParser.Pagina, m: Matcher): Conferencia {
        if (!m.temCodigo) return Conferencia.INCONCLUSIVO
        // o campo "Modelo" da ficha manda: se for de outro produto, a citação do código não conta
        if (pg.modelos.any { m.temCodigoEm(it) } || m.temCodigoEm(pg.titulo)) return Conferencia.E_ELE
        if (pg.modelos.any { m.outroCodigoEm(it) != null }) return Conferencia.OUTRO
        if (m.outroCodigoEm(pg.titulo) != null) return Conferencia.OUTRO
        return if (m.temCodigoEm(pg.identificacao)) Conferencia.E_ELE else Conferencia.INCONCLUSIVO
    }

    /** Abre a página direto; se [insistir] disser que faltou algo, abre no navegador oculto. */
    private suspend fun abrirProduto(url: String, m: Matcher, insistir: (PriceParser.Pagina) -> Boolean): PriceParser.Pagina? {
        val direta = tentar { PriceParser.lerPagina(Http.get(url), m) }
        if (direta != null && !direta.bloqueada && !insistir(direta)) return direta
        val naveg = tentar { PriceParser.lerPagina(naveg(url), m) }
        return listOfNotNull(naveg, direta).firstOrNull { !it.bloqueada }
    }

    /** Lê um link cadastrado. No Mercado Livre tenta primeiro a API pública do anúncio, depois a página. */
    private suspend fun lerLink(store: String, url: String, m: Matcher): Pair<Double, String> {
        val id = if (store == "Mercado Livre") MercadoLivre.itemId(url) else null
        if (id != null) tentar { MercadoLivre.viaApi(id) }?.let { return it }

        val falhas = ArrayList<String>()
        var esgotado = false
        for (naveg in listOf(false, true)) {
            try {
                val pg = PriceParser.lerPagina(if (naveg) naveg(url) else Http.get(url), m)
                if (pg.bloqueada) throw Bloqueada()
                if (pg.indisponivel) throw Indisponivel()
                val preco = pg.preco ?: throw IOException("Preço não encontrado. Página aberta: \"" + pg.titulo.take(50) + "\"")
                // link que redirecionou para a página inicial, uma categoria ou outro item
                if (pg.titulo.isNotBlank() && !m.temCodigoEm(pg.identificacao) && m.nota(pg.titulo) < 0.3) {
                    throw IOException("O link abriu outro produto: \"" + pg.titulo.take(50) + "\"")
                }
                return preco to pg.titulo
            } catch (e: Exception) {
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
                if (e is Indisponivel) esgotado = true
                falhas.add(erro(e))
            }
        }
        if (esgotado) throw Indisponivel()
        // mostra o resultado das duas tentativas: ajuda a separar bloqueio, falta de rede e página diferente
        val unicas = falhas.distinct()
        throw IOException(if (unicas.size == 2) "direto: " + unicas[0] + " | navegador: " + unicas[1] else unicas.first())
    }

    // ---------- apoio ----------

    private suspend fun naveg(url: String): String = navegador.withLock {
        try {
            WebHtml.get(url)
        } catch (e: TimeoutCancellationException) {
            throw IOException("A página demorou demais para abrir")
        }
    }

    private suspend fun <T> tentar(bloco: suspend () -> T): T? =
        try {
            bloco()
        } catch (e: Exception) {
            if (e is CancellationException && e !is TimeoutCancellationException) throw e
            null
        }

    /** Menor preço, sem contar os que destoam muito dos outros (anúncio de peça ou isca). */
    private fun menorConfiavel(hits: List<PriceParser.Hit>): PriceParser.Hit? {
        val piso = piso(hits.map { it.price })
        return hits.filter { it.price >= piso }.minByOrNull { it.price }
    }

    /**
     * Abaixo de que valor um preço é suspeito. Com 3 ou mais, compara com o do meio;
     * com 2, só desconfia quando um custa menos de 35% do outro.
     */
    private fun piso(v: List<Double>): Double = when {
        v.size >= 3 -> mediana(v) * 0.45
        v.size == 2 -> v.max() * 0.35
        else -> 0.0
    }

    /**
     * Tira o que custa bem menos que o produto. A referência é o preço dos links e o que o usuário leu;
     * sem eles, os preços desta busca; com um só preço, o histórico. Link cadastrado sempre fica.
     */
    private fun semDestoantes(qs: List<Quote>, p: Product): List<Quote> {
        val certos = qs.filter { it.como == "link" }.map { it.price } + p.offers.filter { it.how == "manual" }.map { it.price }
        val firmes = qs.filter { it.certeza == 3 }.ifEmpty { qs }.map { it.price }
        val piso = when {
            certos.isNotEmpty() -> mediana(certos) * 0.45
            firmes.size >= 2 -> piso(firmes)
            p.history.size >= 3 -> mediana(p.history.map { it.price }) * 0.35
            else -> 0.0
        }
        // genérico costuma custar muito menos que o de marca: não entra no corte
        return qs.filter { it.como == "link" || it.store.endsWith("(genérico)") || it.price >= piso }
    }

    private fun mediana(v: List<Double>): Double = v.sorted()[v.size / 2]

    private fun erro(e: Exception): String {
        val m = when (e) {
            is java.net.UnknownHostException -> "Sem internet no momento da busca" + WebHtml.economia()
            is java.net.SocketTimeoutException -> "A loja demorou demais para responder"
            else -> e.message ?: e.javaClass.simpleName
        }
        return if (m.length > 220) m.substring(0, 220) else m
    }
}
