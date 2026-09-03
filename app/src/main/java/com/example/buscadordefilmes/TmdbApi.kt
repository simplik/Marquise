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

data class TmdbGenreListResponse(val genres: List<TmdbGenre>)

data class TmdbCredits(val crew: List<TmdbCrewMember>?)

data class TmdbCrewMember(val name: String, val job: String)

data class TmdbPersonSearchResponse(val results: List<TmdbPersonSummary>)

data class TmdbPersonSummary(val id: Int, val name: String, val known_for_department: String?)

data class TmdbPersonDetails(
    val id: Int,
    val name: String,
    val biography: String?,
    val profile_path: String?,
    val known_for_department: String?,
    val birthday: String?,
    val place_of_birth: String?,
)

data class TmdbPersonCreditsResponse(val crew: List<TmdbCrewCreditMovie>?)

data class TmdbCrewCreditMovie(
    val id: Int,
    val title: String,
    val release_date: String?,
    val poster_path: String?,
    val overview: String?,
    val job: String?,
)

data class TmdbWatchProvidersResponse(
    val id: Int,
    val results: Map<String, TmdbCountryProviders>?,
)

data class TmdbCountryProviders(
    val link: String?,
    val flatrate: List<TmdbProvider>?, // streaming por assinatura (Netflix, Prime Video, etc.)
    val rent: List<TmdbProvider>?,
    val buy: List<TmdbProvider>?,
)

data class TmdbProvider(
    val provider_id: Int,
    val provider_name: String,
    val logo_path: String?,
)

/**
 * Constrói a URL do logo de uma plataforma de streaming a partir do logo_path retornado pela TMDb.
 */
fun tmdbProviderLogoUrl(logoPath: String?, width: String = "w92"): String? {
    if (logoPath.isNullOrBlank()) return null
    return "https://image.tmdb.org/t/p/$width$logoPath"
}

/**
 * Constrói a URL da foto de perfil de uma pessoa (ator, diretor, etc.) a partir do profile_path.
 */
fun tmdbProfileUrl(profilePath: String?, width: String = "w185"): String? {
    if (profilePath.isNullOrBlank()) return null
    return "https://image.tmdb.org/t/p/$width$profilePath"
}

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

    // Recomendações da própria TMDb para um filme (leva em conta gênero, elenco e equipe).
    @GET("movie/{id}/recommendations")
    suspend fun getRecommendations(
        @Path("id") id: Int,
        @Query("language") language: String = "pt-BR",
    ): TmdbSearchResponse

    @GET("genre/movie/list")
    suspend fun getGenres(
        @Query("language") language: String = "pt-BR",
    ): TmdbGenreListResponse

    @GET("discover/movie")
    suspend fun discoverByGenre(
        @Query("with_genres") genreId: Int,
        @Query("language") language: String = "pt-BR",
        @Query("sort_by") sortBy: String = "popularity.desc",
    ): TmdbSearchResponse

    @GET("search/person")
    suspend fun searchPerson(
        @Query("query") query: String,
        @Query("language") language: String = "pt-BR",
    ): TmdbPersonSearchResponse

    @GET("person/{id}")
    suspend fun getPersonDetails(
        @Path("id") id: Int,
        @Query("language") language: String = "pt-BR",
    ): TmdbPersonDetails

    @GET("person/{id}/movie_credits")
    suspend fun getPersonMovieCredits(
        @Path("id") id: Int,
        @Query("language") language: String = "pt-BR",
    ): TmdbPersonCreditsResponse

    // Onde assistir (dados do JustWatch, via TMDb): streaming, aluguel e compra por país.
    @GET("movie/{id}/watch/providers")
    suspend fun getWatchProviders(
        @Path("id") id: Int,
    ): TmdbWatchProvidersResponse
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
