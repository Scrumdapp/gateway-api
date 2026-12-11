package com.scrumdapp.gateway.configuration

import com.scrumdapp.gateway.ServiceProperties
import com.scrumdapp.gateway.exceptions.NotAuthorizedException
import com.scrumdapp.gateway.passports.PassportFilters
import com.scrumdapp.gateway.passports.PassportInvalidationFilter
import org.springframework.cloud.gateway.server.mvc.filter.BeforeFilterFunctions.rewritePath
import org.springframework.cloud.gateway.server.mvc.filter.BeforeFilterFunctions.uri
import org.springframework.cloud.gateway.server.mvc.filter.Bucket4jFilterFunctions.rateLimit
import org.springframework.cloud.gateway.server.mvc.handler.GatewayRouterFunctions.route
import org.springframework.cloud.gateway.server.mvc.handler.HandlerFunctions.http
import org.springframework.cloud.gateway.server.mvc.predicate.GatewayRequestPredicates.method
import org.springframework.cloud.gateway.server.mvc.predicate.GatewayRequestPredicates.path
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.web.servlet.function.HandlerFilterFunction
import org.springframework.web.servlet.function.RouterFunction
import org.springframework.web.servlet.function.ServerResponse
import java.time.Duration

@Configuration
class GatewayConfig {

    @Bean
    fun gatewayRoutes(
        passportFilters: PassportFilters,
        passportInvalidationFilter: PassportInvalidationFilter,
        utilFilters: GatewayUtilityFilters,
        services: ServiceProperties
    ): RouterFunction<ServerResponse> {
        val routes: RouterFunction<ServerResponse> =
            route()
                .filter(passportInvalidationFilter.invalidatePassportCheck())
                .filter(utilFilters.blockActuatorRequests())
                .filter(passportFilters.insertPassport())
                .add(route("checkpoints")
                    .route(path("/api/groups/{groupId}/sessions/**"), http())
                    .route(path("/api/groups/{groupId}/checkpoints/**"), http())
                    .before(uri(services.getUrl("checkpoints")))
                    .build()
                )
                .add(route("trends-export")
                    .route(
                        method(HttpMethod.GET, HttpMethod.HEAD)
                            .and(path("/api/groups/{groupId}/trends/users/{userId}/export/{format:csv|pdf}")),
                        http()
                    )
                    .before(uri(services.getUrl("trends")))
                    .filter(trendsExportRateLimit())
                    .build()
                )
                .add(route("trends")
                    .route(path("/api/trends/**"), http())
                    .route(path("/api/groups/{groupId}/trends/**"), http())
                    .before(uri(services.getUrl("trends")))
                    .build()
                )
                .add(route("groups")
                    .route(path("/api/groups/**"), http())
                    .before(uri(services.getUrl("groups")))
                    .build()
                )
                .add(route("users")
                    .route(path("api/users/@me"), http())
                    .before(uri(services.getUrl("users")))
                    .build()
                )
                .add(route("invites")
                    .route(path("api/invites/**"), http())
                    .before(uri(services.getUrl("invites")))
                    .build()
                )

            .before(rewritePath("/api/(?<segment>.*)", $$"/${segment}"))
            .build()

        return routes
    }

    private fun trendsExportRateLimit(): HandlerFilterFunction<ServerResponse, ServerResponse> {
        val period = Duration.ofMinutes(1)
        val limiter = rateLimit { config ->
            config.setCapacity(1)
                .setPeriod(period)
                .setTimeout(Duration.ofSeconds(2))
                .setKeyResolver { request ->
                    val userId = request.servletRequest().getSession(false)?.getAttribute("userId") as? Long
                        ?: throw NotAuthorizedException(message = "Not authorized, please log in")
                    val format = request.pathVariable("format")
                    "trends-export:$userId:$format"
                }
        }

        return rateLimitWithJsonResponse(
            limiter = limiter,
            retryAfter = period,
            errorBody = mapOf(
                "status" to HttpStatus.TOO_MANY_REQUESTS.value(),
                "code" to "RATE_LIMIT_EXCEEDED",
                "titleTranslationKey" to "errors.trends.export.failed.title",
                "descriptionTranslationKey" to "errors.trends.export.failed.description",
            ),
        )
    }
}
