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
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import org.jitsi.jibri.selenium.pageobjects.TileLayout
import org.jitsi.jibri.service.RecordingProfile
import org.jitsi.jibri.service.ScreenConfig
import kotlin.time.Duration.Companion.seconds

/**
 * Runs jibri's [org.jitsi.jibri.selenium.pageobjects.CallPage] implementations against a real
 * docker-jitsi-meet deployment, with real participants in the conference, joined the way jibri joins when
 * it is recording.  Both implementations are put through the same scenarios, because jibri is expected to
 * behave identically whichever one it uses.
 *
 * The scenarios jibri joins as a SIP gateway for are in [SipGatewayCallPageIT].
 *
 * These tests need a deployment: see resources/integration-tests/deployment.sh.
 */
class CallPageIT : ShouldSpec({
    CallPageImpl.entries.forEach { impl ->
        context(impl.name) {
            should("join a conference, then see participants join and leave it") {
                val roomName = TestDeployment.randomRoomName("jibrijoin")
                JibriBrowser(impl).use { jibri ->
                    jibri.joinOrFail(roomName)
                    jibri.page.injectParticipantTrackerScript() shouldBe true

                    jibri.page.getNumParticipants() shouldBe 1
                    jibri.page.isCallEmpty() shouldBe true

                    MeetParticipant("participant-1").use { first ->
                        first.join(roomName)
                        await(description = "jibri to see the first participant") {
                            jibri.page.getNumParticipants() shouldBe 2
                        }
                        jibri.page.isCallEmpty() shouldBe false

                        MeetParticipant("participant-2").use { second ->
                            second.join(roomName)
                            await(description = "jibri to see the second participant") {
                                jibri.page.getNumParticipants() shouldBe 3
                            }
                            // Nothing in this conference is hidden from the recorder, and nobody dialed in.
                            jibri.page.numHiddenParticipants() shouldBe 0
                            jibri.page.numRemoteParticipantsJigasi() shouldBe 0
                        }

                        await(description = "jibri to see the second participant leave") {
                            jibri.page.getNumParticipants() shouldBe 2
                        }
                    }

                    await(description = "jibri to see the conference empty again") {
                        jibri.page.isCallEmpty() shouldBe true
                    }
                    jibri.page.leave() shouldBe true
                }
            }

            should("connect ICE and receive media") {
                val roomName = TestDeployment.randomRoomName("jibrimedia")
                JibriBrowser(impl).use { jibri ->
                    jibri.joinOrFail(roomName)

                    MeetParticipant("participant-1").use { participant ->
                        participant.join(roomName)
                        await(description = "jibri to see the participant") {
                            jibri.page.getNumParticipants() shouldBe 2
                        }

                        await(description = "jibri's ICE connection to come up") {
                            jibri.page.isIceConnected() shouldBe true
                        }

                        // The bitrates drive jibri's media-received health check, so both the per-media
                        // entries and the totals have to be there.
                        await(description = "jibri to report the bitrates it is receiving", timeout = 60.seconds) {
                            val bitrates = jibri.page.getBitrates()
                            bitrates.keys shouldContainAll setOf("audio", "video", "download", "upload")
                            (bitrates["download"] as Number).toInt() shouldBeGreaterThan 0
                        }
                    }
                }
            }

            should("report which remote participants are muted") {
                val roomName = TestDeployment.randomRoomName("jibrimute")
                JibriBrowser(impl).use { jibri ->
                    jibri.joinOrFail(roomName)

                    MeetParticipant("participant-1").use { participant ->
                        participant.join(roomName)
                        await(description = "jibri to see the participant") {
                            jibri.page.getNumParticipants() shouldBe 2
                        }

                        // The participant joins unmuted, so jibri should not count it as muted.
                        await(description = "jibri to see the participant unmuted") {
                            jibri.page.numRemoteParticipantsMuted() shouldBe 0
                        }

                        participant.setMuted(true)
                        await(description = "jibri to see the participant muted") {
                            jibri.page.numRemoteParticipantsMuted() shouldBe 1
                        }

                        participant.setMuted(false)
                        await(description = "jibri to see the participant unmuted again") {
                            jibri.page.numRemoteParticipantsMuted() shouldBe 0
                        }
                    }
                }
            }

            should("count jigasi participants and leave them out of the muted count") {
                val roomName = TestDeployment.randomRoomName("jibrijigasi")
                MeetParticipant("jigasi-1").use { jigasi ->
                    jigasi.join(roomName)
                    // Has to happen before jibri joins: features are only queried when a participant
                    // is first seen.
                    jigasi.advertiseFeature(JIGASI_FEATURE)

                    MeetParticipant("participant-1").use { participant ->
                        participant.join(roomName)

                        JibriBrowser(impl).use { jibri ->
                            jibri.joinOrFail(roomName)
                            await(description = "jibri to see both participants") {
                                jibri.page.getNumParticipants() shouldBe 3
                            }
                            await(description = "jibri to recognise the jigasi participant") {
                                jibri.page.numRemoteParticipantsJigasi() shouldBe 1
                            }

                            // A jigasi participant can report itself muted while still sending audio from
                            // the SIP side, so jibri deliberately ignores it when counting muted people.
                            jigasi.setMuted(true)
                            await(description = "jibri to ignore the muted jigasi participant") {
                                jibri.page.numRemoteParticipantsMuted() shouldBe 0
                            }

                            participant.setMuted(true)
                            await(description = "jibri to count the muted participant") {
                                jibri.page.numRemoteParticipantsMuted() shouldBe 1
                            }
                        }
                    }
                }
            }

            should("notice when it is kicked out of the conference") {
                val roomName = TestDeployment.randomRoomName("jibrikick")
                // The first participant in the room is its moderator, and only a moderator can kick.
                MeetParticipant("moderator").use { moderator ->
                    moderator.join(roomName)

                    JibriBrowser(impl).use { jibri ->
                        jibri.joinOrFail(roomName)
                        jibri.page.injectLocalParticipantTrackerScript() shouldBe true
                        jibri.page.isLocalParticipantKicked() shouldBe false

                        moderator.kickEveryoneElse()
                        await(description = "jibri to notice it was kicked") {
                            jibri.page.isLocalParticipantKicked() shouldBe true
                        }
                    }
                }
            }

            should("report the identities of the participants who took part") {
                val roomName = TestDeployment.randomRoomName("jibriidentity")
                JibriBrowser(impl).use { jibri ->
                    jibri.joinOrFail(roomName)
                    jibri.page.injectParticipantTrackerScript() shouldBe true

                    val user = mapOf(
                        "id" to "user-1",
                        "name" to "First Participant",
                        "email" to "first@example.com"
                    )
                    MeetParticipant("participant-1", user).use { participant ->
                        participant.join(roomName)
                        await(description = "jibri to see the participant") {
                            jibri.page.getNumParticipants() shouldBe 2
                        }

                        // This is what jibri writes into the metadata.json of a finished recording.
                        await(description = "jibri to record the participant's identity") {
                            val identities = jibri.page.getParticipants()
                            identities.size shouldBe 1
                            val identity = identities.single()["user"] as Map<*, *>
                            identity["id"] shouldBe "user-1"
                            identity["email"] shouldBe "first@example.com"
                        }
                    }
                }
            }

            should("keep the identities of the participants who left") {
                val roomName = TestDeployment.randomRoomName("jibriidentityleft")
                JibriBrowser(impl).use { jibri ->
                    // The name jibri itself has in the conference, which must not end up among the participants.
                    jibri.joinOrFail(roomName, extraUrlParams = listOf("userInfo.displayName=\"Jibri\""))
                    jibri.page.injectParticipantTrackerScript() shouldBe true

                    fun recordedUsers() = jibri.page.getParticipants()
                        .map { it["user"] as Map<*, *> }
                        .map { Triple(it["id"], it["name"], it["email"]) }

                    val firstUser = mapOf("id" to "user-1", "name" to "First", "email" to "first@example.com")
                    val secondUser = mapOf("id" to "user-2", "name" to "Second", "email" to "second@example.com")
                    MeetParticipant("participant-2", secondUser).use { second ->
                        MeetParticipant("participant-1", firstUser).use { first ->
                            first.join(roomName)
                            second.join(roomName)
                            await(description = "jibri to record both participants") {
                                recordedUsers() shouldContainExactlyInAnyOrder listOf(
                                    Triple("user-1", "First", "first@example.com"),
                                    Triple("user-2", "Second", "second@example.com")
                                )
                            }

                            first.setDisplayName("First Renamed")
                            await(description = "jibri to record the new name") {
                                recordedUsers().map { it.second } shouldContainExactlyInAnyOrder
                                    listOf("First Renamed", "Second")
                            }
                        }
                        await(description = "jibri to see the first participant leave") {
                            jibri.page.getNumParticipants() shouldBe 2
                        }

                        recordedUsers() shouldContainExactlyInAnyOrder listOf(
                            Triple("user-1", "First Renamed", "first@example.com"),
                            Triple("user-2", "Second", "second@example.com")
                        )
                    }
                }
            }

            should("recognise participants that are hidden from the recorder") {
                val roomName = TestDeployment.randomRoomName("jibrihidden")
                JibriBrowser(impl).use { jibri ->
                    jibri.joinOrFail(roomName)

                    val hiddenUser = mapOf(
                        "id" to "hidden-1",
                        "name" to "Hidden Participant",
                        "hidden-from-recorder" to "true"
                    )
                    jibri.page.injectParticipantTrackerScript() shouldBe true
                    MeetParticipant("hidden-1", hiddenUser).use { hidden ->
                        hidden.join(roomName)
                        MeetParticipant("participant-1").use { visible ->
                            visible.join(roomName)

                            await(description = "jibri to see the hidden participant as hidden") {
                                jibri.page.numHiddenParticipants() shouldBe 1
                                jibri.page.getNumParticipants() shouldBe 2
                            }

                            // The client tells the External API nothing about who a hidden participant is, so only
                            // AppCallPage has the identity.
                            val recordedIds = jibri.page.getParticipants().map { (it["user"] as Map<*, *>)["id"] }
                            recordedIds shouldBe when (impl) {
                                CallPageImpl.APP -> listOf("hidden-1")
                                CallPageImpl.EXTERNAL_API -> listOf()
                            }

                            // Somebody who just joined counts as muted until their sources are announced.
                            await(description = "jibri to see the visible participant unmuted") {
                                jibri.page.numRemoteParticipantsMuted() shouldBe 0
                            }

                            // The muted count is compared with the number of participants, so it has to leave out
                            // the same ones.
                            hidden.setMuted(true)
                            visible.setMuted(true)
                            await(description = "jibri to see the visible participant muted") {
                                jibri.page.numRemoteParticipantsMuted() shouldBe 1
                            }
                            staysTrue { jibri.page.numRemoteParticipantsMuted() shouldBe 1 }
                        }

                        await(description = "jibri to see nobody but the hidden participant") {
                            jibri.page.isCallEmpty() shouldBe true
                        }
                        jibri.page.numHiddenParticipants() shouldBe 1
                    }
                }
            }

            should("publish the properties the recording services put in its presence") {
                val roomName = TestDeployment.randomRoomName("jibripresence")
                MeetParticipant("participant-1").use { participant ->
                    participant.join(roomName)

                    JibriBrowser(impl).use { jibri ->
                        jibri.joinOrFail(roomName)

                        // What FileRecordingJibriService and StreamingJibriService announce once they start.
                        jibri.page.setParticipantProperties(
                            mapOf("session_id" to "test-session-id", "mode" to "file")
                        ) shouldBe true
                        await(description = "the participant to see jibri's recording properties") {
                            participant.remotePresenceValue("session_id") shouldBe "test-session-id"
                            participant.remotePresenceValue("mode") shouldBe "file"
                        }

                        jibri.page.addToPresence("live-stream-view-url", "https://example.com/live") shouldBe true
                        jibri.page.sendPresence() shouldBe true
                        await(description = "the participant to see jibri's stream url") {
                            participant.remotePresenceValue("live-stream-view-url") shouldBe
                                "https://example.com/live"
                        }
                    }
                }
            }

            should("not count a participant with only one of audio and video muted as muted") {
                val roomName = TestDeployment.randomRoomName("jibripartialmute")
                JibriBrowser(impl).use { jibri ->
                    jibri.joinOrFail(roomName)

                    MeetParticipant("participant-1").use { participant ->
                        participant.join(roomName)
                        MeetParticipant("observer").use { observer ->
                            observer.join(roomName)
                            // Somebody who just joined counts as muted until their sources are announced.
                            await(description = "jibri to see both participants unmuted") {
                                jibri.page.getNumParticipants() shouldBe 3
                                jibri.page.numRemoteParticipantsMuted() shouldBe 0
                            }

                            // The observer tells us when the mute went through, because jibri must not react to it.
                            fun awaitMuted(audio: Boolean, video: Boolean) =
                                await(description = "audio muted=$audio, video muted=$video") {
                                    val seen = observer.remoteParticipants()
                                        .single { it["displayName"] == "participant-1" }
                                    seen["audioMuted"] shouldBe audio
                                    seen["videoMuted"] shouldBe video
                                }

                            participant.setAudioMuted(true)
                            awaitMuted(audio = true, video = false)
                            staysTrue { jibri.page.numRemoteParticipantsMuted() shouldBe 0 }

                            participant.setVideoMuted(true)
                            await(description = "jibri to count the fully muted participant") {
                                jibri.page.numRemoteParticipantsMuted() shouldBe 1
                            }

                            participant.setAudioMuted(false)
                            awaitMuted(audio = false, video = true)
                            await(description = "jibri to stop counting the participant") {
                                jibri.page.numRemoteParticipantsMuted() shouldBe 0
                            }
                        }
                    }
                }
            }

            should("report the identity of a participant who was there before it") {
                val roomName = TestDeployment.randomRoomName("jibriearly")
                val user = mapOf("id" to "user-1", "name" to "Name In Token", "email" to "first@example.com")
                MeetParticipant("participant-1", user).use { participant ->
                    participant.join(roomName)

                    JibriBrowser(impl).use { jibri ->
                        jibri.joinOrFail(roomName)
                        jibri.page.injectParticipantTrackerScript() shouldBe true

                        await(description = "jibri to record the participant's identity") {
                            val identity = jibri.page.getParticipants().single()["user"] as Map<*, *>
                            identity["id"] shouldBe "user-1"
                            identity["email"] shouldBe "first@example.com"
                            identity["name"] shouldBe "Name In Token"
                        }
                    }
                }
            }

            should("leave a conference which other participants stay in") {
                val roomName = TestDeployment.randomRoomName("jibrileave")
                MeetParticipant("participant-1").use { first ->
                    first.join(roomName)
                    MeetParticipant("participant-2").use { second ->
                        second.join(roomName)

                        JibriBrowser(impl).use { jibri ->
                            jibri.joinOrFail(roomName)
                            await(description = "the participant to see jibri") {
                                first.remoteParticipants().size shouldBe 2
                            }

                            jibri.page.leave() shouldBe true
                            // Before the browser goes away, so this is the leave and not the connection dropping.
                            await(description = "the participant to see jibri leave", timeout = 5.seconds) {
                                first.remoteParticipants().size shouldBe 1
                            }
                        }
                    }
                }
            }

            should("notice that a participant is gone when they never left") {
                val roomName = TestDeployment.randomRoomName("jibricrash")
                JibriBrowser(impl).use { jibri ->
                    jibri.joinOrFail(roomName)

                    MeetParticipant("participant-1").use { participant ->
                        participant.join(roomName)
                        await(description = "jibri to see the participant") {
                            jibri.page.isCallEmpty() shouldBe false
                        }

                        participant.crash()
                        // The participant stays in the room until prosody gives up on the connection.
                        await(description = "jibri to see the conference empty", timeout = 120.seconds) {
                            jibri.page.isCallEmpty() shouldBe true
                        }
                    }
                }
            }

            should("join the room it is authorized for") {
                val roomName = TestDeployment.randomRoomName("jibriauthorized")
                JibriBrowser(impl).use { jibri ->
                    jibri.joinOrFail(roomName, authorizedRoom = TestDeployment.roomJid(roomName))
                    jibri.page.getNumParticipants() shouldBe 1
                }
            }

            should("join the room it is authorized for when the room has breakout rooms") {
                // The External API gives the JID of the room in another form once there are breakout rooms.
                val roomName = TestDeployment.randomRoomName("jibribreakout")
                MeetParticipant("moderator").use { moderator ->
                    moderator.join(roomName)
                    moderator.createBreakoutRoom("breakout")

                    JibriBrowser(impl).use { jibri ->
                        jibri.joinOrFail(roomName, authorizedRoom = TestDeployment.roomJid(roomName))
                        await(description = "jibri to see the moderator") {
                            jibri.page.getNumParticipants() shouldBe 2
                        }
                    }
                }
            }

            should("join a room of a tenant, and not take it for the same room without the tenant") {
                val roomName = TestDeployment.randomRoomName("jibritenant")
                val tenant = "tenant1"
                MeetParticipant("participant-1").use { participant ->
                    participant.join(roomName, tenant)

                    JibriBrowser(impl).use { jibri ->
                        jibri.joinOrFail(
                            roomName,
                            tenant = tenant,
                            authorizedRoom = TestDeployment.roomJid(roomName, tenant)
                        )
                        await(description = "jibri to be in the same room as the participant") {
                            jibri.page.getNumParticipants() shouldBe 2
                        }
                    }
                    JibriBrowser(impl).use { jibri ->
                        jibri.join(
                            roomName,
                            tenant = tenant,
                            authorizedRoom = TestDeployment.roomJid(roomName)
                        ) shouldBe false
                    }
                }
            }

            should("leave and fail the join when the room is not the one it is authorized for") {
                val roomName = TestDeployment.randomRoomName("jibriother")
                MeetParticipant("participant-1").use { participant ->
                    participant.join(roomName)

                    JibriBrowser(impl).use { jibri ->
                        jibri.join(
                            roomName,
                            authorizedRoom = TestDeployment.roomJid("$roomName-authorized")
                        ) shouldBe false
                        // The browser is still open here, so jibri really left.
                        await(description = "the participant to be alone", timeout = 5.seconds) {
                            participant.remoteParticipants().size shouldBe 0
                        }
                    }
                }
            }

            should("switch tile view on and off") {
                val roomName = TestDeployment.randomRoomName("jibritile")
                MeetParticipant("participant-1").use { first ->
                    first.join(roomName)
                    MeetParticipant("participant-2").use { second ->
                        second.join(roomName)

                        JibriBrowser(impl).use { jibri ->
                            jibri.joinOrFail(roomName)
                            await(description = "jibri to see both participants") {
                                jibri.page.getNumParticipants() shouldBe 3
                            }

                            jibri.page.setTileView(true) shouldBe true
                            await(description = "the client to show tiles") {
                                jibri.isShowingTiles() shouldBe true
                            }
                            jibri.page.setTileView(false) shouldBe true
                            await(description = "the client to stop showing tiles") {
                                jibri.isShowingTiles() shouldBe false
                            }
                        }
                    }
                }
            }

            ScreenConfig.tileCanvases.forEach { canvas ->
                should("get ${canvas.tileCount} tiles of ${canvas.tileResolution} on a ${canvas.canvas} canvas") {
                    // Somebody measured these canvases by hand.  This fails when the client starts to lay tiles
                    // out in another way, and the canvas has to be measured again.
                    val roomName = TestDeployment.randomRoomName("jibricanvas")
                    JibriBrowser(impl).use { jibri ->
                        jibri.setViewport(canvas.canvas)
                        val profile = RecordingProfile(canvas.canvas, canvas.tileResolution, canvas.tileCount)
                        jibri.joinOrFail(roomName, extraUrlParams = profile.urlParams())
                        jibri.page.setTileView(true) shouldBe true

                        val participants = mutableListOf<MeetParticipant>()
                        try {
                            repeat(canvas.tileCount) {
                                participants += MeetParticipant("participant-$it").apply { join(roomName) }
                            }
                            await(description = "the client to show the tiles in the requested size") {
                                jibri.displayedTileSizes() shouldBe List(canvas.tileCount) { canvas.tileResolution }
                            }
                            // Only AppCallPage can read the layout, see ExternalAPIPage.getTileLayout.
                            jibri.page.getTileLayout() shouldBe when (impl) {
                                CallPageImpl.APP -> TileLayout(canvas.tileCount, canvas.tileResolution)
                                CallPageImpl.EXTERNAL_API -> null
                            }
                        } finally {
                            participants.forEach { it.close() }
                        }
                    }
                }
            }
        }
    }
})
