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

import io.kotest.core.spec.style.ShouldSpec
import io.kotest.matchers.longs.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import org.jitsi.jibri.selenium.SeleniumEvent
import org.jitsi.jibri.selenium.status_checks.EmptyCallStatusCheck
import org.jitsi.jibri.selenium.status_checks.IceConnectionStatusCheck
import org.jitsi.jibri.selenium.status_checks.MediaReceivedStatusCheck
import org.jitsi.utils.logging2.createLogger
import org.jitsi.utils.time.FakeClock
import java.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The checks which decide when a call is over or broken, fed by a real conference.  Their unit tests mock the
 * call page, so they cannot tell whether what it reports about real participants leads to the right decision.
 *
 * The conference is real but the clock is not, so that the timeouts, which are minutes long, take no time here.
 * [JibriSessionIT] runs the checks on a real clock.
 */
class CallStatusCheckIT : ShouldSpec({
    val logger = createLogger()
    val second = Duration.ofSeconds(1)

    CallPageImpl.entries.forEach { impl ->
        context(impl.name) {
            context("when the call is empty") {
                val timeout = EmptyCallStatusCheck.defaultCallEmptyTimeout

                should("finish when nobody joins") {
                    JibriBrowser(impl).use { jibri ->
                        jibri.joinOrFail(TestDeployment.randomRoomName("checknobody"))
                        val clock = FakeClock()
                        val check = EmptyCallStatusCheck(logger, clock = clock)

                        check.run(jibri.page) shouldBe null
                        clock.elapse(timeout)
                        check.run(jibri.page) shouldBe null
                        clock.elapse(second)
                        check.run(jibri.page) shouldBe SeleniumEvent.CallEmpty
                    }
                }

                should("only count the time since the last participant left") {
                    val roomName = TestDeployment.randomRoomName("checkleave")
                    JibriBrowser(impl).use { jibri ->
                        jibri.joinOrFail(roomName)
                        val clock = FakeClock()
                        val check = EmptyCallStatusCheck(logger, clock = clock)
                        check.run(jibri.page) shouldBe null
                        clock.elapse(timeout)

                        fun awaitEmpty(empty: Boolean) = await(description = "the call to be empty: $empty") {
                            jibri.page.isCallEmpty() shouldBe empty
                        }

                        MeetParticipant("participant-1").use { first ->
                            first.join(roomName)
                            awaitEmpty(false)
                            check.run(jibri.page) shouldBe null
                            clock.elapse(timeout.multipliedBy(2))
                            check.run(jibri.page) shouldBe null

                            // Somebody stays, so one of two leaving does not matter.
                            MeetParticipant("participant-2").use { it.join(roomName) }
                            await(description = "jibri to be left with one participant") {
                                jibri.page.getNumParticipants() shouldBe 2
                            }
                            check.run(jibri.page) shouldBe null
                            clock.elapse(timeout.multipliedBy(2))
                            check.run(jibri.page) shouldBe null
                        }

                        awaitEmpty(true)
                        check.run(jibri.page) shouldBe null
                        clock.elapse(timeout)

                        // Back just in time, which starts the timeout again when they leave.
                        MeetParticipant("participant-1").use {
                            it.join(roomName)
                            awaitEmpty(false)
                            check.run(jibri.page) shouldBe null
                            clock.elapse(second)
                        }
                        awaitEmpty(true)
                        check.run(jibri.page) shouldBe null
                        clock.elapse(timeout)
                        check.run(jibri.page) shouldBe null
                        clock.elapse(second)
                        check.run(jibri.page) shouldBe SeleniumEvent.CallEmpty
                    }
                }

                // ExternalAPIPage counts participants hidden from the recorder, so to it the call is never empty while
                // one of them is there.  Turn this on for both once it leaves them out, like AppCallPage does.
                should("finish when only participants hidden from the recorder stay").config(
                    enabled = impl == CallPageImpl.APP
                ) {
                    val roomName = TestDeployment.randomRoomName("checkhidden")
                    JibriBrowser(impl).use { jibri ->
                        jibri.joinOrFail(roomName)
                        val hiddenUser = mapOf("id" to "hidden-1", "hidden-from-recorder" to "true")
                        MeetParticipant("hidden-1", hiddenUser).use { hidden ->
                            hidden.join(roomName)
                            MeetParticipant("participant-1").use { visible ->
                                visible.join(roomName)
                                await(description = "jibri to see both") {
                                    jibri.page.numHiddenParticipants() shouldBe 1
                                    jibri.page.isCallEmpty() shouldBe false
                                }
                            }
                            await(description = "the call to be empty") {
                                jibri.page.isCallEmpty() shouldBe true
                            }
                        }
                    }
                }
            }

            context("when everybody is muted") {
                val timeout = MediaReceivedStatusCheck.allMutedTimeout

                should("finish, but only once the last participant is muted") {
                    val roomName = TestDeployment.randomRoomName("checkmuted")
                    JibriBrowser(impl).use { jibri ->
                        jibri.joinOrFail(roomName)
                        MeetParticipant("participant-1").use { first ->
                            first.join(roomName)
                            MeetParticipant("participant-2").use { second2 ->
                                second2.join(roomName)
                                jibri.awaitParticipants(total = 3, muted = 0)
                                val clock = FakeClock()
                                val check = MediaReceivedStatusCheck(logger, clock)
                                check.run(jibri.page) shouldBe null

                                first.setMuted(true)
                                jibri.awaitParticipants(total = 3, muted = 1)
                                jibri.awaitMedia()
                                check.run(jibri.page) shouldBe null
                                clock.elapse(timeout.multipliedBy(2))
                                check.run(jibri.page) shouldBe null

                                second2.setMuted(true)
                                jibri.awaitParticipants(total = 3, muted = 2)
                                check.run(jibri.page) shouldBe null
                                clock.elapse(timeout)
                                check.run(jibri.page) shouldBe null
                                clock.elapse(second)
                                check.run(jibri.page) shouldBe SeleniumEvent.CallEmpty
                            }
                        }
                    }
                }

                should("start over when somebody unmutes or somebody unmuted joins") {
                    val roomName = TestDeployment.randomRoomName("checkunmute")
                    JibriBrowser(impl).use { jibri ->
                        jibri.joinOrFail(roomName)
                        MeetParticipant("participant-1").use { first ->
                            first.join(roomName)
                            first.setMuted(true)
                            jibri.awaitParticipants(total = 2, muted = 1)
                            val clock = FakeClock()
                            val check = MediaReceivedStatusCheck(logger, clock)
                            check.run(jibri.page) shouldBe null
                            clock.elapse(timeout)

                            // Unmuting only one of the two is enough.
                            first.setAudioMuted(false)
                            jibri.awaitParticipants(total = 2, muted = 0)
                            check.run(jibri.page) shouldBe null
                            clock.elapse(second)

                            first.setAudioMuted(true)
                            jibri.awaitParticipants(total = 2, muted = 1)
                            check.run(jibri.page) shouldBe null
                            clock.elapse(timeout)

                            MeetParticipant("participant-2").use {
                                it.join(roomName)
                                jibri.awaitParticipants(total = 3, muted = 1)
                                check.run(jibri.page) shouldBe null
                                clock.elapse(second)
                            }

                            // The only participant who was not muted left, so now everybody is.
                            jibri.awaitParticipants(total = 2, muted = 1)
                            check.run(jibri.page) shouldBe null
                            clock.elapse(timeout)
                            check.run(jibri.page) shouldBe null
                            clock.elapse(second)
                            check.run(jibri.page) shouldBe SeleniumEvent.CallEmpty
                        }
                    }
                }

                should("finish when the only others are jigasi participants, whatever their mute state is") {
                    val roomName = TestDeployment.randomRoomName("checkjigasi")
                    MeetParticipant("jigasi-1").use { jigasi ->
                        jigasi.join(roomName)
                        jigasi.advertiseFeature(JIGASI_FEATURE)
                        MeetParticipant("participant-1").use { participant ->
                            participant.join(roomName)
                            participant.setMuted(true)

                            JibriBrowser(impl).use { jibri ->
                                jibri.joinOrFail(roomName)
                                jibri.awaitParticipants(total = 3, muted = 1)
                                await(description = "jibri to recognise the jigasi participant") {
                                    jibri.page.numRemoteParticipantsJigasi() shouldBe 1
                                }
                                val clock = FakeClock()
                                val check = MediaReceivedStatusCheck(logger, clock)
                                check.run(jibri.page) shouldBe null
                                clock.elapse(timeout.plus(second))
                                check.run(jibri.page) shouldBe SeleniumEvent.CallEmpty
                            }
                        }
                    }
                }

                // With breakout rooms, the External API's getRoomsInfo leaves out who is muted, who is a jigasi and who
                // is hidden.  ExternalAPIPage then sees nobody as muted, and the check fails the session for a lack of
                // media instead of finishing it.  Turn this on for both once getRoomsInfo has them.
                should("finish when the room has breakout rooms").config(enabled = impl == CallPageImpl.APP) {
                    val roomName = TestDeployment.randomRoomName("checkbreakout")
                    MeetParticipant("moderator").use { moderator ->
                        moderator.join(roomName)
                        moderator.createBreakoutRoom("breakout")
                        moderator.setMuted(true)

                        JibriBrowser(impl).use { jibri ->
                            jibri.joinOrFail(roomName)
                            jibri.awaitParticipants(total = 2, muted = 1)
                            val clock = FakeClock()
                            val check = MediaReceivedStatusCheck(logger, clock)
                            check.run(jibri.page) shouldBe null
                            clock.elapse(timeout.plus(second))
                            check.run(jibri.page) shouldBe SeleniumEvent.CallEmpty
                        }
                    }
                }
            }

            context("when no media arrives") {
                val timeout = MediaReceivedStatusCheck.noMediaTimeout

                should("fail if somebody is not muted") {
                    val roomName = TestDeployment.randomRoomName("checknomedia")
                    JibriBrowser(impl).use { jibri ->
                        jibri.joinOrFail(roomName)
                        MeetParticipant("participant-1").use { participant ->
                            participant.join(roomName)
                            jibri.awaitParticipants(total = 2, muted = 0)
                            jibri.awaitMedia()
                            val clock = FakeClock()
                            val check = MediaReceivedStatusCheck(logger, clock)
                            clock.elapse(timeout.multipliedBy(2))
                            check.run(jibri.page) shouldBe null

                            participant.stopSendingMedia()
                            await(description = "the media to stop", timeout = 60.seconds) {
                                jibri.downloadBitrate() shouldBe 0L
                            }
                            jibri.page.numRemoteParticipantsMuted() shouldBe 0
                            clock.elapse(timeout)
                            check.run(jibri.page) shouldBe null
                            clock.elapse(second)
                            check.run(jibri.page) shouldBe SeleniumEvent.NoMediaReceived
                        }
                    }
                }
            }

            context("the ICE connection") {
                val timeout = IceConnectionStatusCheck.iceConnectionTimeout

                should("not matter while jibri is alone, and be up when it is not") {
                    val roomName = TestDeployment.randomRoomName("checkice")
                    JibriBrowser(impl).use { jibri ->
                        jibri.joinOrFail(roomName)
                        val clock = FakeClock()
                        val check = IceConnectionStatusCheck(logger, clock)
                        clock.elapse(timeout.multipliedBy(2))
                        check.run(jibri.page) shouldBe null

                        MeetParticipant("participant-1").use { participant ->
                            participant.join(roomName)
                            await(description = "ICE to connect") {
                                jibri.page.isCallEmpty() shouldBe false
                                jibri.page.isIceConnected() shouldBe true
                            }
                            clock.elapse(timeout.multipliedBy(2))
                            check.run(jibri.page) shouldBe null
                        }

                        await(description = "jibri to be alone again") {
                            jibri.page.isCallEmpty() shouldBe true
                        }
                        clock.elapse(timeout.multipliedBy(2))
                        check.run(jibri.page) shouldBe null
                    }
                }
            }
        }
    }
})

/** Waits until jibri sees [total] participants, itself included, of which [muted] are muted. */
private fun JibriBrowser.awaitParticipants(total: Int, muted: Int) =
    await(description = "jibri to see $total participants, $muted of them muted") {
        page.getNumParticipants() shouldBe total
        page.numRemoteParticipantsMuted() shouldBe muted
    }

private fun JibriBrowser.awaitMedia() = await(description = "jibri to receive media", timeout = 60.seconds) {
    downloadBitrate() shouldBeGreaterThan 0L
}

/** The cast is the one [MediaReceivedStatusCheck] does, so this also checks the type. */
private fun JibriBrowser.downloadBitrate(): Long = page.getBitrates().getOrDefault("download", 0L) as Long
