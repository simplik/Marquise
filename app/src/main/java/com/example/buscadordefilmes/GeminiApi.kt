package com.example.buscadordefilmes

import okhttp3.Interceptor
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.Body
import retrofit2.http.Headers
import retrofit2.http.POST

/* ---------------------------------------------------------
   MODELOS DA API DO GEMINI (Google AI Studio — camada gratuita)
--------------------------------------------------------- */

data class GeminiPart(val text: String)
data class GeminiContent(val parts: List<GeminiPart>, val role: String? = null)
data class GeminiGenerationConfig(val responseMimeType: String = "application/json")

data class GeminiRequest(
    val contents: List<GeminiContent>,
    val systemInstruction: GeminiContent? = null,
    val generationConfig: GeminiGenerationConfig? = null,
)

data class GeminiCandidate(val content: GeminiContent?)
data class GeminiResponse(val candidates: List<GeminiCandidate>?)

/** Um palpite de filme sugerido pela IA a partir da descrição do usuário. */
data class AiMovieGuess(val title: String, val year: Int?, val reason: String?)

interface GeminiApiService {
    @Headers("content-type: application/json")
    @POST("v1beta/models/gemini-3.7-flash:generateContent")
    suspend fun generateContent(@Body request: GeminiRequest): GeminiResponse
}

object GeminiClient {

    private val authInterceptor = Interceptor { chain ->
        val request = chain.request().newBuilder()
            .addHeader("x-goog-api-key", BuildConfig.GEMINI_API_KEY)
            .build()
        chain.proceed(request)
    }

    private val okHttpClient = OkHttpClient.Builder()
        .addInterceptor(authInterceptor)
        .build()

    val api: GeminiApiService by lazy {
        Retrofit.Builder()
            .baseUrl("https://generativelanguage.googleapis.com/")
            .client(okHttpClient)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(GeminiApiService::class.java)
    }
}