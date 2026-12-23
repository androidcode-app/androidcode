package com.androidcode.app.data

import org.json.JSONArray
import org.json.JSONObject

fun JSONObject.str(key: String): String? =
    if (isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }

fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

fun JSONArray?.strings(): List<String> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optString(it).takeIf { s -> s.isNotEmpty() } }

fun JSONObject?.entries(): List<Pair<String, JSONObject>> =
    if (this == null) emptyList() else keys().asSequence().mapNotNull { k -> optJSONObject(k)?.let { k to it } }.toList()

fun jsonOf(vararg pairs: Pair<String, Any?>) = JSONObject().apply {
    for ((k, v) in pairs) if (v != null) put(k, v)
}
