package com.scrumdapp.gateway.configuration

import com.scrumdapp.gateway.ServiceProperties
import org.slf4j.LoggerFactory
import org.springframework.cloud.gateway.server.mvc.common.MvcUtils
import org.springframework.dao.DataAccessException
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.http.CacheControl
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.client.ClientHttpResponse
import org.springframework.stereotype.Component
import org.springframework.web.servlet.function.HandlerFunction
import org.springframework.web.servlet.function.ServerRequest
import org.springframework.web.servlet.function.ServerResponse
import tools.jackson.core.JacksonException
import tools.jackson.databind.ObjectMapper
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.io.SequenceInputStream
import java.security.MessageDigest
import java.time.Duration
import java.util.HexFormat
import java.util.concurrent.TimeUnit

internal const val EXPORT_ACCESS_CHECK_HEADER = "X-Scrumdapp-Check-Export-Access"

@Component
class ExportResponseCache(
    private val limiter: ExportRateLimiter,
    private val redis: StringRedisTemplate,
    private val objectMapper: ObjectMapper,
    services: ServiceProperties,
) {
    private val logger = LoggerFactory.getLogger(ExportResponseCache::class.java)
    private val serviceUrls = listOf(services.getUrl("gateway"), services.getUrl("trends"))

    fun cache(next: HandlerFunction<ServerResponse>, rateLimited: Boolean = false): HandlerFunction<ServerResponse> {
        val fetch = if (rateLimited) limiter.limit(next) else next
        return HandlerFunction { request ->
            if (request.method() != HttpMethod.GET) return@HandlerFunction fetch.handle(request)

            val key = cacheKey(request, rateLimited)
            val cached = find(key)
            if (cached != null) {
                // Ask trends-service to recheck the caller and target before serving the stored data.
                val accessCheck = ServerRequest.from(request)
                    .headers { it.set(EXPORT_ACCESS_CHECK_HEADER, "true") }
                    .build()
                val access = next.handle(accessCheck)
                if (access.statusCode() != HttpStatus.NO_CONTENT) return@HandlerFunction access

                MvcUtils.getAttribute<ClientHttpResponse>(accessCheck, MvcUtils.CLIENT_RESPONSE_ATTR)?.close()
                return@HandlerFunction cached.response("HIT")
            }

            val deadline = System.nanoTime() + EXPORT_WINDOW.toNanos()
            val response = fetch.handle(request)
            if (response.statusCode() != HttpStatus.OK) return@HandlerFunction response

            cacheResponse(request, response, key, deadline)
        }
    }

    private fun cacheResponse(
        request: ServerRequest,
        response: ServerResponse,
        key: String,
        deadline: Long,
    ): ServerResponse {
        val headers = response.headers()
        headers.set("X-Cache", "MISS")
        val contentType = headers.contentType ?: return response
        if (headers.contentLength > MAX_FILE_BYTES || headers.getFirst(HttpHeaders.CONTENT_ENCODING) != null) {
            return response
        }

        val stream = MvcUtils.getAttribute<InputStream>(request, MvcUtils.CLIENT_RESPONSE_INPUT_STREAM_ATTR)
            ?: return response
        val upstream = MvcUtils.getAttribute<ClientHttpResponse>(request, MvcUtils.CLIENT_RESPONSE_ATTR)
        val body = try {
            stream.readNBytes(MAX_FILE_BYTES + 1)
        } catch (e: IOException) {
            upstream?.close()
            throw e
        }
        if (body.size > MAX_FILE_BYTES) {
            val fullStream = SequenceInputStream(ByteArrayInputStream(body), stream)
            MvcUtils.putAttribute(request, MvcUtils.CLIENT_RESPONSE_INPUT_STREAM_ATTR, fullStream)
            return response
        }
        upstream?.close()

        val cached = CachedExport(body, contentType.toString(), headers.getFirst(HttpHeaders.CONTENT_DISPOSITION))
        val stored = remember(key, cached, deadline)
        return stored.response(if (stored === cached) "MISS" else "HIT")
    }

    private fun cacheKey(request: ServerRequest, rateLimited: Boolean): String {
        val userId = request.requireExportUserId()
        // The dates endpoint takes no query parameters.
        val query = if (rateLimited) request.params().toSortedMap() else emptyMap()
        val keyBytes = objectMapper.writeValueAsBytes(listOf(serviceUrls, userId, request.path(), query))
        val digest = MessageDigest.getInstance("SHA-256").digest(keyBytes)
        return "scrumdapp:cache:trends-export:v1:${HexFormat.of().formatHex(digest)}"
    }

    private fun find(key: String): CachedExport? = tryCacheOperation("read") {
        redis.opsForValue().get(key)?.let { objectMapper.readValue(it, CachedExport::class.java) }
    }

    private fun remember(key: String, cached: CachedExport, deadline: Long): CachedExport {
        val stored = tryCacheOperation("write") {
            val payload = objectMapper.writeValueAsString(cached)
            val remainingMillis = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
            if (remainingMillis <= 0) return@tryCacheOperation null
            redis.opsForValue().setIfAbsent(key, payload, Duration.ofMillis(remainingMillis))
        }
        return if (stored == false) find(key) ?: cached else cached
    }

    private inline fun <T> tryCacheOperation(operation: String, action: () -> T?): T? = try {
        action()
    } catch (_: DataAccessException) {
        logger.warn("Could not {} the trends export cache in Redis", operation)
        null
    } catch (_: JacksonException) {
        logger.warn("Could not {} the trends export cache due to a JSON conversion error", operation)
        null
    }

    private data class CachedExport(
        val body: ByteArray,
        val contentType: String,
        val disposition: String? = null,
    ) {
        fun response(cacheStatus: String): ServerResponse {
            val response = ServerResponse.ok()
                .cacheControl(CacheControl.noStore())
                .header("X-Cache", cacheStatus)
                .header(HttpHeaders.CONTENT_TYPE, contentType)
            disposition?.let { response.header(HttpHeaders.CONTENT_DISPOSITION, it) }
            return response.body(body)
        }
    }

    private companion object {
        const val MAX_FILE_BYTES = 4 * 1024 * 1024
    }
}
