package com.willian.cacadorprecos.net

import com.willian.cacadorprecos.data.Product
import com.willian.cacadorprecos.data.Txt

/** Quanta certeza existe de que o anúncio é o produto cadastrado. */
enum class Nivel { CODIGO, DESCRICAO, PARECIDO, NAO }

/** [nota] de 0 a 1: quanto da descrição aparece no anúncio. [motivo] explica a recusa. */
data class Avaliacao(val nivel: Nivel, val nota: Double, val motivo: String = "")

/**
 * Compara anúncios com um produto cadastrado (descrição, modelo e códigos).
 * Não depende do Android, para poder ser testado fora do aparelho.
 *
 * Ordem: recusa o que é claramente outro item (acessório, usado, medida, versão ou marca
 * diferente); depois procura o código; só então compara a descrição.
 */
class Matcher(
    private val desc: String,
    model: String,
    extraCodes: String = "",
    private val tipo: String = Categorias.ELETRO,
    private val attrs: Map<String, String> = emptyMap()
) {

    private val descN = limpar(desc)
    private val modelN = limpar(model)

    /** Códigos que identificam o produto (modelo, referência, EAN), em minúsculas. */
    val codes: List<String>

    /** Modelo sem número (ex.: "Gtech"): vira palavra obrigatória. */
    private val palavrasModelo: List<String>

    private val regexCodigos: List<Pair<String, Regex>>
    private val palavras: List<Pair<String, Double>>
    private val medidas: Map<String, Set<Double>>
    private val marcas: Set<String>
    private val variantes: Set<String>
    private val compactoCadastro: String

    init {
        val lista = LinkedHashSet<String>()
        val soMedidaFora = tirarMedidas(modelN).trim()
        val comp = compacto(soMedidaFora)
        // "NEBCOMDC": só letras, mas não é marca nem palavra da descrição, então também é código
        val sigla = comp.length >= 5 && comp.none { it.isDigit() } && !soMedidaFora.contains(' ') &&
            comp !in MARCAS && comp !in palavrasDe(descN)
        val ehCodigo = sigla || comp.length >= 3 && comp.any { it.isDigit() }
        if (ehCodigo) lista.add(soMedidaFora)
        palavrasModelo = if (ehCodigo) emptyList() else palavrasDe(modelN)
        extraCodes.split(Regex("[,;\\n]+")).map { limpar(it).trim() }
            .filter { compacto(it).length >= 4 }.forEach { lista.add(it) }
        // código escrito no meio da descrição
        pedacos(descN).filter { pareceCodigo(it) }.forEach { lista.add(it) }
        // "LP1419IVSM.EC1AAMZ": vale também só a parte principal
        for (c in lista.toList()) {
            val base = c.substringBefore('.').substringBefore('/').trim()
            if (base != c && compacto(base).length >= 6 && base.any { it.isDigit() }) lista.add(base)
        }
        codes = lista.distinctBy { compacto(it) }
        regexCodigos = codes.map { it to regexDe(it) }

        val tudo = "$descN $modelN"
        medidas = medidasDe(tudo)
        marcas = palavrasDe(tudo).filter { it in MARCAS }.toSet()
        variantes = palavrasDe(tudo).filter { it in VARIANTES }.toSet()
        compactoCadastro = compacto(tudo + " " + extraCodes)

        var semCodigo = tirarMedidas(descN)
        for ((_, r) in regexCodigos) semCodigo = r.replace(semCodigo, " ")
        val base = (palavrasDe(semCodigo) + palavrasModelo).distinct().filter { it !in ENCHIMENTO }
        palavras = base.mapIndexed { i, w ->
            w to when {
                w in MARCAS -> 2.0
                i == 0 -> 2.0
                w in FRACAS -> 0.5
                else -> 1.0
            }
        }
    }

    val temCodigo: Boolean get() = codes.isNotEmpty()

    /** O código aparece no texto como código inteiro (e não como pedaço de outro)? */
    fun temCodigoEm(texto: String): Boolean {
        val t = limpar(texto)
        return regexCodigos.any { it.second.containsMatchIn(t) }
    }

    /** O texto traz código de outro produto e não traz o nosso? */
    fun outroCodigoEm(texto: String): String? {
        val t = limpar(texto)
        if (regexCodigos.any { it.second.containsMatchIn(t) }) return null
        pedacos(t).firstOrNull { pareceCodigo(it) && !compactoCadastro.contains(compacto(it)) }?.let { return it }
        // mesmo nome com outro número: A15 cadastrado e A155 no anúncio, iPhone 15 e iPhone 14
        for (c in codes) {
            val g = Regex("([a-z]+)[\\s-]*(\\d{1,3})").matchEntire(c.trim())?.groupValues ?: continue
            val sep = if (g[1].length >= 3) "[\\s-]?" else "-?"
            val r = Regex("(?<![a-z0-9])" + g[1] + sep + "\\d{1,4}[a-z]?(?![a-z0-9])")
            r.find(t)?.let { return it.value }
        }
        return null
    }

    /** Parte da descrição (com pesos) presente no título. */
    fun nota(titulo: String): Double {
        if (palavras.isEmpty()) return 1.0
        val t = palavrasDe(limpar(titulo)).toSet()
        val total = palavras.sumOf { it.second }
        return palavras.filter { it.first in t }.sumOf { it.second } / total
    }

    fun avaliar(titulo: String, cartao: String = ""): Avaliacao {
        if (tipo != Categorias.ELETRO) {
            val temCod = temCodigo && (temCodigoEm(titulo) || cartao.isNotBlank() && temCodigoEm(cartao))
            return Categorias.avaliar(tipo, desc, attrs, titulo, temCod)
        }
        val t = limpar(titulo)
        val pal = palavrasDe(t)
        if (pal.isEmpty()) return Avaliacao(Nivel.NAO, 0.0, "sem título")
        val nota = nota(titulo)
        fun nao(m: String) = Avaliacao(Nivel.NAO, nota, m)

        val doCadastro = palavrasDe("$descN $modelN").toSet()
        val achado = regexCodigos.firstNotNullOfOrNull { it.second.find(t) }

        pal.firstOrNull { it in USADO && it !in doCadastro }?.let { return nao("produto usado ou de vitrine") }
        if (acessorio(t, pal, doCadastro, achado?.range?.first)) return nao("acessório ou peça")
        outroItem(t, pal, doCadastro)?.let { return nao("começa com \"$it\": peça ou outro produto") }
        if (kitVarios(t)) return nao("kit com várias unidades")

        val mt = medidasDe(t)
        for ((un, meus) in medidas) {
            val dele = mt[un] ?: continue
            if (!compativeis(un, meus, dele)) return nao("medida diferente (" + rotulo(un, dele) + ")")
        }

        if (achado != null) {
            val depois = t.substring(achado.range.last + 1)
            val prox = Regex("^\\s*([+]|[a-z]+)").find(depois)?.groupValues?.get(1)
            val v = if (prox == "+") "plus" else prox
            if (v != null && v in VARIANTES && v !in variantes) return nao("outra versão ($v)")
            val curto = compacto(achado.value).length < 7
            if (curto && (variantes - pal.toSet()).isNotEmpty() && !(("plus" in variantes) && depois.startsWith("+"))) {
                return nao("falta a versão cadastrada")
            }
            // código curto (A15, S23...) sozinho não basta: a descrição também precisa bater
            if (curto && nota < 0.3) return nao("código curto e descrição diferente")
            return Avaliacao(Nivel.CODIGO, nota)
        }

        val marcaDele = pal.filter { it in MARCAS }.toSet()
        if (marcas.isNotEmpty() && marcaDele.isNotEmpty() && (marcas intersect marcaDele).isEmpty()) return nao("outra marca")
        for (g in EXCLUSIVOS) {
            val meu = g.filter { it in doCadastro }
            val dele = g.filter { it in pal }
            if (meu.isNotEmpty() && dele.isNotEmpty() && (meu intersect dele.toSet()).isEmpty()) return nao("outro tipo (" + dele.first() + ")")
        }

        if (temCodigo && cartao.isNotBlank() && temCodigoEm(cartao)) return Avaliacao(Nivel.CODIGO, nota)

        if (temCodigo) outroCodigoEm(titulo)?.let { return nao("outro modelo (" + it.uppercase() + ")") }

        if (palavrasModelo.any { it !in pal }) {
            return if (nota >= 0.6) Avaliacao(Nivel.PARECIDO, nota, "modelo não aparece") else nao("modelo não aparece")
        }
        val varDele = pal.filter { it in VARIANTES }.toSet()
        val mesmaVersao = varDele == variantes
        val medidasCobertas = medidas.keys.filter { it != "v" }.all { it in mt }
        val marcaOk = marcas.isEmpty() || (marcas intersect marcaDele).isNotEmpty()
        val firme = mesmaVersao && marcaOk && medidasCobertas

        // com código cadastrado, a descrição sozinha só vale se for praticamente idêntica
        val minimo = if (temCodigo) 0.9 else 0.75
        val bastante = palavras.size >= (if (temCodigo) 4 else 2)
        return when {
            firme && bastante && nota >= minimo -> Avaliacao(Nivel.DESCRICAO, nota)
            nota >= 0.6 && mesmaVersao -> Avaliacao(Nivel.PARECIDO, nota, "descrição só parecida")
            else -> nao("descrição diferente")
        }
    }

    /**
     * Textos a pesquisar nas lojas, do mais preciso para o mais amplo:
     * só o código; marca e descrição curta com o código; descrição curta sozinha.
     */
    fun consultas(): List<String> {
        if (tipo != Categorias.ELETRO) {
            return codes.take(1).map { it.uppercase() } + Categorias.consultas(tipo, desc, attrs)
        }
        val curta = descricaoCurta()
        val out = ArrayList<String>()
        val cod = codes.firstOrNull()
        if (cod != null) {
            val forte = compacto(cod).length >= 6
            if (forte) out.add(cod.uppercase())
            out.add(juntar(if (forte) curta.split(" ").take(4).joinToString(" ") else curta, cod.uppercase()))
        }
        if (cod == null || curta.split(" ").size >= 3) out.add(juntar(curta, palavrasModelo.filter { it !in curta.split(" ") }.joinToString(" ")))
        return out.map { it.trim() }.filter { it.length >= 3 }.distinct()
    }

    /** Descrição sem código, sem palavras de enfeite, com as medidas que definem o produto. */
    fun descricaoCurta(): String {
        var s = descN
        for ((_, r) in regexCodigos) s = r.replace(s, " ")
        val med = Regex(RE_MEDIDA).findAll(s)
            .filter { unidade(it.groupValues[3]) !in setOf("v", "w", "hz") }
            .map { it.value.replace("\"", " polegadas").trim() }.toList()
        val w = tirarMedidas(s).split(Regex("[^a-z0-9]+"))
            .filter { it.isNotBlank() && it !in STOP && it !in ENCHIMENTO && it !in FRACAS }
            .distinct().take(7)
        return (w + med.take(2)).joinToString(" ")
    }

    private fun juntar(a: String, b: String): String = if (b.isBlank() || a.contains(b, true)) a else "$a $b"

    private fun acessorio(t: String, pal: List<String>, meu: Set<String>, posCodigo: Int?): Boolean {
        val p0 = pal[0]
        if (p0 in ACESSORIO && p0 !in meu) return true
        if (pal.size > 1 && p0 in ABERTURA && pal[1] in ACESSORIO && pal[1] !in meu) return true
        if (Regex("\\bcompat(ivel|iveis)\\b").containsMatchIn(t) && "compativel" !in meu) return true
        // "controle para ar LG LP1419IVSM": o código vem depois de "para"
        if (posCodigo != null) {
            val antes = t.substring(0, posCodigo)
            val i = Regex("\\b(para|p/)\\s").findAll(antes).lastOrNull()
            if (i != null && palavrasDe(antes.substring(i.range.last)).size <= 5 && !Regex("\\bpara\\b").containsMatchIn(descN)) return true
        }
        return false
    }

    /**
     * Em anúncio, o que está à venda vem no começo do título: "Grade traseira ar condicionado LP1419IVSM"
     * vende a grade. Antes do nome do produto só podem vir marca, código, número, palavras do cadastro
     * ou de propaganda. Devolve a palavra estranha, se houver.
     */
    private fun outroItem(t: String, pal: List<String>, meu: Set<String>): String? {
        var semCodigo = t
        for ((c, r) in regexCodigos) {
            // "iPhone 15", "S23": o código é o próprio nome do produto; "LP1419IVSM" só o identifica
            val ehNome = compacto(c).length < 7 || Regex("[a-z]{3,}[\\s-]*\\d{1,3}").matches(c)
            semCodigo = r.replace(semCodigo, if (ehNome) " $NOME " else " ")
        }
        semCodigo = tirarMedidas(semCodigo).replace(Regex("\\([^)]*\\)"), " ")
        val meusTipos = meu.filter { it in TIPOS }
        for (w in palavrasDe(semCodigo)) {
            if (w == NOME) return null
            if (w in meu && w !in FRACAS && w !in MARCAS) return null // chegou ao nome do produto
            if (w in MARCAS || w in meu || w in ABRE_TITULO || w in ENCHIMENTO || w.any { it.isDigit() } || w.length < 2) continue
            if (w in FRACAS || (w.dropLast(1) + "o") in FRACAS) continue
            // "Celular Samsung Galaxy" quando o cadastro diz só "Samsung Galaxy"
            if (w in TIPOS && meusTipos.isEmpty()) continue
            return w
        }
        return null
    }

    private fun kitVarios(t: String): Boolean {
        val re = Regex("^\\s*(kit|combo|conjunto)\\s+(c/|com|de)?\\s*([2-9]|\\d{2})\\b|\\b([2-9]|\\d{2})\\s*(unidades|unids?|un|pecas|pcs)\\b")
        return re.containsMatchIn(t) && !re.containsMatchIn(descN)
    }

    companion object {
        fun de(p: Product): Matcher = Matcher(p.name, p.model, p.codes, p.tipo, p.attrs)

        private const val NOME = "zznomezz"
        private val STOP = setOf(
            "de", "da", "do", "das", "dos", "com", "para", "em", "um", "uma", "por", "sem", "e", "o", "a", "os", "as", "no", "na", "c", "p"
        )
        /** Não ajudam a identificar o produto. */
        private val ENCHIMENTO = setOf(
            "novo", "nova", "original", "lacrado", "lancamento", "garantia", "oficial", "promocao", "oferta", "bivolt",
            "ram", "ssd", "hd", "nf", "nota", "fiscal", "frete", "gratis", "envio", "imediato", "pronta", "entrega", "cor", "modelo", "marca"
        )
        /** Palavras de propaganda: contam pouco. */
        private val FRACAS = setOf(
            "ai", "voice", "smart", "silencioso", "premium", "turbo", "digital", "automatico", "eletrico", "portable",
            "infantil", "adulto", "profissional", "potente", "wifi", "wi", "fi", "bluetooth", "tecnologia", "painel",
            "inteligente", "ultra-silencioso", "compacto", "moderno", "inox", "preto", "branco", "cinza", "prata", "azul"
        )
        private val VARIANTES = setOf("pro", "max", "plus", "ultra", "mini", "lite", "fe", "slim", "se", "neo", "edge")
        private val USADO = setOf(
            "usado", "usada", "seminovo", "seminova", "recondicionado", "recondicionada", "reembalado", "reembalada",
            "refurbished", "mostruario", "vitrine", "defeito", "sucata", "avariado"
        )
        private val ACESSORIO = setOf(
            "mascara", "refil", "peca", "reposicao", "capa", "capinha", "case", "pelicula", "suporte", "cabo",
            "carregador", "adaptador", "filtro", "copo", "mangueira", "bocal", "chicote", "fonte", "bateria",
            "acessorio", "bolsa", "estojo", "tampa", "parafuso", "controle", "placa", "motor", "compressor", "sensor",
            "ventoinha", "turbina", "manual", "tubo", "duto", "borracha", "correia", "resistencia", "botao", "gabinete",
            "display", "tela", "grade", "carcaca", "painel", "rodizio", "exaustor", "evaporador", "condensador", "engrenagem", "puxador", "almofada", "espuma", "pulseira", "haste", "helice", "cesto", "vedacao"
        ).map { sing(it) }.toSet()
        private val ABERTURA = setOf("kit", "par", "jogo", "conjunto", "novo", "nova", "original", "1", "2", "3", "4", "5", "10")
        /** Palavras que podem abrir um título sem mudar o que está à venda. */
        private val ABRE_TITULO = setOf(
            "aparelho", "equipamento", "eletrodomestico", "linha", "super", "mega", "black", "friday", "natal", "exclusivo",
            "exclusiva", "imperdivel", "top", "the", "new", "sistema", "kit", "conjunto", "combo", "eletroportatil", "gamer", "btu"
        )
        /** Tipos de produto: se o cadastro tem um e o anúncio começa com outro, não é o mesmo item. */
        private val TIPOS = setOf(
            "celular", "notebook", "tv", "condicionado", "fone", "geladeira", "inalador", "maquina", "fryer", "console", "monitor", "tablet",
            "relogio", "smartwatch", "computador", "impressora", "camera", "caixa", "fogao", "cooktop", "microonda", "aspirador",
            "ventilador", "climatizador", "aquecedor", "purificador", "cafeteira", "liquidificador", "batedeira", "furadeira",
            "parafusadeira", "freezer", "adega", "lavadora", "secadora", "projetor", "teclado", "mouse", "roteador", "cadeira"
        )
        private val EXCLUSIVOS = listOf(
            setOf("portatil", "split", "janela", "cassete", "multisplit"),
            setOf("gas", "inducao", "cooktop"),
            setOf("masculino", "feminino")
        )
        private val MARCAS = setOf(
            "lg", "samsung", "sony", "philips", "philco", "electrolux", "brastemp", "consul", "panasonic", "gree", "midea",
            "springer", "elgin", "daikin", "fujitsu", "hisense", "tcl", "aoc", "semp", "toshiba", "britania", "mondial",
            "arno", "oster", "cadence", "walita", "wap", "karcher", "bosch", "makita", "dewalt", "vonder", "tramontina",
            "motorola", "xiaomi", "apple", "realme", "nokia", "asus", "acer", "dell", "lenovo", "hp", "positivo", "vaio",
            "logitech", "razer", "hyperx", "redragon", "corsair", "kingston", "sandisk", "seagate", "intelbras", "multilaser",
            "multi", "jbl", "edifier", "bose", "garmin", "amazfit", "huawei", "canon", "epson", "brother", "nikon", "gopro",
            "omron", "gtech", "ga", "nintendo", "microsoft", "playstation", "xbox", "nespresso", "ventisol", "agratto",
            "komeco", "carrier", "whirlpool", "fischer", "suggar", "mueller", "colormaq", "gamma", "stanley", "taurus",
            "benq", "viewsonic", "gigabyte", "msi", "intel", "amd", "tp-link", "tplink", "d-link", "honeywell", "soundcore", "anker"
        )
        private val SINONIMOS = mapOf(
            "nebulizador" to "inalador", "refrigerador" to "geladeira", "smartphone" to "celular", "laptop" to "notebook",
            "televisor" to "tv", "televisao" to "tv", "headphone" to "fone", "headset" to "fone", "earbud" to "fone",
            "lavadora" to "maquina", "condicionador" to "condicionado", "fritadeira" to "fryer",
            "aspirador" to "aspirador", "freezer" to "freezer", "quentefrio" to "quente"
        )

        private const val RE_MEDIDA =
            "(?<![a-z0-9.,])(\\d{1,3}(?:[.,]\\d{3})+|\\d+(?:[.,]\\d+)?)\\s*(mil\\s*)?" +
                "(btus?(?:/h)?|gb|tb|litros?|lts?|l|polegadas?|pol|\"|kg|quilos?|ml|watts?|w|volts?|v|mah|hz|cm|mm)(?![a-z0-9])"

        private fun limpar(s: String): String =
            Txt.norm(s).replace("g-tech", "gtech").replace("tp-link", "tplink").replace('”', '"').replace('“', '"').replace("''", "\"").replace('–', '-').replace('\u00a0', ' ')

        fun compacto(s: String): String = Txt.norm(s).replace(Regex("[^a-z0-9]"), "")

        private fun sing(w: String): String = if (w.length > 3 && w.endsWith("s") && !w.endsWith("ss")) w.dropLast(1) else w

        private fun palavrasDe(s: String): List<String> =
            s.split(Regex("[^a-z0-9]+")).filter { it.isNotBlank() && it !in STOP }
                .map { if (it in MARCAS || it in VARIANTES) it else sing(it).let { w -> SINONIMOS[w] ?: w } }

        private fun pedacos(s: String): List<String> =
            s.split(Regex("[\\s,;/()|+\\[\\]:\"]+")).map { it.trim('.', '-', '_') }.filter { it.isNotBlank() }

        private val NAO_CODIGO = listOf(
            Regex("\\d+(x\\d+)+(px|cm|mm)?"), Regex("i[3579]\\d{3,5}[a-z]{0,3}\\d?"), Regex("(rtx|gtx|rx|gt)\\d{3,4}(ti|xt|super)?"),
            Regex("(lp|g)?ddr\\d.*"), Regex("usb.*"), Regex("wifi.*"), Regex("r\\d{2,3}a?"), Regex("ipx?\\d+.*"), Regex("mp\\d"),
            Regex("[a-z]+20[12]\\d"), Regex("hdmi.*"), Regex("bluetooth\\d+"), Regex("(ryzen|core|ultra)\\d.*"), Regex("cat\\d[a-z]?"),
            Regex("\\d+(btus?|btush|gb|tb|gbps|mbps|w|v|kw|hz|mhz|ghz|mah|ah|ml|l|kg|g|cm|mm|m|mp|fps|rpm|dpi|pol|polegadas|litros|in1|em1|k|p|un|pcs|anos?|meses|x|d|h|min|velocidades|bar|psi|portas|bocas)"),
            Regex("(110|127)v?(220|240)v?"), Regex("\\d+(gb|tb)(ram|ssd|hd|rom)?\\d*(gb|tb)?(ssd|hd|ram|rom)?")
        )

        /** "S3-Q09AA31F" parece código de produto; "1920x1080", "3200mhz" e "i5-1235u" não. */
        fun pareceCodigo(pedaco: String): Boolean {
            val c = compacto(pedaco)
            if (c.length < 5 || c.length > 24) return false
            if (c.count { it.isDigit() } < 2 || c.none { it.isLetter() }) return false
            if (NAO_CODIGO.any { it.matches(c) }) return false
            var trocas = 0
            for (i in 1 until c.length) if (c[i].isDigit() != c[i - 1].isDigit()) trocas++
            return trocas >= 2 || c.length >= 6
        }

        /**
         * Expressão que acha o código mesmo escrito com hífen, ponto ou espaço ("WH-1000XM5", "WH 1000XM5"),
         * mas não dentro de outro código (A15 não casa com A155).
         */
        private fun regexDe(cod: String): Regex {
            val partes = Regex("[a-z]+|\\d+").findAll(Txt.norm(cod)).map { it.value }.toList()
            val tam = partes.sumOf { it.length }
            val palavrasSoltas = cod.trim().contains(' ')
            val sep = if (tam >= 5 || palavrasSoltas) "[\\s\\-./_]{0,2}" else "-?"
            val soNumero = partes.size == 1 && partes[0][0].isDigit()
            // códigos longos aceitam um sufixo de cor ou região: LP1419IVSM + "B"
            val fim = if (tam >= 8 && !soNumero) "[a-z]{0,3}(?![a-z0-9])" else "(?![a-z0-9])"
            return Regex("(?<![a-z0-9])" + partes.joinToString(sep) + fim)
        }

        private fun unidade(u: String): String = when {
            u.startsWith("btu") -> "btu"
            u == "tb" -> "gb"
            u == "l" || u.startsWith("lt") || u.startsWith("litro") -> "l"
            u == "\"" || u.startsWith("pol") -> "pol"
            u == "kg" || u.startsWith("quilo") -> "kg"
            u.startsWith("w") -> "w"
            u.startsWith("v") -> "v"
            else -> u
        }

        private fun numero(s: String): Double =
            if (Regex("\\d{1,3}([.,]\\d{3})+").matches(s)) s.replace(Regex("[.,]"), "").toDouble()
            else s.replace(',', '.').toDoubleOrNull() ?: 0.0

        /** Capacidade, tamanho, memória, voltagem... por unidade. */
        fun medidasDe(texto: String): Map<String, Set<Double>> {
            val t = limpar(texto)
            val out = HashMap<String, MutableSet<Double>>()
            for (m in Regex(RE_MEDIDA).findAll(t)) {
                var n = numero(m.groupValues[1])
                if (m.groupValues[2].isNotBlank()) n *= 1000
                val u = unidade(m.groupValues[3])
                if (m.groupValues[3] == "tb") n *= 1000
                if (u == "gb" && n == 1024.0) n = 1000.0
                if (u == "v") n = if (n in 100.0..130.0) 110.0 else if (n in 200.0..250.0) 220.0 else continue
                if (n > 0) out.getOrPut(u) { HashSet() }.add(n)
            }
            if (Regex("\\bbivolt\\b|(110|115|120|127)\\s*v?\\s*(/|-|e|ou|a)\\s*(220|230|240)").containsMatchIn(t)) out.remove("v")
            return out
        }

        private fun tirarMedidas(s: String): String = Regex(RE_MEDIDA).replace(s, " ")

        private fun compativeis(un: String, a: Set<Double>, b: Set<Double>): Boolean {
            val tol = if (un == "w") 0.1 else if (un == "l" || un == "kg") 0.02 else 0.0
            fun tem(x: Double, s: Set<Double>) = s.any { kotlin.math.abs(it - x) <= x * tol + 1e-6 }
            return a.all { tem(it, b) } || b.all { tem(it, a) }
        }

        private fun rotulo(un: String, v: Set<Double>): String =
            v.joinToString("/") { if (it % 1.0 == 0.0) it.toLong().toString() else it.toString() } + " " + un.uppercase()
    }
}
