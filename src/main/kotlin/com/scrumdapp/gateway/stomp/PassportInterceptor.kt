package com.scrumdapp.gateway.stomp

import com.scrumdapp.gateway.exceptions.NotAuthorizedException
import com.scrumdapp.gateway.passports.PassportContent
import com.scrumdapp.gateway.passports.PassportService
import com.scrumdapp.gateway.security.auth.AuthPrincipal
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpSession
import org.springframework.http.server.ServerHttpRequest
import org.springframework.http.server.ServerHttpResponse
import org.springframework.http.server.ServletServerHttpRequest
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken
import org.springframework.security.oauth2.core.user.OAuth2User
import org.springframework.stereotype.Component
import org.springframework.web.socket.WebSocketHandler
import org.springframework.web.socket.server.HandshakeInterceptor

@Component
class PassportInterceptor(
    private val passportService: PassportService
) : HandshakeInterceptor {

    override fun beforeHandshake(
        request: ServerHttpRequest,
        response: ServerHttpResponse,
        wsHandler: WebSocketHandler,
        attributes: MutableMap<String, Any>
    ): Boolean {
        var servletReq = request as ServletServerHttpRequest
        val session = servletReq.servletRequest.session
        val userId = session.getAttribute("userId") as? Long ?: return false
        val token = passportService.getPassportToken(userId)
        attributes["token"] = "Bearer $token"
        return true
    }

    override fun afterHandshake(
        request: ServerHttpRequest,
        response: ServerHttpResponse,
        wsHandler: WebSocketHandler,
        exception: Exception?
    ) {
    }
}