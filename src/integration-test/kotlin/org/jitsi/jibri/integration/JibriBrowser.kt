/*
 * Copyright @ 2026 - present 8x8, Inc.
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

package org.jitsi.jibri.integration

import io.kotest.assertions.fail
import org.jitsi.jibri.CallUrlInfo
import org.jitsi.jibri.selenium.RECORDING_URL_OPTIONS
import org.jitsi.jibri.selenium.SIP_GW_URL_OPTIONS
import org.jitsi.jibri.selenium.pageobjects.AppCallPage
import org.jitsi.jibri.selenium.pageobjects.CallPage
import org.jitsi.jibri.selenium.pageobjects.ExternalAPIPage
import org.jitsi.jibri.util.Resolution
import org.jxmpp.jid.EntityBareJid
import org.openqa.selenium.chrome.ChromeDriver
import org.openqa.selenium.chrome.ChromeOptions
import org.openqa.selenium.logging.LogType
import org.openqa.selenium.logging.LoggingPreferences
import org.openqa.selenium.remote.RemoteWebDriver
import java.time.Duration
import java.util.logging.Level

/**
 * The two [CallPage] implementations jibri can join a conference with.  Every test runs against both, so the
 * two stay behaviourally interchangeable.
 */
enum class CallPageImpl(val create: (RemoteWebDriver) -> CallPage) {
    APP({ AppCallPage(it) }),
    EXTERNAL_API({ ExternalAPIPage(it) })
}

/** The url params jibri joins with, which differ between recording and gatewaying a SIP call. */
enum class JoinMode(val urlParams: List<String>) {
    RECORDER(RECORDING_URL_OPTIONS),

    /**
     * The SIP gateway params, minus the pinned `devices.videoInput`: in production that names the PJSUA
     * virtual camera, which does not exist in a test browser.  Everything else is what jibri really uses.
     */
    SIP_GATEWAY(SIP_GW_URL_OPTIONS.filterNot { it.startsWith("devices.videoInput") })
}

/**
 * A chrome instance driven by selenium the same way jibri drives it in production, joined to a conference
 * through one of the [CallPage] implementations.
 */
class JibriBrowser(private val impl: CallPageImpl) : AutoCloseable {
    private val driver: ChromeDriver = ChromeDriver(chromeOptions())
    val page: CallPage = impl.create(driver)

    init {
        driver.manage().timeouts().pageLoadTimeout(Duration.ofSeconds(60))
    }

    /**
     * Joins [roomName] with the url params jibri uses in [mode].  Returns whether the join succeeded.
     *
     * [authorizedRoom] is the room from the start request, which jibri checks the joined room against.
     */
    fun join(
        roomName: String,
        mode: JoinMode = JoinMode.RECORDER,
        extraUrlParams: List<String> = listOf(),
        tenant: String = "",
        authorizedRoom: EntityBareJid? = null
    ): Boolean = page.visit(
        CallUrlInfo(
            baseUrl = if (tenant.isEmpty()) TestDeployment.baseUrl else "${TestDeployment.baseUrl}/$tenant",
            callName = roomName,
            tenant = tenant,
            urlParams = mode.urlParams + extraUrlParams,
            authorizedRoom = authorizedRoom
        )
    )

    /**
     * Same as [join], but fails the test with the browser log attached if the join did not succeed: without it
     * a failed join says nothing about why the page could not reach the deployment.
     */
    fun joinOrFail(
        roomName: String,
        mode: JoinMode = JoinMode.RECORDER,
        extraUrlParams: List<String> = listOf(),
        tenant: String = "",
        authorizedRoom: EntityBareJid? = null
    ) {
        if (!join(roomName, mode, extraUrlParams, tenant, authorizedRoom)) {
            fail("Failed to join $roomName as $mode. Browser log:\n${browserLogs().joinToString("\n")}")
        }
    }

    /** Gives the page exactly [size], the way it has the whole screen in production. */
    fun setViewport(size: Resolution) {
        driver.executeCdpCommand(
            "Emulation.setDeviceMetricsOverride",
            mapOf("width" to size.width, "height" to size.height, "deviceScaleFactor" to 1, "mobile" to false)
        )
    }

    /**
     * Runs [script] in the jitsi-meet client itself.  With the External API the client is in an iframe, which
     * jibri's own code cannot look into but webdriver can.
     */
    fun runInClient(script: String): Any? {
        if (impl == CallPageImpl.EXTERNAL_API) {
            driver.switchTo().frame(0)
        }
        return try {
            driver.executeScript(script)
        } finally {
            driver.switchTo().defaultContent()
        }
    }

    /** Whether the client shows the participants as tiles. */
    fun isShowingTiles(): Boolean = runInClient(
        "return document.querySelector('#videoconference_page').classList.contains('tile-view');"
    ) as Boolean

    /** The size of each tile on the page. */
    fun displayedTileSizes(): List<Resolution> {
        val sizes = runInClient(
            """
            return Array.from(document.querySelectorAll('.videocontainer[id^="participant_"]'))
                .map(tile => tile.getBoundingClientRect())
                .filter(rect => rect.width > 0)
                .map(rect => [ Math.round(rect.width), Math.round(rect.height) ]);
            """.trimIndent()
        ) as List<*>
        return sizes.map { size ->
            val (width, height) = (size as List<*>).map { (it as Number).toInt() }
            Resolution(width, height)
        }
    }

    /**
     * The warnings and errors from the chrome console, which is where jitsi-meet reports why it could not
     * connect.  The full log is far too noisy to attach to a test failure.
     */
    fun browserLogs(): List<String> = try {
        driver.manage().logs().get(LogType.BROWSER).all
            .filter { it.level.intValue() >= Level.WARNING.intValue() }
            .takeLast(MAX_LOG_ENTRIES)
            .map { it.toString() }
    } catch (t: Throwable) {
        listOf("Could not read the browser log: $t")
    }

    override fun close() {
        driver.quit()
    }

    private companion object {
        const val MAX_LOG_ENTRIES = 30

        fun chromeOptions() = ChromeOptions().apply {
            // ExternalAPIPage loads the recorder page from a file:// url, so chrome has to allow that page to
            // reach the deployment.
            addArguments("--allow-file-access-from-files")
            // The test deployment serves a self-signed certificate.
            setAcceptInsecureCerts(true)
            addArguments("--ignore-certificate-errors")
            addArguments("--use-fake-ui-for-media-stream")
            addArguments("--use-fake-device-for-media-stream")
            addArguments("--autoplay-policy=no-user-gesture-required")
            addArguments("--no-sandbox")
            addArguments("--disable-dev-shm-usage")
            addArguments("--disable-gpu")
            addArguments("--window-size=1280,720")
            if (TestDeployment.headless) {
                addArguments("--headless=new")
            }
            setCapability(
                "goog:loggingPrefs",
                LoggingPreferences().apply { enable(LogType.BROWSER, Level.ALL) }
            )
        }
    }
}
