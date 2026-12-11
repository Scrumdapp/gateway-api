package com.scrumdapp.gateway.configuration

import com.scrumdapp.gateway.exceptions.ServiceUnavailableException
import io.github.bucket4j.distributed.ExpirationAfterWriteStrategy
import io.github.bucket4j.distributed.proxy.AsyncProxyManager
import io.github.bucket4j.redis.lettuce.Bucket4jLettuce
import io.lettuce.core.RedisClient
import io.lettuce.core.RedisException
import io.lettuce.core.cluster.RedisClusterClient
import org.springframework.beans.factory.BeanCreationException
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Lazy
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory
import org.springframework.http.CacheControl
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.web.servlet.function.HandlerFilterFunction
import org.springframework.web.servlet.function.ServerResponse
import java.time.Duration
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeoutException

@Configuration
class RateLimiterConfig {
    @Bean
    @Lazy
    fun rateLimitBuckets(connectionFactory: LettuceConnectionFactory): AsyncProxyManager<String> {
        val builder = when (val client = connectionFactory.requiredNativeClient) {
            is RedisClient -> Bucket4jLettuce.casBasedBuilder(client)
            is RedisClusterClient -> Bucket4jLettuce.casBasedBuilder(client)
            else -> error("Unsupported Redis client for rate limiting")
        }

        return builder
            .expirationAfterWrite(ExpirationAfterWriteStrategy.basedOnTimeForRefillingBucketUpToMax(Duration.ofSeconds(1)))
            .build()
            .withMapper<String> { key -> "scrumdapp:rate-limit:$key".toByteArray(Charsets.UTF_8) }
            .asAsync()
    }
}

internal fun rateLimitWithJsonResponse(
    limiter: HandlerFilterFunction<ServerResponse, ServerResponse>,
    retryAfter: Duration,
    errorBody: Map<String, Any>,
): HandlerFilterFunction<ServerResponse, ServerResponse> = HandlerFilterFunction { request, next ->
    var forwarded = false
    val response = try {
        limiter.filter(request) {
            forwarded = true
            next.handle(it)
        }
    } catch (e: Exception) {
        val unavailable = e is RedisException || e is ExecutionException || e is TimeoutException ||
            (e is BeanCreationException && e.mostSpecificCause is RedisException)
        if (forwarded || !unavailable) throw e
        throw ServiceUnavailableException(message = "Rate limiter unavailable")
    }

    if (forwarded || response.statusCode() != HttpStatus.TOO_MANY_REQUESTS) return@HandlerFilterFunction response

    ServerResponse.status(response.statusCode())
        .headers { it.addAll(response.headers()) }
        .header(HttpHeaders.RETRY_AFTER, retryAfter.toSeconds().toString())
        .cacheControl(CacheControl.noStore())
        .contentType(MediaType.APPLICATION_JSON)
        .body(errorBody)
}
