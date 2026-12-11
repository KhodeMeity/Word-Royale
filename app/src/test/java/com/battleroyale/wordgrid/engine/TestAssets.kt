package com.battleroyale.wordgrid.engine

import java.io.File

/** Loads the shipped word assets straight from src/main/assets (unit tests run in the app/ module dir). */
object TestAssets {
    private fun read(name: String): List<String> =
        Regex("\"([A-Za-z]+)\"").findAll(File("src/main/assets/$name").readText()).map { it.groupValues[1] }.toList()

    val targets: List<String> by lazy { read("targets.json") }
    val valid: List<String> by lazy { read("valid.json") }
    val dictionary: GridGenerator.Dictionary by lazy { GridGenerator.buildDictionary(targets, valid) }
}
