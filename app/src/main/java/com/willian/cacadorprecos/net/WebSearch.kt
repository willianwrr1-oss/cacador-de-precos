package com.willian.cacadorprecos.net

import android.util.Base64
import com.willian.cacadorprecos.data.Txt
import org.jsoup.Jsoup
import java.net.URLDecoder

/** Busca livre na web: lê a página de resultados de um buscador e devolve os endereços encontrados. */
object WebSearch {

    /** Buscador usado quando o principal não responde. */
    fun reserva(q: String): String = "https://www.bing.com/search?setlang=pt-BR&cc=BR&q=" + Txt.enc(q)

    fun links(html: String, base: String): List<String> =
        Jsoup.parse(html, base).select("a[href]")
            .mapNotNull { destino(it.absUrl("href")) }
            .filter { it.startsWith("http") }
            .distinct()

    /** Desfaz o redirecionamento do buscador (DuckDuckGo: uddg=; Bing: u=a1...). */
    private fun destino(u: String): String? {
        if (u.contains("duckduckgo.com/l/")) {
            val p = Regex("[?&]uddg=([^&]+)").find(u)?.groupValues?.get(1) ?: return null
            return URLDecoder.decode(p, "UTF-8")
        }
        if (u.contains("bing.com/ck/")) {
            val p = Regex("[?&]u=a1([^&]+)").find(u)?.groupValues?.get(1) ?: return null
            return try {
                String(Base64.decode(p, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP), Charsets.UTF_8)
            } catch (e: Exception) {
                null
            }
        }
        return if (u.contains("duckduckgo.com") || u.contains("bing.com")) null else u
    }
}
