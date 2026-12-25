package com.willian.cacadorprecos.data

/** Uma leitura de preço guardada no histórico. */
data class PricePoint(
    val time: Long,
    val price: Double,
    val store: String,
    val url: String,
    /** Título do anúncio encontrado (para conferir se é o produto certo). */
    val title: String = "",
    /** Como o anúncio foi confirmado: "link", "manual", "codigo", "pagina", "descricao" ou "parecido". */
    val how: String = ""
)

/** Certeza de que o anúncio é o produto: 3 = código ou link, 2 = descrição, 1 = parecido. */
fun certezaDe(how: String): Int = when (how) {
    "descricao" -> 2
    "parecido" -> 1
    else -> 3
}

/** Identifica um anúncio sem os parâmetros de rastreio do endereço. */
fun chaveAnuncio(url: String, title: String): String {
    val u = url.substringBefore('?').substringBefore('#').trimEnd('/').lowercase()
    // endereço de propaganda muda a cada busca: usa o título
    return if (u.contains("//click") || u.contains("/mclics") || u.contains("/sspa/")) "t:" + Txt.slug(title) else u
}

/** Link de uma loja para acompanhar um produto (fonte cadastrada). */
data class ProductLink(
    val store: String,
    val url: String
)

data class Product(
    val id: String,
    /** Descrição do produto (ex.: "Fone de ouvido sem fio Sony com cancelamento de ruído"). */
    val name: String,
    /** Modelo exato (ex.: "WH-1000XM5"). Faz a busca ser precisa; pode ficar em branco. */
    val model: String = "",
    /** Outros códigos aceitos (EAN, referência do fabricante, SKU), separados por vírgula. */
    val codes: String = "",
    /** Por quantos dias as leituras ficam guardadas para comparação. */
    val keepDays: Int = 30,
    val category: String = "",
    /** "eletro", "remedio", "movel" ou "outros": define as regras de comparação. */
    val tipo: String = "eletro",
    /** Campos da categoria (dosagem, medidas...). Em branco = não conferido. */
    val attrs: Map<String, String> = emptyMap(),
    /** Busca livre em qualquer loja .br, e não só nas grandes. */
    val openWeb: Boolean = false,
    val targetPrice: Double? = null,
    val alertPct: Int = 5,
    /** "ultimo", "media" ou "menor" */
    val compare: String = "ultimo",
    val searchRegistered: Boolean = true,
    val searchOpen: Boolean = true,
    /** Aceitar anúncios parecidos quando nenhum traz o modelo no título. Desligado = só modelo exato. */
    val allowSimilar: Boolean = false,
    val paused: Boolean = false,
    val links: List<ProductLink> = emptyList(),
    /** Leituras do período escolhido em [keepDays] (a mais antiga primeiro). */
    val history: List<PricePoint> = emptyList(),
    /** Menor valor já verificado, guardado à parte. */
    val lowest: PricePoint? = null,
    val lastAlertPrice: Double? = null,
    val lastCheck: Long = 0L,
    val lastError: String? = null,
    /** Preços encontrados na última busca, um por loja, do menor para o maior. */
    val offers: List<PricePoint> = emptyList(),
    /** Resultado da última leitura de cada link cadastrado (endereço -> mensagem). */
    val linkMsgs: Map<String, String> = emptyMap(),
    /** Anúncios que o usuário marcou como "não é este produto" (ver [chaveAnuncio]). */
    val recusados: Set<String> = emptySet(),
    /** Mensagem da última pesquisa concluída e o tipo dela (ver [resultadoDe]). */
    val resultMsg: String = "",
    val resultKind: String = ""
) {
    /**
     * Melhor oferta disponível agora, vinda da última busca. Fica nula quando a busca não achou nenhuma
     * (por exemplo, produto esgotado): o último preço do histórico não vale como preço atual.
     */
    val current: PricePoint?
        get() = offers.sortedWith(compareByDescending<PricePoint> { certezaDe(it.how) }.thenBy { it.price }).firstOrNull()
            ?: history.lastOrNull()?.takeIf { lastCheck <= it.time }

    /** Já teve preço, mas a última busca não encontrou nenhuma oferta. */
    val semOferta: Boolean get() = history.isNotEmpty() && current == null

    /** Variação do último preço em relação ao preço anterior diferente. */
    val changePct: Double?
        get() {
            if (history.size < 2 || current?.price != history.last().price) return null
            val a = history[history.size - 2].price
            val b = history[history.size - 1].price
            return (b - a) / a * 100.0
        }
}

data class AlertItem(
    val id: String,
    val time: Long,
    val productId: String,
    val title: String,
    val text: String,
    /** "queda", "alvo" ou "menor" */
    val kind: String,
    val unread: Boolean
)

/** Loja incluída pelo usuário. [search] é o endereço de busca, com {busca} no lugar do produto. */
data class CustomStore(
    val name: String,
    val search: String,
    val tipos: Set<String>
)

data class Settings(
    val intervalMin: Int = 180,
    val defaultPct: Int = 5,
    val notifications: Boolean = true,
    val quiet: Boolean = false,
    val openSearch: Boolean = true,
    val disabledStores: Set<String> = emptySet(),
    /** Endereço de busca editado pelo usuário, por loja. {busca} é trocado pelo produto. */
    val storeUrls: Map<String, String> = emptyMap(),
    val lastRun: Long = 0L,
    val customStores: List<CustomStore> = emptyList()
)

data class StoreStatus(
    val ok: Boolean,
    val time: Long,
    val message: String
)

data class AppState(
    val products: List<Product> = emptyList(),
    val alerts: List<AlertItem> = emptyList(),
    val settings: Settings = Settings(),
    val status: Map<String, StoreStatus> = emptyMap(),
    val checking: Boolean = false,
    /** Produtos com pesquisa em andamento. */
    val checkingIds: Set<String> = emptySet()
)
