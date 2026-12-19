package com.kg.merapaisa.sync.crypto

import com.kg.merapaisa.data.base64UrlEncode

/**
 * What a phone signs to show the relay who is asking. The relay builds the same text from the request
 * it got, so nothing in it can be changed on the way, and the time keeps it from being used again.
 * `relay/cases/signatures.json` holds both to it.
 */
internal fun signedRequest(method: String, path: String, time: Long, body: ByteArray): String =
    "mp1\n$method\n$path\n$time\n${base64UrlEncode(sha256(body))}"

/** The headers that go with it. */
fun DeviceKeys.requestHeaders(method: String, path: String, time: Long, body: ByteArray): Map<String, String> = mapOf(
    "mp-device" to deviceId,
    "mp-time" to time.toString(),
    "mp-signature" to base64UrlEncode(sign(signedRequest(method, path, time, body).toByteArray()))
)
