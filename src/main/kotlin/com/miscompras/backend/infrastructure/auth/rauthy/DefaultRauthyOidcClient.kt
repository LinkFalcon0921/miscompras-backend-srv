package com.miscompras.backend.infrastructure.auth.rauthy

import com.miscompras.backend.contracts.auth.OidcAuthClient
import com.miscompras.backend.contracts.auth.OidcTokenResponse
import com.miscompras.backend.contracts.common.AppError
import com.miscompras.backend.contracts.common.BackendDomainException
import com.miscompras.backend.contracts.common.InfrastructureError
import com.miscompras.backend.contracts.config.RauthyOidcConfig
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.forms.submitForm
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.parameters
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory

/**
 * Ktor CIO server-to-server [OidcAuthClient] communicating with Rauthy strictly over
 * [RauthyOidcConfig.normalizedInternalBaseUrl] (internal Docker network).
 */
class DefaultRauthyOidcClient(
    private val config: RauthyOidcConfig,
    private val httpClient: HttpClient = createDefaultHttpClient(config),
    private val json: Json = Json { ignoreUnknownKeys = true },
) : OidcAuthClient {
    private val logger = LoggerFactory.getLogger(DefaultRauthyOidcClient::class.java)

    override suspend fun exchangeAuthorizationCode(
        code: String,
        codeVerifier: String,
        redirectUri: String,
    ): OidcTokenResponse {
        val tokenUrl = "${config.normalizedInternalBaseUrl}$TOKEN_PATH"
        return executeTokenRequest(tokenUrl) {
            httpClient.submitForm(
                url = tokenUrl,
                formParameters =
                    parameters {
                        append("grant_type", "authorization_code")
                        append("code", code)
                        append("code_verifier", codeVerifier)
                        append("redirect_uri", redirectUri)
                        append("client_id", config.clientId)
                        if (config.clientSecret.isNotBlank()) {
                            append("client_secret", config.clientSecret)
                        }
                    },
            )
        }
    }

    override suspend fun refreshToken(refreshToken: String): OidcTokenResponse {
        val tokenUrl = "${config.normalizedInternalBaseUrl}$TOKEN_PATH"
        return executeTokenRequest(tokenUrl) {
            httpClient.submitForm(
                url = tokenUrl,
                formParameters =
                    parameters {
                        append("grant_type", "refresh_token")
                        append("refresh_token", refreshToken)
                        append("client_id", config.clientId)
                        if (config.clientSecret.isNotBlank()) {
                            append("client_secret", config.clientSecret)
                        }
                    },
            )
        }
    }

    override suspend fun revokeRefreshToken(refreshToken: String) {
        val revokeUrl = "${config.normalizedInternalBaseUrl}$REVOKE_PATH"
        try {
            httpClient.submitForm(
                url = revokeUrl,
                formParameters =
                    parameters {
                        append("token", refreshToken)
                        append("token_type_hint", "refresh_token")
                        append("client_id", config.clientId)
                        if (config.clientSecret.isNotBlank()) {
                            append("client_secret", config.clientSecret)
                        }
                    },
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (ex: Exception) {
            logger.warn("Rauthy token revocation failed cleanly: {}", ex.javaClass.simpleName)
        }
    }

    override fun close() {
        httpClient.close()
    }

    private suspend fun executeTokenRequest(
        endpoint: String,
        call: suspend () -> io.ktor.client.statement.HttpResponse,
    ): OidcTokenResponse {
        val response =
            try {
                call()
            } catch (ce: CancellationException) {
                throw ce
            } catch (ex: Exception) {
                logger.warn("Rauthy OIDC request failed [endpoint={}, error={}].", endpoint, ex.javaClass.simpleName)
                throw BackendDomainException(
                    AppError.Infrastructure(
                        cause =
                            InfrastructureError.Unavailable(
                                component = "rauthy_oidc",
                                message = "Authentication provider is temporarily unavailable.",
                            ),
                    ),
                    cause = ex,
                )
            }

        return when {
            response.status == HttpStatusCode.OK ->
                runCatching { json.decodeFromString<OidcTokenResponse>(response.bodyAsText()) }
                    .getOrElse {
                        throw BackendDomainException(
                            AppError.Infrastructure(
                                cause =
                                    InfrastructureError.Unavailable(
                                        component = "rauthy_oidc",
                                        message = "Authentication provider returned an invalid token payload.",
                                    ),
                            ),
                        )
                    }

            response.status == HttpStatusCode.BadRequest || response.status == HttpStatusCode.Unauthorized ->
                throw BackendDomainException(
                    AppError.Unauthorized(message = "OIDC authorization code or refresh token was rejected."),
                )

            else -> {
                logger.warn("Rauthy OIDC returned unexpected HTTP status={}.", response.status.value)
                throw BackendDomainException(
                    AppError.Infrastructure(
                        cause =
                            InfrastructureError.Unavailable(
                                component = "rauthy_oidc",
                                message = "Authentication provider is temporarily unavailable.",
                            ),
                    ),
                )
            }
        }
    }

    companion object {
        const val TOKEN_PATH: String = "/auth/v1/oidc/token"
        const val REVOKE_PATH: String = "/auth/v1/oidc/revoke"

        fun createDefaultHttpClient(config: RauthyOidcConfig): HttpClient =
            HttpClient(CIO) {
                install(HttpTimeout) {
                    connectTimeoutMillis = config.httpConnectTimeoutMs
                    requestTimeoutMillis = config.httpRequestTimeoutMs
                    socketTimeoutMillis = config.httpRequestTimeoutMs
                }
            }
    }
}
