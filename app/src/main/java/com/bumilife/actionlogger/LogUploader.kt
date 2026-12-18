package com.bumilife.actionlogger

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * 로컬 큐(queue.jsonl)를 Cloudflare Worker 의 /ingest 로 전송한다.
 * - POST <workerUrl>/ingest
 * - Authorization: Bearer <token>
 * - Content-Type: application/json
 * - 본문: {"events": [ {ts, pkg, app, event, screen, target, text, extra}, ... ]}
 * - HTTP 2xx 일 때만 전송한 줄을 큐에서 제거한다.
 */
object LogUploader {
    data class UploadResult(val ok: Boolean, val sent: Int, val message: String)

    private const val BATCH_SIZE = 200
    private const val MAX_BATCHES_PER_RUN = 50
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 20_000

    fun buildEndpoint(workerUrl: String): String {
        val base = workerUrl.trim().trimEnd('/')
        return if (base.endsWith("/ingest")) base else "$base/ingest"
    }

    /** 큐에 쌓인 이벤트를 가능한 만큼(최대 MAX_BATCHES_PER_RUN 배치) 전송한다. */
    fun uploadPending(context: Context): UploadResult {
        val url = Prefs.getWorkerUrl(context)
        val token = Prefs.getWorkerToken(context)
        if (url.isBlank()) {
            return UploadResult(false, 0, "Worker URL이 비어 있습니다.")
        }
        val endpoint = buildEndpoint(url)

        var totalSent = 0
        var batches = 0
        while (batches < MAX_BATCHES_PER_RUN) {
            val lines = QueueStore.peekBatch(context, BATCH_SIZE)
            if (lines.isEmpty()) break
            batches++

            val events = JSONArray()
            var parsed = 0
            for (line in lines) {
                try {
                    events.put(JSONObject(line))
                    parsed++
                } catch (_: Throwable) {
                    // 깨진 줄은 건너뛴다 (아래에서 함께 큐에서 제거)
                }
            }
            if (parsed == 0) {
                // 모두 깨진 줄이면 무한 반복을 막기 위해 제거하고 계속
                QueueStore.removeFirst(context, lines.size)
                continue
            }

            val body = JSONObject().put("events", events).toString()
            val resp = postJson(endpoint, token, body)
            if (!resp.ok) {
                val msg = if (totalSent > 0) {
                    "일부 ${totalSent}건 전송 후 실패: ${resp.message}"
                } else {
                    "전송 실패: ${resp.message}"
                }
                return UploadResult(false, totalSent, msg)
            }

            // 서버가 2xx 로 응답한 경우에만 보낸 줄을 큐에서 제거
            QueueStore.removeFirst(context, lines.size)
            totalSent += parsed
        }

        return if (totalSent == 0) {
            UploadResult(true, 0, "전송할 로그가 없습니다.")
        } else {
            UploadResult(true, totalSent, "${totalSent}건 전송 완료")
        }
    }

    private data class HttpResult(val ok: Boolean, val code: Int, val message: String)

    private fun postJson(endpoint: String, token: String, body: String): HttpResult {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
                if (token.isNotBlank()) {
                    setRequestProperty("Authorization", "Bearer $token")
                }
            }
            conn.outputStream.use { out ->
                out.write(body.toByteArray(Charsets.UTF_8))
                out.flush()
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = try {
                stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            } catch (_: Throwable) {
                ""
            }
            return if (code in 200..299) {
                HttpResult(true, code, "HTTP $code")
            } else {
                HttpResult(false, code, "HTTP $code ${text.take(200)}".trim())
            }
        } catch (e: Exception) {
            return HttpResult(false, 0, "${e.javaClass.simpleName}: ${e.message ?: ""}".trim())
        } finally {
            conn?.disconnect()
        }
    }
}
