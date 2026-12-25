package com.willian.cacadorprecos.net

import com.willian.cacadorprecos.data.StoreDef
import com.willian.cacadorprecos.data.Txt
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URL

/** Leitura de preços e de dados do produto a partir das páginas das lojas. */
object PriceParser {

    /** Anúncio lido em uma página de busca. [card] = todo o texto do anúncio, com referências e EAN. */
    data class Hit(val title: String, val price: Double, val url: String, val card: String = "")

    /** Dados lidos na página de um produto. */
    data class Pagina(
        val titulo: String,
        val preco: Double?,
        /** Título, ficha técnica, descrição e códigos do produto principal (sem produtos relacionados). */
        val identificacao: String,
        /** Valores dos campos "Modelo", "Referência" e afins. */
        val modelos: List<String>,
        val indisponivel: Boolean,
        val bloqueada: Boolean
    )

    // ---------- valores ----------

    /** Converte "R$ 1.649,00", "1649.00", "1.649" etc. em número. */
    fun parseMoney(raw: String?): Double? {
        if (raw == null) return null
        val m = Regex("""\d[\d.,]*""").find(raw) ?: return null
        val s = m.value.trimEnd('.', ',')
        val lastDot = s.lastIndexOf('.')
        val lastCom = s.lastIndexOf(',')
        val limpo = when {
            lastDot >= 0 && lastCom >= 0 ->
                if (lastCom > lastDot) s.replace(".", "").replace(',', '.') else s.replace(",", "")
            lastCom >= 0 -> s.replace(".", "").replace(',', '.')
            lastDot >= 0 ->
                if (Regex("""^\d{1,3}(\.\d{3})+$""").matches(s)) s.replace(".", "") else s
            else -> s
        }
        val v = limpo.toDoubleOrNull() ?: return null
        return if (v > 0.0) v else null
    }

    private val RE_REAIS = Regex("""r\$\s*(\d{1,3}(?:\.\d{3})+(?:\s*,\s*\d{2})?|\d+(?:\s*,\s*\d{2})?)""")

    /**
     * Preço à vista em um texto de anúncio. Ignora parcela ("10x de R$ 219,90"), preço riscado
     * ("de R$ 2.999 por"), frete, cupom, cashback e desconto; entre os que sobram fica com o menor.
     */
    fun precoAVista(texto: String): Double? {
        val t = Txt.norm(texto).replace('\u00a0', ' ')
        val bons = ArrayList<Double>()
        val riscados = ArrayList<Double>()
        for (m in RE_REAIS.findAll(t)) {
            val v = parseMoney(m.groupValues[1].replace(" ", "")) ?: continue
            val antes = t.substring((m.range.first - 28).coerceAtLeast(0), m.range.first)
            val depois = t.substring(m.range.last + 1, (m.range.last + 26).coerceAtMost(t.length))
            if (Regex("""\d+\s*x\s*(de|sem juros( de)?|iguais de)?\s*$""").containsMatchIn(antes)) continue
            if (Regex("""(parcelas?( de)?|frete( de)?|entrega( por)?|cupom( de)?|economize|economia de|desconto de|ganhe|cashback( de)?|acima de|a partir de r\$ [\d.,]+ em)\s*$""").containsMatchIn(antes)) continue
            // preço só para clube, assinatura ou programa de laboratório
            if (Regex("""(clube|assinantes?|assinatura|programa de desconto|programa do laboratorio)\s*:?\s*(por)?\s*$""").containsMatchIn(antes)) continue
            if (Regex("""^\s*(no clube|para assinantes?|na assinatura|no programa)""").containsMatchIn(depois)) continue
            if (Regex("""^\s*(/\s*mes|por mes|de volta|de cashback|de desconto|off\b|em cupom|de frete)""").containsMatchIn(depois)) continue
            if (Regex("""\b(de|era|antes)\s*:?\s*$""").containsMatchIn(antes) && Regex("""^.{0,12}?\b(por|agora)\b|^\s*r\$""").containsMatchIn(depois)) {
                riscados.add(v)
                continue
            }
            bons.add(v)
        }
        val usar = bons.ifEmpty { riscados }
        if (usar.isEmpty()) return null
        val maior = usar.max()
        return usar.filter { it >= maior * 0.4 }.min()
    }

    // ---------- JSON-LD ----------

    /** Texto do campo; no Android, optString devolveria a palavra "null" quando o valor é nulo. */
    private fun JSONObject.txt(k: String): String = if (isNull(k)) "" else optString(k)

    private fun typeIs(o: JSONObject, vararg t: String): Boolean {
        val ty = o.opt("@type")
        val nomes = when (ty) {
            is String -> listOf(ty)
            is JSONArray -> (0 until ty.length()).map { ty.optString(it) }
            else -> emptyList()
        }
        return nomes.any { n -> t.any { n.substringAfterLast('/').equals(it, ignoreCase = true) } }
    }

    private fun collectProducts(node: Any?, out: MutableList<JSONObject>, prof: Int = 0) {
        if (prof > 12) return
        if (node is JSONObject) {
            if (typeIs(node, "Product", "ProductGroup")) out.add(node)
            val keys = node.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                if (k == "isRelatedTo" || k == "isSimilarTo") continue
                collectProducts(node.opt(k), out, prof + 1)
            }
        } else if (node is JSONArray) {
            for (i in 0 until node.length()) collectProducts(node.opt(i), out, prof + 1)
        }
    }

    private fun jsonLdProducts(doc: Document): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        for (s in doc.select("script[type=application/ld+json]")) {
            val txt = s.data().ifBlank { s.html() }.trim()
            if (txt.isEmpty()) continue
            try {
                collectProducts(JSONTokener(txt).nextValue(), out)
            } catch (e: Exception) {
                // JSON-LD malformado: ignora
            }
        }
        return out
    }

    /** Preço das ofertas; ignora oferta esgotada e em outra moeda. */
    private fun priceOf(offers: Any?): Double? {
        if (offers is JSONObject) {
            val moeda = offers.txt("priceCurrency")
            if (moeda.isNotBlank() && !moeda.equals("BRL", true) && moeda != "R$") return null
            if (esgotada(offers)) return null
            for (k in listOf("price", "lowPrice")) {
                if (offers.has(k)) {
                    val v = parseMoney(offers.opt(k)?.toString())
                    if (v != null) return v
                }
            }
            val esp = offers.opt("priceSpecification")
            val lista = when (esp) {
                is JSONObject -> listOf(esp)
                is JSONArray -> (0 until esp.length()).mapNotNull { esp.optJSONObject(it) }
                else -> emptyList()
            }
            lista.mapNotNull { parseMoney(it.opt("price")?.toString()) }.minOrNull()?.let { return it }
            if (offers.has("offers")) return priceOf(offers.opt("offers"))
        } else if (offers is JSONArray) {
            return (0 until offers.length()).mapNotNull { priceOf(offers.opt(it)) }.minOrNull()
        }
        return null
    }

    private fun esgotada(o: JSONObject): Boolean =
        Regex("OutOfStock|SoldOut|Discontinued", RegexOption.IGNORE_CASE).containsMatchIn(o.txt("availability"))

    private fun todasEsgotadas(offers: Any?): Boolean = when (offers) {
        is JSONObject -> esgotada(offers) || (!offers.has("availability") && offers.has("offers") && todasEsgotadas(offers.opt("offers")))
        is JSONArray -> offers.length() > 0 && (0 until offers.length()).all { todasEsgotadas(offers.opt(it)) }
        else -> false
    }

    private fun codigosLd(o: JSONObject): List<String> {
        val out = ArrayList<String>()
        for (k in listOf("sku", "mpn", "model", "gtin", "gtin8", "gtin12", "gtin13", "gtin14", "productID")) {
            val v = o.opt(k)
            if (v is JSONObject) out.add(v.txt("name")) else if (v != null && v != JSONObject.NULL) out.add(v.toString())
        }
        return out.filter { it.isNotBlank() }
    }

    // ---------- dados embutidos (JSON) ----------

    private val K_NOME = listOf("productName", "name", "title", "productTitle", "nome", "shortName")
    private val K_PRECO = listOf(
        "bestPrice", "priceWithDiscount", "price_with_discount", "spotPrice", "salePrice", "finalPrice", "currentPrice",
        "sellingPrice", "preco_desconto", "Price", "price", "lowPrice", "minPrice", "preco", "value"
    )
    private val K_CAIXA = listOf("price", "prices", "priceRange", "sellingPrice", "offers", "offer", "commertialOffer", "sellers", "items", "bestOffer", "priceInfo")
    private val K_URL = listOf("url", "link", "permalink", "productUrl", "canonicalUrl", "href", "path", "linkText", "slug")

    private fun valorDe(v: Any?): Double? = when (v) {
        is Number -> v.toDouble().takeIf { it > 0 }
        is String -> if (Regex("""^\s*(r\$)?\s*\d[\d.,]*\s*$""", RegexOption.IGNORE_CASE).matches(v)) parseMoney(v) else null
        else -> null
    }

    private fun precoJson(o: JSONObject, prof: Int = 0): Double? {
        val disp = o.opt("AvailableQuantity")
        if (disp is Number && disp.toInt() == 0) return null
        for (k in listOf("available", "isAvailable", "inStock")) if (o.opt(k) == false) return null
        if (esgotada(o) || Regex("unavailable|out_of_stock|esgotado|indisponivel").containsMatchIn(Txt.norm(o.txt("availability")))) return null
        for (k in K_PRECO) {
            if (k == "value" && prof == 0) continue
            valorDe(o.opt(k))?.let { return it }
        }
        if (prof >= 4) return null
        for (k in K_CAIXA) {
            val c = o.opt(k)
            if (c is JSONObject) precoJson(c, prof + 1)?.let { return it }
            if (c is JSONArray) {
                (0 until minOf(c.length(), 12)).mapNotNull { i -> c.optJSONObject(i)?.let { precoJson(it, prof + 1) } }
                    .minOrNull()?.let { return it }
            }
        }
        return null
    }

    private fun textos(node: Any?, out: StringBuilder, prof: Int = 0) {
        if (prof > 5 || out.length > 1500) return
        when (node) {
            is JSONObject -> { val ks = node.keys(); while (ks.hasNext()) textos(node.opt(ks.next()), out, prof + 1) }
            is JSONArray -> for (i in 0 until minOf(node.length(), 10)) textos(node.opt(i), out, prof + 1)
            is String -> if (node.length in 3..160 && !node.startsWith("http")) out.append(node).append(" | ")
            is Number -> out.append(node.toString()).append(" | ")
        }
    }

    private fun andar(node: Any?, baseUrl: String, out: MutableList<Hit>, prof: Int = 0) {
        if (prof > 22 || out.size > 150) return
        if (node is JSONObject) {
            val nome = K_NOME.map { node.opt(it) }.firstOrNull { it is String && it.length >= 10 } as String?
            val preco = if (nome != null) precoJson(node) else null
            if (nome != null && preco != null) {
                var u = K_URL.map { node.opt(it) }.firstOrNull { it is String && it.isNotBlank() } as String? ?: ""
                if (u.isNotBlank() && !u.startsWith("http") && !u.startsWith("/")) {
                    u = if (u.contains('/')) "/$u" else if (node.has("linkText")) "/$u/p" else ""
                }
                val sb = StringBuilder()
                textos(node, sb)
                out.add(Hit(nome, preco, if (u.isBlank()) baseUrl else absolute(baseUrl, u), sb.toString()))
                return
            }
            val ks = node.keys()
            while (ks.hasNext()) andar(node.opt(ks.next()), baseUrl, out, prof + 1)
        } else if (node is JSONArray) {
            for (i in 0 until node.length()) andar(node.opt(i), baseUrl, out, prof + 1)
        }
    }

    /** Produtos guardados em JSON dentro da página (__NEXT_DATA__ e parecidos). */
    private fun embutidos(doc: Document, baseUrl: String): List<Hit> {
        val out = ArrayList<Hit>()
        for (s in doc.select("script")) {
            if (s.attr("type") == "application/ld+json") continue
            val d = s.data().trim()
            if (d.length < 40 || !d.contains("rice") && !d.contains("reco")) continue
            val ini = when {
                d.startsWith("{") || d.startsWith("[") -> 0
                else -> Regex("""^(window\.|var |let |const )?[\w.\$\[\]"']+\s*=\s*(?=[\{\[])""").find(d)?.range?.last?.plus(1) ?: continue
            }
            try {
                andar(JSONTokener(d.substring(ini)).nextValue(), baseUrl, out)
            } catch (e: Exception) {
                // não é JSON puro
            } catch (e: StackOverflowError) {
                // JSON profundo demais
            }
        }
        return out
    }

    /** Resposta em JSON de uma API de catálogo da loja. */
    fun parseJson(txt: String, baseUrl: String): List<Hit> {
        val out = ArrayList<Hit>()
        try {
            andar(JSONTokener(txt).nextValue(), baseUrl, out)
        } catch (e: Exception) {
            return emptyList()
        }
        return out
    }

    // ---------- página de um produto ----------

    private const val RELACIONADOS =
        "[class*=related], [class*=Related], [class*=carousel], [class*=Carousel], [class*=recommend], [class*=Recommend], " +
            "[class*=shelf], [class*=Shelf], [class*=upsell], [class*=similar], [class*=Similar], [class*=vitrine], " +
            "[class*=breadcrumb], [class*=sponsored], [id*=related], [id*=Related], [id*=recommend], [id*=Recommend], " +
            "[id*=carousel], [id*=sims-], [id*=sp_detail], [cel_widget_id*=sims], [cel_widget_id*=sp_], [data-component-type*=sp-], [id*=similar], [data-testid*=related], [data-testid*=recommend], [data-testid*=carousel]"

    private const val FICHA =
        "table, dl, [class*=spec], [class*=Spec], [class*=ficha], [class*=Ficha], [class*=caracter], [class*=Caracter], " +
            "[class*=tecnic], [class*=Tecnic], [class*=attribute], [class*=Attribute], [id*=spec], [id*=Spec], " +
            "[id*=detailBullets], [id*=productDetails], [id*=caracter], [id*=Caracter], [data-testid*=spec]"

    private const val DESCRICAO =
        "#description, #descricao, [id*=description], [id*=Description], [id*=descricao], [class*=description], " +
            "[class*=Description], [class*=descricao], [class*=Descricao], [itemprop=description], #feature-bullets, #productTitle"

    private val BLOQUEIO = Regex(
        "nao e possivel acessar|access denied|acesso negado|captcha|robot check|are you (a )?human|voce e humano|" +
            "just a moment|verifique se voce|verificacao de seguranca|attention required|pardon our interruption|account-verification"
    )

    fun ehBloqueio(html: String): Boolean {
        val doc = Jsoup.parse(html)
        val url = Regex("""<!--URL:(.*?)-->""").find(html)?.groupValues?.get(1).orEmpty()
        if (BLOQUEIO.containsMatchIn(Txt.norm(doc.title() + " " + url))) return true
        val corpo = doc.body()?.text().orEmpty()
        return corpo.length < 900 && BLOQUEIO.containsMatchIn(Txt.norm(corpo))
    }

    /** Lê a página de um produto. [m] ajuda a escolher o produto certo quando a página traz vários. */
    fun lerPagina(html: String, m: Matcher): Pagina {
        val doc = Jsoup.parse(html)
        val bloqueada = ehBloqueio(html)
        val h1 = doc.select("h1").firstOrNull { it.text().length > 5 }?.text().orEmpty()
        val og = doc.selectFirst("meta[property=og:title]")?.attr("content").orEmpty()
        val nomes = listOf(h1, og, doc.title()).filter { it.isNotBlank() }

        // produto principal do JSON-LD: o que mais combina com o cadastro, dentre os que combinam com a página
        val lds = jsonLdProducts(doc).filter { it.txt("name").isNotBlank() || it.has("offers") }
        val principal = lds.maxByOrNull { o ->
            val n = o.txt("name")
            (if (m.temCodigoEm(n + " " + codigosLd(o).joinToString(" "))) 2.0 else 0.0) + m.nota(n) +
                (if (o.has("offers")) 0.2 else 0.0)
        }
        val titulo = (listOf(h1, principal?.txt("name").orEmpty(), og, doc.title())).firstOrNull { it.isNotBlank() }.orEmpty()

        var esgotado = false
        var preco: Double? = null
        if (principal != null) {
            preco = priceOf(principal.opt("offers"))
                ?: principal.optJSONArray("hasVariant")?.let { v -> (0 until v.length()).mapNotNull { i -> priceOf(v.optJSONObject(i)?.opt("offers")) }.minOrNull() }
            esgotado = preco == null && todasEsgotadas(principal.opt("offers"))
        }

        val emEstoque = principal != null && preco != null && Regex("InStock|InStoreOnly|LimitedAvailability", RegexOption.IGNORE_CASE)
            .containsMatchIn(principal.opt("offers")?.toString().orEmpty())

        val limpo = doc.clone()
        limpo.select("script, style, noscript, nav, footer, header, aside").remove()
        limpo.select(RELACIONADOS).filter { it.selectFirst("h1") == null }.forEach { it.remove() }

        // A disponibilidade vem antes do preço: página de produto esgotado mostra preço de outros itens
        if (!esgotado && !emEstoque) esgotado = semEstoque(limpo)
        if (esgotado) preco = null
        if (preco == null && !esgotado) preco = precoDaPagina(doc, limpo, m, nomes)

        val ident = ArrayList<String>()
        ident.addAll(nomes)
        if (principal != null) {
            ident.add(principal.txt("name"))
            ident.addAll(codigosLd(principal))
            ident.add(principal.txt("description").take(3000))
        }
        ident.add(doc.selectFirst("meta[name=description]")?.attr("content").orEmpty())
        limpo.select(FICHA).forEach { ident.add(it.text().take(4000)) }
        limpo.select(DESCRICAO).forEach { ident.add(it.text().take(4000)) }

        return Pagina(
            titulo = titulo,
            preco = preco,
            identificacao = ident.filter { it.isNotBlank() }.distinct().joinToString(" | ").take(40_000),
            modelos = camposModelo(limpo) + (principal?.let { p -> listOf("mpn", "model").map { p.txt(it) } } ?: emptyList()).filter { it.isNotBlank() },
            indisponivel = esgotado,
            bloqueada = bloqueada && preco == null
        )
    }

    private val SEM_ESTOQUE_CERTO = Regex(
        "nao temos previsao de quando|nao temos (mais )?(esse |este |o )?(produto )?(em )?estoque|(anuncio|publicacao) (pausad|finalizad|encerrad)[ao]|" +
            "este produto (esta|encontra-se|se encontra) (temporariamente )?(indisponivel|esgotado|fora de estoque)"
    )
    private val SEM_ESTOQUE_PROVAVEL = Regex(
        "produto (temporariamente )?(indisponivel|esgotado|fora de estoque|fora de linha)|(item|estoque) esgotado|" +
            "nao disponivel no momento|indisponivel no momento|avise-me quando|avisar quando chegar|me avise quando"
    )
    private val COMPRAR = Regex("^(comprar( agora)?|compre agora|(adicionar|colocar|por|botar) (ao|a|no|na) (carrinho|sacola|cesta)( de compras)?)$")

    /** O produto desta página está fora de venda? [doc] já sem vitrines e produtos relacionados. */
    private fun semEstoque(doc: Document): Boolean {
        // Amazon: bloco próprio de disponibilidade
        if (doc.selectFirst("#outOfStock, #outOfStock_feature_div #outOfStock") != null) return true
        doc.selectFirst("#availability")?.let {
            if (Regex("nao disponivel|indisponivel|nao temos previsao").containsMatchIn(Txt.norm(it.text()))) return true
        }
        val t = Txt.norm(doc.text())
        if (SEM_ESTOQUE_CERTO.containsMatchIn(t)) return true
        if (!SEM_ESTOQUE_PROVAVEL.containsMatchIn(t)) return false
        // com botão de compra ativo, o aviso é de outra voltagem, cor ou vendedor
        return doc.select("button, input[type=submit], input[type=button], a[role=button], a[class*=buy], a[class*=btn]").none { b ->
            !b.hasAttr("disabled") && b.attr("aria-disabled") != "true" &&
                COMPRAR.matches(Txt.norm(b.text().ifBlank { b.attr("value").ifBlank { b.attr("aria-label") } }).trim())
        }
    }

    private fun camposModelo(doc: Document): List<String> {
        val t = Txt.norm(doc.select(FICHA).joinToString(" | ") { it.text() })
        return Regex("""\b(?:modelo(?: detalhado| do fabricante)?|numero do modelo|referencia(?: do fabricante)?|part number)\s*:?\s+([a-z0-9][a-z0-9\-./]{3,24})""")
            .findAll(t).map { it.groupValues[1].trim('.', '-', '/') }.distinct().take(6).toList()
    }

    private fun precoDaPagina(doc: Document, limpo: Document, m: Matcher, nomes: List<String>): Double? {
        for (sel in listOf("meta[property=product:price:amount]", "meta[property=og:price:amount]", "meta[itemprop=price]")) {
            parseMoney(doc.selectFirst(sel)?.attr("content"))?.let { return it }
        }
        // Mercado Livre
        limpo.selectFirst(".ui-pdp-price__second-line .andes-money-amount, .ui-pdp-price .andes-money-amount:not(s)")?.let { el ->
            val f = el.selectFirst(".andes-money-amount__fraction")?.text()
            if (f != null) parseMoney(f + "," + (el.selectFirst(".andes-money-amount__cents")?.text() ?: "00"))?.let { return it }
        }
        val sels = listOf(
            "#corePriceDisplay_desktop_feature_div .priceToPay .a-offscreen", "#corePrice_feature_div .a-offscreen",
            "#corePriceDisplay_mobile_feature_div .a-offscreen", "#corePrice_mobile_feature_div .a-offscreen",
            "#apex_offerDisplay_mobile .a-offscreen", "#apex_offerDisplay_desktop .a-offscreen", "span.priceToPay .a-offscreen",
            "h4.finalPrice", "[class*=finalPrice]", "[data-testid=price-value]", "[data-testid=product-price]", "[itemprop=price]"
        )
        for (sel in sels) {
            val el = limpo.selectFirst(sel) ?: continue
            val v = if (el.hasAttr("content")) parseMoney(el.attr("content")) else precoAVista(el.text()) ?: parseMoney(el.text())
            if (v != null) return v
        }
        // Dados embutidos: só vale o objeto que tem o nome deste produto
        val base = nomes.map { Matcher.compacto(it) }
        embutidos(doc, "").filter { h ->
            val n = Matcher.compacto(h.title)
            m.temCodigoEm(h.title + " " + h.card) || base.any { b -> b.contains(n) || n.contains(b) && b.length > 12 }
        }.minByOrNull { it.price }?.let { return it.price }
        // Na Amazon o preço do produto só fica nos blocos acima; o resto da página é de outros itens
        if (doc.selectFirst("#productTitle, #dp, #ppd") != null) return null
        // Blocos de preço da página, sem as vitrines
        for (el in limpo.select("[class*=price], [class*=Price], [class*=preco], [class*=Preco], [id*=price], [id*=preco]")) {
            val t = el.text()
            if (t.length in 4..400) precoAVista(t)?.let { return it }
        }
        return null
    }

    // ---------- página de resultados de busca ----------

    private fun absolute(base: String, u: String): String =
        try {
            if (base.isBlank()) u else URL(URL(base), u).toString()
        } catch (e: Exception) {
            u
        }

    private fun priceFromItem(el: Element, st: StoreDef): Double? {
        if (st.priceSel.isBlank()) return null
        if (st.host.contains("mercadolivre")) {
            val atual = el.selectFirst(".poly-price__current .andes-money-amount")
                ?: el.select(".andes-money-amount").firstOrNull { it.tagName() != "s" && !it.className().contains("previous") }
                ?: return null
            val f = atual.selectFirst(".andes-money-amount__fraction")?.text() ?: return null
            return parseMoney(f + "," + (atual.selectFirst(".andes-money-amount__cents")?.text() ?: "00"))
        }
        // preço riscado não vale
        val e = el.select(st.priceSel).firstOrNull { x -> x.closest(".a-text-price, s, del, [data-a-strike=true]") == null } ?: return null
        return precoAVista(e.text()) ?: parseMoney(e.text())
    }

    fun parseSearch(html: String, baseUrl: String, st: StoreDef): List<Hit> {
        val doc = Jsoup.parse(html, baseUrl)
        val out = ArrayList<Hit>()

        if (st.itemSel.isNotBlank()) {
            for (el in doc.select(st.itemSel)) {
                val title = if (st.titleSel.isBlank()) "" else
                    el.select(st.titleSel).map { it.text().ifBlank { it.attr("aria-label") } }.maxByOrNull { it.length }.orEmpty()
                val price = priceFromItem(el, st) ?: precoAVista(el.text())
                val link = (if (st.linkSel.isBlank()) null else el.selectFirst(st.linkSel)) ?: el.selectFirst("a[href]")
                    ?: el.takeIf { it.hasAttr("href") }
                if (title.isNotBlank() && price != null) {
                    out.add(Hit(title, price, link?.absUrl("href").orEmpty().ifBlank { baseUrl }, cartao(el)))
                }
            }
        }
        for (o in jsonLdProducts(doc)) {
            val name = o.txt("name")
            val p = priceOf(o.opt("offers"))
            val u = o.txt("url").ifBlank { o.txt("@id") }
            if (name.isNotBlank() && p != null) {
                out.add(Hit(name, p, if (u.isBlank()) baseUrl else absolute(baseUrl, u), codigosLd(o).joinToString(" ")))
            }
        }
        // o site mudou de layout: usa os dados embutidos e, por último, os links com "R$" por perto
        if (out.isEmpty()) out.addAll(embutidos(doc, baseUrl))
        if (out.isEmpty()) out.addAll(generic(doc))
        return out.filterNot { ESGOTADO_NO_CARTAO.containsMatchIn(Txt.norm(it.card)) }.distinctBy { it.url + "|" + it.price + "|" + it.title }
    }

    private val ESGOTADO_NO_CARTAO = Regex("\\b(produto )?(indisponivel|esgotado)\\b|avise-me|nao disponivel")

    private fun cartao(el: Element): String {
        val extra = el.select("[aria-label], [title], img[alt]").joinToString(" ") { it.attr("aria-label") + " " + it.attr("title") + " " + it.attr("alt") }
        return (el.text() + " " + extra).take(1500)
    }

    /** Leitura genérica: o maior bloco em volta do link que ainda pertence a um só produto. */
    private fun generic(doc: Document): List<Hit> {
        val out = ArrayList<Hit>()
        for (a in doc.select("a[href]")) {
            if (out.size >= 80) break
            val href = a.absUrl("href")
            if (!href.startsWith("http")) continue
            var node: Element? = a
            var price: Double? = null
            var bloco: Element? = null
            var depth = 0
            while (node != null && depth < 6) {
                val destinos = node.select("a[href]").map { it.absUrl("href").substringBefore('?') }.distinct().size
                if (depth > 0 && destinos > 3 || node.text().length > 900) break
                price = precoAVista(node.text())
                if (price != null) {
                    bloco = node
                    break
                }
                node = node.parent()
                depth++
            }
            if (price == null || bloco == null) continue
            val nomes = listOf(
                a.attr("title"), a.attr("aria-label"), a.selectFirst("h2, h3, h4")?.text().orEmpty(),
                bloco.selectFirst("h2, h3, h4, [class*=name], [class*=title], [class*=Name], [class*=Title]")?.text().orEmpty(),
                a.selectFirst("img[alt]")?.attr("alt").orEmpty(), a.text().substringBefore("R$")
            )
            val title = nomes.map { it.substringBefore("R$").trim() }.firstOrNull { it.length >= 12 } ?: continue
            out.add(Hit(title, price, href, cartao(bloco)))
        }
        return out.distinctBy { it.url + it.price }
    }
}
