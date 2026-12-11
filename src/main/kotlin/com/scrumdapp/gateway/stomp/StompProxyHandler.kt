package com.scrumdapp.gateway.stomp

import org.springframework.http.HttpHeaders
import org.springframework.web.socket.CloseStatus
import org.springframework.web.socket.SubProtocolCapable
import org.springframework.web.socket.WebSocketHttpHeaders
import org.springframework.web.socket.WebSocketMessage
import org.springframework.web.socket.WebSocketSession
import org.springframework.web.socket.client.standard.StandardWebSocketClient
import org.springframework.web.socket.handler.AbstractWebSocketHandler
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class StompProxyHandler(
    private val backendBaseUrl: () -> String,
) : AbstractWebSocketHandler(), SubProtocolCapable {

    private val client = StandardWebSocketClient()
    private val backends = ConcurrentHashMap<String, WebSocketSession>()

    override fun getSubProtocols() = listOf("v12.stomp", "v11.stomp", "v10.stomp")

    override fun afterConnectionEstablished(clientSession: WebSocketSession) {
        val downstream = ConcurrentWebSocketSessionDecorator(clientSession, 10_000, 512 * 1024)

        val headers = WebSocketHttpHeaders().apply {
            clientSession.handshakeHeaders.forEach { string, strings ->
                set(string, strings[0])
            }
            clientSession.attributes["token"]?.takeIf { it is String }?.let {
                set(HttpHeaders.AUTHORIZATION, it as String)
            }
            clientSession.acceptedProtocol
                ?.takeIf { it.isNotEmpty() }
                ?.let { secWebSocketProtocol = listOf(it) }

            remove("cookie")
            remove("Sec-WebSocket-Extensions")
            remove("Origin")
        }

        val target = URI.create(
            backendBaseUrl().replaceFirst("http", "ws") + "/ws" +
                    (clientSession.uri?.rawQuery?.let { "?$it" } ?: "")
        )

        val backendHandler = object : AbstractWebSocketHandler() {
            override fun handleMessage(session: WebSocketSession, message: WebSocketMessage<*>) {
                downstream.sendMessage(message)
            }
            override fun afterConnectionClosed(session: WebSocketSession, status: CloseStatus) {
                if (clientSession.isOpen) clientSession.close(status)
            }
            override fun handleTransportError(session: WebSocketSession, ex: Throwable) {
                if (clientSession.isOpen) clientSession.close(CloseStatus.SERVER_ERROR)
            }
        }

        val backend = client.execute(backendHandler, headers, target).get(5, TimeUnit.SECONDS)
        backends[clientSession.id] = ConcurrentWebSocketSessionDecorator(backend, 10_000, 512 * 1024)
    }

    override fun handleMessage(session: WebSocketSession, message: WebSocketMessage<*>) {
        backends[session.id]?.sendMessage(message)
    }

    override fun afterConnectionClosed(session: WebSocketSession, status: CloseStatus) {
        backends.remove(session.id)?.let { if (it.isOpen) it.close(status) }
    }

    override fun handleTransportError(session: WebSocketSession, ex: Throwable) {
        backends.remove(session.id)?.let { if (it.isOpen) it.close(CloseStatus.SERVER_ERROR) }
    }
}