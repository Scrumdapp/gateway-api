package com.scrumdapp.gateway.configuration

import com.scrumdapp.gateway.exceptions.NotAuthorizedException
import com.scrumdapp.gateway.exceptions.ServiceUnavailableException
import org.springframework.dao.DataAccessException
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.http.CacheControl
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.servlet.function.HandlerFunction
import org.springframework.web.servlet.function.ServerRequest
import org.springframework.web.servlet.function.ServerResponse
import java.time.Duration
import java.util.concurrent.TimeUnit

internal val EXPORT_WINDOW = Duration.ofMinutes(1)

internal fun ServerRequest.requireExportUserId(): Long =
    servletRequest().getSession(false)?.getAttribute("userId") as? Long
        ?: throw NotAuthorizedException(message = "Not authorized, please log in")

@Component
class ExportRateLimiter(
    private val redis: StringRedisTemplate,
) {
    fun limit(next: HandlerFunction<ServerResponse>): HandlerFunction<ServerResponse> = HandlerFunction { request ->
        val userId = request.requireExportUserId()
        val format = request.pathVariable("format")
        val key = "scrumdapp:rate-limit:trends-export:$userId:$format"

        val retryAfter = try {
            when (redis.opsForValue().setIfAbsent(key, "1", EXPORT_WINDOW)) {
                true -> null
                false -> {
                    val remainingMillis: Long? = redis.getExpire(key, TimeUnit.MILLISECONDS)
                    val remainingSeconds = ((remainingMillis ?: EXPORT_WINDOW.toMillis()) + 999) / 1000
                    remainingSeconds.coerceIn(1, EXPORT_WINDOW.toSeconds())
                }
                null -> throw ServiceUnavailableException(message = "Export rate limiter unavailable")
            }
        } catch (_: DataAccessException) {
            throw ServiceUnavailableException(message = "Export rate limiter unavailable")
        }

        if (retryAfter == null) {
            next.handle(request)
        } else {
            ServerResponse.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, retryAfter.toString())
                .cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_JSON)
                .body(
                    mapOf(
                        "status" to HttpStatus.TOO_MANY_REQUESTS.value(),
                        "code" to "RATE_LIMIT_EXCEEDED",
                        "titleTranslationKey" to "errors.trends.export.failed.title",
                        "descriptionTranslationKey" to "errors.trends.export.failed.description"
                    )
                )
        }
    }
}
