package com.scrumdapp.gateway.passports

import org.springframework.http.HttpMethod
import org.springframework.stereotype.Component
import org.springframework.web.servlet.function.HandlerFilterFunction
import org.springframework.web.servlet.function.HandlerFunction
import org.springframework.web.servlet.function.ServerRequest
import org.springframework.web.servlet.function.ServerResponse


@Component
class PassportInvalidationFilter(
    private val passportRevokePaths: Map<String, List<HttpMethod>> = mapOf(
        "/api/invites/{id}/accept" to listOf(HttpMethod.POST),
        "/api/users/{id}" to listOf(HttpMethod.POST, HttpMethod.PATCH),
        "/api/groups" to listOf(HttpMethod.POST),
    ),
) {

    fun invalidatePassportCheck(): HandlerFilterFunction<ServerResponse, ServerResponse> {
        return HandlerFilterFunction { req: ServerRequest, next: HandlerFunction<ServerResponse> ->
            val res = next.handle(req)
            val session = req.session() ?: return@HandlerFilterFunction res

            if (passportRevokePaths.containsKey(req.path()) && passportRevokePaths[req.path()]?.contains(req.method()) == true) {
                session.removeAttribute("JWT_AC_TOKEN")
            }
            res
        }
    }
}