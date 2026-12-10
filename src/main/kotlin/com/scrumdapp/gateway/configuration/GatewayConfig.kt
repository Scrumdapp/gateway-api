package com.scrumdapp.gateway.configuration

import com.scrumdapp.gateway.ServiceProperties
import com.scrumdapp.gateway.passports.PassportFilters
import com.scrumdapp.gateway.passports.PassportInvalidationFilter
import org.springframework.cloud.gateway.server.mvc.filter.BeforeFilterFunctions.rewritePath
import org.springframework.cloud.gateway.server.mvc.filter.BeforeFilterFunctions.uri
import org.springframework.cloud.gateway.server.mvc.handler.GatewayRouterFunctions.route
import org.springframework.cloud.gateway.server.mvc.handler.HandlerFunctions.http
import org.springframework.cloud.gateway.server.mvc.predicate.GatewayRequestPredicates.method
import org.springframework.cloud.gateway.server.mvc.predicate.GatewayRequestPredicates.path
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpMethod
import org.springframework.web.servlet.function.RouterFunction
import org.springframework.web.servlet.function.ServerResponse

private const val TRENDS_EXPORT_PREFIX = "/api/groups/{groupId}/trends/users/{userId}/export"
private const val TRENDS_DOWNLOAD_PATH = "$TRENDS_EXPORT_PREFIX/{format:csv|pdf}"
private const val TRENDS_EXPORT_DATES_PATH = "$TRENDS_EXPORT_PREFIX/dates"

@Configuration
class GatewayConfig {

    @Bean
    fun gatewayRoutes(
        passportFilters: PassportFilters,
        passportInvalidationFilter: PassportInvalidationFilter,
        exportCache: ExportResponseCache,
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
                .add(route("trends")
                    .route(
                        method(HttpMethod.GET, HttpMethod.HEAD)
                            .and(path(TRENDS_DOWNLOAD_PATH)),
                        exportCache.cache(http(), rateLimited = true)
                    )
                    .route(method(HttpMethod.GET).and(path(TRENDS_EXPORT_DATES_PATH)), exportCache.cache(http()))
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
}
