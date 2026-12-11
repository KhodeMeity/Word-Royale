package com.battleroyale.wordgrid.network

import com.battleroyale.wordgrid.engine.NetworkPacket
import com.battleroyale.wordgrid.engine.Player
import org.json.JSONArray
import org.json.JSONObject

/** One packet == one JSON line (JSONObject.toString never emits a raw newline). */
object PacketCodec {

    fun encode(p: NetworkPacket): String {
        val o = JSONObject()
        o.put("type", p.type)
        p.playerId?.let { o.put("playerId", it) }
        p.wordId?.let { o.put("wordId", it) }
        p.path?.let { list -> o.put("path", JSONArray().also { arr -> list.forEach { arr.put(it) } }) }
        p.name?.let { o.put("name", it) }
        p.seed?.let { o.put("seed", it) }
        p.rows?.let { o.put("rows", it) }
        p.cols?.let { o.put("cols", it) }
        p.mode?.let { o.put("mode", it) }
        p.durationSec?.let { o.put("durationSec", it) }
        p.remainingSec?.let { o.put("remainingSec", it) }
        p.message?.let { o.put("message", it) }
        p.boardHash?.let { o.put("boardHash", it) }
        p.seq?.let { o.put("seq", it) }
        p.style?.let { o.put("style", it) }
        p.players?.let { list ->
            val arr = JSONArray()
            list.forEach { pl ->
                arr.put(
                    JSONObject()
                        .put("id", pl.id)
                        .put("name", pl.name)
                        .put("colorHex", pl.colorHex)
                        .put("score", pl.score)
                        .put("wordsFound", pl.wordsFound)
                )
            }
            o.put("players", arr)
        }
        return o.toString()
    }

    fun decode(line: String): NetworkPacket? = try {
        val o = JSONObject(line)
        val players = if (o.has("players")) {
            val arr = o.getJSONArray("players")
            (0 until arr.length()).map { i ->
                val j = arr.getJSONObject(i)
                Player(
                    id = j.getString("id"),
                    name = j.getString("name"),
                    colorHex = j.getLong("colorHex"),
                    score = j.optInt("score", 0),
                    wordsFound = j.optInt("wordsFound", 0)
                )
            }
        } else null
        NetworkPacket(
            type = o.getString("type"),
            playerId = if (o.has("playerId")) o.getString("playerId") else null,
            wordId = if (o.has("wordId")) o.getString("wordId") else null,
            path = if (o.has("path")) o.getJSONArray("path").let { a -> (0 until a.length()).map { a.getInt(it) } } else null,
            name = if (o.has("name")) o.getString("name") else null,
            seed = if (o.has("seed")) o.getLong("seed") else null,
            rows = if (o.has("rows")) o.getInt("rows") else null,
            cols = if (o.has("cols")) o.getInt("cols") else null,
            mode = if (o.has("mode")) o.getString("mode") else null,
            durationSec = if (o.has("durationSec")) o.getInt("durationSec") else null,
            remainingSec = if (o.has("remainingSec")) o.getInt("remainingSec") else null,
            players = players,
            message = if (o.has("message")) o.getString("message") else null,
            boardHash = if (o.has("boardHash")) o.getLong("boardHash") else null,
            seq = if (o.has("seq")) o.getInt("seq") else null,
            style = if (o.has("style")) o.getString("style") else null
        )
    } catch (e: Exception) {
        null
    }
}
