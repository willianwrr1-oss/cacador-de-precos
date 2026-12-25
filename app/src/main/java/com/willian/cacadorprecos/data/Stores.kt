package com.willian.cacadorprecos.data

import java.net.URI
import java.net.URLEncoder
import java.text.Normalizer

object Txt {
    fun norm(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "").lowercase()

    fun slug(s: String): String = norm(s).replace(Regex("[^a-z0-9]+"), "-").trim('-')

    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
}

/**
 * Loja de grande porte usada na busca aberta.
 * Os seletores CSS (itemSel, titleSel, priceSel, linkSel) servem para ler a página de resultados.
 * Se ficarem em branco, ou se o site mudar, o app tenta uma leitura genérica.
 */
data class StoreDef(
    val name: String,
    val host: String,
    val searchUrl: (String) -> String,
    val itemSel: String = "",
    val titleSel: String = "",
    val priceSel: String = "",
    val linkSel: String = "",
    /** Catálogo da loja em JSON, consultado antes da página (se não responder, usa a página). */
    val apiUrl: ((String) -> String)? = null,
    /** Busca livre: em vez de uma loja, é um buscador. */
    val web: Boolean = false,
    /** Categorias de produto pesquisadas nesta loja. */
    val tipos: Set<String> = setOf("eletro", "outros")
)

object Stores {
    const val BUSCA_LIVRE = "Busca livre (web)"

    private val GERAL = setOf("eletro", "outros", "movel")
    private val TODAS = setOf("eletro", "outros", "movel", "remedio")

    /** Lojas incluídas pelo usuário (atualizadas pelo [Repo] a cada mudança nos ajustes). */
    @Volatile
    private var extras: List<StoreDef> = emptyList()

    val ALL: List<StoreDef> get() = FIXAS.filter { !it.web } + extras + FIXAS.filter { it.web }

    fun definirLojas(lista: List<CustomStore>) {
        extras = lista.mapNotNull { def(it) }
    }

    private fun def(c: CustomStore): StoreDef? {
        val host = hostDe(c.search) ?: return null
        val busca = { q: String -> preencher(c.search, q) }
        // endereço no padrão das lojas VTEX: o catálogo da própria loja responde com preço e estoque
        val api: ((String) -> String)? =
            if (c.search.contains("map=ft")) { q -> vtex(URI(c.search.replace(MARCA, "x")).host, q) } else null
        return StoreDef(c.name, host, busca, apiUrl = api, tipos = c.tipos)
    }

    private fun preencher(modelo: String, q: String): String {
        val i = modelo.indexOf('?')
        val caminho = if (i < 0) modelo else modelo.substring(0, i)
        val consulta = if (i < 0) "" else modelo.substring(i)
        return caminho.replace(MARCA, Txt.enc(q).replace("+", "%20")) + consulta.replace(MARCA, Txt.enc(q))
    }

    private fun hostDe(url: String): String? = try {
        URI(url.trim().replace(MARCA, "x")).host?.lowercase()?.removePrefix("www.")
    } catch (e: Exception) {
        null
    }

    /**
     * Transforma o endereço de uma página de resultados em modelo de busca: descobre a palavra
     * pesquisada no parâmetro (_q, q, termo...) e troca por {busca}. Nulo se não der para saber.
     */
    fun modeloDe(url: String): String? {
        val u = url.trim()
        if (!u.startsWith("https://") && !u.startsWith("http://") || u.contains(' ') || hostDe(u) == null) return null
        if (u.contains(MARCA)) return u
        val termo = Regex("[?&](_q|q|k|s|w|term|termo|query|search|busca|keyword|text|ft|palavra|termoPesquisa|search_query)=([^&#]+)")
            .find(u)?.groupValues?.get(2) ?: return null
        val esc = Regex.escape(termo)
        // só trechos inteiros: valor de parâmetro ou pedaço do caminho
        return Regex("(?<=[=/])$esc(?=$|[&#/?])", RegexOption.IGNORE_CASE).replace(u.substringBefore('#'), MARCA)
    }

    /** O nome ou o endereço já pertencem a outra loja? */
    fun repetida(nome: String, url: String): Boolean {
        val host = hostDe(url)
        return ALL.any { Txt.norm(it.name) == Txt.norm(nome.trim()) || !it.web && it.host.removePrefix("www.") == host }
    }

    private val FIXAS: List<StoreDef> = listOf(
        StoreDef(
            "Amazon", "amazon.com.br",
            { q -> "https://www.amazon.com.br/s?k=" + Txt.enc(q) },
            "div[data-component-type=s-search-result]", "h2", "span.a-price span.a-offscreen", "h2 a, a:has(h2)", tipos = GERAL
        ),
        StoreDef(
            "Mercado Livre", "mercadolivre.com.br",
            { q -> "https://lista.mercadolivre.com.br/" + Txt.slug(q) },
            "li.ui-search-layout__item, div.ui-search-result__wrapper",
            "a.poly-component__title, .poly-component__title, h2.ui-search-item__title, h2, h3",
            ".poly-price__current .andes-money-amount__fraction, .andes-money-amount__fraction",
            "a.poly-component__title, .poly-component__title a, a.ui-search-link", tipos = GERAL
        ),
        StoreDef(
            "Magazine Luiza", "magazineluiza.com.br",
            { q -> "https://www.magazineluiza.com.br/busca/" + Txt.enc(q).replace("+", "%20") + "/" },
            "li[data-testid=product-card-container], a[data-testid=product-card-container]",
            "[data-testid=product-title], h2", "p[data-testid=price-value]", "a", tipos = GERAL
        ),
        StoreDef(
            "KaBuM!", "kabum.com.br",
            { q -> "https://www.kabum.com.br/busca/" + Txt.slug(q) },
            "article.productCard", "span.nameCard, h2, h3", "span.priceCard", "a.productLink"
        ),
        StoreDef(
            "Americanas", "americanas.com.br", { q -> "https://www.americanas.com.br/busca/" + Txt.slug(q) },
            apiUrl = { q -> vtex("www.americanas.com.br", q) }, tipos = GERAL
        ),
        StoreDef("Casas Bahia", "casasbahia.com.br", { q -> "https://www.casasbahia.com.br/" + Txt.slug(q) + "/b" }, tipos = GERAL),
        StoreDef(
            "Fast Shop", "fastshop.com.br",
            { q -> "https://site.fastshop.com.br/" + Txt.enc(q).replace("+", "%20") + "?_q=" + Txt.enc(q) + "&map=ft" },
            apiUrl = { q -> vtex("site.fastshop.com.br", q) }
        ),
        // Comparadores de preço (reúnem ofertas de várias lojas; ajudam quando uma loja bloqueia o app)
        StoreDef(
            "Buscapé", "buscape.com.br",
            { q -> "https://www.buscape.com.br/search?q=" + Txt.enc(q) },
            "[data-testid=\"product-card\"]",
            "[data-testid=\"product-card::name\"], h2",
            "[data-testid=\"product-card::price\"]",
            "a[href]", tipos = TODAS
        ),
        StoreDef(
            "Zoom", "zoom.com.br",
            { q -> "https://www.zoom.com.br/search?q=" + Txt.enc(q) },
            "[data-testid=\"product-card\"]",
            "[data-testid=\"product-card::name\"], h2",
            "[data-testid=\"product-card::price\"]",
            "a[href]", tipos = TODAS
        ),
        // Móveis
        StoreDef("MadeiraMadeira", "madeiramadeira.com.br", { q -> "https://www.madeiramadeira.com.br/busca?q=" + Txt.enc(q) }, tipos = setOf("movel")),
        StoreDef("Mobly", "mobly.com.br", { q -> "https://www.mobly.com.br/catalog/?q=" + Txt.enc(q) }, tipos = setOf("movel")),
        StoreDef("Tok&Stok", "tokstok.com.br", { q -> "https://www.tokstok.com.br/busca?q=" + Txt.enc(q) }, tipos = setOf("movel")),
        StoreDef("Leroy Merlin", "leroymerlin.com.br", { q -> "https://www.leroymerlin.com.br/search?term=" + Txt.enc(q) }, tipos = setOf("movel", "outros")),
        // Farmácias
        StoreDef("Drogasil", "drogasil.com.br", { q -> "https://www.drogasil.com.br/search?w=" + Txt.enc(q) }, tipos = setOf("remedio")),
        StoreDef("Droga Raia", "drogaraia.com.br", { q -> "https://www.drogaraia.com.br/search?w=" + Txt.enc(q) }, tipos = setOf("remedio")),
        StoreDef(
            "Drogaria São Paulo", "drogariasaopaulo.com.br", { q -> "https://www.drogariasaopaulo.com.br/" + Txt.enc(q).replace("+", "%20") },
            apiUrl = { q -> vtex("www.drogariasaopaulo.com.br", q) }, tipos = setOf("remedio")
        ),
        StoreDef(
            "Pague Menos", "paguemenos.com.br", { q -> "https://www.paguemenos.com.br/" + Txt.enc(q).replace("+", "%20") },
            apiUrl = { q -> vtex("www.paguemenos.com.br", q) }, tipos = setOf("remedio")
        ),
        StoreDef("Panvel", "panvel.com", { q -> "https://www.panvel.com/panvel/buscarProduto.do?termoPesquisa=" + Txt.enc(q) }, tipos = setOf("remedio")),
        StoreDef(BUSCA_LIVRE, "duckduckgo.com", { q -> "https://html.duckduckgo.com/html/?kl=br-pt&q=" + Txt.enc(q) }, web = true, tipos = setOf("eletro", "outros", "movel", "remedio"))
    )

    /** Grandes lojas aceitas na busca livre. Site fora desta lista nunca é aberto. */
    val CONFIAVEIS: Map<String, String> = linkedMapOf(
        "amazon.com.br" to "Amazon", "mercadolivre.com.br" to "Mercado Livre", "magazineluiza.com.br" to "Magazine Luiza",
        "magalu.com" to "Magazine Luiza", "kabum.com.br" to "KaBuM!", "americanas.com.br" to "Americanas",
        "casasbahia.com.br" to "Casas Bahia", "pontofrio.com.br" to "Ponto", "extra.com.br" to "Extra",
        "fastshop.com.br" to "Fast Shop", "carrefour.com.br" to "Carrefour", "leroymerlin.com.br" to "Leroy Merlin",
        "madeiramadeira.com.br" to "MadeiraMadeira", "havan.com.br" to "Havan", "colombo.com.br" to "Colombo",
        "angeloni.com.br" to "Angeloni", "polishop.com.br" to "Polishop", "webcontinental.com.br" to "WebContinental",
        "frigelar.com.br" to "Frigelar", "dufrio.com.br" to "Dufrio", "centralar.com.br" to "CentralAr",
        "leveros.com.br" to "Leveros", "pichau.com.br" to "Pichau", "terabyteshop.com.br" to "Terabyte",
        "drogaraia.com.br" to "Droga Raia", "drogasil.com.br" to "Drogasil", "paguemenos.com.br" to "Pague Menos",
        "drogariaspacheco.com.br" to "Drogarias Pacheco", "drogariasaopaulo.com.br" to "Drogaria São Paulo",
        "netshoes.com.br" to "Netshoes", "centauro.com.br" to "Centauro", "decathlon.com.br" to "Decathlon",
        "dell.com" to "Dell", "lenovo.com" to "Lenovo", "samsung.com" to "Samsung", "lg.com" to "LG",
        "electrolux.com.br" to "Electrolux", "brastemp.com.br" to "Brastemp", "consul.com.br" to "Consul",
        "loja.philco.com.br" to "Philco", "philco.com.br" to "Philco", "mondial.com.br" to "Mondial",
        "lojadomecanico.com.br" to "Loja do Mecânico", "mobly.com.br" to "Mobly", "tokstok.com.br" to "Tok&Stok",
        "panvel.com" to "Panvel", "petz.com.br" to "Petz", "cobasi.com.br" to "Cobasi"
    )

    /** Nome da grande loja dona do endereço, ou null se não for página de produto de loja aceita. */
    fun confiavel(url: String): String? {
        val u = try {
            URI(url.trim())
        } catch (e: Exception) {
            return null
        }
        val host = u.host?.lowercase() ?: return null
        val dono = (CONFIAVEIS + extras.associate { it.host to it.name }).entries
            .firstOrNull { host == it.key || host.endsWith("." + it.key) } ?: return null
        val cam = (u.path ?: "").lowercase()
        // site do fabricante: só a versão brasileira
        if (extras.none { it.host == dono.key } && !dono.key.endsWith(".br") && dono.key != "magalu.com" && dono.key != "panvel.com" && !Regex("^/(br|pt-br|pt/br|br/pt)(/|$)").containsMatchIn(cam)) return null
        if (cam.length < 6 || Regex("/(busca|search|s|blog|reviews?|lista|c|categoria|ajuda|noticias?)(/|$)").containsMatchIn(cam)) return null
        if (host.startsWith("lista.") || host.startsWith("blog.")) return null
        return dono.value
    }

    /** Sites que a busca aberta nunca usa: usados, redes sociais e conteúdo. */
    private val FORA = listOf(
        "olx.", "enjoei.", "youtube.", "facebook.", "instagram.", "tiktok.", "pinterest.", "reclameaqui.", "wikipedia.",
        "google.", "bing.", "duckduckgo.", "blogspot.", "wordpress.", "globo.com", "uol.com", "gov.br"
    )

    /** Loja qualquer (busca aberta): só https, endereço .br e página que não seja de busca ou conteúdo. */
    fun aberta(url: String): String? {
        val u = try {
            URI(url.trim())
        } catch (e: Exception) {
            return null
        }
        val host = u.host?.lowercase() ?: return null
        if (u.scheme?.lowercase() != "https" || !host.endsWith(".br") || FORA.any { host.contains(it) }) return null
        val cam = (u.path ?: "").lowercase()
        if (cam.length < 6 || Regex("/(busca|search|s|blog|reviews?|lista|c|categoria|ajuda|noticias?)(/|$)").containsMatchIn(cam)) return null
        return host.removePrefix("www.")
    }

    /** O endereço é de uma das grandes lojas conhecidas? */
    fun verificada(url: String): Boolean {
        val host = try {
            URI(url.trim()).host?.lowercase() ?: ""
        } catch (e: Exception) {
            ""
        }
        return CONFIAVEIS.keys.any { host == it || host.endsWith(".$it") } || ALL.any { !it.web && (host == it.host || host.endsWith("." + it.host)) }
    }

    private fun vtex(host: String, q: String): String =
        "https://" + host + "/api/catalog_system/pub/products/search?ft=" + Txt.enc(q).replace("+", "%20") + "&_from=0&_to=29"

    const val MARCA = "{busca}"
    private const val TOKEN = "zzbuscazz"

    /** Endereço de busca padrão da loja, com {busca} no lugar do produto. */
    fun defaultTemplate(st: StoreDef): String = st.searchUrl(TOKEN).replace(TOKEN, MARCA)

    /** Endereço de busca em uso (o editado pelo usuário ou o padrão). */
    fun template(st: StoreDef, s: Settings): String = s.storeUrls[st.name]?.takeIf { it.isNotBlank() } ?: defaultTemplate(st)

    /** Monta o endereço de busca para o produto. */
    fun searchUrl(st: StoreDef, s: Settings, q: String): String {
        val t = s.storeUrls[st.name]?.takeIf { it.isNotBlank() } ?: return st.searchUrl(q)
        val termo = if (t.contains("/" + MARCA) && !t.contains("=" + MARCA)) Txt.slug(q) else Txt.enc(q)
        return if (t.contains(MARCA)) t.replace(MARCA, termo) else t + termo
    }

    /** Descobre o nome da loja pelo endereço do link. */
    fun nameFor(url: String): String {
        val host = try {
            URI(url.trim()).host?.lowercase() ?: ""
        } catch (e: Exception) {
            ""
        }
        for (s in ALL) {
            if (!s.web && (host == s.host || host.endsWith("." + s.host))) return s.name
        }
        CONFIAVEIS.entries.firstOrNull { host == it.key || host.endsWith("." + it.key) }?.let { return it.value }
        val limpo = host.removePrefix("www.")
        return if (limpo.isBlank()) "Loja" else limpo
    }
}
