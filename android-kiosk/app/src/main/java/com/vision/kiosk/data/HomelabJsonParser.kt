package com.vision.kiosk.data

import com.vision.kiosk.model.ActionItem
import com.vision.kiosk.model.ActionResult
import com.vision.kiosk.model.AppShortcut
import com.vision.kiosk.model.HomelabState
import com.vision.kiosk.model.HostMetrics
import com.vision.kiosk.model.NewsItem
import com.vision.kiosk.model.NotificationItem
import com.vision.kiosk.model.ServiceItem
import com.vision.kiosk.model.TickerItem
import com.vision.kiosk.model.TodoItem
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Parser'ın verdiği anlaşılır hata. Ham org.json hataları asla dışarı sızmaz. */
class HomelabParseException(message: String) : Exception(message)

/**
 * JSON yanıtını saf `org.json` ile çözen parser.
 * Hiçbir girdi için çökmez: alanlar eksik/yanlış tipteyse makul
 * varsayılanlarla (boş liste, 0, false, boş string) devam eder;
 * gövde hiç JSON değilse [HomelabParseException] fırlatır.
 */
object HomelabJsonParser {

    fun parseState(json: String): HomelabState {
        val root = parseObject(json, "state")
        val host = root.optJSONObject("host")?.let { h ->
            HostMetrics(
                cpuPercent = h.optDouble("cpu_percent", 0.0),
                ramUsedMb = h.optInt("ram_used_mb", 0),
                ramTotalMb = h.optInt("ram_total_mb", 0),
                tempC = h.optDouble("temp_c", 0.0),
                diskUsedPercent = h.optDouble("disk_used_percent", 0.0),
                uptimeHours = h.optInt("uptime_hours", 0)
            )
        }
        return HomelabState(
            timestamp = root.optString("timestamp", ""),
            host = host,
            services = optArray(root, "services").map { o ->
                val rawUrl = o.optString("url", "").trim()
                ServiceItem(
                    name = o.optString("name", ""),
                    status = o.optString("status", ""),
                    url = rawUrl.takeIf { AppShortcutsRegistry.isAllowedUrl(it) },
                    subtitle = o.optString("subtitle", "").trim().ifBlank { null },
                    iconKey = o.optString("icon_key", "").trim().ifEmpty {
                        o.optString("iconKey", "").trim()
                    }
                )
            },
            actions = optArray(root, "actions").map { o ->
                ActionItem(
                    id = o.optString("id", ""),
                    label = o.optString("label", ""),
                    category = o.optString("category", ""),
                    confirmRequired = o.optBoolean("confirm_required", false)
                )
            },
            todos = optArray(root, "todos").map { o ->
                TodoItem(
                    id = o.optString("id", ""),
                    title = o.optString("title", ""),
                    done = o.optBoolean("done", false),
                    isLocal = false,
                    dueTime = if (o.isNull("due_time")) null else o.optString("due_time", "").ifBlank { null },
                    category = if (o.isNull("category")) null else o.optString("category", "").ifBlank { null }
                )
            },
            notifications = optArray(root, "notifications").map { o ->
                NotificationItem(
                    id = o.optString("id", ""),
                    source = o.optString("source", ""),
                    title = o.optString("title", ""),
                    body = o.optString("body", ""),
                    timestamp = o.optString("timestamp", ""),
                    priority = o.optString("priority", "normal")
                )
            },
            tickers = optArray(root, "tickers").map { o ->
                TickerItem(
                    symbol = o.optString("symbol", ""),
                    price = o.optDouble("price", 0.0),
                    changePercent = o.optDouble("change_percent", 0.0)
                )
            },
            news = optArray(root, "news").map { o ->
                NewsItem(
                    title = o.optString("title", ""),
                    source = o.optString("source", ""),
                    url = o.optString("url", "")
                )
            },
            apps = optArray(root, "apps").mapIndexedNotNull { idx, o ->
                val url = o.optString("url", "").trim()
                val title = o.optString("title", "").trim().ifEmpty {
                    o.optString("name", "").trim()
                }
                if (title.isEmpty() || !AppShortcutsRegistry.isAllowedUrl(url)) return@mapIndexedNotNull null
                val id = o.optString("id", "").trim().ifEmpty { "homelab_app_$idx" }
                val subtitle = o.optString("subtitle", "").trim().ifEmpty { url }
                val iconKey = o.optString("icon_key", "").trim().ifEmpty {
                    o.optString("iconKey", "").trim().ifEmpty { "web" }
                }
                AppShortcut(
                    id = id,
                    title = title,
                    subtitle = subtitle,
                    url = url,
                    category = AppShortcutsRegistry.CATEGORY_HOMELAB,
                    iconKey = iconKey
                )
            }
        )
    }

    fun parseActionResult(json: String): ActionResult {
        val root = parseObject(json, "action result")
        return ActionResult(
            ok = root.optBoolean("ok", false),
            message = root.optString("message", "")
        )
    }

    private fun parseObject(json: String, what: String): JSONObject {
        if (json.isBlank()) throw HomelabParseException("Boş yanıt: $what çözümlenemedi")
        return try {
            JSONObject(json)
        } catch (e: JSONException) {
            throw HomelabParseException("Geçersiz JSON ($what): ${e.message}")
        }
    }

    /** `null` veya dizi olmayan alanlar için boş liste döner (v2 alanları opsiyonel). */
    private fun optArray(root: JSONObject, key: String): List<JSONObject> {
        val arr: JSONArray = root.optJSONArray(key) ?: return emptyList()
        val out = ArrayList<JSONObject>(arr.length())
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.let { out.add(it) }
        }
        return out
    }
}
