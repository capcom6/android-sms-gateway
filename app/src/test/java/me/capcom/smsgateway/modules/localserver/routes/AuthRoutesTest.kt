package me.capcom.smsgateway.modules.localserver.routes

import android.content.Context
import com.google.gson.JsonParser
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.gson.gson
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.jwt.jwt
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import me.capcom.smsgateway.data.dao.RefreshRotationResult
import me.capcom.smsgateway.data.dao.TokensDao
import me.capcom.smsgateway.modules.localserver.LocalServerSettings
import me.capcom.smsgateway.modules.localserver.auth.AuthScopes
import me.capcom.smsgateway.modules.localserver.auth.GeneratedTokenPair
import me.capcom.smsgateway.modules.localserver.auth.JwtService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthRoutesTest {
    @Test
    fun `token refresh responds with 201 and a new token pair`() {
        val (status, body, original) = refresh(RefreshRotationResult.Rotated)

        assertEquals(HttpStatusCode.Created, status)

        val json = JsonParser.parseString(body).asJsonObject
        val accessToken = json.get("access_token").asString
        val refreshToken = json.get("refresh_token").asString
        assertTrue(accessToken.isNotBlank())
        assertTrue(refreshToken.isNotBlank())
        assertNotEquals(original.access.token, accessToken)
        assertNotEquals(original.refresh.token, refreshToken)
    }

    @Test
    fun `replayed refresh token is rejected`() {
        val (status, _) = refresh(RefreshRotationResult.AlreadyRevoked)

        assertEquals(HttpStatusCode.Unauthorized, status)
    }

    private data class Result(
        val status: HttpStatusCode,
        val body: String,
        val original: GeneratedTokenPair,
    )

    private fun refresh(rotation: RefreshRotationResult): Result {
        val context = mockk<Context> {
            every { packageName } returns "me.capcom.smsgateway"
        }
        val settings = mockk<LocalServerSettings> {
            every { jwtSecret } returns "test-secret"
            every { jwtTtlSeconds } returns 3600L
        }
        val tokensDao = mockk<TokensDao>(relaxed = true) {
            coEvery { rotateRefreshToken(any(), any(), any()) } returns rotation
        }
        val jwtService = JwtService(context, settings, tokensDao, mockk(relaxed = true))

        var result: Result? = null
        testApplication {
            application {
                install(Authentication) {
                    jwt("auth-jwt") {
                        verifier { jwtService.verifier() }
                        validate { JWTPrincipal(it.payload) }
                    }
                }
                install(ContentNegotiation) {
                    gson()
                }
                routing {
                    authenticate("auth-jwt") {
                        route("/auth") {
                            AuthRoutes(jwtService, mockk(relaxed = true)).register(this)
                        }
                    }
                }
            }

            val tokens = jwtService.generateTokenPair(listOf(AuthScopes.MessagesRead.value), null)
            val response = client.post("/auth/token/refresh") {
                bearerAuth(tokens.refresh.token)
            }
            result = Result(response.status, response.bodyAsText(), tokens)
        }
        return checkNotNull(result)
    }
}
