/** 提供前台更新任务的取消、互斥、HTTPS 请求及有界文本读取。 */
package com.mcarplay.app.update

import java.io.Closeable
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean

/** 一次更新操作的取消凭据，无参创建时未取消。 */
class UpdateJob {
    /** 主线程和后台下载线程共享的取消标记。 */
    private val cancelled = AtomicBoolean(false)

    /** 任务是否已被用户或宿主取消。 */
    val isCancelled: Boolean get() = cancelled.get()

    /** 标记任务已取消，无入参和返回值。 */
    fun cancel() {
        cancelled.set(true)
    }

    /** 已取消时抛出更新异常，否则继续；无入参和返回值。 */
    fun check() {
        if (cancelled.get()) throw UpdateException("CANCELLED", "更新操作已取消")
    }
}

/** 串行化进程内的更新任务。 */
object UpdateJobs {
    /** 当前持有更新权限的任务，空闲时为 null。 */
    private var active: UpdateJob? = null

    /** 无入参；空闲时返回新任务，已有任务时返回 null。 */
    @Synchronized fun acquire(): UpdateJob? = if (active != null) null else UpdateJob().also { active = it }

    /** 仅释放调用方持有的 [job]，无返回值。 */
    @Synchronized fun release(job: UpdateJob) {
        if (active === job) active = null
    }
}

/**
 * @constructor 关联响应流 [input] 和释放连接的 [cleanup] 操作。
 * @property input 由调用方读取的响应内容。
 * @property cleanup 关闭流后必定执行的清理动作。
 */
class UpdateResponse(
    val input: InputStream,
    private val cleanup: () -> Unit = {},
) : Closeable {
    /** 关闭流并释放连接，无入参和返回值。 */
    override fun close() {
        try {
            input.close()
        } finally {
            cleanup()
        }
    }
}

/** 可替换为内存响应的更新传输接口。 */
fun interface UpdateTransport {
    /** 在 [job] 控制下请求 [url]，返回由调用方负责关闭的响应。 */
    fun open(
        url: String,
        job: UpdateJob,
    ): UpdateResponse
}

/** GitHub HTTPS 请求，逐跳检查地址。 */
object GitHubHttp : UpdateTransport {
    /** 一次请求含重定向最多允许的连接次数。 */
    private const val MAX_REQUESTS = 6

    /** 建立 HTTPS 连接的超时毫秒数。 */
    private const val CONNECT_TIMEOUT_MS = 15_000

    /** 等待下一批响应数据的超时毫秒数。 */
    private const val READ_TIMEOUT_MS = 20_000

    /** GitHub 返回的 HTTP 请求过多状态码。 */
    private const val TOO_MANY_REQUESTS = 429

    /** 可携带 Location 的 HTTP 重定向状态码。 */
    private val redirectStatuses = setOf(301, 302, 303, 307, 308)

    /** 在 [job] 控制下访问 [url] 并跟随受信跳转，返回可关闭的成功响应。 */
    override fun open(
        url: String,
        job: UpdateJob,
    ): UpdateResponse {
        var current = url
        repeat(MAX_REQUESTS) {
            job.check()
            UpdateSource.requireTransportUrl(current)
            val connection = URI(current).toURL().openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = CONNECT_TIMEOUT_MS
                connection.readTimeout = READ_TIMEOUT_MS
                connection.setRequestProperty("User-Agent", "mcarplay-updater")
                connection.setRequestProperty("Accept", "application/vnd.github+json, application/octet-stream")
                connection.setRequestProperty("Accept-Encoding", "identity")
                val status = connection.responseCode
                job.check()
                if (status in redirectStatuses) {
                    val location =
                        connection.getHeaderField("Location")
                            ?: throw UpdateException("BAD_REDIRECT", "GitHub 返回了无效的下载跳转")
                    current = URI(current).resolve(location).toString()
                    connection.disconnect()
                } else {
                    if (status == HttpURLConnection.HTTP_FORBIDDEN || status == TOO_MANY_REQUESTS) {
                        throw UpdateException("RATE_LIMIT", "GitHub 请求受限，请稍后重试或打开发行页")
                    }
                    if (status != HttpURLConnection.HTTP_OK) throw UpdateException("HTTP_$status", "GitHub 请求失败（HTTP $status），请稍后重试")
                    return UpdateResponse(connection.inputStream) { connection.disconnect() }
                }
            } catch (error: Exception) {
                connection.disconnect()
                throw error
            }
        }
        throw UpdateException("REDIRECT_LIMIT", "GitHub 下载跳转次数过多，已停止")
    }
}

/** 在 [job] 控制下从 [url] 读取不超过 [limit] 字节的内容，返回 UTF-8 文本。 */
fun UpdateTransport.text(
    url: String,
    limit: Int,
    job: UpdateJob,
): String =
    open(url, job).use { response ->
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            job.check()
            val count = response.input.read(buffer)
            if (count < 0) break
            if (output.size() + count > limit) throw UpdateException("RESPONSE_TOO_LARGE", "GitHub 返回内容过大，已停止")
            output.write(buffer, 0, count)
        }
        job.check()
        output.toString(Charsets.UTF_8.name())
    }
