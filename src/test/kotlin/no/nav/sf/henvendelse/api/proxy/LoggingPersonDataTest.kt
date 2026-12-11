package no.nav.sf.henvendelse.api.proxy

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.nimbusds.jwt.JWTClaimsSet
import io.mockk.every
import io.mockk.mockk
import no.nav.security.token.support.core.jwt.JwtToken
import no.nav.security.token.support.core.jwt.JwtTokenClaims
import no.nav.sf.henvendelse.api.proxy.token.AccessTokenHandler
import no.nav.sf.henvendelse.api.proxy.token.CLAIM_AZP_NAME
import no.nav.sf.henvendelse.api.proxy.token.CLAIM_NAV_IDENT
import no.nav.sf.henvendelse.api.proxy.token.TokenValidator
import no.nav.sf.henvendelse.api.proxy.token.safeRoute
import org.http4k.core.HttpHandler
import org.http4k.core.Method
import org.http4k.core.Request
import org.http4k.core.Response
import org.http4k.core.Status
import org.http4k.core.Uri
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory

class LoggingPersonDataTest {
    private val syntheticAktorId = "9999999999999"
    private val syntheticKjedeId = "SYNTKJEDE123"
    private val syntheticResponseValue = "SYNTETISK-SAKSINNHOLD"

    private val mockTokenValidator = mockk<TokenValidator>()
    private val mockToken = mockk<JwtToken>()
    private val mockAccessTokenHandler = mockk<AccessTokenHandler>()
    private val mockClient = mockk<HttpHandler>()

    private val application =
        Application(
            tokenValidator = mockTokenValidator,
            accessTokenHandler = mockAccessTokenHandler,
            devContext = false,
            client = mockClient,
            teamLogAll = false,
        )

    private val rootLogger = LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME) as Logger
    private val appender = ListAppender<ILoggingEvent>()

    @BeforeEach
    fun setup() {
        every { mockTokenValidator.firstValidToken(any(), any()) } returns mockToken
        every { mockToken.encodedToken } returns "mockToken"
        every { mockToken.jwtTokenClaims } returns
            JwtTokenClaims(
                JWTClaimsSet
                    .Builder()
                    .claim(CLAIM_NAV_IDENT, "Z999999")
                    .claim(CLAIM_AZP_NAME, "azp-name")
                    .build(),
            )
        every { mockAccessTokenHandler.instanceUrl } returns "https://localhost:8080"
        every { mockAccessTokenHandler.accessToken } returns "accesstoken"

        appender.start()
        rootLogger.addAppender(appender)
    }

    @AfterEach
    fun teardown() {
        rootLogger.detachAppender(appender)
        appender.stop()
    }

    private fun callWithResponse(status: Status) {
        every { mockClient.invoke(any()) } returns
            Response(status).body("""{"aktorId":"$syntheticAktorId","tekst":"$syntheticResponseValue"}""")
        application.handleApiRequest(
            Request(
                Method.GET,
                "$API_BASE_PATH/henvendelseinfo/henvendelse/$syntheticKjedeId?aktorid=$syntheticAktorId",
            ).header(HEADER_X_CORRELATION_ID, "corr-1"),
        )
    }

    private fun ILoggingEvent.isTeamLog() = markerList?.any { it.name == "TEAM_LOGS" } == true

    private fun ILoggingEvent.allText() = formattedMessage + " " + mdcPropertyMap.values.joinToString(" ")

    private fun ordinaryEvents() = appender.list.filterNot { it.isTeamLog() }

    @Test
    fun `ordinary logs should not contain person data from uri or response, in message or MDC`() {
        callWithResponse(Status.INTERNAL_SERVER_ERROR)

        val ordinary = ordinaryEvents()
        assertTrue(ordinary.isNotEmpty())
        ordinary.forEach { event ->
            listOf(syntheticAktorId, syntheticKjedeId, syntheticResponseValue).forEach { value ->
                assertFalse(event.allText().contains(value), "Ordinary log leaked '$value': ${event.allText()}")
            }
        }
    }

    @Test
    fun `ordinary logs should keep non personal status, route and correlation fields`() {
        callWithResponse(Status.OK)

        val summary = ordinaryEvents().single { it.formattedMessage.startsWith("Summary :") }
        assertEquals("200", summary.mdcPropertyMap["status"])
        assertEquals("/henvendelseinfo/henvendelse/{id}", summary.mdcPropertyMap["route"])
        assertEquals("corr-1", summary.mdcPropertyMap[HEADER_X_CORRELATION_ID])
        assertTrue(summary.mdcPropertyMap.containsKey("callIndex"))
    }

    @Test
    fun `team logs should still contain full uri and response for failed calls`() {
        callWithResponse(Status.INTERNAL_SERVER_ERROR)

        val teamEvent = appender.list.single { it.isTeamLog() }
        assertTrue(teamEvent.formattedMessage.contains(syntheticAktorId))
        assertTrue(teamEvent.mdcPropertyMap["responseBody"]!!.contains(syntheticResponseValue))
    }

    @Test
    fun `safeRoute should strip query and path variables`() {
        assertEquals(
            "/henvendelseinfo/henvendelseliste/v2",
            Uri.of("/api/henvendelseinfo/henvendelseliste/v2?aktorid=$syntheticAktorId").safeRoute(),
        )
        assertEquals(
            "/henvendelse/behandling/{id}",
            Uri.of("/services/apexrest/henvendelse/behandling/$syntheticKjedeId").safeRoute(),
        )
        assertEquals("/henvendelse/ukjent/{id}", Uri.of("/api/henvendelse/ukjent/$syntheticAktorId").safeRoute())
    }
}
