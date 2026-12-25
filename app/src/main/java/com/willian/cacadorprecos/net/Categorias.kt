package com.willian.cacadorprecos.net

import com.willian.cacadorprecos.data.Txt

/**
 * Regras de comparação por categoria. Campo em branco não é conferido.
 * Eletro continua usando as regras do [Matcher]; aqui ficam remédio, móvel e outros.
 */
object Categorias {
    const val ELETRO = "eletro"
    const val REMEDIO = "remedio"
    const val MOVEL = "movel"
    const val OUTROS = "outros"

    val NOMES = linkedMapOf(ELETRO to "Eletro", REMEDIO to "Remédio", MOVEL to "Móvel", OUTROS to "Outros")

    private val STOP = setOf("de", "da", "do", "das", "dos", "com", "para", "em", "e", "o", "a", "c", "p", "por", "um", "uma", "sem")

    private val FORMAS: Map<String, Set<String>> = mapOf(
        "comprimido" to setOf("comprimido", "comprimidos", "comp", "comps", "cpr", "cprs", "dragea", "drageas"),
        "capsula" to setOf("capsula", "capsulas", "caps", "cps"),
        "xarope" to setOf("xarope"),
        "gotas" to setOf("gotas"),
        "suspensao" to setOf("suspensao"),
        "solucao" to setOf("solucao"),
        "pomada" to setOf("pomada"),
        "creme" to setOf("creme"),
        "gel" to setOf("gel"),
        "spray" to setOf("spray", "aerosol"),
        "injetavel" to setOf("injetavel", "ampola", "ampolas", "caneta")
    )
    private val PASTOSOS = setOf("pomada", "creme", "gel")

    private val CORES = setOf(
        "branco", "preto", "cinza", "marrom", "bege", "azul", "verde", "vermelho", "amarelo", "rosa", "amendoa", "freijo",
        "carvalho", "nogueira", "amadeirado", "off", "grafite", "caramelo", "terracota"
    )
    private val MATERIAIS = setOf("mdf", "mdp", "macica", "vidro", "aco", "ferro", "aluminio", "plastico", "couro", "linho", "veludo", "suede", "rattan")

    private fun norm(s: String) = Txt.norm(s).replace('\u00a0', ' ')

    private fun sing(w: String) = if (w.length > 3 && w.endsWith("s") && !w.endsWith("ss")) w.dropLast(1) else w

    private fun palavras(s: String): List<String> =
        norm(s).split(Regex("[^a-z0-9]+")).filter { it.isNotBlank() && it !in STOP }.map { sing(it) }

    private fun num(s: String): Double =
        if (Regex("\\d{1,3}(\\.\\d{3})+").matches(s)) s.replace(".", "").toDouble() else s.replace(',', '.').toDoubleOrNull() ?: 0.0

    private fun fmt(d: Double) = if (d % 1.0 == 0.0) d.toLong().toString() else d.toString().replace('.', ',')

    // ---------- remédio ----------

    private val RE_DOSE = Regex("(?<![a-z0-9.,])(\\d+(?:[.,]\\d+)*)\\s*(mg/ml|mcg/ml|mg|mcg|ui|g|%)(?![a-z0-9])")

    /** Dosagens do texto, em miligramas quando dá para converter. "50+12,5mg" vale como duas. */
    fun doses(texto: String, pastoso: Boolean = false): Set<String> {
        var t = norm(texto)
        t = Regex("(\\d+(?:[.,]\\d+)?)\\s*(?:\\+|/)\\s*(?=(\\d+(?:[.,]\\d+)?)\\s*(mg|mcg)(?![a-z0-9/]))").replace(t) {
            it.groupValues[1] + it.groupValues[3] + " "
        }
        val out = LinkedHashSet<String>()
        for (m in RE_DOSE.findAll(t)) {
            val n = num(m.groupValues[1])
            when (m.groupValues[2]) {
                "mg" -> out.add(fmt(n) + "mg")
                "mcg" -> out.add(fmt(n / 1000) + "mg")
                // em pomada e creme, "30 g" é o tamanho da bisnaga
                "g" -> if (!pastoso && n <= 5) out.add(fmt(n * 1000) + "mg")
                else -> out.add(fmt(n) + m.groupValues[2])
            }
        }
        return out
    }

    private fun formaDe(texto: String): Set<String> {
        val p = norm(texto).split(Regex("[^a-z0-9]+")).toSet()
        return FORMAS.filter { f -> f.value.any { it in p } }.keys
    }

    /** Quantidade da embalagem: número e unidade ("un", "ml" ou "g"). */
    fun quantidade(texto: String, pastoso: Boolean = false): Pair<Double, String>? {
        val t = norm(texto)
        Regex("(?<![a-z0-9.,])(\\d{1,4})\\s*(comprimidos?|comps?|cprs?|cps|capsulas?|caps|cp|drageas?|unidades|unids?|un|ampolas?|saches?|doses)(?![a-z0-9])")
            .find(t)?.let { return num(it.groupValues[1]) to "un" }
        Regex("(?<![a-z0-9.,/])(\\d{1,4}(?:[.,]\\d+)?)\\s*ml(?![a-z0-9])").find(t)?.let { return num(it.groupValues[1]) to "ml" }
        if (pastoso) Regex("(?<![a-z0-9.,])(\\d{1,4}(?:[.,]\\d+)?)\\s*g(?![a-z0-9])").find(t)?.let { return num(it.groupValues[1]) to "g" }
        Regex("\\b(?:c/|com)\\s*(\\d{1,3})(?![a-z0-9.,])").find(t)?.let { return num(it.groupValues[1]) to "un" }
        return null
    }

    /** Palavras que são o nome do remédio: tira dosagem, quantidade, forma e laboratório. */
    fun nomeRemedio(desc: String, lab: String = ""): List<String> {
        var t = norm(desc)
        t = RE_DOSE.replace(t, " ")
        val fora = FORMAS.values.flatten().map { sing(it) }.toSet() + palavras(lab) +
            setOf("generico", "caixa", "frasco", "bisnaga", "unidade", "un", "ml", "mg", "g", "remedio", "medicamento", "revestido")
        return palavras(t).filter { it !in fora && it.any { c -> c.isLetter() } && it.length > 1 }.distinct()
    }

    private fun remedio(desc: String, a: Map<String, String>, titulo: String, temCodigo: Boolean): Avaliacao {
        val t = norm(titulo)
        val pt = palavras(titulo).toSet()
        val nomes = nomeRemedio(desc, a["lab"].orEmpty())
        val nota = if (nomes.isEmpty()) 1.0 else nomes.count { it in pt }.toDouble() / nomes.size
        fun nao(m: String) = Avaliacao(Nivel.NAO, nota, m)

        val formaQuero = formaDe(a["forma"].orEmpty()).ifEmpty { formaDe(desc) }
        val pastoso = formaQuero.any { it in PASTOSOS } || formaDe(titulo).any { it in PASTOSOS }

        if (Regex("\\b(kit|combo|leve)\\s*(c/|com)?\\s*([2-9]|\\d{2})\\b(?!\\s*(comp|cpr|cap|mg|ml))|\\b([2-9]|\\d{2})\\s*(caixas|embalagens)\\b").containsMatchIn(t))
            return nao("mais de uma caixa")

        val dosagem = a["dosagem"].orEmpty()
        // "50" sem unidade no campo vale como mg
        val quero = doses(if (Regex("[0-9.,+/ ]+").matches(dosagem) && dosagem.any { it.isDigit() }) dosagem.trim() + "mg" else dosagem, pastoso)
            .ifEmpty { doses(desc, pastoso) }
        if (quero.isNotEmpty()) {
            val dele = doses(titulo, pastoso)
            if (dele.isEmpty()) return nao("não mostra a dosagem")
            if (dele != quero) return nao("outra dosagem (" + dele.joinToString(" + ") + ")")
        }

        val formaDele = formaDe(titulo)
        if (formaQuero.isNotEmpty() && formaDele.isNotEmpty() && (formaQuero intersect formaDele).isEmpty()) return nao("outra forma")

        val qtdCampo = a["qtd"].orEmpty()
        val qtd = if (qtdCampo.trim().matches(Regex("\\d+"))) qtdCampo.trim().toDouble() to "un" else quantidade(qtdCampo, pastoso) ?: quantidade(desc, pastoso)
        if (qtd != null) {
            val dele = quantidade(titulo, pastoso) ?: return nao("não mostra a quantidade")
            if (dele != qtd) return nao("outra quantidade (" + fmt(dele.first) + " " + dele.second + ")")
        }

        val lab = palavras(a["lab"].orEmpty())
        if (lab.isNotEmpty() && !pt.containsAll(lab)) return nao("outro laboratório ou não informado")

        val ehGenerico = "generico" in pt
        val aceita = a["generico"] == "1"
        if (ehGenerico && !aceita && "generico" !in palavras(desc)) return nao("genérico")
        if (ehGenerico && aceita) {
            val principio = palavras(a["principio"].orEmpty())
            if (principio.isNotEmpty() && pt.containsAll(principio)) return Avaliacao(Nivel.DESCRICAO, 1.0)
        }

        return when {
            temCodigo -> Avaliacao(Nivel.CODIGO, nota)
            nota >= 0.99 -> Avaliacao(Nivel.DESCRICAO, nota)
            nota >= 0.6 -> Avaliacao(Nivel.PARECIDO, nota, "nome só parecido")
            else -> nao("outro remédio")
        }
    }

    // ---------- móvel ----------

    /** Medidas em centímetros escritas no texto: "180x200x50", "1,80 m", "180 cm". */
    fun centimetros(texto: String): List<Double> {
        var t = norm(texto)
        val out = ArrayList<Double>()
        val bloco = Regex("(\\d+(?:[.,]\\d+)?)\\s*(cm|mm|m)?\\s*x\\s*(\\d+(?:[.,]\\d+)?)\\s*(cm|mm|m)?(?:\\s*x\\s*(\\d+(?:[.,]\\d+)?)\\s*(cm|mm|m)?)?")
        fun cm(n: String, u: String): Double {
            val v = num(n)
            return when {
                u == "m" || u.isEmpty() && v < 5 -> v * 100
                u == "mm" -> v / 10
                else -> v
            }
        }
        for (m in bloco.findAll(t)) {
            val g = m.groupValues
            val u = listOf(g[6], g[4], g[2]).firstOrNull { it.isNotEmpty() }.orEmpty()
            out.add(cm(g[1], g[2].ifEmpty { u })); out.add(cm(g[3], g[4].ifEmpty { u }))
            if (g[5].isNotEmpty()) out.add(cm(g[5], g[6].ifEmpty { u }))
        }
        t = bloco.replace(t, " ")
        for (m in Regex("(?<![a-z0-9.,])(\\d+(?:[.,]\\d+)?)\\s*(cm|mm|m)(?![a-z0-9])").findAll(t)) out.add(cm(m.groupValues[1], m.groupValues[2]))
        return out
    }

    private fun lugares(texto: String): Int? =
        Regex("(?<![a-z0-9])(\\d{1,2})\\s*(portas?|lugares|lugar|assentos|cadeiras|gavetas?)\\b").find(norm(texto))?.groupValues?.get(1)?.toIntOrNull()

    private fun movel(desc: String, a: Map<String, String>, titulo: String, temCodigo: Boolean): Avaliacao {
        val pt = palavras(titulo)
        val set = pt.toSet()
        val base = palavras(Regex("\\d+([.,]\\d+)?\\s*(cm|mm|m)?(\\s*x\\s*\\d+([.,]\\d+)?\\s*(cm|mm|m)?)+").replace(norm(desc), " "))
            .filter { it.length > 1 && it.any { c -> c.isLetter() } && it !in CORES }.distinct()
        val nota = if (base.isEmpty()) 1.0 else base.count { it in set }.toDouble() / base.size
        fun nao(m: String) = Avaliacao(Nivel.NAO, nota, m)

        val primeira = pt.firstOrNull()
        if (primeira in setOf("capa", "puxador", "parafuso", "protetor", "adesivo", "peca", "kit") && primeira !in base) return nao("acessório ou peça")
        if (set.any { it == "usado" || it == "usada" || it == "seminovo" || it == "mostruario" } ) return nao("produto usado ou de vitrine")
        // o tipo (primeira palavra da descrição) precisa estar no anúncio
        if (base.isNotEmpty() && base[0] !in set) return nao("outro tipo de móvel")

        val marca = palavras(a["marca"].orEmpty())
        if (marca.isNotEmpty() && !set.containsAll(marca)) return nao("outra marca ou linha")

        val portasQuero = a["portas"].orEmpty().filter { it.isDigit() }.toIntOrNull() ?: lugares(desc)
        val portasDele = lugares(titulo)
        if (portasQuero != null && portasDele != null && portasQuero != portasDele) return nao("outra quantidade de portas ou lugares")

        val campo = a["medidas"].orEmpty()
        val quero = centimetros(campo).ifEmpty {
            val soltos = Regex("\\d+(?:[.,]\\d+)?").findAll(campo).map { num(it.value) }.toList()
            if (soltos.isNotEmpty()) soltos.map { if (it < 5) it * 100 else it } else centimetros(desc)
        }
        val dele = centimetros(titulo)
        val tol = (a["tol"].orEmpty().filter { it.isDigit() }.toIntOrNull() ?: 3) / 100.0
        if (quero.isNotEmpty() && dele.isNotEmpty()) {
            // o título pode trazer só algumas medidas: cada uma dele precisa existir entre as pedidas, e vice-versa
            val menor = if (dele.size <= quero.size) dele else quero
            val maior = if (dele.size <= quero.size) quero else dele
            if (menor.any { x -> maior.none { kotlin.math.abs(it - x) <= x * tol + 0.5 } }) return nao("medida diferente")
        }

        for ((campoNome, lista, rotulo) in listOf(Triple("cor", CORES, "outra cor"), Triple("material", MATERIAIS, "outro material"))) {
            val meu = palavras(a[campoNome].orEmpty()).toSet()
            val doAnuncio = set intersect lista
            if (meu.isNotEmpty() && doAnuncio.isNotEmpty() && (meu intersect set).isEmpty()) return nao(rotulo)
        }

        return when {
            temCodigo -> Avaliacao(Nivel.CODIGO, nota)
            nota >= 0.6 -> Avaliacao(Nivel.DESCRICAO, nota)
            nota >= 0.4 -> Avaliacao(Nivel.PARECIDO, nota, "descrição só parecida")
            else -> nao("descrição diferente")
        }
    }

    // ---------- outros ----------

    private fun lista(s: String) = s.split(Regex("[,;\\n]+")).map { palavras(it) }.filter { it.isNotEmpty() }

    private fun outros(desc: String, a: Map<String, String>, titulo: String, temCodigo: Boolean): Avaliacao {
        val set = palavras(titulo).toSet()
        val base = palavras(desc).filter { it.length > 1 }.distinct()
        val nota = if (base.isEmpty()) 1.0 else base.count { it in set }.toDouble() / base.size
        fun nao(m: String) = Avaliacao(Nivel.NAO, nota, m)
        lista(a["naopode"].orEmpty()).firstOrNull { set.containsAll(it) }?.let { return nao("tem \"" + it.joinToString(" ") + "\"") }
        lista(a["precisa"].orEmpty()).firstOrNull { !set.containsAll(it) }?.let { return nao("falta \"" + it.joinToString(" ") + "\"") }
        return when {
            temCodigo -> Avaliacao(Nivel.CODIGO, nota)
            nota >= 0.75 -> Avaliacao(Nivel.DESCRICAO, nota)
            nota >= 0.5 -> Avaliacao(Nivel.PARECIDO, nota, "descrição só parecida")
            else -> nao("descrição diferente")
        }
    }

    fun avaliar(tipo: String, desc: String, a: Map<String, String>, titulo: String, temCodigo: Boolean): Avaliacao = when {
        palavras(titulo).isEmpty() -> Avaliacao(Nivel.NAO, 0.0, "sem título")
        tipo == REMEDIO -> remedio(desc, a, titulo, temCodigo)
        tipo == MOVEL -> movel(desc, a, titulo, temCodigo)
        else -> outros(desc, a, titulo, temCodigo)
    }

    /** O que escrever na pesquisa das lojas, além do código. */
    fun consultas(tipo: String, desc: String, a: Map<String, String>): List<String> {
        val d = desc.trim().replace(Regex("\\s+"), " ")
        fun junta(base: String, extra: String?) =
            if (extra.isNullOrBlank() || Txt.norm(base).replace(" ", "").contains(Txt.norm(extra).replace(" ", ""))) base else "$base $extra"
        return when (tipo) {
            REMEDIO -> {
                var q = d
                var dose = a["dosagem"].orEmpty().trim()
                if (dose.matches(Regex("[0-9.,]+"))) dose += "mg"
                q = junta(q, dose)
                val principio = a["principio"].orEmpty().trim()
                val curta = junta(q, a["qtd"]?.trim())
                listOfNotNull(curta, q, if (a["generico"] == "1" && principio.isNotBlank()) junta("$principio genérico", dose) else null)
            }
            MOVEL -> {
                val q = junta(junta(d, a["marca"]?.trim()), a["portas"]?.trim()?.takeIf { it.isNotBlank() }?.let { "$it portas" })
                listOf(junta(q, a["cor"]?.trim()), d)
            }
            else -> listOf(d)
        }.map { it.trim() }.filter { it.length >= 3 }.distinct()
    }
}
