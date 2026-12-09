package com.scrumdapp.gateway.stomp

import com.scrumdapp.gateway.ServiceProperties
import org.springframework.context.annotation.Configuration
import org.springframework.web.socket.config.annotation.EnableWebSocket
import org.springframework.web.socket.config.annotation.WebSocketConfigurer
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry

@Configuration
@EnableWebSocket
class WebSocketProxyConfig(
    private val services: ServiceProperties,
    private val passportInterceptor: PassportInterceptor
) : WebSocketConfigurer {

    override fun registerWebSocketHandlers(registry: WebSocketHandlerRegistry) {
        registry.addHandler(StompProxyHandler { services.getUrl("stomp") }, "/api/ws")
            .addInterceptors(passportInterceptor)
            .setAllowedOriginPatterns("*") // tighten this
    }
}

