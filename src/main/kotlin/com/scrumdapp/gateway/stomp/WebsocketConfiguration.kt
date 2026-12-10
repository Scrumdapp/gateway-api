package com.scrumdapp.gateway.stomp

import com.scrumdapp.gateway.ServiceProperties
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.web.socket.config.annotation.EnableWebSocket
import org.springframework.web.socket.config.annotation.WebSocketConfigurer
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry

@Configuration
@EnableWebSocket
class WebSocketProxyConfig(
    private val services: ServiceProperties,
    private val passportInterceptor: PassportInterceptor,
    @Value("@{gateway.allowed-origin}")
    private val origin: String
) : WebSocketConfigurer {

    override fun registerWebSocketHandlers(registry: WebSocketHandlerRegistry) {
        registry.addHandler(StompProxyHandler { services.getUrl("stomp") }, "/api/ws")
            .addInterceptors(passportInterceptor)
            .setAllowedOriginPatterns(origin)
    }

}

