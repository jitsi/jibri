/*
 * Copyright @ 2018 - present 8x8, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.jitsi.jibri.webhooks.v1

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.ShouldSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.client.engine.mock.respondOk
import io.ktor.client.engine.mock.toByteReadPacket
import io.ktor.client.request.HttpRequestData
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.readText
import kotlinx.coroutines.delay
import org.jitsi.jibri.helpers.inPlaceExecutor
import org.jitsi.jibri.helpers.resetIoPool
import org.jitsi.jibri.status.ComponentBusyStatus
import org.jitsi.jibri.status.ComponentHealthStatus
import org.jitsi.jibri.status.JibriSessionStatus
import org.jitsi.jibri.status.JibriStatus
import org.jitsi.jibri.status.OverallHealth
import org.jitsi.jibri.util.TaskPools
import org.jitsi.xmpp.extensions.jibri.JibriIq
import java.net.ConnectException
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger

class WebhookClientTest : ShouldSpec({
    isolationMode = IsolationMode.InstancePerLeaf

    val requests = mutableListOf<HttpRequestData>()
    val goodStatus = JibriStatus(
        ComponentBusyStatus.IDLE,
        OverallHealth(
            ComponentHealthStatus.HEALTHY,
            mapOf()
        )
    )
    val badStatus = JibriStatus(
        ComponentBusyStatus.IDLE,
        OverallHealth(
            ComponentHealthStatus.UNHEALTHY,
            mapOf()
        )
    )
    val sessionStatus = JibriSessionStatus("session", JibriIq.Status.ON)
    val client = WebhookClient(
        "test",
        client = HttpClient(MockEngine) {
            engine {
                addHandler { request ->
                    requests += request
                    with(request.url.toString()) {
                        when {
                            contains("success") -> {
                                respondOk()
                            }

                            contains("delay") -> {
                                delay(1000)
                                respondOk()
                            }

                            contains("error") -> {
                                respondError(HttpStatusCode.BadRequest)
                            }

                            contains("notfound") -> {
                                if (contains("/v1/session/status")) {
                                    respondError(HttpStatusCode.NotFound)
                                } else {
                                    respondOk()
                                }
                            }

                            contains("refused") -> {
                                throw ConnectException("Connection refused")
                            }

                            else -> error("Unsupported URL")
                        }
                    }
                }
            }
        }
    )

    beforeSpec {
        TaskPools.ioPool = inPlaceExecutor
    }

    afterSpec {
        TaskPools.resetIoPool()
    }

    context("when the client") {
        context("has a valid subscriber") {
            client.addSubscriber("success")
            context("calling updateStatus") {
                client.updateStatus(goodStatus)
                should("send a POST to the subscriber at the proper url") {
                    requests shouldHaveSize 1
                    with(requests[0]) {
                        url.toString() shouldContain "/v1/status"
                        method shouldBe HttpMethod.Post
                    }
                }
                should("send the correct data") {
                    requests[0].body.contentType shouldBe ContentType.Application.Json
                    val requestBody = requests[0].body.toByteReadPacket().readText()
                    requestBody shouldBe jacksonObjectMapper().writeValueAsString(
                        JibriEvent.HealthEvent("test", goodStatus)
                    )
                    requestBody shouldContain """
                        "jibriId":"test"
                    """.trimIndent()
                }
                context("and calling updateStatus again") {
                    client.updateStatus(badStatus)
                    should("send another request with the new status") {
                        requests shouldHaveSize 2
                        val request1Body = requests[1].body.toByteReadPacket().readText()

                        request1Body shouldContain jacksonObjectMapper().writeValueAsString(
                            JibriEvent.HealthEvent("test", badStatus)
                        )
                    }
                }
            }
        }
        context("has multiple subscribers") {
            client.addSubscriber("https://success")
            client.addSubscriber("https://delay")
            client.addSubscriber("https://error")
            context("calling updateStatus") {
                client.updateStatus(goodStatus)
                should("send a POST to the subscribers at the proper url") {
                    requests shouldHaveSize 3
                    requests shouldContainRequestTo "success"
                    requests shouldContainRequestTo "delay"
                    requests shouldContainRequestTo "error"
                }
                context("and calling updateStatus again") {
                    requests.clear()
                    client.updateStatus(goodStatus)
                    should("send a POST to the subscribers at the proper url") {
                        requests shouldHaveSize 3
                        requests shouldContainRequestTo "success"
                        requests shouldContainRequestTo "delay"
                        requests shouldContainRequestTo "error"
                    }
                }
            }
        }
        context("has a subscriber that does not support session status") {
            val infoLogs = mutableListOf<String>()
            val logHandler = object : Handler() {
                override fun publish(record: LogRecord) {
                    if (record.level == Level.INFO) {
                        infoLogs += record.message
                    }
                }
                override fun flush() {}
                override fun close() {}
            }
            val julLogger = Logger.getLogger(WebhookClient::class.java.name)
            julLogger.addHandler(logHandler)
            afterTest { julLogger.removeHandler(logHandler) }

            client.addSubscriber("https://success")
            client.addSubscriber("https://notfound")
            client.addSubscriber("https://error")
            context("calling updateSessionStatus") {
                client.updateSessionStatus(sessionStatus)
                should("send a POST to all subscribers at the proper url") {
                    requests shouldHaveSize 3
                    requests shouldContainRequestTo "success"
                    requests shouldContainRequestTo "notfound"
                    requests shouldContainRequestTo "error"
                    requests.forEach {
                        it.url.toString() shouldContain "/v1/session/status"
                        it.method shouldBe HttpMethod.Post
                    }
                }
                should("send the correct data") {
                    requests[0].body.contentType shouldBe ContentType.Application.Json
                    requests[0].body.toByteReadPacket().readText() shouldBe jacksonObjectMapper().writeValueAsString(
                        JibriEvent.SessionEvent("test", sessionStatus)
                    )
                }
                should("log the 404 at info") {
                    infoLogs.filter { it.contains("notfound") } shouldHaveSize 1
                }
                context("and calling updateSessionStatus again") {
                    requests.clear()
                    client.updateSessionStatus(sessionStatus)
                    should("still send it to all subscribers") {
                        requests shouldHaveSize 3
                        requests shouldContainRequestTo "notfound"
                    }
                    should("not log the second 404 at info") {
                        infoLogs.filter { it.contains("notfound") } shouldHaveSize 1
                    }
                }
                context("and calling updateStatus") {
                    requests.clear()
                    client.updateStatus(goodStatus)
                    should("send it to all subscribers") {
                        requests shouldHaveSize 3
                        requests shouldContainRequestTo "notfound"
                        requests.forEach { it.url.toString() shouldContain "/v1/status" }
                    }
                }
            }
        }
        context("has a subscriber that refuses connections") {
            client.addSubscriber("https://success")
            client.addSubscriber("https://refused")
            should("not throw from updateStatus") {
                client.updateStatus(goodStatus)
                requests shouldContainRequestTo "success"
            }
            should("not throw from updateSessionStatus") {
                client.updateSessionStatus(sessionStatus)
                requests shouldContainRequestTo "success"
            }
        }
    }
})

infix fun List<HttpRequestData>.shouldContainRequestTo(host: String) {
    this.find { it.url.host.contains(host) } shouldNotBe null
}
