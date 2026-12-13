// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancel
import org.slf4j.LoggerFactory
import org.springframework.http.MediaType
import org.springframework.web.context.request.async.DeferredResult
import org.springframework.web.context.request.async.StandardServletAsyncWebRequest
import org.springframework.web.context.request.async.WebAsyncUtils
import tools.jackson.databind.ObjectMapper

/** A status and an optional JSON body, decided in the Arc application scope. */
internal class ArcJsonResult(val status: Int, val body: Any? = null)

/**
 * Answers a request with JSON decided by suspending work in the Arc application scope, through Spring MVC's asynchronous
 * request processing, so no request thread blocks. Responses are never cached.
 */
internal class ArcAsyncJsonResponses(
    private val coroutineScope: ArcApplicationCoroutineScope,
    private val objectMapper: ObjectMapper,
    private val properties: ArcProperties
) {
    /** Answers [request] with what [decide] returns; call it from an `HttpRequestHandler` on every dispatch. */
    fun respond(request: HttpServletRequest, response: HttpServletResponse, decide: suspend () -> ArcJsonResult) {
        response.setHeader("Cache-Control", "no-store")
        response.setHeader("Pragma", "no-cache")
        val asyncManager = WebAsyncUtils.getAsyncManager(request)
        if (asyncManager.hasConcurrentResult()) {
            val result = asyncManager.concurrentResult as? ArcJsonResult ?: ArcJsonResult(HttpServletResponse.SC_INTERNAL_SERVER_ERROR)
            asyncManager.clearConcurrentResult()
            write(response, result)
            return
        }
        if (!request.isAsyncSupported) {
            response.status = HttpServletResponse.SC_INTERNAL_SERVER_ERROR
            return
        }
        if (asyncManager.asyncWebRequest == null) {
            asyncManager.setAsyncWebRequest(StandardServletAsyncWebRequest(request, response))
        }
        val failed = ArcJsonResult(HttpServletResponse.SC_INTERNAL_SERVER_ERROR)
        val deferred = DeferredResult<ArcJsonResult>(properties.requestTimeout.toMillis(), failed)
        val job = coroutineScope.tryLaunch(start = CoroutineStart.LAZY) {
            try {
                deferred.setResult(decide())
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                logger.error("An Arc request to '{}' failed", request.requestURI, exception)
                deferred.setResult(failed)
            }
        }
        if (job == null) {
            response.status = HttpServletResponse.SC_SERVICE_UNAVAILABLE
            response.setHeader("Retry-After", properties.overloadRetryAfterSeconds.toString())
            return
        }
        deferred.onTimeout { job.cancel("The Arc request timed out.") }
        deferred.onError { exception ->
            job.cancel("The Arc servlet request failed.", exception)
            deferred.setResult(failed)
        }
        deferred.onCompletion { job.cancel("The Arc servlet request completed.") }
        try {
            asyncManager.startDeferredResultProcessing(deferred)
            job.start()
        } catch (exception: Exception) {
            job.cancel("Spring MVC could not start the Arc request.", exception)
            logger.error("Spring MVC could not start the Arc request to '{}'", request.requestURI, exception)
            response.status = HttpServletResponse.SC_INTERNAL_SERVER_ERROR
        }
    }

    private fun write(response: HttpServletResponse, result: ArcJsonResult) {
        response.status = result.status
        val body = result.body ?: return
        response.contentType = MediaType.APPLICATION_JSON_VALUE
        objectMapper.writeValue(response.outputStream, body)
    }

    private companion object {
        val logger = LoggerFactory.getLogger(ArcAsyncJsonResponses::class.java)
    }
}
