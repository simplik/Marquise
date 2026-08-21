package com.example.buscadordefilmes

import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.GET
import retrofit2.http.Path
import retrofit2.http.Query

/* ---------------------------------------------------------
   MODELOS DE DADOS DA TMDb (The Movie Database)
--------------------------------------------------------- */

data class TmdbSearchResponse(
    val page: Int,
    val results: List<TmdbMovieSummary>,
)

data class TmdbMovieSummary(
    val id: Int,
    val title: String,
    val release_date: String?,
    val poster_path: String?,
    val overview: String?,
)

data class TmdbMovieDetails(
    val id: Int,
    val title: String,
    val release_date: String?,
    val poster_path: String?,
    val overview: String?,
    val genres: List<TmdbGenre>?,
    val credits: TmdbCredits?,
)

data class TmdbGenre(val id: Int, val name: String)

data class TmdbCredits(val crew: List<TmdbCrewMember>?)

data class TmdbCrewMember(val name: String, val job: String)

/**
 * Constrói a URL completa do pôster a partir do poster_path retornado pela TMDb.
 * Retorna null se o filme não tiver pôster cadastrado.
 */
fun tmdbPosterUrl(posterPath: String?, width: String = "w500"): String? {
    if (posterPath.isNullOrBlank()) return null
    return "https://image.tmdb.org/t/p/$width$posterPath"
}

/* ---------------------------------------------------------
   SERVIÇO (endpoints usados)
--------------------------------------------------------- */

interface TmdbApiService {

    @GET("search/movie")
    suspend fun searchMovies(
        @Query("query") query: String,
        @Query("language") language: String = "pt-BR",
        @Query("include_adult") includeAdult: Boolean = false,
    ): TmdbSearchResponse

    @GET("movie/{id}")
    suspend fun getMovieDetails(
        @Path("id") id: Int,
        @Query("language") language: String = "pt-BR",
        @Query("append_to_response") append: String = "credits",
    ): TmdbMovieDetails
}

/* ---------------------------------------------------------
   CLIENTE HTTP — injeta o token de leitura em toda requisição
--------------------------------------------------------- */

object TmdbClient {

    private val authInterceptor = Interceptor { chain ->
        val request = chain.request().newBuilder()
            .addHeader("Authorization", "Bearer ${BuildConfig.TMDB_READ_TOKEN}")
            .addHeader("accept", "application/json")
            .build()
        chain.proceed(request)
    }

    private val loggingInterceptor = HttpLoggingInterceptor().apply {
        level = HttpLoggingInterceptor.Level.BASIC
    }

    private val okHttpClient = OkHttpClient.Builder()
        .addInterceptor(authInterceptor)
        .addInterceptor(loggingInterceptor)
        .build()

    val api: TmdbApiService by lazy {
        Retrofit.Builder()
            .baseUrl("https://api.themoviedb.org/3/")
            .client(okHttpClient)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(TmdbApiService::class.java)
    }
}
