package com.orca.colab.network

import com.orca.colab.data.Balance
import org.json.JSONArray
import org.json.JSONObject

object BalanceParser {
    fun parse(raw: String): Balance {
        val text = raw.trim().removePrefix(")]}'").trim()
        val data: Any? = try {
            if (text.startsWith("[")) JSONArray(text) else JSONObject(text)
        } catch (e: Exception) {
            throw IllegalStateException("余额接口返回非 JSON 内容")
        }
        return when (data) {
            is JSONArray -> {
                val row: JSONArray = if (data.length() == 1 && data.opt(0) is JSONArray) {
                    data.optJSONArray(0) ?: JSONArray()
                } else data
                Balance(
                    balance = numOrNull(row.opt(0)),
                    hourlyRate = numOrNull(row.opt(1)),
                    assignmentsCount = numOrNull(row.opt(2)),
                )
            }
            is JSONObject -> Balance(
                balance = firstNum(data, "currentBalance", "paidComputeUnitsBalance", "paidBalance"),
                hourlyRate = firstNum(data, "consumptionRateHourly", "hourlyRate"),
                assignmentsCount = firstNum(data, "assignmentsCount"),
            )
            else -> Balance()
        }
    }

    private fun firstNum(o: JSONObject, vararg keys: String): Double? {
        for (k in keys) {
            if (o.has(k) && !o.isNull(k)) {
                numOrNull(o.opt(k))?.let { return it }
            }
        }
        return null
    }

    private fun numOrNull(v: Any?): Double? {
        if (v == null || v == JSONObject.NULL) return null
        val s = v.toString().trim()
        if (s.isEmpty() || s.equals("null", true)) return null
        val d = s.toDoubleOrNull() ?: return null
        return if (d.isFinite()) d else null
    }
}
