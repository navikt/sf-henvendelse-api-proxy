package no.nav.sf.henvendelse.api.proxy

import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import mu.KotlinLogging
import no.nav.sf.henvendelse.api.proxy.httpclient.noProxy
import no.nav.sf.henvendelse.api.proxy.token.EntraTokenHandler
import org.http4k.core.Headers
import org.http4k.core.HttpHandler
import org.http4k.core.Method
import org.http4k.core.Request
import org.http4k.core.Response
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors
import kotlin.system.measureTimeMillis

object Cache {
    private val log = KotlinLogging.logger { }
    private val entraTokenHandler = EntraTokenHandler()

    // private val client: HttpHandler = supportProxy()
    private val clientNoProxy: HttpHandler = noProxy()

    private val endpointSfHenvendelserDb = "http://sf-henvendelse-db/cache/henvendelseliste"
//        if (isDev) {
//            "https://sf-henvendelse-db.intern.dev.nav.no/cache/henvendelseliste"
//        } else {
//            "https://sf-henvendelse-db.intern.nav.no/cache/henvendelseliste"
//        }

    private val authHeaders: Headers get() = listOf(HEADER_AUTHORIZATION to "Bearer ${entraTokenHandler.accessToken}")

    // TODO Add the pageSize and page parmeteres to rest call + use service discovery - store the default values as config.
    fun get(
        aktorId: String,
        page: Int,
        pageSize: Int,
        endpointLabel: String,
        version: String = "v1",
    ): Response {
        val request =
            Request(
                Method.GET,
                "$endpointSfHenvendelserDb?aktorId=$aktorId&page=$page&pageSize=$pageSize&version=$version",
            ).headers(authHeaders)
        val response: Response

        val callTime =
            measureTimeMillis {
                response = clientNoProxy(request)
            }

        Metrics.postgresHenvendelselisteCache
            .labels(
                Method.GET.name,
                response.status.code.toString(),
                callTime.toLabel(),
                endpointLabel,
            ).inc()
        if (response.status.code != 200 && response.status.code != 204) {
            log.warn { "Postgres cache get failed with status ${response.status.code} ($endpointLabel)" }
        }
        return response
    }

    fun put(
        aktorId: String,
        page: Int,
        pageSize: Int,
        json: String,
        endpointLabel: String,
        version: String = "v1",
    ) {
        val request =
            Request(
                Method.POST,
                "$endpointSfHenvendelserDb?aktorId=$aktorId&page=$page&pageSize=$pageSize&version=$version",
            ).headers(authHeaders).body(json)
        lateinit var response: Response
        var retryCount = 0
        val maxRetries = 2

        val callTime =
            measureTimeMillis {
                while (retryCount <= maxRetries) {
                    response = clientNoProxy(request)

                    if (response.status.successful) {
                        break
                    }

                    retryCount++
                }
                if (!response.status.successful) {
                    delete(aktorId, "$endpointLabel - failed POST")
                }
            }

        val retryLbl = if (retryCount > 0) " - retry $retryCount" else ""
        Metrics.postgresHenvendelselisteCache
            .labels(
                Method.POST.name,
                response.status.code.toString(),
                callTime.toLabel(),
                endpointLabel + retryLbl,
            ).inc()
        if (!response.status.successful) {
            log.warn { "Postgres cache put failed with status ${response.status.code} ($endpointLabel)" }
        }
    }

    fun delete(
        aktorId: String,
        endpointLabel: String,
    ) {
        val request =
            Request(Method.DELETE, "$endpointSfHenvendelserDb?aktorId=$aktorId").headers(authHeaders)
        val response: Response
        val callTime =
            measureTimeMillis {
                response = clientNoProxy(request)
            }
        Metrics.postgresHenvendelselisteCache
            .labels(
                Method.DELETE.name,
                response.status.code.toString(),
                callTime.toLabel(),
                endpointLabel,
            ).inc()
    }

    fun doAsyncGet(
        aktorId: String,
        page: Int,
        pageSize: Int,
        endpointLabel: String,
        version: String = "v1",
    ) {
        log.info { "Will perform async postgres cache get ($endpointLabel)" }
        GlobalScope.launch {
            get(aktorId, page, pageSize, endpointLabel, version)
        }
    }

    fun doAsyncPut(
        aktorId: String,
        page: Int,
        pageSize: Int,
        json: String,
        endpointLabel: String,
        version: String = "v1",
    ) {
        log.info { "Will perform async postgres cache put ($endpointLabel)" }
        GlobalScope.launch {
            put(aktorId, page, pageSize, json, endpointLabel, version)
        }
    }

    fun doAsyncDelete(
        aktorId: String,
        endpointLabel: String,
    ) {
        log.info { "Will perform async postgres cache delete ($endpointLabel)" }
        GlobalScope.launch {
            delete(aktorId, endpointLabel)
        }
    }

    val currentDateTime: String get() = LocalDateTime.now().format(DateTimeFormatter.ISO_DATE_TIME)

    fun Long.toLabel(): String =
        when {
            this < 100 -> "< 100"
            this < 200 -> "< 200"
            this < 300 -> "< 300"
            this < 400 -> "< 400"
            this < 500 -> "< 500"
            else -> "500+"
        }

    val scheduler = Executors.newSingleThreadScheduledExecutor()

    val secondsToRetry = 10
}
