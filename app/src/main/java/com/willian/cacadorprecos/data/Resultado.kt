package com.willian.cacadorprecos.data

import kotlin.math.abs

/** Tipo e texto da mensagem mostrada quando a pesquisa de um produto termina. */
data class Resultado(val kind: String, val text: String)

/**
 * Compara o produto antes e depois da pesquisa.
 * Tipos: "igual", "queda", "alta", "primeiro", "voltou", "esgotado", "sem" e "erro".
 */
fun resultadoDe(antes: Product, depois: Product, semRede: Boolean, esgotado: Boolean): Resultado {
    if (semRede) return Resultado("erro", "Pesquisa não concluída: sem internet. O preço anterior foi mantido.")
    val a = antes.current
    val d = depois.current
    if (d == null) {
        return if (esgotado) Resultado("esgotado", "Pesquisa realizada: o produto está indisponível nas lojas encontradas.")
        else Resultado("sem", "Pesquisa realizada: nenhum preço encontrado desta vez.")
    }
    val agora = Fmt.money(d.price) + " (" + d.store + ")"
    if (a == null) {
        return if (antes.history.isEmpty()) Resultado("primeiro", "Pesquisa realizada: primeiro preço registrado, $agora.")
        else Resultado("voltou", "Pesquisa realizada: o produto voltou a ter oferta, $agora.")
    }
    if (abs(d.price - a.price) < 0.01) {
        return Resultado("igual", "Pesquisa realizada: o produto continua sem atualização no preço, $agora.")
    }
    val pct = Fmt.pctPlain((d.price - a.price) / a.price * 100.0)
    return if (d.price < a.price) Resultado("queda", "Pesquisa realizada: o preço caiu $pct, de " + Fmt.money(a.price) + " para $agora.")
    else Resultado("alta", "Pesquisa realizada: o preço subiu $pct, de " + Fmt.money(a.price) + " para $agora.")
}
