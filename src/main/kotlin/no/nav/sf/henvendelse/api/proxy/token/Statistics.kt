package no.nav.sf.henvendelse.api.proxy.token

import mu.KotlinLogging
import no.nav.sf.henvendelse.api.proxy.APEX_REST_BASE_PATH
import no.nav.sf.henvendelse.api.proxy.API_BASE_PATH
import no.nav.sf.henvendelse.api.proxy.Metrics
import org.http4k.core.Uri
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * pathsWithPathVars - list of known paths in api that includes a path variable.
 *                     Used to exclude path variables from path statistics and logs
 */
val pathsWithPathVars =
    listOf("/henvendelse/sladding/aarsaker/", "/henvendelse/behandling/", "/henvendelseinfo/henvendelse/")

private val safeSegment = Regex("^[A-Za-z_-]*$|^v\\d+$")

/**
 * safeRoute - path template without query string and path variables, safe for ordinary (non team) logs
 */
fun Uri.safeRoute(): String {
    val route = path.removePrefix(APEX_REST_BASE_PATH).removePrefix(API_BASE_PATH)
    pathsWithPathVars.firstOrNull { route.startsWith(it) }?.let { return "$it{id}" }
    return route.split("/").joinToString("/") { if (safeSegment.matches(it)) it else "{id}" }
}

/**
 * Statistics - Stores and handles data for logging and measurements, instantiated per request.
 */
class Statistics {
    private val log = KotlinLogging.logger { }

    var elapsedTimeTokenValidation = 0L // Time spent on validating token on incoming call
    var elapsedTimeAccessTokenRequest = 0L // Time spent on fetching access token to Salesforce
    var latestCallElapsedTime = 0L // Time spent performing the call to Salesforce

    var srcLabel = ""
    var machine = false

    fun logAndUpdateMetrics(
        status: Int,
        uri: Uri,
    ) {
        try {
            log.info {
                "Timings : Validation $elapsedTimeTokenValidation, Accesstoken: $elapsedTimeAccessTokenRequest," +
                    "Call $latestCallElapsedTime," +
                    " Sum ${elapsedTimeTokenValidation + elapsedTimeAccessTokenRequest + latestCallElapsedTime}."
            }

            /**
             * statsPath is a version of request path that is shortened and with known path variables removed
             * to use as a clean metric
             */
            val statsPath =
                (pathsWithPathVars.firstOrNull { uri.path.contains(it) } ?: uri.path)
                    .replace(APEX_REST_BASE_PATH, "")

            Metrics.elapsedTimeAccessTokenRequest.set(elapsedTimeAccessTokenRequest.toDouble())
            Metrics.elapsedTimeTokenValidation.set(elapsedTimeTokenValidation.toDouble())
            Metrics.elapsedTimeCall.set(latestCallElapsedTime.toDouble())
            Metrics.elapsedTimeCallPerPath.labels(statsPath).set(latestCallElapsedTime.toDouble())
            val totalTimeTokenHandling = elapsedTimeAccessTokenRequest + elapsedTimeTokenValidation
            Metrics.elapsedTimeTokenHandling.set(totalTimeTokenHandling.toDouble())
            val totalTime = totalTimeTokenHandling + latestCallElapsedTime
            Metrics.elapsedTimeTotal.set(totalTime.toDouble())

            Metrics.elapsedTimeCallHistogram.observe(latestCallElapsedTime.toDouble())
            Metrics.elapsedTimeTotalHistogram.observe(totalTime.toDouble())
            if (status in 200..299) {
                Metrics.successCalls.labels(statsPath).inc()
            } else {
                Metrics.failedCalls.labels(status.toString()).inc()
            }
            val callTimeBucket =
                if (latestCallElapsedTime < 2000) {
                    "less then 2000 ms"
                } else if (latestCallElapsedTime < 4000) {
                    "2000 to 4000 ms"
                } else {
                    "4000 ms or worse"
                }
            Metrics.calls.labels(statsPath, status.toString(), srcLabel, callTimeBucket).inc()
            if (machine) Metrics.machineCalls.labels(statsPath).inc()
        } catch (t: Throwable) {
            log.error { "Failed to update metrics:" + t.message }
        }
    }

    val currentDateTime: String get() = LocalDateTime.now().format(DateTimeFormatter.ISO_DATE_TIME)
}
