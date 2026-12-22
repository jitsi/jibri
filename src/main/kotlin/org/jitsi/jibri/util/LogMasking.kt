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

/** The user info of an RTMP(S) URL, up to the last '@' before the path. */
private val RTMP_USER_INFO = Regex("^(rtmps?://)[^/]*@", RegexOption.IGNORE_CASE)

/**
 * An RTMP(S) URL inside a line of text, such as a line of ffmpeg output. It ends at whitespace or a quote, and does
 * not include a trailing ':', '.' or ',' (ffmpeg writes "<url>: Input/output error").
 */
private val RTMP_URL_IN_TEXT = Regex("""rtmps?://[^\s'"]*[^\s'":.,]""", RegexOption.IGNORE_CASE)

/** Whether [this] looks like a full RTMP(S) URL, as opposed to a bare stream key. */
fun String.isRtmpUrl(): Boolean = startsWith("rtmp://", ignoreCase = true) || startsWith("rtmps://", ignoreCase = true)

/**
 * Returns [this] RTMP(S) URL with the stream key (the last path segment) replaced with a placeholder, for logging.
 * The query, the fragment and any trailing '/' are removed first, and the user info is replaced too.
 */
fun String.redactStreamKey(): String {
    val path = substringBefore('?').substringBefore('#').trimEnd('/')
    return (path.substringBeforeLast('/') + "/****").replace(RTMP_USER_INFO, "$1****@")
}

/** Returns [this] text with the stream key of each RTMP(S) URL in it replaced with a placeholder. */
fun String.redactRtmpUrls(): String = replace(RTMP_URL_IN_TEXT) { it.value.redactStreamKey() }

/**
 * Returns a copy of the command of a process that is safe to log: the value of a `--password` argument and the
 * stream key of an RTMP(S) URL are replaced with a placeholder.
 */
fun List<String>.maskedForLog(): List<String> = map {
    when {
        it.startsWith("--password") -> "--password=****"
        it.isRtmpUrl() -> it.redactStreamKey()
        else -> it
    }
}
