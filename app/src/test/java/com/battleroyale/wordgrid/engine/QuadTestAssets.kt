package com.battleroyale.wordgrid.engine

import com.battleroyale.wordgrid.engine.quad.QuadWordBank
import java.io.File

/** Loads the shipped Royal Twist word list straight from src/main/assets (unit tests run in the app/ module dir). */
object QuadTestAssets {
    private val text: String by lazy { File("src/main/assets/quad_words.json").readText() }

    fun list(key: String): List<String> {
        val body = Regex("\"$key\"\\s*:\\s*\\[(.*?)]", RegexOption.DOT_MATCHES_ALL).find(text)?.groupValues?.get(1) ?: return emptyList()
        return Regex("\"([^\"]*)\"").findAll(body).map { it.groupValues[1] }.toList()
    }

    val bank: QuadWordBank by lazy { QuadWordBank.of(list("words4"), list("words5"), list("words6")) }
}
