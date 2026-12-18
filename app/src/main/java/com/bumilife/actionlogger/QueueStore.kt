package com.bumilife.actionlogger

import android.content.Context
import android.util.Log
import java.io.File

/**
 * filesDir/queue.jsonl 에 이벤트를 한 줄에 하나의 JSON으로 보관하는 로컬 큐.
 * 접근성 서비스(메인 스레드)와 전송 스레드/WorkManager가 동시에 접근하므로
 * 모든 파일 조작은 단일 락으로 동기화한다.
 */
object QueueStore {
    private const val TAG = "ActionLoggerQueue"
    private const val FILE_NAME = "queue.jsonl"
    private const val MAX_FILE_BYTES = 2 * 1024 * 1024L // 2MB를 넘으면 오래된 줄부터 정리
    private const val TRIM_KEEP_RATIO = 0.75             // 정리 시 최신 75%만 남김

    private val lock = Any()

    private fun file(context: Context): File =
        File(context.applicationContext.filesDir, FILE_NAME)

    fun append(context: Context, jsonLine: String) {
        synchronized(lock) {
            try {
                val f = file(context)
                f.parentFile?.mkdirs()
                f.appendText(jsonLine + "\n", Charsets.UTF_8)
                if (f.length() > MAX_FILE_BYTES) {
                    trimLocked(f)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "queue append failed", t)
            }
            Unit
        }
    }

    private fun trimLocked(f: File) {
        val lines = f.readLines(Charsets.UTF_8).filter { it.isNotBlank() }
        if (lines.isEmpty()) return
        val keep = (lines.size * TRIM_KEEP_RATIO).toInt().coerceAtLeast(1)
        replaceFileLocked(f, lines.takeLast(keep))
    }

    /** 현재 대기 중인 이벤트 줄 수 */
    fun count(context: Context): Int {
        synchronized(lock) {
            try {
                val f = file(context)
                if (!f.exists()) return 0
                return f.readLines(Charsets.UTF_8).count { it.isNotBlank() }
            } catch (t: Throwable) {
                return 0
            }
        }
    }

    /** 파일 앞쪽부터 최대 [maxLines]개의 비어 있지 않은 줄을 꺼낸다. (파일에서 지우지 않음) */
    fun peekBatch(context: Context, maxLines: Int): List<String> {
        synchronized(lock) {
            try {
                val f = file(context)
                if (!f.exists()) return emptyList()
                val result = ArrayList<String>(maxLines)
                f.forEachLine(Charsets.UTF_8) { line ->
                    if (result.size < maxLines && line.isNotBlank()) result.add(line)
                }
                return result
            } catch (t: Throwable) {
                return emptyList()
            }
        }
    }

    /** 전송에 성공한 앞쪽 [count]개의 줄을 큐에서 제거한다. */
    fun removeFirst(context: Context, count: Int) {
        if (count <= 0) return
        synchronized(lock) {
            try {
                val f = file(context)
                if (!f.exists()) return
                val lines = f.readLines(Charsets.UTF_8).filter { it.isNotBlank() }
                if (count >= lines.size) {
                    f.delete()
                    return
                }
                replaceFileLocked(f, lines.drop(count))
            } catch (t: Throwable) {
                Log.w(TAG, "queue remove failed", t)
            }
        }
    }

    fun clear(context: Context) {
        synchronized(lock) {
            try {
                file(context).delete()
            } catch (_: Throwable) {
            }
        }
    }

    private fun replaceFileLocked(f: File, lines: List<String>) {
        val text = if (lines.isEmpty()) "" else lines.joinToString("\n", postfix = "\n")
        val tmp = File(f.parentFile, "$FILE_NAME.tmp")
        tmp.writeText(text, Charsets.UTF_8)
        if (!tmp.renameTo(f)) {
            f.writeText(text, Charsets.UTF_8)
            tmp.delete()
        }
    }
}
