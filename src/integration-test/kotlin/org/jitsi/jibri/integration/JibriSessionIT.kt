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
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.jitsi.jibri.selenium.FailedToJoinCall
import org.jitsi.jibri.status.ComponentState
import java.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Whole sessions through [org.jitsi.jibri.selenium.JibriSelenium]: logging in the way jibri does in production,
 * and ending on their own, with the checks running on their real schedule.
 *
 * The details of when a session ends are in [CallStatusCheckIT].
 */
class JibriSessionIT : ShouldSpec({
    CallPageImpl.entries.forEach { impl ->
        context(impl.name) {
            context("a recording") {
                should("be invisible, and finish after everybody left") {
                    val roomName = TestDeployment.randomRoomName("sessionempty")
                    JibriSession(impl, JoinMode.RECORDER, emptyCallTimeout = Duration.ofSeconds(5)).use { session ->
                        MeetParticipant("participant-1").use { participant ->
                            participant.join(roomName)
                            session.join(roomName, TestDeployment.recorderCredentials)

                            await(description = "the participant to see jibri as hidden") {
                                participant.onlyRemoteParticipant()["hidden"] shouldBe true
                            }
                            // Longer than the timeout and than the time between two checks.
                            staysTrue(25.seconds) { session.states shouldBe listOf(ComponentState.Running) }
                        }
                        session.awaitFinished()
                    }
                }

                should("finish after everybody has been muted for a while") {
                    val roomName = TestDeployment.randomRoomName("sessionmuted")
                    MeetParticipant("participant-1").use { participant ->
                        participant.join(roomName)
                        JibriSession(impl, JoinMode.RECORDER).use { session ->
                            session.join(roomName, TestDeployment.recorderCredentials)
                            participant.setMuted(true)
                            session.awaitFinished()
                        }

                        // Jibri gave up on the call, and the participant is still in it.
                        await(description = "jibri to be gone", timeout = 5.seconds) {
                            participant.remoteParticipants().size shouldBe 0
                        }
                    }
                }

                should("get into a room with a password and a lobby") {
                    val roomName = TestDeployment.randomRoomName("sessionlocked")
                    MeetParticipant("moderator").use { moderator ->
                        moderator.join(roomName)
                        moderator.lockRoom("secret")
                        moderator.enableLobby()
                        JibriSession(impl, JoinMode.RECORDER).use { session ->
                            session.join(roomName, TestDeployment.recorderCredentials)
                            await(description = "the moderator to see jibri") {
                                moderator.onlyRemoteParticipant()["hidden"] shouldBe true
                            }
                        }
                    }
                }
            }

            context("a SIP gateway call") {
                should("get into a room with a password, but only with the right one") {
                    val roomName = TestDeployment.randomRoomName("sessionpasscode")
                    MeetParticipant("moderator").use { moderator ->
                        moderator.join(roomName)
                        moderator.lockRoom("secret")

                        JibriSession(impl, JoinMode.SIP_GATEWAY).use { session ->
                            session.startJoining(roomName, passcode = "wrong")
                            await(description = "the join to fail", timeout = JibriSession.JOIN_TIMEOUT) {
                                val state = session.states.single().shouldBeInstanceOf<ComponentState.Error>()
                                state.error shouldBe FailedToJoinCall
                            }
                        }
                        moderator.remoteParticipants().size shouldBe 0

                        JibriSession(impl, JoinMode.SIP_GATEWAY).use { session ->
                            session.join(roomName, passcode = "secret")
                            await(description = "the moderator to see the SIP participant") {
                                val jibri = moderator.onlyRemoteParticipant()
                                jibri["hidden"] shouldBe false
                                jibri["displayName"] shouldBe JibriSession.DISPLAY_NAME
                            }
                        }
                    }
                }

                should("finish when it is kicked") {
                    val roomName = TestDeployment.randomRoomName("sessionkick")
                    MeetParticipant("moderator").use { moderator ->
                        moderator.join(roomName)
                        JibriSession(impl, JoinMode.SIP_GATEWAY).use { session ->
                            session.join(roomName)
                            await(description = "the moderator to see jibri") {
                                moderator.remoteParticipants().size shouldBe 1
                            }
                            moderator.kickEveryoneElse()
                            session.awaitFinished()
                        }
                    }
                }

                should("toggle audio and video on *6 and *7") {
                    val roomName = TestDeployment.randomRoomName("sessiondtmf")
                    MeetParticipant("participant-1").use { participant ->
                        participant.join(roomName)
                        JibriSession(impl, JoinMode.SIP_GATEWAY).use { session ->
                            session.join(roomName)

                            fun awaitMuted(audio: Boolean, video: Boolean) =
                                await(description = "jibri to have audio muted=$audio, video muted=$video") {
                                    val jibri = participant.onlyRemoteParticipant()
                                    jibri["audioMuted"] shouldBe audio
                                    jibri["videoMuted"] shouldBe video
                                    jibri["raisedHand"] shouldBe false
                                }

                            awaitMuted(audio = false, video = false)
                            session.selenium.handleDtmfStar6()
                            awaitMuted(audio = true, video = false)
                            session.selenium.handleDtmfStar7()
                            awaitMuted(audio = true, video = true)
                            session.selenium.handleDtmfStar6()
                            awaitMuted(audio = false, video = true)
                            session.selenium.handleDtmfStar7()
                            awaitMuted(audio = false, video = false)
                        }
                    }
                }

                should("raise its hand on *6 when it may not unmute") {
                    val roomName = TestDeployment.randomRoomName("sessionhand")
                    MeetParticipant("moderator").use { moderator ->
                        moderator.join(roomName)
                        JibriSession(impl, JoinMode.SIP_GATEWAY).use { session ->
                            session.join(roomName)
                            session.selenium.handleDtmfStar6()
                            await(description = "jibri to be muted") {
                                moderator.onlyRemoteParticipant()["audioMuted"] shouldBe true
                            }
                            moderator.setAvModerationEnabled("audio", true)

                            // The moderation reaches jibri a moment later, and until then *6 unmutes.
                            staysTrue(3.seconds) { moderator.onlyRemoteParticipant()["audioMuted"] shouldBe true }
                            session.selenium.handleDtmfStar6()
                            await(description = "jibri to raise its hand") {
                                moderator.onlyRemoteParticipant()["raisedHand"] shouldBe true
                            }
                            moderator.onlyRemoteParticipant()["audioMuted"] shouldBe true
                        }
                    }
                }
            }
        }
    }
})

/** The checks run every 15 seconds, so this leaves room for a timeout of 20 seconds and then some. */
private fun JibriSession.awaitFinished() = await(description = "the session to finish", timeout = 90.seconds) {
    states shouldBe listOf(ComponentState.Running, ComponentState.Finished)
}
