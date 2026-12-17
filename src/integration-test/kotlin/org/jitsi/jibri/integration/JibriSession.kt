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
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import org.jitsi.jibri.CallUrlInfo
import org.jitsi.jibri.config.XmppCredentials
import org.jitsi.jibri.selenium.JibriSelenium
import org.jitsi.jibri.selenium.JibriSeleniumOptions
import org.jitsi.jibri.selenium.pageobjects.CallPage
import org.jitsi.jibri.status.ComponentState
import org.jitsi.utils.logging2.createLogger
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.seconds

/**
 * A call joined through [JibriSelenium], the way the recording and SIP gateway services do it.  Compared to
 * [JibriBrowser] this adds the login which jibri hands to the client through the local storage, the recurring
 * call status checks, and the state which the services act on.
 */
class JibriSession(
    impl: CallPageImpl,
    private val mode: JoinMode,
    emptyCallTimeout: Duration = Duration.ofMinutes(5)
) : AutoCloseable {
    /** Every state the session went through, oldest first. */
    val states = CopyOnWriteArrayList<ComponentState>()

    val selenium: JibriSelenium

    init {
        // Which implementation jibri uses comes from its config, which is read once per process.
        mockkObject(CallPage.Companion)
        try {
            every { CallPage.create(any()) } answers { impl.create(firstArg()) }
            selenium = JibriSelenium(
                createLogger(),
                JibriSeleniumOptions(
                    displayName = DISPLAY_NAME,
                    extraChromeCommandLineFlags = chromeFlags(),
                    emptyCallTimeout = emptyCallTimeout,
                    enableLocalParticipantStatusChecks = mode == JoinMode.SIP_GATEWAY
                )
            )
        } finally {
            unmockkObject(CallPage.Companion)
        }
        selenium.addStatusHandler { states.add(it) }
    }

    /** Starts joining [roomName].  Returns at once: what becomes of it shows up in [states]. */
    fun startJoining(roomName: String, credentials: XmppCredentials? = null, passcode: String? = null) {
        selenium.joinCall(
            CallUrlInfo(
                TestDeployment.baseUrl,
                roomName,
                urlParams = mode.urlParams,
                authorizedRoom = TestDeployment.roomJid(roomName)
            ),
            credentials,
            passcode,
            unmute = mode == JoinMode.SIP_GATEWAY
        )
    }

    /** Joins [roomName] and waits until the session is running. */
    fun join(roomName: String, credentials: XmppCredentials? = null, passcode: String? = null) {
        startJoining(roomName, credentials, passcode)
        await(timeout = JOIN_TIMEOUT, description = "jibri to join or to fail") {
            if (states.isEmpty()) fail("No state yet")
        }
        if (states.first() != ComponentState.Running) {
            fail("Failed to join $roomName as $mode: $states")
        }
    }

    /** Leaves the call and quits chrome, which is what a service does when it stops. */
    override fun close() {
        selenium.leaveCallAndQuitBrowser()
    }

    companion object {
        const val DISPLAY_NAME = "Jibri"

        // Longer than the 30 seconds the call page waits for the join.
        val JOIN_TIMEOUT = 90.seconds

        /** On top of the flags from jibri's default config. */
        private fun chromeFlags() = buildList {
            add("--allow-file-access-from-files")
            add("--ignore-certificate-errors")
            add("--use-fake-device-for-media-stream")
            add("--no-sandbox")
            add("--disable-dev-shm-usage")
            add("--disable-gpu")
            if (TestDeployment.headless) {
                add("--headless=new")
            }
        }
    }
}
