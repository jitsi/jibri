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

package org.jitsi.jibri.util

import io.kotest.core.spec.style.ShouldSpec
import io.kotest.matchers.shouldBe

internal class LogMaskingTest : ShouldSpec() {
    init {
        context("redactStreamKey") {
            should("replace the last path segment") {
                "rtmp://a.rtmp.youtube.com/live2/abcd-efgh".redactStreamKey() shouldBe
                    "rtmp://a.rtmp.youtube.com/live2/****"
            }
            should("replace a query after the stream key") {
                "rtmps://live.example.com:443/app/key?token=t1".redactStreamKey() shouldBe
                    "rtmps://live.example.com:443/app/****"
            }
            should("replace the user info") {
                "RTMP://user:pw@live.example.com/app/key".redactStreamKey() shouldBe
                    "RTMP://****@live.example.com/app/****"
            }
            should("replace all of the user info when the password has an @") {
                "rtmp://user:p@ss@live.example.com/app/key".redactStreamKey() shouldBe
                    "rtmp://****@live.example.com/app/****"
            }
            should("replace the stream key when the URL ends with a slash") {
                "rtmp://live.example.com/app/key/".redactStreamKey() shouldBe "rtmp://live.example.com/app/****"
            }
            should("replace the stream key when the query has a slash") {
                "rtmps://live.example.com/app/key?sig=a/b".redactStreamKey() shouldBe
                    "rtmps://live.example.com/app/****"
            }
            should("replace the stream key when the fragment has a slash") {
                "rtmp://live.example.com/app/key#x/y".redactStreamKey() shouldBe "rtmp://live.example.com/app/****"
            }
        }
        context("redactRtmpUrls") {
            should("mask the stream key in an ffmpeg error line, and keep the rest of the line") {
                (
                    "[out#0/flv @ 0x55d5c6c1c840] Error opening output " +
                        "rtmps://live.example.com:443/app/key: Input/output error"
                    ).redactRtmpUrls() shouldBe
                    "[out#0/flv @ 0x55d5c6c1c840] Error opening output " +
                    "rtmps://live.example.com:443/app/****: Input/output error"
            }
            should("mask a quoted URL and a URL at the end of a sentence") {
                "Output #0, flv, to 'rtmp://live.example.com/app/key':".redactRtmpUrls() shouldBe
                    "Output #0, flv, to 'rtmp://live.example.com/app/****':"
                "Error opening output file RTMP://live.example.com/app/key.".redactRtmpUrls() shouldBe
                    "Error opening output file RTMP://live.example.com/app/****."
            }
            should("keep a line with no RTMP(S) URL as it is") {
                "frame=42 fps=30 Broken pipe".redactRtmpUrls() shouldBe "frame=42 fps=30 Broken pipe"
            }
        }
        context("maskedForLog") {
            should("mask a password and an RTMP(S) URL, and keep the other arguments") {
                listOf(
                    "ffmpeg",
                    "-f",
                    "flv",
                    "--password=pw",
                    "rtmps://live.example.com/app/key",
                    "RTMP://live.example.com/app/key2",
                    "/tmp/recording.mp4"
                ).maskedForLog() shouldBe listOf(
                    "ffmpeg",
                    "-f",
                    "flv",
                    "--password=****",
                    "rtmps://live.example.com/app/****",
                    "RTMP://live.example.com/app/****",
                    "/tmp/recording.mp4"
                )
            }
        }
    }
}
