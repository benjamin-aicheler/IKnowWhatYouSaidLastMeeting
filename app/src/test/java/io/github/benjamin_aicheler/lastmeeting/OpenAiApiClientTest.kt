// SPDX-FileCopyrightText: 2026 Benjamin Aicheler
// SPDX-License-Identifier: AGPL-3.0-or-later

package io.github.benjamin_aicheler.lastmeeting

import io.github.benjamin_aicheler.lastmeeting.data.api.ApiHttpException
import io.github.benjamin_aicheler.lastmeeting.data.api.AudioFileTooLargeException
import io.github.benjamin_aicheler.lastmeeting.data.api.BaseUrlValidationResult
import io.github.benjamin_aicheler.lastmeeting.data.api.EmptyAiResponseException
import io.github.benjamin_aicheler.lastmeeting.data.api.IncompleteCompletionException
import io.github.benjamin_aicheler.lastmeeting.data.api.InvalidApiKeyException
import io.github.benjamin_aicheler.lastmeeting.data.api.MalformedAiResponseException
import io.github.benjamin_aicheler.lastmeeting.data.api.OpenAiApiClient
import io.github.benjamin_aicheler.lastmeeting.data.api.UnexpectedModelsResponseException
import io.github.benjamin_aicheler.lastmeeting.data.api.UnsupportedModelsEndpointException
import io.github.benjamin_aicheler.lastmeeting.data.preferences.SettingsRepository
import io.github.benjamin_aicheler.lastmeeting.data.preferences.TranscriptionMode
import io.github.benjamin_aicheler.lastmeeting.service.AndroidAudioRecorder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class OpenAiApiClientTest {

    @Test
    fun testMissingApiKeyFails() = runBlocking {
        val client = OpenAiApiClient()
        val tempFile = File.createTempFile("test", ".m4a")
        tempFile.writeBytes(byteArrayOf(1, 2, 3, 4))

        try {
            val audioResult = client.transcribeAudio(
                baseUrl = "https://api.openai.com/v1/",
                apiKey = "",
                model = SettingsRepository.DEFAULT_TRANSCRIPTION_MODEL,
                prompt = "Transcribe this",
                audioFile = tempFile
            )
            assertTrue(audioResult.isFailure)

            val textResult = client.generateFromText(
                baseUrl = "https://api.openai.com/v1/",
                apiKey = "   ",
                model = SettingsRepository.DEFAULT_PROTOCOL_MODEL,
                systemPrompt = "Create protocol",
                userText = "Meeting transcript"
            )
            assertTrue(textResult.isFailure)
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun testEmptyFileAndBlankTranscriptFail() = runBlocking {
        val client = OpenAiApiClient()
        val emptyFile = File.createTempFile("test_empty", ".m4a")

        try {
            val audioResult = client.transcribeAudio(
                baseUrl = "https://api.openai.com/v1/",
                apiKey = "sk-test",
                model = SettingsRepository.DEFAULT_TRANSCRIPTION_MODEL,
                prompt = "Transcribe this",
                audioFile = emptyFile
            )
            assertTrue(audioResult.isFailure)

            val textResult = client.generateFromText(
                baseUrl = "https://api.openai.com/v1/",
                apiKey = "sk-test",
                model = SettingsRepository.DEFAULT_PROTOCOL_MODEL,
                systemPrompt = "Create protocol",
                userText = "   "
            )
            assertTrue(textResult.isFailure)
        } finally {
            emptyFile.delete()
        }
    }

    @Test
    fun testModelResolutionDefaultsAndLegacyMigration() {
        assertEquals(
            SettingsRepository.DEFAULT_TRANSCRIPTION_MODEL,
            SettingsRepository.resolveModel(
                stored = null,
                legacyStored = null,
                defaultModel = SettingsRepository.DEFAULT_TRANSCRIPTION_MODEL
            )
        )
        assertEquals(
            SettingsRepository.DEFAULT_PROTOCOL_MODEL,
            SettingsRepository.resolveModel(
                stored = "   ",
                legacyStored = null,
                defaultModel = SettingsRepository.DEFAULT_PROTOCOL_MODEL
            )
        )
        assertEquals(
            SettingsRepository.DEFAULT_TRANSCRIPTION_MODEL,
            SettingsRepository.resolveModel(
                stored = null,
                legacyStored = "gpt-4o-audio-preview",
                defaultModel = SettingsRepository.DEFAULT_TRANSCRIPTION_MODEL
            )
        )
        assertEquals(
            SettingsRepository.DEFAULT_PROTOCOL_MODEL,
            SettingsRepository.resolveModel(
                stored = "gpt-4o-audio-preview",
                legacyStored = null,
                defaultModel = SettingsRepository.DEFAULT_PROTOCOL_MODEL
            )
        )
        assertEquals(
            "google/gemini-2.5-flash",
            SettingsRepository.resolveModel(
                stored = null,
                legacyStored = "google/gemini-2.5-flash",
                defaultModel = SettingsRepository.DEFAULT_TRANSCRIPTION_MODEL
            )
        )
    }

    @Test
    fun testOneHourRecordingBitrateStaysBelow25MbLimit() {
        val oneHourBytes = (AndroidAudioRecorder.AUDIO_BIT_RATE.toLong() * 3600L) / 8L
        val openAiUploadLimitBytes = 25L * 1024L * 1024L
        assertTrue(
            "Expected 1h audio ($oneHourBytes bytes) to stay well below 25 MB ($openAiUploadLimitBytes bytes)",
            oneHourBytes < openAiUploadLimitBytes
        )
    }

    @Test
    fun testOpenAiTranscriptionUsesMultipartAudioTranscriptionsEndpoint() = runBlocking {
        var capturedRequest: Request? = null
        val httpClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                capturedRequest = chain.request()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""{"text":"  Verbatim meeting transcript  "}""".toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()

        val client = OpenAiApiClient(httpClient = httpClient)
        val tempFile = File.createTempFile("meeting_openai", ".m4a")
        val audioBytes = byteArrayOf(0x00, 0x00, 0x00, 0x18, 0x66, 0x74, 0x79, 0x70)
        tempFile.writeBytes(audioBytes)

        try {
            val result = client.transcribeAudio(
                baseUrl = "https://api.openai.com/v1/",
                apiKey = "sk-test",
                model = "", // blank falls back to DEFAULT_TRANSCRIPTION_MODEL
                prompt = "Transcribe accurately",
                audioFile = tempFile
            )

            assertTrue(result.isSuccess)
            assertEquals("Verbatim meeting transcript", result.getOrNull())

            val request = capturedRequest
            assertNotNull(request)
            assertEquals("https://api.openai.com/v1/audio/transcriptions", request!!.url.toString())

            val multipartBody = request.body as MultipartBody
            assertEquals(3, multipartBody.size)

            val filePartBuffer = Buffer()
            multipartBody.part(0).body.writeTo(filePartBuffer)
            assertArrayEquals(audioBytes, filePartBuffer.readByteArray())
            assertEquals("audio/mp4", multipartBody.part(0).body.contentType().toString())

            val modelPartBuffer = Buffer()
            multipartBody.part(1).body.writeTo(modelPartBuffer)
            assertEquals(SettingsRepository.DEFAULT_TRANSCRIPTION_MODEL, modelPartBuffer.readUtf8())

            val promptPartBuffer = Buffer()
            multipartBody.part(2).body.writeTo(promptPartBuffer)
            assertEquals("Transcribe accurately", promptPartBuffer.readUtf8())
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun testCustomEndpointTranscriptionPreservesChatCompletionsWithM4a() = runBlocking {
        var capturedRequest: Request? = null
        val httpClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                capturedRequest = chain.request()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(
                        """{"choices":[{"message":{"content":"Custom endpoint transcript"}}]}"""
                            .toResponseBody("application/json".toMediaType())
                    )
                    .build()
            })
            .build()

        val client = OpenAiApiClient(httpClient = httpClient)
        val tempFile = File.createTempFile("meeting_custom", ".m4a")
        val originalBytes = ByteArray(25_000) { (it * 31).toByte() }
        tempFile.writeBytes(originalBytes)

        try {
            val result = client.transcribeAudio(
                baseUrl = "https://openrouter.ai/api/v1",
                apiKey = "sk-or-test",
                model = "google/gemini-2.5-flash",
                prompt = "Line 1\n\"Quoted\" prompt",
                audioFile = tempFile
            )

            assertTrue(result.isSuccess)
            assertEquals("Custom endpoint transcript", result.getOrNull())

            val request = capturedRequest
            assertNotNull(request)
            assertEquals("https://openrouter.ai/api/v1/chat/completions", request!!.url.toString())

            val buffer = Buffer()
            request.body!!.writeTo(buffer)
            val root = Json.parseToJsonElement(buffer.readUtf8()).jsonObject
            assertEquals("google/gemini-2.5-flash", root["model"]?.jsonPrimitive?.content)

            val messages = root["messages"]!!.jsonArray
            val content = messages[0].jsonObject["content"]!!.jsonArray
            assertEquals("Line 1\n\"Quoted\" prompt", content[0].jsonObject["text"]?.jsonPrimitive?.content)

            val inputAudio = content[1].jsonObject["input_audio"]!!.jsonObject
            assertEquals("m4a", inputAudio["format"]?.jsonPrimitive?.content)

            val encodedData = inputAudio["data"]!!.jsonPrimitive.content
            val decodedBytes = Base64.getDecoder().decode(encodedData)
            assertArrayEquals(originalBytes, decodedBytes)
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun testProtocolGenerationSendsTextOnlyToChatCompletions() = runBlocking {
        var capturedRequest: Request? = null
        val httpClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                capturedRequest = chain.request()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(
                        """{"choices":[{"message":{"content":"## Executive Summary\nDecisions made."}}]}"""
                            .toResponseBody("application/json".toMediaType())
                    )
                    .build()
            })
            .build()

        val client = OpenAiApiClient(httpClient = httpClient)
        val result = client.generateFromText(
            baseUrl = "https://api.openai.com/v1/",
            apiKey = "sk-test",
            model = "", // blank falls back to DEFAULT_PROTOCOL_MODEL
            systemPrompt = "You are an executive assistant.",
            userText = "Alice: Let's ship v1.0 on Friday.\nBob: Agreed."
        )

        assertTrue(result.isSuccess)
        assertEquals("## Executive Summary\nDecisions made.", result.getOrNull())

        val request = capturedRequest
        assertNotNull(request)
        assertEquals("https://api.openai.com/v1/chat/completions", request!!.url.toString())

        val buffer = Buffer()
        request.body!!.writeTo(buffer)
        val jsonBody = buffer.readUtf8()
        assertFalse(jsonBody.contains("input_audio"))

        val root = Json.parseToJsonElement(jsonBody).jsonObject
        assertEquals(SettingsRepository.DEFAULT_PROTOCOL_MODEL, root["model"]?.jsonPrimitive?.content)

        val messages = root["messages"]!!.jsonArray
        assertEquals(2, messages.size)
        assertEquals("system", messages[0].jsonObject["role"]?.jsonPrimitive?.content)
        assertEquals("You are an executive assistant.", messages[0].jsonObject["content"]?.jsonPrimitive?.content)
        assertEquals("user", messages[1].jsonObject["role"]?.jsonPrimitive?.content)
        assertEquals(
            "Alice: Let's ship v1.0 on Friday.\nBob: Agreed.",
            messages[1].jsonObject["content"]?.jsonPrimitive?.content
        )
    }

    @Test
    fun testAudioFileAbove25MbLimitFailsWithoutCallingNetwork() = runBlocking {
        val calls = AtomicInteger(0)
        val httpClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor {
                calls.incrementAndGet()
                error("Network should not be called for oversized files")
            })
            .build()
        val client = OpenAiApiClient(httpClient = httpClient)
        val tempFile = File.createTempFile("meeting_oversized", ".m4a")
        RandomAccessFile(tempFile, "rw").use { raf ->
            raf.setLength(OpenAiApiClient.MAX_AUDIO_UPLOAD_BYTES + 1)
        }

        try {
            val result = client.transcribeAudio(
                baseUrl = "https://api.openai.com/v1/",
                apiKey = "sk-test",
                model = SettingsRepository.DEFAULT_TRANSCRIPTION_MODEL,
                prompt = "Transcribe this",
                audioFile = tempFile
            )
            assertTrue(result.isFailure)
            assertTrue(result.exceptionOrNull() is AudioFileTooLargeException)
            assertEquals(0, calls.get())
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun testExplicitAudioTranscriptionsModeRoutesCustomHostToMultipartEndpoint() = runBlocking {
        var capturedRequest: Request? = null
        val httpClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                capturedRequest = chain.request()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""{"text":"Groq Whisper transcript"}""".toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()

        val client = OpenAiApiClient(httpClient = httpClient)
        val tempFile = File.createTempFile("meeting_groq", ".m4a")
        tempFile.writeBytes(byteArrayOf(1, 2, 3, 4))

        try {
            val result = client.transcribeAudio(
                baseUrl = "https://api.groq.com/openai/v1",
                apiKey = "gsk-test",
                model = "whisper-large-v3-turbo",
                prompt = "Meeting hints",
                audioFile = tempFile,
                transcriptionMode = TranscriptionMode.AUDIO_TRANSCRIPTIONS
            )

            val request = checkNotNull(capturedRequest)
            assertTrue(result.isSuccess)
            assertEquals("Groq Whisper transcript", result.getOrNull())
            assertEquals("https://api.groq.com/openai/v1/audio/transcriptions", request.url.toString())
            assertTrue(request.body is MultipartBody)
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun testExplicitChatCompletionsModeRoutesOpenAiHostToChatAudioEndpoint() = runBlocking {
        var capturedRequest: Request? = null
        val httpClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                capturedRequest = chain.request()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(
                        """{"choices":[{"message":{"content":"Chat audio transcript"}}]}"""
                            .toResponseBody("application/json".toMediaType())
                    )
                    .build()
            })
            .build()

        val client = OpenAiApiClient(httpClient = httpClient)
        val tempFile = File.createTempFile("meeting_chat_override", ".m4a")
        tempFile.writeBytes(byteArrayOf(5, 6, 7, 8))

        try {
            val result = client.transcribeAudio(
                baseUrl = "https://api.openai.com/v1/",
                apiKey = "sk-test",
                model = "gpt-4o-audio-preview",
                prompt = "Transcribe",
                audioFile = tempFile,
                transcriptionMode = TranscriptionMode.CHAT_COMPLETIONS
            )

            val request = checkNotNull(capturedRequest)
            assertTrue(result.isSuccess)
            assertEquals("Chat audio transcript", result.getOrNull())
            assertEquals("https://api.openai.com/v1/chat/completions", request.url.toString())
            val buffer = Buffer()
            request.body!!.writeTo(buffer)
            assertTrue(buffer.readUtf8().contains("input_audio"))
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun testTranscriptionModeFromStorageDefaultsToAuto() {
        assertEquals(TranscriptionMode.AUTO, TranscriptionMode.fromStorage(null))
        assertEquals(TranscriptionMode.AUTO, TranscriptionMode.fromStorage("   "))
        assertEquals(TranscriptionMode.AUTO, TranscriptionMode.fromStorage("unknown_mode"))
        assertEquals(TranscriptionMode.AUDIO_TRANSCRIPTIONS, TranscriptionMode.fromStorage("audio_transcriptions"))
        assertEquals(TranscriptionMode.CHAT_COMPLETIONS, TranscriptionMode.fromStorage("CHAT_COMPLETIONS"))
    }

    @Test
    fun testValidateBaseUrlHandlesValidHttpHttpsAndRejectsInvalidUrls() {
        val defaultValid = OpenAiApiClient.validateBaseUrl("   ")
        assertEquals(
            BaseUrlValidationResult.Valid(SettingsRepository.DEFAULT_BASE_URL, isPlainHttp = false),
            defaultValid
        )

        val customHttps = OpenAiApiClient.validateBaseUrl("https://api.groq.com/openai/v1")
        assertEquals(
            BaseUrlValidationResult.Valid("https://api.groq.com/openai/v1/", isPlainHttp = false),
            customHttps
        )

        val localHttp = OpenAiApiClient.validateBaseUrl("http://localhost:8080/v1")
        assertEquals(
            BaseUrlValidationResult.Valid("http://localhost:8080/v1/", isPlainHttp = true),
            localHttp
        )

        assertEquals(BaseUrlValidationResult.InvalidSchemeOrHost, OpenAiApiClient.validateBaseUrl("ftp://example.com/v1"))
        assertEquals(BaseUrlValidationResult.InvalidSchemeOrHost, OpenAiApiClient.validateBaseUrl("not-a-url"))
        assertEquals(
            BaseUrlValidationResult.ContainsCredentialsOrQuery,
            OpenAiApiClient.validateBaseUrl("https://user:pass@example.com/v1")
        )
        assertEquals(
            BaseUrlValidationResult.ContainsCredentialsOrQuery,
            OpenAiApiClient.validateBaseUrl("https://example.com/v1?key=123")
        )
        assertEquals(
            BaseUrlValidationResult.ContainsCredentialsOrQuery,
            OpenAiApiClient.validateBaseUrl("https://example.com/v1#frag")
        )
    }

    @Test
    fun testConnectionProbesModelsEndpointAndReportsAuthFailure() = runBlocking {
        var capturedRequest: Request? = null
        var responseCode = 200
        var responseBody = """{"data":[]}"""
        val httpClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                capturedRequest = chain.request()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(responseCode)
                    .message(if (responseCode == 200) "OK" else "Unauthorized")
                    .body(responseBody.toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()

        val client = OpenAiApiClient(httpClient = httpClient)
        val okResult = client.testConnection("https://api.example.com/v1", "sk-valid")
        assertTrue(okResult.isSuccess)
        assertEquals("GET", capturedRequest?.method)
        assertEquals("https://api.example.com/v1/models", capturedRequest?.url.toString())
        assertEquals("Bearer sk-valid", capturedRequest?.header("Authorization"))

        responseCode = 401
        responseBody = """{"error":{"message":"Invalid API key"}}"""
        val failResult = client.testConnection("https://api.example.com/v1/", "sk-bad")
        assertTrue(failResult.isFailure)
        val exception = failResult.exceptionOrNull() as? ApiHttpException
        assertNotNull(exception)
        assertEquals(401, exception!!.code)
        assertEquals("Invalid API key", exception.message)
    }

    @Test
    fun testConnectionValidatesModelListAndDistinguishesFailuresWithoutFallbackRequests() = runBlocking {
        suspend fun runWithSyntheticResponse(
            code: Int,
            contentType: String,
            body: String
        ): Pair<Result<Unit>, Int> {
            val calls = AtomicInteger()
            val httpClient = OkHttpClient.Builder()
                .addInterceptor(Interceptor { chain ->
                    calls.incrementAndGet()
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(code)
                        .message(if (code in 200..299) "OK" else "Error")
                        .body(body.toResponseBody(contentType.toMediaType()))
                        .build()
                })
                .build()
            val result = OpenAiApiClient(httpClient = httpClient)
                .testConnection("https://api.example.com/v1/", "sk-test")
            return result to calls.get()
        }

        for (validPayload in listOf(
            """{"object":"list","data":[{"id":"gpt-4o-mini"}]}""",
            """{"data":[{"id":"google/gemini-2.5-flash"}]}""",
            """{"data":[]}"""
        )) {
            val (result, callCount) = runWithSyntheticResponse(200, "application/json", validPayload)
            assertTrue("Expected success for $validPayload", result.isSuccess)
            assertEquals(1, callCount)
        }

        val (htmlResult, htmlCalls) = runWithSyntheticResponse(
            200,
            "text/html",
            "<!doctype html><html><body>Welcome</body></html>"
        )
        assertTrue(htmlResult.exceptionOrNull() is UnexpectedModelsResponseException)
        assertEquals(1, htmlCalls)

        for (unexpectedJson in listOf(
            """{"status":"ok"}""",
            """{"data":null}""",
            """{"data":[{}]}""",
            """{"data":[{"id":123}]}""",
            """{"data":[{"id":"   "}]}""",
            """[]""",
            ""
        )) {
            val (result, callCount) = runWithSyntheticResponse(200, "application/json", unexpectedJson)
            assertTrue(
                "Expected UnexpectedModelsResponseException for '$unexpectedJson'",
                result.exceptionOrNull() is UnexpectedModelsResponseException
            )
            assertEquals(1, callCount)
        }

        for (unsupportedCode in listOf(404, 405, 501)) {
            val (result, callCount) = runWithSyntheticResponse(
                unsupportedCode,
                "application/json",
                """{"error":{"message":"Not found"}}"""
            )
            val err = result.exceptionOrNull() as? UnsupportedModelsEndpointException
            assertNotNull("Expected UnsupportedModelsEndpointException for $unsupportedCode", err)
            assertEquals(unsupportedCode, err!!.code)
            assertEquals(1, callCount)
        }

        for (authCode in listOf(401, 403)) {
            val (result, callCount) = runWithSyntheticResponse(
                authCode,
                "application/json",
                """{"error":{"message":"Unauthorized"}}"""
            )
            val err = result.exceptionOrNull() as? ApiHttpException
            assertNotNull(err)
            assertFalse(err is UnsupportedModelsEndpointException)
            assertEquals(authCode, err!!.code)
            assertEquals(1, callCount)
        }

        val ioCalls = AtomicInteger()
        val ioClient = OpenAiApiClient(
            httpClient = OkHttpClient.Builder()
                .addInterceptor(Interceptor {
                    ioCalls.incrementAndGet()
                    throw IOException("Connection refused")
                })
                .build()
        )
        val ioResult = ioClient.testConnection("https://api.example.com/v1/", "sk-test")
        val ioErr = ioResult.exceptionOrNull()
        assertTrue(ioErr is IOException)
        assertFalse(ioErr is ApiHttpException)
        assertFalse(ioErr is UnexpectedModelsResponseException)
        assertEquals(1, ioCalls.get())
    }

    @Test
    fun testChatCompletionAcceptsCompleteAndOmittedFinishReasons() = runBlocking {
        val tempFile = File.createTempFile("meeting_complete_reason", ".m4a").apply {
            writeBytes(byteArrayOf(1, 2, 3, 4))
        }
        try {
            for (jsonPayload in listOf(
                """{"choices":[{"message":{"content":"Complete output"},"finish_reason":"stop"}]}""",
                """{"choices":[{"message":{"content":"Complete output"},"finish_reason":"STOP"}]}""",
                """{"choices":[{"message":{"content":"Complete output"},"finish_reason":"end_turn"}]}""",
                """{"choices":[{"message":{"content":"Complete output"},"finish_reason":null}]}""",
                """{"choices":[{"message":{"content":"Complete output"}}]}"""
            )) {
                val client = OpenAiApiClient(
                    httpClient = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
                        Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(jsonPayload.toResponseBody("application/json".toMediaType()))
                            .build()
                    }).build()
                )
                val protocolResult = client.generateFromText(
                    baseUrl = "https://api.example.com/v1/",
                    apiKey = "sk-test",
                    model = "gpt-4o-mini",
                    systemPrompt = "Summarize",
                    userText = "Meeting transcript"
                )
                assertEquals("Complete output", protocolResult.getOrNull())

                val audioResult = client.transcribeAudio(
                    baseUrl = "https://openrouter.ai/api/v1/",
                    apiKey = "sk-test",
                    model = "google/gemini-2.5-flash",
                    prompt = "Transcribe",
                    audioFile = tempFile,
                    transcriptionMode = TranscriptionMode.CHAT_COMPLETIONS
                )
                assertEquals("Complete output", audioResult.getOrNull())
            }
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun testChatCompletionRejectsIncompleteFinishReasons() = runBlocking {
        val tempFile = File.createTempFile("meeting_incomplete_reason", ".m4a").apply {
            writeBytes(byteArrayOf(1, 2, 3, 4))
        }
        try {
            for (reason in listOf("length", "content_filter", "max_tokens")) {
                val client = OpenAiApiClient(
                    httpClient = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
                        Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(
                                """{"choices":[{"message":{"content":"Partial truncated text"},"finish_reason":"$reason"}]}"""
                                    .toResponseBody("application/json".toMediaType())
                            )
                            .build()
                    }).build()
                )

                val protocolResult = client.generateFromText(
                    baseUrl = "https://api.example.com/v1/",
                    apiKey = "sk-test",
                    model = "gpt-4o-mini",
                    systemPrompt = "Summarize",
                    userText = "Meeting transcript"
                )
                val protocolError = protocolResult.exceptionOrNull() as? IncompleteCompletionException
                assertNotNull("Expected IncompleteCompletionException for $reason", protocolError)
                assertEquals(reason, protocolError!!.finishReason)

                val audioResult = client.transcribeAudio(
                    baseUrl = "https://openrouter.ai/api/v1/",
                    apiKey = "sk-test",
                    model = "google/gemini-2.5-flash",
                    prompt = "Transcribe",
                    audioFile = tempFile,
                    transcriptionMode = TranscriptionMode.CHAT_COMPLETIONS
                )
                val audioError = audioResult.exceptionOrNull() as? IncompleteCompletionException
                assertNotNull("Expected IncompleteCompletionException for chat audio $reason", audioError)
                assertEquals(reason, audioError!!.finishReason)
            }
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun testParseErrorBoundsLongStructuredMessagesAndOmitsRawResponseBodies() = runBlocking {
        val rawBodySecret = "RAW_HTML_OR_JSON_SECRET"
        fun clientForMode(mode: String): OpenAiApiClient {
            val httpClient = OkHttpClient.Builder()
                .addInterceptor(Interceptor { chain ->
                    val body = when (mode) {
                        "raw-html" -> "<html><body>$rawBodySecret${"A".repeat(25_000)}</body></html>"
                        "raw-json" -> """{"detail":"$rawBodySecret${"B".repeat(25_000)}"}"""
                        else -> """{"error":{"message":"  Line 1\n\tLine 2 ${"C".repeat(1_000)}"}}"""
                    }
                    val mediaType = if (mode == "raw-html") "text/html" else "application/json"
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(502)
                        .message("Bad Gateway")
                        .body(body.toResponseBody(mediaType.toMediaType()))
                        .build()
                })
                .build()
            return OpenAiApiClient(httpClient = httpClient)
        }

        val rawJsonFail = clientForMode("raw-json").generateFromText(
            baseUrl = "https://api.example.com/v1/",
            apiKey = "sk-test",
            model = "gpt-4o-mini",
            systemPrompt = "Prompt",
            userText = "Transcript"
        ).exceptionOrNull() as? ApiHttpException
        assertNotNull(rawJsonFail)
        assertEquals("HTTP 502: Bad Gateway", rawJsonFail!!.message)
        assertFalse(rawJsonFail.message!!.contains(rawBodySecret))

        val rawHtmlFail = clientForMode("raw-html").generateFromText(
            baseUrl = "https://api.example.com/v1/",
            apiKey = "sk-test",
            model = "gpt-4o-mini",
            systemPrompt = "Prompt",
            userText = "Transcript"
        ).exceptionOrNull() as? ApiHttpException
        assertNotNull(rawHtmlFail)
        assertEquals("HTTP 502: Bad Gateway", rawHtmlFail!!.message)
        assertFalse(rawHtmlFail.message!!.contains(rawBodySecret))

        val longStructuredFail = clientForMode("long-structured").generateFromText(
            baseUrl = "https://api.example.com/v1/",
            apiKey = "sk-test",
            model = "gpt-4o-mini",
            systemPrompt = "Prompt",
            userText = "Transcript"
        ).exceptionOrNull() as? ApiHttpException
        assertNotNull(longStructuredFail)
        assertTrue(longStructuredFail!!.message!!.length <= OpenAiApiClient.MAX_API_ERROR_MESSAGE_CHARS)
        assertTrue(longStructuredFail.message!!.startsWith("Line 1 Line 2 "))
        assertTrue(longStructuredFail.message!!.endsWith("…"))
    }

    @Test
    fun coroutineCancellationAbortsHttpCallBeforeHeadersDuringBodyAndDuringUpload() = runBlocking {
        // 1. Cancel before response headers arrive (protocol generation)
        run {
            val requestReceived = CompletableDeferred<Unit>()
            val releaseServer = CountDownLatch(1)
            val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
            val serverThread = thread(isDaemon = true) {
                runCatching {
                    server.accept().use { socket ->
                        val reader = socket.getInputStream().bufferedReader()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        requestReceived.complete(Unit)
                        releaseServer.await(5, TimeUnit.SECONDS)
                    }
                }
            }
            val okHttp = OkHttpClient()
            val client = OpenAiApiClient(httpClient = okHttp)
            try {
                val job = async(Dispatchers.Default) {
                    client.generateFromText(
                        baseUrl = "http://127.0.0.1:${server.localPort}/v1/",
                        apiKey = "sk-test",
                        model = "gpt-4o-mini",
                        systemPrompt = "Prompt",
                        userText = "Transcript"
                    )
                }
                withTimeout(5_000) { requestReceived.await() }
                job.cancel()
                val thrown = runCatching { withTimeout(5_000) { job.await() } }.exceptionOrNull()
                assertTrue("Expected CancellationException, got $thrown", thrown is CancellationException)
                withTimeout(2_000) {
                    while (okHttp.dispatcher.runningCallsCount() + okHttp.dispatcher.queuedCallsCount() > 0) {
                        delay(10)
                    }
                }
                assertEquals(0, okHttp.dispatcher.runningCallsCount() + okHttp.dispatcher.queuedCallsCount())
            } finally {
                releaseServer.countDown()
                server.close()
                serverThread.join(2_000)
                okHttp.dispatcher.executorService.shutdown()
                okHttp.connectionPool.evictAll()
            }
        }

        // 2. Cancel while reading a streaming response body (testConnection)
        run {
            val headersFlushed = CompletableDeferred<Unit>()
            val releaseBody = CountDownLatch(1)
            val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
            val serverThread = thread(isDaemon = true) {
                runCatching {
                    server.accept().use { socket ->
                        val reader = socket.getInputStream().bufferedReader()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val out = socket.getOutputStream()
                        out.write(
                            ("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n" +
                                "Content-Length: 100\r\n\r\n{\"data\":[{\"id\":\"")
                                .toByteArray(Charsets.US_ASCII)
                        )
                        out.flush()
                        headersFlushed.complete(Unit)
                        releaseBody.await(5, TimeUnit.SECONDS)
                    }
                }
            }
            val okHttp = OkHttpClient()
            val client = OpenAiApiClient(httpClient = okHttp)
            try {
                val job = async(Dispatchers.Default) {
                    client.testConnection(
                        baseUrl = "http://127.0.0.1:${server.localPort}/v1/",
                        apiKey = "sk-test"
                    )
                }
                withTimeout(5_000) { headersFlushed.await() }
                job.cancel()
                val thrown = runCatching { withTimeout(5_000) { job.await() } }.exceptionOrNull()
                assertTrue("Expected CancellationException, got $thrown", thrown is CancellationException)
            } finally {
                releaseBody.countDown()
                server.close()
                serverThread.join(2_000)
                okHttp.dispatcher.executorService.shutdown()
                okHttp.connectionPool.evictAll()
            }
        }

        // 3. Cancel while uploading audio (transcribeAudio) + normal completion control
        run {
            val uploadStarted = CompletableDeferred<Unit>()
            val releaseUpload = CountDownLatch(1)
            val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
            val serverThread = thread(isDaemon = true) {
                runCatching {
                    server.accept().use { socket ->
                        val input = socket.getInputStream()
                        val buf = ByteArray(256)
                        if (input.read(buf) > 0) {
                            uploadStarted.complete(Unit)
                        }
                        // Stop draining so client stays stalled on upload / response
                        releaseUpload.await(5, TimeUnit.SECONDS)
                    }
                }
            }
            val audioFile = File.createTempFile("cancel_upload_", ".m4a").apply {
                writeBytes(ByteArray(256 * 1024) { 0x11 })
            }
            val okHttp = OkHttpClient()
            val client = OpenAiApiClient(httpClient = okHttp)
            try {
                val job = async(Dispatchers.Default) {
                    client.transcribeAudio(
                        baseUrl = "http://127.0.0.1:${server.localPort}/v1/",
                        apiKey = "sk-test",
                        model = "gpt-4o-mini-transcribe",
                        prompt = "Transcribe",
                        audioFile = audioFile,
                        transcriptionMode = TranscriptionMode.AUDIO_TRANSCRIPTIONS
                    )
                }
                withTimeout(5_000) { uploadStarted.await() }
                job.cancel()
                val thrown = runCatching { withTimeout(5_000) { job.await() } }.exceptionOrNull()
                assertTrue("Expected CancellationException, got $thrown", thrown is CancellationException)
            } finally {
                releaseUpload.countDown()
                server.close()
                serverThread.join(2_000)
                audioFile.delete()
                okHttp.dispatcher.executorService.shutdown()
                okHttp.connectionPool.evictAll()
            }
        }

        // 4. Normal loopback completion with suspendCancellableCoroutine transport
        run {
            val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
            val body = """{"choices":[{"message":{"content":"Loopback summary"}}]}"""
            val serverThread = thread(isDaemon = true) {
                runCatching {
                    server.accept().use { socket ->
                        val input = socket.getInputStream()
                        val reader = input.bufferedReader()
                        var contentLength = 0
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.startsWith("Content-Length:", ignoreCase = true)) {
                                contentLength = line.substringAfter(':').trim().toIntOrNull() ?: 0
                            }
                            if (line.isEmpty()) break
                        }
                        repeat(contentLength) { reader.read() }
                        val response = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n" +
                            "Content-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"
                        socket.getOutputStream().write(response.toByteArray(Charsets.UTF_8))
                        socket.getOutputStream().flush()
                    }
                }
            }
            val okHttp = OkHttpClient()
            val client = OpenAiApiClient(httpClient = okHttp)
            try {
                val result = withTimeout(5_000) {
                    client.generateFromText(
                        baseUrl = "http://127.0.0.1:${server.localPort}/v1/",
                        apiKey = "sk-test",
                        model = "gpt-4o-mini",
                        systemPrompt = "Prompt",
                        userText = "Transcript"
                    )
                }
                assertEquals("Loopback summary", result.getOrNull())
            } finally {
                server.close()
                serverThread.join(2_000)
                okHttp.dispatcher.executorService.shutdown()
                okHttp.connectionPool.evictAll()
            }
        }
    }

    @Test
    fun testBlankAndMalformed2xxResponsesAreDistinguishedByRoute() = runBlocking {
        val tempFile = File.createTempFile("meeting_blank_malformed", ".m4a").apply {
            writeBytes(byteArrayOf(1, 2, 3, 4))
        }
        fun clientWithBody(jsonBody: String): OpenAiApiClient = OpenAiApiClient(
            httpClient = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(jsonBody.toResponseBody("application/json".toMediaType()))
                    .build()
            }).build()
        )

        try {
            // Blank transcription passes through as "" for both multipart and chat-audio
            for (blankTextJson in listOf("""{"text":""}""", """{"text":"   "}""")) {
                val res = clientWithBody(blankTextJson).transcribeAudio(
                    baseUrl = "https://api.openai.com/v1/",
                    apiKey = "sk-test",
                    model = SettingsRepository.DEFAULT_TRANSCRIPTION_MODEL,
                    prompt = "",
                    audioFile = tempFile,
                    transcriptionMode = TranscriptionMode.AUDIO_TRANSCRIPTIONS
                )
                assertEquals("", res.getOrNull())
            }

            val blankChatAudio = clientWithBody("""{"choices":[{"message":{"content":"  "},"finish_reason":"stop"}]}""")
                .transcribeAudio(
                    baseUrl = "https://openrouter.ai/api/v1/",
                    apiKey = "sk-test",
                    model = "google/gemini-2.5-flash",
                    prompt = "Transcribe",
                    audioFile = tempFile,
                    transcriptionMode = TranscriptionMode.CHAT_COMPLETIONS
                )
            assertEquals("", blankChatAudio.getOrNull())

            // Blank text-protocol completion fails with EmptyAiResponseException (not IOException)
            val blankProtocol = clientWithBody("""{"choices":[{"message":{"content":"   "},"finish_reason":"stop"}]}""")
                .generateFromText(
                    baseUrl = "https://api.openai.com/v1/",
                    apiKey = "sk-test",
                    model = SettingsRepository.DEFAULT_PROTOCOL_MODEL,
                    systemPrompt = "Summarize",
                    userText = "Meeting transcript"
                )
            assertTrue(blankProtocol.exceptionOrNull() is EmptyAiResponseException)

            // Missing fields / error envelopes / empty choices fail with MalformedAiResponseException
            for (malformedTranscription in listOf("""{}""", """{"error":{"message":"quota"}}""")) {
                val res = clientWithBody(malformedTranscription).transcribeAudio(
                    baseUrl = "https://api.openai.com/v1/",
                    apiKey = "sk-test",
                    model = SettingsRepository.DEFAULT_TRANSCRIPTION_MODEL,
                    prompt = "",
                    audioFile = tempFile,
                    transcriptionMode = TranscriptionMode.AUDIO_TRANSCRIPTIONS
                )
                assertTrue(res.exceptionOrNull() is MalformedAiResponseException)
            }

            for (malformedChat in listOf(
                """{"choices":[]}""",
                """{"choices":[{"message":{},"finish_reason":"stop"}]}""",
                """{"error":{"message":"upstream error"}}"""
            )) {
                val audioRes = clientWithBody(malformedChat).transcribeAudio(
                    baseUrl = "https://openrouter.ai/api/v1/",
                    apiKey = "sk-test",
                    model = "google/gemini-2.5-flash",
                    prompt = "Transcribe",
                    audioFile = tempFile,
                    transcriptionMode = TranscriptionMode.CHAT_COMPLETIONS
                )
                assertTrue(audioRes.exceptionOrNull() is MalformedAiResponseException)

                val protocolRes = clientWithBody(malformedChat).generateFromText(
                    baseUrl = "https://api.openai.com/v1/",
                    apiKey = "sk-test",
                    model = SettingsRepository.DEFAULT_PROTOCOL_MODEL,
                    systemPrompt = "Summarize",
                    userText = "Transcript"
                )
                assertTrue(protocolRes.exceptionOrNull() is MalformedAiResponseException)
            }
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun testConnectionReusesPoolAndDispatcherWithBoundedTimeouts() {
        val apiClient = OpenAiApiClient()

        assertSame(apiClient.mainHttpClient.connectionPool, apiClient.testConnectionClient.connectionPool)
        assertSame(apiClient.mainHttpClient.dispatcher, apiClient.testConnectionClient.dispatcher)

        assertEquals(60_000, apiClient.mainHttpClient.connectTimeoutMillis)
        assertEquals(300_000, apiClient.mainHttpClient.readTimeoutMillis)
        assertEquals(120_000, apiClient.mainHttpClient.writeTimeoutMillis)
        assertEquals(0, apiClient.mainHttpClient.callTimeoutMillis)

        assertEquals(15_000, apiClient.testConnectionClient.connectTimeoutMillis)
        assertEquals(15_000, apiClient.testConnectionClient.readTimeoutMillis)
        assertEquals(15_000, apiClient.testConnectionClient.writeTimeoutMillis)
        assertEquals(15_000, apiClient.testConnectionClient.callTimeoutMillis)
    }

    @Test
    fun slowModelsBodyTimesOutWithinCallBudgetWithoutChangingUploadTimeouts() = runBlocking {
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val serverThread = thread(isDaemon = true) {
            runCatching {
                server.accept().use { socket ->
                    val input = socket.getInputStream().bufferedReader()
                    while (true) {
                        val line = input.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    val out = socket.getOutputStream()
                    val header = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nTransfer-Encoding: chunked\r\n\r\n"
                    out.write(header.toByteArray())
                    out.flush()
                    val chunks = listOf("{\"data\":[", "{\"id\":\"", "gpt-4o", "\"}]}")
                    repeat(14) { idx ->
                        val chunk = if (idx < chunks.size) chunks[idx] else " "
                        val bytes = chunk.toByteArray()
                        val frame = "${Integer.toHexString(bytes.size)}\r\n"
                        out.write(frame.toByteArray())
                        out.write(bytes)
                        out.write("\r\n".toByteArray())
                        out.flush()
                        Thread.sleep(250)
                    }
                    out.write("0\r\n\r\n".toByteArray())
                    out.flush()
                }
            }
        }

        try {
            val apiClient = OpenAiApiClient(testConnectionTimeoutSeconds = 1L)
            assertEquals(60_000, apiClient.mainHttpClient.connectTimeoutMillis)
            assertEquals(300_000, apiClient.mainHttpClient.readTimeoutMillis)
            assertEquals(120_000, apiClient.mainHttpClient.writeTimeoutMillis)
            assertEquals(0, apiClient.mainHttpClient.callTimeoutMillis)
            assertEquals(1_000, apiClient.testConnectionClient.callTimeoutMillis)

            val startedNs = System.nanoTime()
            val result = apiClient.testConnection(
                baseUrl = "http://127.0.0.1:${server.localPort}/v1/",
                apiKey = "sk-test"
            )
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNs)

            assertTrue("Expected timeout failure, got $result", result.isFailure)
            val error = result.exceptionOrNull()
            assertTrue("Expected InterruptedIOException, got $error", error is InterruptedIOException)
            assertTrue("Expected timeout under 2500ms, took ${elapsedMs}ms", elapsedMs < 2_500L)
        } finally {
            server.close()
            serverThread.join(1_000)
        }
    }

    @Test
    fun trimsOuterWhitespaceConsistentlyAcrossAllFourRoutes() = runBlocking {
        val capturedAuthHeaders = mutableListOf<Pair<String, String?>>()
        val apiClient = OpenAiApiClient(
            httpClient = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
                val req = chain.request()
                capturedAuthHeaders += req.url.encodedPath to req.header("Authorization")
                val body = when {
                    req.url.encodedPath.endsWith("/models") -> """{"data":[{"id":"gpt-4o"}]}"""
                    req.url.encodedPath.endsWith("/audio/transcriptions") -> """{"text":"hello"}"""
                    else -> """{"choices":[{"message":{"content":"ok"},"finish_reason":"stop"}]}"""
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }).build()
        )
        val audioFile = File.createTempFile("trim-auth-", ".m4a").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val paddedKey = "  \tsk-test-key\n "

        try {
            assertTrue(
                apiClient.transcribeAudio(
                    baseUrl = "https://api.openai.com/v1/",
                    apiKey = paddedKey,
                    model = SettingsRepository.DEFAULT_TRANSCRIPTION_MODEL,
                    prompt = "",
                    audioFile = audioFile,
                    transcriptionMode = TranscriptionMode.AUDIO_TRANSCRIPTIONS
                ).isSuccess
            )
            assertTrue(
                apiClient.transcribeAudio(
                    baseUrl = "https://openrouter.ai/api/v1/",
                    apiKey = paddedKey,
                    model = "google/gemini-2.5-flash",
                    prompt = "Transcribe",
                    audioFile = audioFile,
                    transcriptionMode = TranscriptionMode.CHAT_COMPLETIONS
                ).isSuccess
            )
            assertTrue(
                apiClient.generateFromText(
                    baseUrl = "https://api.openai.com/v1/",
                    apiKey = paddedKey,
                    model = SettingsRepository.DEFAULT_PROTOCOL_MODEL,
                    systemPrompt = "Summarize",
                    userText = "Transcript"
                ).isSuccess
            )
            assertTrue(
                apiClient.testConnection(
                    baseUrl = "https://api.openai.com/v1/",
                    apiKey = paddedKey
                ).isSuccess
            )

            assertEquals(4, capturedAuthHeaders.size)
            capturedAuthHeaders.forEach { (path, auth) ->
                assertEquals("Unexpected header for $path", "Bearer sk-test-key", auth)
            }
        } finally {
            audioFile.delete()
        }
    }

    @Test
    fun invalidApiKeyCharactersFailWithoutNetworkCallsOrSecretLeakAcrossAllRoutes() = runBlocking {
        val calls = AtomicInteger()
        val apiClient = OpenAiApiClient(
            httpClient = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
                calls.incrementAndGet()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("{}".toResponseBody("application/json".toMediaType()))
                    .build()
            }).build()
        )
        val audioFile = File.createTempFile("invalid-key-", ".m4a").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val invalidKeys = listOf(
            "sk-secret\u200Bkey",
            "\u200Bsk-secret",
            "sk-secret\u00A0key",
            "sk-secret\nnext",
            "sk-secret withspace"
        )

        fun assertInvalidKeyError(result: Result<*>, rawKey: String) {
            val error = result.exceptionOrNull()
            assertTrue("Expected InvalidApiKeyException, got $error", error is InvalidApiKeyException)
            val message = error?.message ?: ""
            assertFalse("Error leaked key marker", message.contains("sk-secret"))
            assertFalse("Error leaked raw key", message.contains(rawKey))
            assertNull("Unexpected cause could leak raw OkHttp header error", error?.cause)
        }

        try {
            for (badKey in invalidKeys) {
                assertInvalidKeyError(
                    apiClient.transcribeAudio(
                        baseUrl = "https://api.openai.com/v1/",
                        apiKey = badKey,
                        model = SettingsRepository.DEFAULT_TRANSCRIPTION_MODEL,
                        prompt = "",
                        audioFile = audioFile,
                        transcriptionMode = TranscriptionMode.AUDIO_TRANSCRIPTIONS
                    ),
                    badKey
                )
                assertInvalidKeyError(
                    apiClient.transcribeAudio(
                        baseUrl = "https://openrouter.ai/api/v1/",
                        apiKey = badKey,
                        model = "google/gemini-2.5-flash",
                        prompt = "Transcribe",
                        audioFile = audioFile,
                        transcriptionMode = TranscriptionMode.CHAT_COMPLETIONS
                    ),
                    badKey
                )
                assertInvalidKeyError(
                    apiClient.generateFromText(
                        baseUrl = "https://api.openai.com/v1/",
                        apiKey = badKey,
                        model = SettingsRepository.DEFAULT_PROTOCOL_MODEL,
                        systemPrompt = "Summarize",
                        userText = "Transcript"
                    ),
                    badKey
                )
                assertInvalidKeyError(
                    apiClient.testConnection(
                        baseUrl = "https://api.openai.com/v1/",
                        apiKey = badKey
                    ),
                    badKey
                )
            }
            assertEquals(0, calls.get())
        } finally {
            audioFile.delete()
        }
    }

    @Test
    fun queuedConnectionTestTimesOutWithoutRunningWhenAllHostSlotsAreHeld() = runBlocking {
        val maxPerHost = 5
        val backgroundEntered = CountDownLatch(maxPerHost)
        val releaseBackground = CountDownLatch(1)
        val modelsInterceptorCalls = AtomicInteger(0)

        val sharedClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                if (req.url.encodedPath.endsWith("/models")) {
                    modelsInterceptorCalls.incrementAndGet()
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("""{"data":[{"id":"gpt-4o"}]}""".toResponseBody("application/json".toMediaType()))
                        .build()
                } else {
                    backgroundEntered.countDown()
                    check(releaseBackground.await(10, TimeUnit.SECONDS)) { "Timed out waiting to release background slots" }
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(
                            """{"choices":[{"message":{"content":"background ok"},"finish_reason":"stop"}]}"""
                                .toResponseBody("application/json".toMediaType())
                        )
                        .build()
                }
            })
            .build()

        val apiClient = OpenAiApiClient(
            testConnectionTimeoutSeconds = 1L,
            httpClient = sharedClient
        )

        val backgroundJobs = List(maxPerHost) { idx ->
            async(Dispatchers.IO) {
                apiClient.generateFromText(
                    baseUrl = "https://busy.example.com/v1/",
                    apiKey = "sk-test",
                    model = "gpt-4o-mini",
                    systemPrompt = "Summarize",
                    userText = "Meeting $idx"
                )
            }
        }

        try {
            assertTrue(backgroundEntered.await(5, TimeUnit.SECONDS))

            val startedNs = System.nanoTime()
            val timeoutResult = apiClient.testConnection(
                baseUrl = "https://busy.example.com/v1/",
                apiKey = "sk-test"
            )
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNs)

            assertTrue("Expected queued connection test to fail on timeout, got $timeoutResult", timeoutResult.isFailure)
            val error = timeoutResult.exceptionOrNull()
            assertTrue("Expected SocketTimeoutException, got $error", error is SocketTimeoutException)
            assertTrue("Expected timeout within 2500ms, took ${elapsedMs}ms", elapsedMs < 2_500L)
            assertEquals(0, modelsInterceptorCalls.get())
        } finally {
            releaseBackground.countDown()
        }

        // All unrelated background calls complete normally and the timed-out queued call never runs.
        val backgroundResults = backgroundJobs.map { it.await() }
        assertTrue(backgroundResults.all { it.isSuccess })
        delay(100)
        assertEquals(0, modelsInterceptorCalls.get())

        // Once slots are free, a prompt connection test succeeds normally.
        val followUp = apiClient.testConnection(
            baseUrl = "https://busy.example.com/v1/",
            apiKey = "sk-test"
        )
        assertTrue("Expected follow-up connection test to succeed, got $followUp", followUp.isSuccess)
        assertEquals(1, modelsInterceptorCalls.get())
    }

    @Test
    fun parentCancellationDuringQueuedConnectionTestPropagatesAndCancelsQueuedCall() = runBlocking {
        val maxPerHost = 5
        val backgroundEntered = CountDownLatch(maxPerHost)
        val releaseBackground = CountDownLatch(1)
        val modelsInterceptorCalls = AtomicInteger(0)

        val sharedClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                if (req.url.encodedPath.endsWith("/models")) {
                    modelsInterceptorCalls.incrementAndGet()
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("""{"data":[{"id":"gpt-4o"}]}""".toResponseBody("application/json".toMediaType()))
                        .build()
                } else {
                    backgroundEntered.countDown()
                    check(releaseBackground.await(10, TimeUnit.SECONDS))
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(
                            """{"choices":[{"message":{"content":"ok"},"finish_reason":"stop"}]}"""
                                .toResponseBody("application/json".toMediaType())
                        )
                        .build()
                }
            })
            .build()

        val apiClient = OpenAiApiClient(
            testConnectionTimeoutSeconds = 15L,
            httpClient = sharedClient
        )

        val backgroundJobs = List(maxPerHost) { idx ->
            async(Dispatchers.IO) {
                apiClient.generateFromText(
                    baseUrl = "https://cancel.example.com/v1/",
                    apiKey = "sk-test",
                    model = "gpt-4o-mini",
                    systemPrompt = "Summarize",
                    userText = "Meeting $idx"
                )
            }
        }

        var caughtCancellation = false
        try {
            assertTrue(backgroundEntered.await(5, TimeUnit.SECONDS))
            val testJob = async(Dispatchers.IO) {
                try {
                    apiClient.testConnection(
                        baseUrl = "https://cancel.example.com/v1/",
                        apiKey = "sk-test"
                    )
                } catch (e: CancellationException) {
                    caughtCancellation = true
                    throw e
                }
            }
            delay(100)
            testJob.cancel()
            testJob.join()
            assertTrue("Expected parent CancellationException to propagate", caughtCancellation)
        } finally {
            releaseBackground.countDown()
        }

        assertTrue(backgroundJobs.all { it.await().isSuccess })
        delay(100)
        assertEquals(0, modelsInterceptorCalls.get())
    }
}
