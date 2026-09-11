package com.example.buscadordefilmes

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.ThumbDown
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.google.firebase.auth.ktx.auth
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.ktx.firestore
import com.google.firebase.ktx.Firebase
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.text.SimpleDateFormat
import java.util.*
import kotlin.random.Random

/** Instâncias únicas do Firebase usadas no app inteiro. */
object FirebaseServices {
    val auth by lazy { Firebase.auth }
    val db by lazy { Firebase.firestore }
}

/* ---------------------------------------------------------
   TEMA — paleta cinema (marquise dourada / platéia escura)
--------------------------------------------------------- */

val ColorBg = Color(0xFF14110F)
val ColorSurface = Color(0xFF1E1A16)
val ColorSurface2 = Color(0xFF241F19)
val ColorLine = Color(0xFF332920)
val ColorAccent = Color(0xFFE3B23C)
val ColorAccent2 = Color(0xFFC7442E)
val ColorText = Color(0xFFF2EDE4)
val ColorMuted = Color(0xFF9C948A)

val AvatarPalette = listOf(
    Color(0xFFC7442E), Color(0xFF3C7A5E), Color(0xFF3C6E97),
    Color(0xFF8A5A3C), Color(0xFF7A4E97), Color(0xFFB08A2E),
)

// Pares de cores usados como pôster "de reserva" quando o filme não tem imagem.
// A escolha do par é determinística a partir do nome do gênero (mesmo gênero = mesmo visual).
private val GradientPairs = listOf(
    Color(0xFF3C2A22) to Color(0xFFC7442E),
    Color(0xFF0F2436) to Color(0xFF3C6E97),
    Color(0xFF1E1E14) to Color(0xFFB08A2E),
    Color(0xFF3C3113) to Color(0xFFE3B23C),
    Color(0xFF1A0E0E) to Color(0xFF7A1C1C),
    Color(0xFF2A1E3C) to Color(0xFF7A4E97),
    Color(0xFF3C1E2A) to Color(0xFFC7442E),
    Color(0xFF241A0E) to Color(0xFF8A5A3C),
    Color(0xFF1C241C) to Color(0xFF3C7A5E),
    Color(0xFF1E1436) to Color(0xFF7A4E97),
)

fun posterGradient(genre: String): Brush {
    val index = if (genre.isBlank()) 0 else Math.abs(genre.hashCode()) % GradientPairs.size
    val (a, b) = GradientPairs[index]
    return Brush.linearGradient(listOf(a, b))
}

/* ---------------------------------------------------------
   MODELOS LOCAIS
--------------------------------------------------------- */

data class UserProfile(
    val id: String,
    val name: String,
    val email: String,
    val bio: String,
    val avatarColorIndex: Int,
)

/** Snapshot local de um filme da TMDb, guardado assim que alguém o abre pela primeira vez. */
data class LocalMovie(
    val tmdbId: Int,
    val title: String,
    val year: Int?,
    val genre: String,
    val director: String,
    val synopsis: String,
    val posterPath: String?,
)

data class Review(
    val id: String,
    val movieId: Int,
    val userId: String,
    val rating: Int,
    val comment: String,
    val createdAt: String,
)

enum class WatchStatus { WATCHED, WANT_TO_WATCH }

data class WatchEntry(
    val userId: String,
    val movieId: Int,
    val status: WatchStatus,
)

/** Um filme que o usuário já abriu pela busca, guardado pra ele achar de novo depois. */
data class SearchHistoryEntry(
    val movieId: Int,
    val title: String,
    val year: Int?,
    val posterPath: String?,
    val openedAt: Long,
)

/** Onde assistir esse filme no Brasil agora (dados do JustWatch, via TMDb). */
data class WatchProviderInfo(
    val link: String?,
    val flatrate: List<TmdbProvider>,
    val rent: List<TmdbProvider>,
    val buy: List<TmdbProvider>,
)

enum class VoteType { LIKE, DISLIKE }

data class ReviewVote(
    val reviewId: String,
    val userId: String,
    val vote: VoteType,
)

enum class SearchMode { TITLE, DIRECTOR, GENRE, DESCRIPTION_AI }

sealed class Screen {
    object Auth : Screen()
    object Home : Screen()
    object Search : Screen()
    data class MovieDetail(val movieId: Int) : Screen()
    data class Profile(val userId: String) : Screen()
    object Users : Screen()
    object EditProfile : Screen()
}

fun newId(prefix: String) = prefix + Random.nextInt(100000, 999999)
fun todayString(): String = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())
fun formatDate(iso: String): String {
    return try {
        val parts = iso.split("-")
        "${parts[2]}/${parts[1]}/${parts[0]}"
    } catch (e: Exception) {
        iso
    }
}

/* ---------------------------------------------------------
   VIEWMODEL
--------------------------------------------------------- */

class AppViewModel : ViewModel() {

    // Lista de perfis, mantida em sincronia em tempo real com o Firestore (coleção "users").
    val users = mutableStateListOf<UserProfile>()
    private var usersListener: ListenerRegistration? = null

    // Catálogo, reviews e status: sincronizados em tempo real com o Firestore.
    val movies = mutableStateListOf<LocalMovie>()
    val reviews = mutableStateListOf<Review>()
    val watchEntries = mutableStateListOf<WatchEntry>()
    val searchHistory = mutableStateListOf<SearchHistoryEntry>()
    val reviewVotes = mutableStateListOf<ReviewVote>()
    private var moviesListener: ListenerRegistration? = null
    private var reviewsListener: ListenerRegistration? = null
    private var watchListener: ListenerRegistration? = null
    private var historyListener: ListenerRegistration? = null
    private var votesListener: ListenerRegistration? = null

    var currentUserId by mutableStateOf<String?>(null)
    var screen by mutableStateOf<Screen>(Screen.Auth)
    var toast by mutableStateOf<String?>(null)
    var authLoading by mutableStateOf(false)

    init {
        // Reage a login/logout, inclusive quando o app abre com uma sessão já ativa.
        FirebaseServices.auth.addAuthStateListener { firebaseAuth ->
            val firebaseUser = firebaseAuth.currentUser
            if (firebaseUser != null) {
                currentUserId = firebaseUser.uid
                if (screen == Screen.Auth) screen = Screen.Home
                startUsersListener()
                startCatalogListeners()
            } else {
                currentUserId = null
                usersListener?.remove(); usersListener = null
                moviesListener?.remove(); moviesListener = null
                reviewsListener?.remove(); reviewsListener = null
                watchListener?.remove(); watchListener = null
                historyListener?.remove(); historyListener = null
                votesListener?.remove(); votesListener = null
                users.clear(); movies.clear(); reviews.clear(); watchEntries.clear(); searchHistory.clear(); reviewVotes.clear()
            }
        }
    }

    private fun startUsersListener() {
        if (usersListener != null) return
        usersListener = FirebaseServices.db.collection("users")
            .addSnapshotListener { snapshot, _ ->
                if (snapshot == null) return@addSnapshotListener
                users.clear()
                for (doc in snapshot.documents) {
                    users.add(
                        UserProfile(
                            id = doc.id,
                            name = doc.getString("name") ?: "",
                            email = doc.getString("email") ?: "",
                            bio = doc.getString("bio") ?: "",
                            avatarColorIndex = (doc.getLong("avatarColorIndex") ?: 0L).toInt(),
                        )
                    )
                }
            }
    }

    /** Mantém movies, reviews e watchEntries sempre espelhados com o Firestore, em tempo real. */
    private fun startCatalogListeners() {
        if (moviesListener == null) {
            moviesListener = FirebaseServices.db.collection("movies")
                .addSnapshotListener { snapshot, _ ->
                    if (snapshot == null) return@addSnapshotListener
                    movies.clear()
                    for (doc in snapshot.documents) {
                        val tmdbId = doc.id.toIntOrNull() ?: continue
                        movies.add(
                            LocalMovie(
                                tmdbId = tmdbId,
                                title = doc.getString("title") ?: "",
                                year = doc.getLong("year")?.toInt(),
                                genre = doc.getString("genre") ?: "Sem gênero",
                                director = doc.getString("director") ?: "Não informado",
                                synopsis = doc.getString("synopsis") ?: "",
                                posterPath = doc.getString("posterPath"),
                            )
                        )
                    }
                }
        }
        if (reviewsListener == null) {
            reviewsListener = FirebaseServices.db.collection("reviews")
                .addSnapshotListener { snapshot, _ ->
                    if (snapshot == null) return@addSnapshotListener
                    reviews.clear()
                    for (doc in snapshot.documents) {
                        val movieId = doc.getLong("movieId")?.toInt() ?: continue
                        reviews.add(
                            Review(
                                id = doc.id,
                                movieId = movieId,
                                userId = doc.getString("userId") ?: "",
                                rating = doc.getLong("rating")?.toInt() ?: 0,
                                comment = doc.getString("comment") ?: "",
                                createdAt = doc.getString("createdAt") ?: "",
                            )
                        )
                    }
                }
        }
        if (watchListener == null) {
            watchListener = FirebaseServices.db.collection("watchEntries")
                .addSnapshotListener { snapshot, _ ->
                    if (snapshot == null) return@addSnapshotListener
                    watchEntries.clear()
                    for (doc in snapshot.documents) {
                        val movieId = doc.getLong("movieId")?.toInt() ?: continue
                        val status = try {
                            WatchStatus.valueOf(doc.getString("status") ?: continue)
                        } catch (e: Exception) {
                            continue
                        }
                        watchEntries.add(WatchEntry(userId = doc.getString("userId") ?: "", movieId = movieId, status = status))
                    }
                }
        }
        if (votesListener == null) {
            votesListener = FirebaseServices.db.collection("reviewVotes")
                .addSnapshotListener { snapshot, _ ->
                    if (snapshot == null) return@addSnapshotListener
                    reviewVotes.clear()
                    for (doc in snapshot.documents) {
                        val vote = try {
                            VoteType.valueOf(doc.getString("vote") ?: continue)
                        } catch (e: Exception) {
                            continue
                        }
                        reviewVotes.add(
                            ReviewVote(
                                reviewId = doc.getString("reviewId") ?: continue,
                                userId = doc.getString("userId") ?: "",
                                vote = vote,
                            )
                        )
                    }
                }
        }
        if (historyListener == null) {
            val uid = currentUserId ?: return
            historyListener = FirebaseServices.db.collection("searchHistory")
                .whereEqualTo("userId", uid)
                .addSnapshotListener { snapshot, _ ->
                    if (snapshot == null) return@addSnapshotListener
                    searchHistory.clear()
                    for (doc in snapshot.documents) {
                        val movieId = doc.getLong("movieId")?.toInt() ?: continue
                        searchHistory.add(
                            SearchHistoryEntry(
                                movieId = movieId,
                                title = doc.getString("title") ?: "",
                                year = doc.getLong("year")?.toInt(),
                                posterPath = doc.getString("posterPath"),
                                openedAt = doc.getLong("openedAt") ?: 0L,
                            )
                        )
                    }
                    searchHistory.sortByDescending { it.openedAt }
                }
        }
    }

    private fun friendlyAuthError(e: Exception): String {
        val msg = e.message ?: ""
        return when {
            msg.contains("badly formatted", true) -> "E-mail inválido."
            msg.contains("already in use", true) -> "Já existe uma conta com esse e-mail."
            msg.contains("no user record", true) || msg.contains("password is invalid", true) ||
                msg.contains("INVALID_LOGIN_CREDENTIALS", true) -> "E-mail ou senha incorretos."
            msg.contains("least 6 characters", true) -> "A senha precisa ter pelo menos 6 caracteres."
            msg.contains("network", true) -> "Falha de conexão. Verifique sua internet."
            else -> "Não foi possível concluir. Tente novamente."
        }
    }

    // Estado da busca TMDb
    var searchQuery by mutableStateOf("")
    val searchResults = mutableStateListOf<TmdbMovieSummary>()
    var searchLoading by mutableStateOf(false)
    var searchError by mutableStateOf<String?>(null)
    var searchMode by mutableStateOf(SearchMode.TITLE)
    var directorInfo by mutableStateOf<TmdbPersonDetails?>(null)
    var aiDescriptionText by mutableStateOf("")
    var aiError by mutableStateOf<String?>(null)
    val genres = mutableStateListOf<TmdbGenre>()
    private var genresLoaded = false
    var selectedGenreId by mutableStateOf<Int?>(null)

    // Estado das recomendações
    val recommendations = mutableStateListOf<TmdbMovieSummary>()
    var recommendationsLoading by mutableStateOf(false)
    var recommendationsError by mutableStateOf<String?>(null)
    var homeTab by mutableStateOf("catalogo") // "catalogo" | "recomendados"

    // Estado de carregamento de detalhes de um filme específico
    var movieDetailLoading by mutableStateOf(false)

    // Onde assistir: buscado sob demanda (não é salvo no Firestore, pois muda com o tempo).
    val watchProviders = mutableStateMapOf<Int, WatchProviderInfo?>()

    fun loadWatchProviders(movieId: Int) {
        if (watchProviders.containsKey(movieId)) return
        viewModelScope.launch {
            try {
                val response = TmdbClient.api.getWatchProviders(movieId)
                val br = response.results?.get("BR")
                watchProviders[movieId] = if (br == null) null else WatchProviderInfo(
                    link = br.link,
                    flatrate = br.flatrate ?: emptyList(),
                    rent = br.rent ?: emptyList(),
                    buy = br.buy ?: emptyList(),
                )
            } catch (e: Exception) {
                watchProviders[movieId] = null
            }
        }
    }

    val currentUser: UserProfile?
        get() = users.find { it.id == currentUserId }

    fun showToast(msg: String) {
        toast = msg
    }

    fun clearToast() {
        toast = null
    }

    // ---------- AUTH ----------

    fun login(email: String, password: String, onError: (String) -> Unit) {
        if (email.isBlank() || password.isBlank()) {
            onError("Preencha e-mail e senha.")
            return
        }
        viewModelScope.launch {
            authLoading = true
            try {
                FirebaseServices.auth.signInWithEmailAndPassword(email.trim(), password).await()
                // o addAuthStateListener cuida de atualizar currentUserId e a tela
            } catch (e: Exception) {
                onError(friendlyAuthError(e))
            } finally {
                authLoading = false
            }
        }
    }

    fun signup(name: String, email: String, password: String, bio: String, onError: (String) -> Unit) {
        if (name.isBlank() || email.isBlank() || password.isBlank()) {
            onError("Preencha nome, e-mail e senha.")
            return
        }
        viewModelScope.launch {
            authLoading = true
            try {
                val result = FirebaseServices.auth.createUserWithEmailAndPassword(email.trim(), password).await()
                val uid = result.user?.uid ?: return@launch
                val profileData = hashMapOf(
                    "name" to name.trim(),
                    "email" to email.trim(),
                    "bio" to bio.trim(),
                    "avatarColorIndex" to Random.nextInt(AvatarPalette.size),
                )
                FirebaseServices.db.collection("users").document(uid).set(profileData).await()
            } catch (e: Exception) {
                onError(friendlyAuthError(e))
            } finally {
                authLoading = false
            }
        }
    }

    fun logout() {
        FirebaseServices.auth.signOut()
        screen = Screen.Auth
    }

    // ---------- BUSCA TMDb ----------

    fun updateSearchQuery(q: String) {
        searchQuery = q
    }

    fun searchMovies(query: String) {
        if (query.isBlank()) {
            searchResults.clear()
            searchError = null
            return
        }
        viewModelScope.launch {
            searchLoading = true
            searchError = null
            try {
                val response = TmdbClient.api.searchMovies(query)
                searchResults.clear()
                searchResults.addAll(response.results)
            } catch (e: Exception) {
                searchError = "Não foi possível buscar agora. Verifique sua internet e sua chave de API."
            } finally {
                searchLoading = false
            }
        }
    }

    /** Busca filmes dirigidos pela pessoa cujo nome mais se aproxima da consulta. */
    fun searchByDirector(query: String) {
        if (query.isBlank()) {
            searchResults.clear()
            directorInfo = null
            searchError = null
            return
        }
        viewModelScope.launch {
            searchLoading = true
            searchError = null
            try {
                val personResponse = TmdbClient.api.searchPerson(query)
                val person = personResponse.results.firstOrNull { it.known_for_department.equals("Directing", true) }
                    ?: personResponse.results.firstOrNull()
                searchResults.clear()
                if (person != null) {
                    directorInfo = try {
                        TmdbClient.api.getPersonDetails(person.id)
                    } catch (e: Exception) {
                        null
                    }
                    val credits = TmdbClient.api.getPersonMovieCredits(person.id)
                    val directed = credits.crew?.filter { it.job == "Director" } ?: emptyList()
                    searchResults.addAll(
                        directed.distinctBy { it.id }.map {
                            TmdbMovieSummary(it.id, it.title, it.release_date, it.poster_path, it.overview)
                        }
                    )
                } else {
                    directorInfo = null
                }
            } catch (e: Exception) {
                directorInfo = null
                searchError = "Não foi possível buscar agora. Verifique sua internet e sua chave de API."
            } finally {
                searchLoading = false
            }
        }
    }

    fun loadGenresIfNeeded() {
        if (genresLoaded) return
        viewModelScope.launch {
            try {
                val response = TmdbClient.api.getGenres()
                genres.clear()
                genres.addAll(response.genres)
                genresLoaded = true
            } catch (e: Exception) {
                // silencioso: os chips de gênero simplesmente não aparecem
            }
        }
    }

    fun searchByGenre(genreId: Int) {
        selectedGenreId = genreId
        viewModelScope.launch {
            searchLoading = true
            searchError = null
            try {
                val response = TmdbClient.api.discoverByGenre(genreId)
                searchResults.clear()
                searchResults.addAll(response.results)
            } catch (e: Exception) {
                searchError = "Não foi possível buscar agora. Verifique sua internet e sua chave de API."
            } finally {
                searchLoading = false
            }
        }
    }

    /**
     * Busca por descrição, assistida por IA (gratuita, via Gemini): manda o que o usuário
     * lembra (cenas, atores, época, trama) e recebe títulos prováveis. Cada sugestão é então
     * confirmada na TMDb pra vir com dados reais (pôster, ano certo, id) — a IA só aponta o caminho.
     */
    fun searchByDescription(description: String) {
        if (description.isBlank()) {
            searchResults.clear()
            aiError = null
            return
        }
        viewModelScope.launch {
            searchLoading = true
            aiError = null
            searchError = null
            searchResults.clear()
            try {
                val systemPrompt = """
                    Você ajuda a identificar filmes a partir de descrições vagas ou parciais dadas por alguém que esqueceu o nome (cenas específicas, atores, época aproximada, trama, etc).
                    Responda com um array JSON de filmes reais que existem de verdade, no formato:
                    [{"title":"Nome do Filme","year":2010,"reason":"breve motivo em português, uma frase curta"}]
                    Sugira entre 3 e 6 filmes, do mais provável para o menos provável, com base na descrição.
                    Se não souber o ano ao certo, use null no campo year. Não invente filmes que não existem.
                """.trimIndent()

                val request = GeminiRequest(
                    contents = listOf(GeminiContent(parts = listOf(GeminiPart(description)))),
                    systemInstruction = GeminiContent(parts = listOf(GeminiPart(systemPrompt))),
                    generationConfig = GeminiGenerationConfig(responseMimeType = "application/json"),
                )
                val response = GeminiClient.api.generateContent(request)
                val rawText = response.candidates?.firstOrNull()?.content?.parts?.firstOrNull()?.text ?: "[]"

                val guesses: List<AiMovieGuess> = try {
                    val type = object : com.google.gson.reflect.TypeToken<List<AiMovieGuess>>() {}.type
                    com.google.gson.Gson().fromJson(rawText, type)
                } catch (e: Exception) {
                    emptyList()
                }

                // Confirma cada palpite na TMDb, pra trazer pôster e dados reais.
                for (guess in guesses.take(6)) {
                    try {
                        val tmdbResponse = TmdbClient.api.searchMovies(guess.title)
                        val bestMatch = if (guess.year != null) {
                            tmdbResponse.results.firstOrNull { it.release_date?.take(4)?.toIntOrNull() == guess.year }
                                ?: tmdbResponse.results.firstOrNull()
                        } else {
                            tmdbResponse.results.firstOrNull()
                        }
                        if (bestMatch != null && searchResults.none { it.id == bestMatch.id }) {
                            searchResults.add(bestMatch)
                        }
                    } catch (e: Exception) {
                        // uma sugestão falhar não deve derrubar as outras
                    }
                }

                if (searchResults.isEmpty()) {
                    aiError = "A IA não encontrou nenhum filme correspondente. Tente descrever com mais detalhes."
                }
            } catch (e: Exception) {
                aiError = "Não foi possível buscar com IA agora. Verifique sua internet e sua chave do Gemini."
            } finally {
                searchLoading = false
            }
        }
    }


    fun loadRecommendations() {
        val likedMovieIds = reviews
            .filter { it.userId == currentUserId && it.rating >= 3 }
            .map { it.movieId }
            .distinct()

        if (likedMovieIds.isEmpty()) {
            recommendations.clear()
            recommendationsError = null
            return
        }

        val alreadyMine = movies.filter { statusFor(it.tmdbId) != null || myReviewFor(it.tmdbId) != null }
            .map { it.tmdbId }.toSet()

        viewModelScope.launch {
            recommendationsLoading = true
            recommendationsError = null
            try {
                val scoreByMovie = mutableMapOf<Int, Int>()
                val summaryByMovie = mutableMapOf<Int, TmdbMovieSummary>()
                for (movieId in likedMovieIds.take(6)) {
                    try {
                        val response = TmdbClient.api.getRecommendations(movieId)
                        for (result in response.results) {
                            if (result.id in alreadyMine) continue
                            scoreByMovie[result.id] = (scoreByMovie[result.id] ?: 0) + 1
                            summaryByMovie[result.id] = result
                        }
                    } catch (e: Exception) {
                        // um filme falhar não deve derrubar as recomendações dos outros
                    }
                }
                val ranked = scoreByMovie.entries.sortedByDescending { it.value }.mapNotNull { summaryByMovie[it.key] }
                recommendations.clear()
                recommendations.addAll(ranked.take(16))
                if (recommendations.isEmpty()) {
                    recommendationsError = "Não encontramos recomendações novas por enquanto. Avalie mais alguns filmes."
                }
            } catch (e: Exception) {
                recommendationsError = "Não foi possível carregar recomendações agora."
            } finally {
                recommendationsLoading = false
            }
        }
    }

    /** Garante que o filme está salvo no Firestore, buscando detalhes na TMDb se necessário. */
    fun ensureMovieCached(tmdbId: Int) {
        if (movies.any { it.tmdbId == tmdbId }) return
        viewModelScope.launch {
            movieDetailLoading = true
            try {
                val details = TmdbClient.api.getMovieDetails(tmdbId)
                val director = details.credits?.crew?.firstOrNull { it.job == "Director" }?.name ?: "Não informado"
                val data = hashMapOf(
                    "title" to details.title,
                    "year" to details.release_date?.take(4)?.toIntOrNull(),
                    "genre" to (details.genres?.firstOrNull()?.name ?: "Sem gênero"),
                    "director" to director,
                    "synopsis" to (details.overview?.ifBlank { "Sem sinopse disponível." } ?: "Sem sinopse disponível."),
                    "posterPath" to details.poster_path,
                )
                // Não precisa adicionar manualmente à lista: o listener do Firestore atualiza `movies` sozinho.
                FirebaseServices.db.collection("movies").document(tmdbId.toString()).set(data).await()
            } catch (e: Exception) {
                showToast("Não foi possível carregar esse filme agora.")
            } finally {
                movieDetailLoading = false
            }
        }
    }

    fun openMovieFromSearch(summary: TmdbMovieSummary) {
        screen = Screen.MovieDetail(summary.id)
        ensureMovieCached(summary.id) // busca os detalhes reais e SALVA no Firestore (a tela mostra loading enquanto isso)
        recordSearchHistory(summary.id, summary.title, summary.release_date?.take(4)?.toIntOrNull(), summary.poster_path)
    }

    fun openMovieFromHistory(entry: SearchHistoryEntry) {
        screen = Screen.MovieDetail(entry.movieId)
        ensureMovieCached(entry.movieId)
    }

    private fun recordSearchHistory(movieId: Int, title: String, year: Int?, posterPath: String?) {
        val uid = currentUserId ?: return
        viewModelScope.launch {
            try {
                val data = hashMapOf(
                    "userId" to uid, "movieId" to movieId, "title" to title,
                    "year" to year, "posterPath" to posterPath, "openedAt" to System.currentTimeMillis(),
                )
                FirebaseServices.db.collection("searchHistory").document("${uid}_${movieId}").set(data).await()
            } catch (e: Exception) {
                // histórico não é crítico: falha aqui não deve travar a navegação
            }
        }
    }

    // ---------- STATUS (Já vi / Quero ver) ----------

    fun statusFor(movieId: Int): WatchStatus? =
        watchEntries.find { it.movieId == movieId && it.userId == currentUserId }?.status

    fun setStatus(movieId: Int, status: WatchStatus) {
        val uid = currentUserId ?: return
        val docId = "${uid}_${movieId}"
        val current = statusFor(movieId)
        viewModelScope.launch {
            try {
                if (current == status) {
                    // clicar de novo no mesmo status remove a marcação
                    FirebaseServices.db.collection("watchEntries").document(docId).delete().await()
                } else {
                    val data = hashMapOf("userId" to uid, "movieId" to movieId, "status" to status.name)
                    FirebaseServices.db.collection("watchEntries").document(docId).set(data).await()
                }
            } catch (e: Exception) {
                showToast("Não foi possível atualizar agora.")
            }
        }
    }

    // ---------- REVIEWS ----------

    fun myReviewFor(movieId: Int): Review? =
        reviews.find { it.movieId == movieId && it.userId == currentUserId }

    fun saveReview(movieId: Int, rating: Int, comment: String) {
        val uid = currentUserId ?: return
        val docId = "${movieId}_${uid}"
        viewModelScope.launch {
            try {
                val data = hashMapOf(
                    "movieId" to movieId,
                    "userId" to uid,
                    "rating" to rating,
                    "comment" to comment,
                    "createdAt" to todayString(),
                )
                FirebaseServices.db.collection("reviews").document(docId).set(data).await()
                showToast("Review salva!")
            } catch (e: Exception) {
                showToast("Não foi possível salvar a review agora.")
            }
        }
    }

    fun deleteReview(reviewId: String) {
        viewModelScope.launch {
            try {
                FirebaseServices.db.collection("reviews").document(reviewId).delete().await()
                showToast("Review removida.")
            } catch (e: Exception) {
                showToast("Não foi possível remover agora.")
            }
        }
    }

    // ---------- VOTOS (like/dislike) EM REVIEWS ----------

    fun likeCount(reviewId: String) = reviewVotes.count { it.reviewId == reviewId && it.vote == VoteType.LIKE }
    fun dislikeCount(reviewId: String) = reviewVotes.count { it.reviewId == reviewId && it.vote == VoteType.DISLIKE }
    fun myVote(reviewId: String): VoteType? =
        reviewVotes.find { it.reviewId == reviewId && it.userId == currentUserId }?.vote

    fun setVote(reviewId: String, vote: VoteType) {
        val uid = currentUserId ?: return
        val docId = "${reviewId}_${uid}"
        val current = myVote(reviewId)
        viewModelScope.launch {
            try {
                if (current == vote) {
                    FirebaseServices.db.collection("reviewVotes").document(docId).delete().await()
                } else {
                    val data = hashMapOf("reviewId" to reviewId, "userId" to uid, "vote" to vote.name)
                    FirebaseServices.db.collection("reviewVotes").document(docId).set(data).await()
                }
            } catch (e: Exception) {
                showToast("Não foi possível registrar seu voto agora.")
            }
        }
    }

    // ---------- PERFIL ----------

    fun editProfile(name: String, bio: String, avatarColorIndex: Int) {
        val uid = currentUserId ?: return
        val fallbackName = currentUser?.name ?: ""
        viewModelScope.launch {
            try {
                FirebaseServices.db.collection("users").document(uid)
                    .update(
                        mapOf(
                            "name" to name.trim().ifBlank { fallbackName },
                            "bio" to bio,
                            "avatarColorIndex" to avatarColorIndex,
                        )
                    ).await()
                showToast("Perfil atualizado!")
            } catch (e: Exception) {
                showToast("Não foi possível atualizar o perfil agora.")
            }
        }
    }

    fun avgRating(movieId: Int): Float? {
        val list = reviews.filter { it.movieId == movieId }
        if (list.isEmpty()) return null
        return list.map { it.rating }.average().toFloat()
    }
}

/* ---------------------------------------------------------
   COMPONENTES PEQUENOS
--------------------------------------------------------- */

@Composable
fun Avatar(user: UserProfile, size: Int = 40) {
    Box(
        modifier = Modifier
            .size(size.dp)
            .clip(CircleShape)
            .background(AvatarPalette[user.avatarColorIndex % AvatarPalette.size]),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = user.name.trim().take(1).uppercase(),
            color = ColorBg,
            fontWeight = FontWeight.Bold,
            fontSize = (size * 0.42).sp,
        )
    }
}

@Composable
fun StarsDisplay(value: Float, size: Int = 16) {
    Row {
        for (n in 1..5) {
            Icon(
                imageVector = if (n <= Math.round(value)) Icons.Filled.Star else Icons.Filled.StarBorder,
                contentDescription = null,
                tint = if (n <= Math.round(value)) ColorAccent else ColorMuted,
                modifier = Modifier.size(size.dp),
            )
        }
    }
}

@Composable
fun StarPicker(value: Int, onChange: (Int) -> Unit) {
    Row {
        for (n in 1..5) {
            IconButton(onClick = { onChange(n) }, modifier = Modifier.size(36.dp)) {
                Icon(
                    imageVector = if (n <= value) Icons.Filled.Star else Icons.Filled.StarBorder,
                    contentDescription = "$n estrelas",
                    tint = if (n <= value) ColorAccent else ColorMuted,
                    modifier = Modifier.size(26.dp),
                )
            }
        }
    }
}

@Composable
fun TicketBadge(value: Float?) {
    Box(
        modifier = Modifier
            .border(1.dp, if (value != null) ColorAccent else ColorLine, RoundedCornerShape(4.dp))
            .background(ColorSurface2, RoundedCornerShape(4.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        if (value == null) {
            Text("sem notas", color = ColorMuted, fontSize = 11.sp)
        } else {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(String.format("%.1f", value), color = ColorAccent, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Text(" / 5", color = ColorMuted, fontSize = 10.sp)
            }
        }
    }
}

/** Pôster do filme: mostra a imagem real da TMDb, ou um gradiente com o título por cima se não houver imagem. */
@Composable
fun MoviePoster(title: String, genre: String, posterPath: String?, modifier: Modifier = Modifier) {
    val url = tmdbPosterUrl(posterPath)
    if (url != null) {
        AsyncImage(
            model = url,
            contentDescription = title,
            contentScale = ContentScale.Crop,
            modifier = modifier.background(posterGradient(genre)),
        )
    } else {
        Box(modifier = modifier.background(posterGradient(genre)).padding(10.dp), contentAlignment = Alignment.BottomStart) {
            Text(title, color = ColorText, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 3)
        }
    }
}

@Composable
fun AppTextField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String = "",
    isPassword: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
    minLines: Int = 1,
) {
    Column(Modifier.padding(bottom = 14.dp)) {
        Text(label.uppercase(), color = ColorMuted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.5.sp)
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            placeholder = { Text(placeholder, color = ColorMuted) },
            singleLine = minLines == 1,
            minLines = minLines,
            visualTransformation = if (isPassword) androidx.compose.ui.text.input.PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
            keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = ColorAccent,
                unfocusedBorderColor = ColorLine,
                focusedContainerColor = ColorSurface2,
                unfocusedContainerColor = ColorSurface2,
                focusedTextColor = ColorText,
                unfocusedTextColor = ColorText,
                cursorColor = ColorAccent,
            ),
            shape = RoundedCornerShape(6.dp),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/* ---------------------------------------------------------
   APP ROOT
--------------------------------------------------------- */

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(background = ColorBg, surface = ColorSurface, primary = ColorAccent)) {
                MarquiseApp()
            }
        }
    }
}

@Composable
fun MarquiseApp(vm: AppViewModel = viewModel()) {
    Surface(color = ColorBg, modifier = Modifier.fillMaxSize()) {
        val screen = vm.screen
        val user = vm.currentUser

        LaunchedEffect(vm.toast) {
            if (vm.toast != null) {
                delay(2200)
                vm.clearToast()
            }
        }

        if (screen == Screen.Auth || user == null) {
            AuthScreen(vm)
        } else {
            Scaffold(
                containerColor = ColorBg,
                topBar = { TopNavBar(vm, user) },
                snackbarHost = {
                    vm.toast?.let {
                        Snackbar(
                            containerColor = ColorSurface2,
                            contentColor = ColorText,
                            modifier = Modifier.padding(12.dp),
                        ) { Text(it) }
                    }
                },
            ) { padding ->
                Box(Modifier.padding(padding).fillMaxSize()) {
                    when (val s = screen) {
                        Screen.Home -> HomeScreen(vm)
                        Screen.Search -> SearchScreen(vm)
                        is Screen.MovieDetail -> MovieDetailScreen(vm, s.movieId)
                        is Screen.Profile -> ProfileScreen(vm, s.userId)
                        Screen.Users -> UsersScreen(vm)
                        Screen.EditProfile -> EditProfileDialog(vm)
                        else -> {}
                    }
                }
            }
        }
    }
}

@Composable
fun TopNavBar(vm: AppViewModel, user: UserProfile) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(ColorSurface)
            .border(width = 1.dp, color = ColorLine)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.clickable { vm.screen = Screen.Home },
        ) {
            Icon(Icons.Filled.Movie, contentDescription = null, tint = ColorAccent)
            Spacer(Modifier.width(6.dp))
            Text("Marquise", color = ColorAccent, fontWeight = FontWeight.Bold, fontSize = 18.sp)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            NavIconButton(Icons.Filled.LocalMovies, "Filmes") { vm.screen = Screen.Home }
            NavIconButton(Icons.Filled.People, "Perfis") { vm.screen = Screen.Users }
            IconButton(onClick = { vm.screen = Screen.Profile(user.id) }) {
                Avatar(user, size = 30)
            }
            IconButton(onClick = { vm.logout() }) {
                Icon(Icons.Filled.Logout, contentDescription = "Sair", tint = ColorMuted)
            }
        }
    }
}

@Composable
fun NavIconButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(icon, contentDescription = label, tint = ColorMuted)
    }
}

/* ---------------------------------------------------------
   AUTENTICAÇÃO — Cadastrar Perfil / Login
--------------------------------------------------------- */

@Composable
fun AuthScreen(vm: AppViewModel) {
    var mode by rememberSaveable { mutableStateOf("login") }
    var name by rememberSaveable { mutableStateOf("") }
    var email by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    var bio by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    Box(Modifier.fillMaxSize().background(ColorBg), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .padding(24.dp)
                .widthIn(max = 380.dp)
                .background(ColorSurface, RoundedCornerShape(10.dp))
                .border(1.dp, ColorLine, RoundedCornerShape(10.dp))
                .padding(28.dp),
        ) {
            Text("🎬 Marquise", color = ColorAccent, fontSize = 28.sp, fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(4.dp))
            Text(
                if (mode == "login") "Entre para ver e escrever reviews" else "Crie seu perfil de cinéfilo",
                color = ColorMuted, fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(20.dp))

            error?.let {
                Text(it, color = ColorAccent2, fontSize = 13.sp, modifier = Modifier.padding(bottom = 10.dp))
            }

            if (mode == "signup") {
                AppTextField("Nome", name, { name = it }, "Seu nome")
            }
            AppTextField("E-mail", email, { email = it }, "voce@email.com", keyboardType = KeyboardType.Email)
            AppTextField("Senha", password, { password = it }, "••••••", isPassword = true)
            if (mode == "signup") {
                AppTextField("Bio (opcional)", bio, { bio = it }, "Fale sobre seus gostos de cinema", minLines = 2)
            }

            Button(
                onClick = {
                    error = null
                    if (mode == "login") {
                        vm.login(email, password) { error = it }
                    } else {
                        vm.signup(name, email, password, bio) { error = it }
                    }
                },
                enabled = !vm.authLoading,
                colors = ButtonDefaults.buttonColors(containerColor = ColorAccent, contentColor = ColorBg),
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier.fillMaxWidth().height(46.dp),
            ) {
                if (vm.authLoading) {
                    CircularProgressIndicator(color = ColorBg, modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    Text(if (mode == "login") "Entrar" else "Criar perfil", fontWeight = FontWeight.Bold)
                }
            }

            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.Center, modifier = Modifier.fillMaxWidth()) {
                Text(
                    if (mode == "login") "Ainda não tem perfil? " else "Já tem perfil? ",
                    color = ColorMuted, fontSize = 13.sp,
                )
                Text(
                    if (mode == "login") "Cadastre-se" else "Entrar",
                    color = ColorAccent, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.clickable {
                        mode = if (mode == "login") "signup" else "login"
                        error = null
                    },
                )
            }
        }
    }
}

/* ---------------------------------------------------------
   HOME — catálogo local (filmes já abertos/avaliados por alguém)
--------------------------------------------------------- */

@Composable
fun HomeScreen(vm: AppViewModel) {
    // Catálogo pessoal de verdade: só filmes que EU marquei (já vi / quero ver) ou avaliei.
    // Filmes só abertos pela busca não entram aqui — esses ficam no histórico de pesquisa.
    val myMovies = vm.movies.filter { movie ->
        vm.statusFor(movie.tmdbId) != null || vm.reviews.any { it.movieId == movie.tmdbId && it.userId == vm.currentUserId }
    }

    LaunchedEffect(vm.homeTab) {
        if (vm.homeTab == "recomendados") vm.loadRecommendations()
    }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(
                if (vm.homeTab == "catalogo") "Seu catálogo" else "Recomendados pra você",
                color = ColorAccent, fontWeight = FontWeight.Bold, fontSize = 20.sp,
                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false).padding(end = 8.dp),
            )
            Button(
                onClick = { vm.screen = Screen.Search },
                colors = ButtonDefaults.buttonColors(containerColor = ColorAccent, contentColor = ColorBg),
                shape = RoundedCornerShape(6.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Buscar", fontSize = 13.sp)
            }
        }
        Spacer(Modifier.height(12.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HomeTabChip("Catálogo", vm.homeTab == "catalogo") { vm.homeTab = "catalogo" }
            HomeTabChip("Recomendados", vm.homeTab == "recomendados") { vm.homeTab = "recomendados" }
        }
        Spacer(Modifier.height(16.dp))

        if (vm.homeTab == "catalogo") {
            if (myMovies.isEmpty()) {
                Box(Modifier.fillMaxWidth().padding(top = 60.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("Seu catálogo está vazio.", color = ColorMuted, textAlign = TextAlign.Center)
                        Spacer(Modifier.height(4.dp))
                        Text("Marque \"Já vi\" ou \"Quero ver\" em algum filme para ele aparecer aqui.", color = ColorMuted, fontSize = 12.sp, textAlign = TextAlign.Center)
                    }
                }
            } else {
                LazyVerticalGrid(columns = GridCells.Fixed(2), verticalArrangement = Arrangement.spacedBy(14.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(myMovies) { movie ->
                        MovieCard(movie, vm.avgRating(movie.tmdbId), vm.reviews.count { it.movieId == movie.tmdbId }, vm.statusFor(movie.tmdbId)) {
                            vm.screen = Screen.MovieDetail(movie.tmdbId)
                        }
                    }
                }
            }
        } else {
            when {
                vm.recommendationsLoading -> {
                    Box(Modifier.fillMaxWidth().padding(top = 60.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = ColorAccent)
                    }
                }
                vm.recommendationsError != null -> {
                    Box(Modifier.fillMaxWidth().padding(top = 60.dp), contentAlignment = Alignment.Center) {
                        Text(vm.recommendationsError!!, color = ColorMuted, textAlign = TextAlign.Center)
                    }
                }
                vm.recommendations.isEmpty() -> {
                    Box(Modifier.fillMaxWidth().padding(top = 60.dp), contentAlignment = Alignment.Center) {
                        Text("Avalie algum filme com 3 estrelas ou mais para receber recomendações baseadas no seu gosto.", color = ColorMuted, textAlign = TextAlign.Center)
                    }
                }
                else -> {
                    Text("Baseado em gênero, elenco e direção dos filmes que você curtiu", color = ColorMuted, fontSize = 11.sp, modifier = Modifier.padding(bottom = 10.dp))
                    LazyVerticalGrid(columns = GridCells.Fixed(2), verticalArrangement = Arrangement.spacedBy(14.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        items(vm.recommendations) { result ->
                            RecommendationCard(result) { vm.openMovieFromSearch(result) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun HomeTabChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(if (selected) ColorAccent else ColorSurface2)
            .border(1.dp, if (selected) ColorAccent else ColorLine, RoundedCornerShape(20.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Text(label, color = if (selected) ColorBg else ColorText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun RecommendationCard(result: TmdbMovieSummary, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(ColorSurface)
            .border(1.dp, ColorLine, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick),
    ) {
        MoviePoster("Sem gênero".let { result.title }, "Sem gênero", result.poster_path, modifier = Modifier.fillMaxWidth().height(160.dp))
        Column(Modifier.padding(10.dp)) {
            Text(result.title, color = ColorText, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1)
            Text(result.release_date?.take(4) ?: "—", color = ColorMuted, fontSize = 10.sp)
        }
    }
}

@Composable
fun MovieCard(movie: LocalMovie, avg: Float?, reviewCount: Int, status: WatchStatus?, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(ColorSurface)
            .border(1.dp, ColorLine, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick),
    ) {
        Box {
            MoviePoster(movie.title, movie.genre, movie.posterPath, modifier = Modifier.fillMaxWidth().height(160.dp))
            if (status != null) {
                val label = if (status == WatchStatus.WATCHED) "Já vi" else "Quero ver"
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .background(if (status == WatchStatus.WATCHED) ColorAccent else ColorSurface2, RoundedCornerShape(4.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(label, color = if (status == WatchStatus.WATCHED) ColorBg else ColorText, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        Column(Modifier.padding(10.dp)) {
            Text(movie.title, color = ColorText, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1)
            Text("${movie.year ?: "—"} · ${movie.genre}", color = ColorMuted, fontSize = 10.sp)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                TicketBadge(avg)
                Text("$reviewCount review${if (reviewCount != 1) "s" else ""}", color = ColorMuted, fontSize = 10.sp)
            }
        }
    }
}

/* ---------------------------------------------------------
   BUSCA — estilo Letterboxd, puxando da TMDb
--------------------------------------------------------- */

@Composable
fun SearchScreen(vm: AppViewModel) {
    LaunchedEffect(Unit) { vm.loadGenresIfNeeded() }

    LaunchedEffect(vm.searchQuery, vm.searchMode) {
        if (vm.searchMode == SearchMode.GENRE || vm.searchMode == SearchMode.DESCRIPTION_AI) return@LaunchedEffect
        delay(400) // debounce: espera parar de digitar antes de buscar
        when (vm.searchMode) {
            SearchMode.TITLE -> vm.searchMovies(vm.searchQuery)
            SearchMode.DIRECTOR -> vm.searchByDirector(vm.searchQuery)
            else -> {}
        }
    }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 14.dp)) {
            IconButton(onClick = { vm.screen = Screen.Home }) {
                Icon(Icons.Filled.ArrowBack, contentDescription = null, tint = ColorMuted)
            }
            Text("Buscar filme", color = ColorAccent, fontWeight = FontWeight.Bold, fontSize = 20.sp)
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 14.dp),
        ) {
            SearchModeChip("Título", vm.searchMode == SearchMode.TITLE) {
                vm.searchMode = SearchMode.TITLE
                vm.searchResults.clear(); vm.directorInfo = null; vm.aiError = null
            }
            SearchModeChip("Diretor", vm.searchMode == SearchMode.DIRECTOR) {
                vm.searchMode = SearchMode.DIRECTOR
                vm.searchResults.clear(); vm.directorInfo = null; vm.aiError = null
            }
            SearchModeChip("Gênero", vm.searchMode == SearchMode.GENRE) {
                vm.searchMode = SearchMode.GENRE
                vm.searchResults.clear(); vm.directorInfo = null; vm.aiError = null
            }
            SearchModeChip("Descrever (IA)", vm.searchMode == SearchMode.DESCRIPTION_AI, cornerRadius = 6) {
                vm.searchMode = SearchMode.DESCRIPTION_AI
                vm.searchResults.clear(); vm.directorInfo = null; vm.aiError = null
            }
        }

        when (vm.searchMode) {
            SearchMode.GENRE -> {
                if (vm.genres.isNotEmpty()) {
                    GenreGrid(vm)
                    Spacer(Modifier.height(14.dp))
                }
            }
            SearchMode.DESCRIPTION_AI -> {
                Text(
                    "Descreva o que você lembra: atores, época, cenas, cor do pôster, trama...",
                    color = ColorMuted, fontSize = 12.sp, modifier = Modifier.padding(bottom = 8.dp),
                )
                OutlinedTextField(
                    value = vm.aiDescriptionText,
                    onValueChange = { vm.aiDescriptionText = it },
                    placeholder = { Text("Ex: um filme dos anos 90, o ator principal era detetive e no final descobre que...", color = ColorMuted) },
                    minLines = 3,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = ColorAccent, unfocusedBorderColor = ColorLine,
                        focusedContainerColor = ColorSurface2, unfocusedContainerColor = ColorSurface2,
                        focusedTextColor = ColorText, unfocusedTextColor = ColorText,
                    ),
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = { vm.searchByDescription(vm.aiDescriptionText) },
                    enabled = vm.aiDescriptionText.isNotBlank() && !vm.searchLoading,
                    colors = ButtonDefaults.buttonColors(containerColor = ColorAccent, contentColor = ColorBg),
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Filled.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Buscar com IA")
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "Sugestões geradas por IA a partir do que você descreveu — podem não ser exatas.",
                    color = ColorMuted, fontSize = 10.sp,
                )
            }
            else -> {
                OutlinedTextField(
                    value = vm.searchQuery,
                    onValueChange = { vm.updateSearchQuery(it) },
                    placeholder = {
                        Text(
                            if (vm.searchMode == SearchMode.DIRECTOR) "Digite o nome de um diretor..." else "Digite o nome de um filme...",
                            color = ColorMuted,
                        )
                    },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, tint = ColorMuted) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = ColorAccent, unfocusedBorderColor = ColorLine,
                        focusedContainerColor = ColorSurface2, unfocusedContainerColor = ColorSurface2,
                        focusedTextColor = ColorText, unfocusedTextColor = ColorText,
                    ),
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        Spacer(Modifier.height(16.dp))

        if (vm.searchMode == SearchMode.DIRECTOR && vm.directorInfo != null && !vm.searchLoading) {
            DirectorCard(vm.directorInfo!!)
            Spacer(Modifier.height(16.dp))
        }

        when {
            vm.searchLoading -> {
                Box(Modifier.fillMaxWidth().padding(top = 40.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = ColorAccent)
                }
            }
            vm.searchMode == SearchMode.DESCRIPTION_AI && vm.aiError != null -> {
                Text(vm.aiError!!, color = ColorAccent2, fontSize = 13.sp)
            }
            vm.searchError != null -> {
                Text(vm.searchError!!, color = ColorAccent2, fontSize = 13.sp)
            }
            vm.searchMode == SearchMode.DESCRIPTION_AI && vm.searchResults.isEmpty() -> {
                Box(Modifier.fillMaxWidth().padding(top = 20.dp), contentAlignment = Alignment.Center) {
                    Text("Descreva o filme acima e toque em \"Buscar com IA\".", color = ColorMuted, textAlign = TextAlign.Center)
                }
            }
            vm.searchMode != SearchMode.GENRE && vm.searchMode != SearchMode.DESCRIPTION_AI && vm.searchQuery.isBlank() -> {
                if (vm.searchHistory.isEmpty()) {
                    Box(Modifier.fillMaxWidth().padding(top = 40.dp), contentAlignment = Alignment.Center) {
                        Text("Digite algo para buscar no catálogo da TMDb.", color = ColorMuted, textAlign = TextAlign.Center)
                    }
                } else {
                    Text("Pesquisas recentes", color = ColorAccent, fontWeight = FontWeight.Bold, fontSize = 15.sp, modifier = Modifier.padding(bottom = 10.dp))
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(vm.searchHistory) { entry ->
                            SearchHistoryRow(entry) { vm.openMovieFromHistory(entry) }
                        }
                    }
                }
            }
            vm.searchMode == SearchMode.GENRE && vm.selectedGenreId == null -> {
                Box(Modifier.fillMaxWidth().padding(top = 20.dp), contentAlignment = Alignment.Center) {
                    Text("Escolha um gênero acima.", color = ColorMuted, textAlign = TextAlign.Center)
                }
            }
            vm.searchResults.isEmpty() -> {
                Text("Nenhum filme encontrado.", color = ColorMuted)
            }
            else -> {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(vm.searchResults) { result ->
                        SearchResultRow(result) { vm.openMovieFromSearch(result) }
                    }
                }
            }
        }
    }
}

@Composable
fun SearchModeChip(label: String, selected: Boolean, cornerRadius: Int = 20, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(cornerRadius.dp))
            .background(if (selected) ColorAccent else ColorSurface2)
            .border(1.dp, if (selected) ColorAccent else ColorLine, RoundedCornerShape(cornerRadius.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
    ) {
        Text(label, color = if (selected) ColorBg else ColorText, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun DirectorCard(info: TmdbPersonDetails) {
    var expanded by remember(info.id) { mutableStateOf(false) }
    val photoUrl = tmdbProfileUrl(info.profile_path)
    val bio = info.biography?.trim().orEmpty()

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(ColorSurface)
            .border(1.dp, ColorLine, RoundedCornerShape(10.dp))
            .padding(14.dp),
    ) {
        if (photoUrl != null) {
            AsyncImage(
                model = photoUrl, contentDescription = info.name, contentScale = ContentScale.Crop,
                modifier = Modifier.size(width = 72.dp, height = 96.dp).clip(RoundedCornerShape(8.dp)),
            )
        } else {
            Box(
                modifier = Modifier.size(width = 72.dp, height = 96.dp).clip(RoundedCornerShape(8.dp)).background(ColorSurface2),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.Person, contentDescription = null, tint = ColorMuted, modifier = Modifier.size(28.dp))
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(info.name, color = ColorText, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            if (!info.place_of_birth.isNullOrBlank() || !info.birthday.isNullOrBlank()) {
                Text(
                    listOfNotNull(info.birthday, info.place_of_birth).joinToString(" · "),
                    color = ColorMuted, fontSize = 11.sp,
                )
            }
            Spacer(Modifier.height(6.dp))
            if (bio.isBlank()) {
                Text("Sem biografia disponível.", color = ColorMuted, fontSize = 12.sp)
            } else {
                Text(
                    bio, color = ColorText.copy(alpha = 0.85f), fontSize = 12.sp, lineHeight = 17.sp,
                    maxLines = if (expanded) Int.MAX_VALUE else 3,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
                if (bio.length > 160) {
                    Text(
                        if (expanded) "ver menos" else "ver mais",
                        color = ColorAccent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clickable { expanded = !expanded }.padding(top = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
fun GenreGrid(vm: AppViewModel) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.heightIn(max = 260.dp),
    ) {
        items(vm.genres) { g ->
            val selected = vm.selectedGenreId == g.id
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (selected) ColorAccent else ColorSurface)
                    .border(1.dp, if (selected) ColorAccent else ColorLine, RoundedCornerShape(8.dp))
                    .clickable { vm.searchByGenre(g.id) }
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(g.name, color = if (selected) ColorBg else ColorText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            }
        }
        // Espaço reservado invisível: se a quantidade de gêneros for ímpar, mantém a última linha simétrica
        // sem precisar inventar um gênero falso que não existe na TMDb.
        if (vm.genres.size % 2 != 0) {
            item {
                Spacer(Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
fun SearchResultRow(result: TmdbMovieSummary, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(ColorSurface)
            .border(1.dp, ColorLine, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(10.dp),
    ) {
        MoviePoster(
            result.title, "Sem gênero", result.poster_path,
            modifier = Modifier.size(width = 56.dp, height = 80.dp).clip(RoundedCornerShape(6.dp)),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
            Text(result.title, color = ColorText, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Text(result.release_date?.take(4) ?: "Ano desconhecido", color = ColorMuted, fontSize = 12.sp)
            if (!result.overview.isNullOrBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(result.overview, color = ColorMuted, fontSize = 11.sp, maxLines = 2)
            }
        }
    }
}

@Composable
fun SearchHistoryRow(entry: SearchHistoryEntry, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(ColorSurface)
            .border(1.dp, ColorLine, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MoviePoster(
            entry.title, "Sem gênero", entry.posterPath,
            modifier = Modifier.size(width = 44.dp, height = 62.dp).clip(RoundedCornerShape(6.dp)),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(entry.title, color = ColorText, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Text(entry.year?.toString() ?: "Ano desconhecido", color = ColorMuted, fontSize = 12.sp)
        }
        Icon(Icons.Filled.History, contentDescription = null, tint = ColorMuted, modifier = Modifier.size(18.dp))
    }
}

/* ---------------------------------------------------------
   DETALHE DO FILME — status, reviews, escrever review
--------------------------------------------------------- */

@Composable
fun MovieDetailScreen(vm: AppViewModel, movieId: Int) {
    LaunchedEffect(movieId) { vm.ensureMovieCached(movieId) }

    val movie = vm.movies.find { it.tmdbId == movieId }
    val currentUser = vm.currentUser ?: return

    if (movie == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = ColorAccent)
        }
        return
    }

    val movieReviews = vm.reviews.filter { it.movieId == movieId }
    val myReview = vm.myReviewFor(movieId)
    val myStatus = vm.statusFor(movieId)

    var editing by remember(movieId) { mutableStateOf(myReview == null) }
    var rating by remember(movieId) { mutableStateOf(myReview?.rating ?: 0) }
    var comment by remember(movieId) { mutableStateOf(myReview?.comment ?: "") }

    LazyColumn(Modifier.fillMaxSize().padding(16.dp)) {
        item {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.clickable { vm.screen = Screen.Home }.padding(bottom = 16.dp),
            ) {
                Icon(Icons.Filled.ArrowBack, contentDescription = null, tint = ColorMuted, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Voltar", color = ColorMuted, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            }

            Row(Modifier.fillMaxWidth()) {
                MoviePoster(
                    movie.title, movie.genre, movie.posterPath,
                    modifier = Modifier.size(width = 110.dp, height = 160.dp).clip(RoundedCornerShape(10.dp)),
                )
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(movie.genre.uppercase(), color = ColorMuted, fontSize = 11.sp, letterSpacing = 1.sp)
                    Text(movie.title, color = ColorText, fontSize = 21.sp, fontWeight = FontWeight.Bold, lineHeight = 24.sp)
                    Spacer(Modifier.height(4.dp))
                    Text("${movie.year ?: "—"} · ${movie.director}", color = ColorMuted, fontSize = 12.sp)
                    Spacer(Modifier.height(10.dp))
                    TicketBadge(vm.avgRating(movieId))
                }
            }

            Spacer(Modifier.height(14.dp))
            Text(movie.synopsis, color = ColorText.copy(alpha = 0.9f), fontSize = 13.5.sp, lineHeight = 19.sp)
            Spacer(Modifier.height(18.dp))

            // Botões de status: Já vi / Quero ver
            Row {
                StatusChip("Já vi", Icons.Filled.CheckCircle, myStatus == WatchStatus.WATCHED) {
                    vm.setStatus(movieId, WatchStatus.WATCHED)
                }
                Spacer(Modifier.width(10.dp))
                StatusChip("Quero ver", Icons.Filled.BookmarkBorder, myStatus == WatchStatus.WANT_TO_WATCH) {
                    vm.setStatus(movieId, WatchStatus.WANT_TO_WATCH)
                }
            }

            Spacer(Modifier.height(20.dp))
            WatchProvidersSection(vm, movieId)
            Spacer(Modifier.height(20.dp))

            // Bloco de review do usuário atual
            if (myStatus != WatchStatus.WATCHED && myReview == null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(ColorSurface, RoundedCornerShape(8.dp))
                        .border(1.dp, ColorLine, RoundedCornerShape(8.dp))
                        .padding(16.dp),
                ) {
                    Text("Marque \"Já vi\" para poder escrever uma review.", color = ColorMuted, fontSize = 13.sp)
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(ColorSurface, RoundedCornerShape(8.dp))
                        .border(1.dp, ColorLine, RoundedCornerShape(8.dp))
                        .padding(18.dp),
                ) {
                    if (editing) {
                        Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                            Text(if (myReview != null) "Editar sua review" else "Escrever review", color = ColorAccent, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                            if (myReview != null) {
                                IconButton(onClick = { editing = false }) {
                                    Icon(Icons.Filled.Close, contentDescription = null, tint = ColorMuted)
                                }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Text("SUA NOTA", color = ColorMuted, fontSize = 11.sp)
                        StarPicker(rating) { rating = it }
                        Spacer(Modifier.height(8.dp))
                        AppTextField("Comentário", comment, { comment = it }, "O que você achou do filme?", minLines = 3)
                        Button(
                            onClick = {
                                if (rating > 0) {
                                    vm.saveReview(movieId, rating, comment)
                                    editing = false
                                }
                            },
                            enabled = rating > 0,
                            colors = ButtonDefaults.buttonColors(containerColor = ColorAccent, contentColor = ColorBg),
                            shape = RoundedCornerShape(6.dp),
                        ) {
                            Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Salvar review")
                        }
                    } else if (myReview != null) {
                        Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                            Text("Sua review", color = ColorAccent, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                            Row {
                                IconButton(onClick = { editing = true }) {
                                    Icon(Icons.Filled.Edit, contentDescription = "Editar", tint = ColorMuted, modifier = Modifier.size(18.dp))
                                }
                                IconButton(onClick = {
                                    vm.deleteReview(myReview.id)
                                    rating = 0; comment = ""; editing = true
                                }) {
                                    Icon(Icons.Filled.Delete, contentDescription = "Excluir", tint = ColorAccent2, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        StarsDisplay(myReview.rating.toFloat())
                        Spacer(Modifier.height(6.dp))
                        Text(myReview.comment, color = ColorText.copy(alpha = 0.9f), fontSize = 13.5.sp, lineHeight = 19.sp)
                        VoteRow(vm, myReview.id)
                    }
                }
            }

            Spacer(Modifier.height(20.dp))
            Text("Reviews (${movieReviews.size})", color = ColorAccent, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Spacer(Modifier.height(8.dp))
        }

        val otherReviews = movieReviews.filter { it.userId != currentUser.id }.sortedByDescending { it.createdAt }
        if (otherReviews.isEmpty()) {
            item {
                Box(Modifier.fillMaxWidth().padding(vertical = 30.dp), contentAlignment = Alignment.Center) {
                    Text("Ainda não há outras reviews.", color = ColorMuted)
                }
            }
        } else {
            items(otherReviews) { r ->
                val author = vm.users.find { it.id == r.userId }
                if (author != null) {
                    ReviewRow(vm, author, r) { vm.screen = Screen.Profile(author.id) }
                }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
fun StatusChip(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, selected: Boolean, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(if (selected) ColorAccent else ColorSurface2)
            .border(1.dp, if (selected) ColorAccent else ColorLine, RoundedCornerShape(20.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Icon(icon, contentDescription = null, tint = if (selected) ColorBg else ColorMuted, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, color = if (selected) ColorBg else ColorText, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun WatchProvidersSection(vm: AppViewModel, movieId: Int) {
    LaunchedEffect(movieId) { vm.loadWatchProviders(movieId) }

    val hasLoaded = vm.watchProviders.containsKey(movieId)
    val info = vm.watchProviders[movieId]
    val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current

    if (!hasLoaded) return // ainda carregando: não mostra nada pra não "piscar" um estado vazio

    val hasAnything = info != null && (info.flatrate.isNotEmpty() || info.rent.isNotEmpty() || info.buy.isNotEmpty())

    Column {
        Text("ONDE ASSISTIR", color = ColorMuted, fontSize = 11.sp, letterSpacing = 0.5.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        if (!hasAnything) {
            Text("Não encontramos esse filme em nenhum streaming no Brasil no momento.", color = ColorMuted, fontSize = 13.sp)
        } else {
            if (info!!.flatrate.isNotEmpty()) ProviderRow("Streaming", info.flatrate)
            if (info.rent.isNotEmpty()) ProviderRow("Alugar", info.rent)
            if (info.buy.isNotEmpty()) ProviderRow("Comprar", info.buy)
            Spacer(Modifier.height(4.dp))
            Text(
                "Dados fornecidos por JustWatch" + if (info.link != null) " · ver mais opções" else "",
                color = ColorMuted, fontSize = 10.sp,
                modifier = if (info.link != null) Modifier.clickable { uriHandler.openUri(info.link) } else Modifier,
            )
        }
    }
}

@Composable
fun ProviderRow(label: String, providers: List<TmdbProvider>) {
    Column(Modifier.padding(bottom = 10.dp)) {
        Text(label, color = ColorText, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            providers.take(6).forEach { p ->
                val logoUrl = tmdbProviderLogoUrl(p.logo_path)
                if (logoUrl != null) {
                    AsyncImage(
                        model = logoUrl,
                        contentDescription = p.provider_name,
                        modifier = Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)),
                    )
                }
            }
        }
    }
}

@Composable
fun VoteRow(vm: AppViewModel, reviewId: String) {
    val myVote = vm.myVote(reviewId)
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .clickable { vm.setVote(reviewId, VoteType.LIKE) }
                .padding(horizontal = 8.dp, vertical = 4.dp),
        ) {
            Icon(
                imageVector = if (myVote == VoteType.LIKE) Icons.Filled.ThumbUp else Icons.Outlined.ThumbUp,
                contentDescription = "Curtir", modifier = Modifier.size(15.dp),
                tint = if (myVote == VoteType.LIKE) ColorAccent else ColorMuted,
            )
            Spacer(Modifier.width(4.dp))
            Text("${vm.likeCount(reviewId)}", color = if (myVote == VoteType.LIKE) ColorAccent else ColorMuted, fontSize = 12.sp)
        }
        Spacer(Modifier.width(6.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .clickable { vm.setVote(reviewId, VoteType.DISLIKE) }
                .padding(horizontal = 8.dp, vertical = 4.dp),
        ) {
            Icon(
                imageVector = if (myVote == VoteType.DISLIKE) Icons.Filled.ThumbDown else Icons.Outlined.ThumbDown,
                contentDescription = "Não curtir", modifier = Modifier.size(15.dp),
                tint = if (myVote == VoteType.DISLIKE) ColorAccent2 else ColorMuted,
            )
            Spacer(Modifier.width(4.dp))
            Text("${vm.dislikeCount(reviewId)}", color = if (myVote == VoteType.DISLIKE) ColorAccent2 else ColorMuted, fontSize = 12.sp)
        }
    }
}

@Composable
fun ReviewRow(vm: AppViewModel, author: UserProfile, review: Review, onAuthorClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        Avatar(author, size = 36)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Text(author.name, color = ColorText, fontWeight = FontWeight.Bold, fontSize = 14.sp,
                    modifier = Modifier.clickable(onClick = onAuthorClick))
                Text(formatDate(review.createdAt), color = ColorMuted, fontSize = 11.sp)
            }
            StarsDisplay(review.rating.toFloat(), size = 13)
            Spacer(Modifier.height(4.dp))
            Text(review.comment, color = ColorText.copy(alpha = 0.9f), fontSize = 13.sp, lineHeight = 18.sp)
            VoteRow(vm, review.id)
        }
    }
    HorizontalDivider(color = ColorLine)
}

/* ---------------------------------------------------------
   LISTA DE PERFIS
--------------------------------------------------------- */

@Composable
fun UsersScreen(vm: AppViewModel) {
    var query by rememberSaveable { mutableStateOf("") }
    val filtered = vm.users.filter { it.name.contains(query, ignoreCase = true) }

    LazyColumn(Modifier.fillMaxSize().padding(16.dp)) {
        item {
            Text("Perfis", color = ColorAccent, fontWeight = FontWeight.Bold, fontSize = 18.sp, modifier = Modifier.padding(bottom = 12.dp))
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Buscar perfil pelo nome...", color = ColorMuted) },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, tint = ColorMuted) },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = ColorAccent, unfocusedBorderColor = ColorLine,
                    focusedContainerColor = ColorSurface2, unfocusedContainerColor = ColorSurface2,
                    focusedTextColor = ColorText, unfocusedTextColor = ColorText,
                ),
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
            )
            if (query.isNotBlank() && filtered.isEmpty()) {
                Text("Nenhum perfil encontrado com esse nome.", color = ColorMuted, fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp))
            }
        }
        items(filtered) { u ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 10.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(ColorSurface)
                    .border(1.dp, ColorLine, RoundedCornerShape(8.dp))
                    .clickable { vm.screen = Screen.Profile(u.id) }
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Avatar(u, size = 44)
                Spacer(Modifier.width(14.dp))
                Column {
                    Text(
                        u.name + if (u.id == vm.currentUserId) " (você)" else "",
                        color = ColorText, fontWeight = FontWeight.Bold, fontSize = 14.sp,
                    )
                    Text(u.bio.ifBlank { "Sem bio ainda." }, color = ColorMuted, fontSize = 12.sp)
                }
            }
        }
    }
}

/* ---------------------------------------------------------
   PERFIL — dados + reviews da pessoa
--------------------------------------------------------- */

@Composable
fun ProfileScreen(vm: AppViewModel, userId: String) {
    val user = vm.users.find { it.id == userId } ?: return
    val isOwn = userId == vm.currentUserId
    val userReviews = vm.reviews.filter { it.userId == userId }.sortedByDescending { it.createdAt }

    LazyColumn(Modifier.fillMaxSize().padding(16.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
                Avatar(user, size = 72)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(user.name, color = ColorText, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    Text(user.bio.ifBlank { "Sem bio ainda." }, color = ColorMuted, fontSize = 13.sp)
                }
                if (isOwn) {
                    OutlinedButton(
                        onClick = { vm.screen = Screen.EditProfile },
                        border = androidx.compose.foundation.BorderStroke(1.dp, ColorLine),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = ColorText),
                    ) {
                        Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Editar", fontSize = 12.sp)
                    }
                }
            }
            Text("Reviews escritas (${userReviews.size})", color = ColorAccent, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Spacer(Modifier.height(8.dp))
        }

        if (userReviews.isEmpty()) {
            item {
                Box(Modifier.fillMaxWidth().padding(vertical = 30.dp), contentAlignment = Alignment.Center) {
                    Text("Nenhuma review escrita ainda.", color = ColorMuted)
                }
            }
        } else {
            items(userReviews) { r ->
                val movie = vm.movies.find { it.tmdbId == r.movieId }
                if (movie != null) {
                    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
                        MoviePoster(
                            movie.title, movie.genre, movie.posterPath,
                            modifier = Modifier.size(width = 44.dp, height = 62.dp).clip(RoundedCornerShape(6.dp)),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    "${movie.title} (${movie.year ?: "—"})", color = ColorText, fontWeight = FontWeight.Bold, fontSize = 14.sp,
                                    modifier = Modifier.clickable { vm.screen = Screen.MovieDetail(movie.tmdbId) },
                                )
                                Text(formatDate(r.createdAt), color = ColorMuted, fontSize = 11.sp)
                            }
                            StarsDisplay(r.rating.toFloat(), size = 13)
                            Text(r.comment, color = ColorText.copy(alpha = 0.9f), fontSize = 13.sp, lineHeight = 18.sp)
                            VoteRow(vm, r.id)
                        }
                    }
                    HorizontalDivider(color = ColorLine)
                }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

/* ---------------------------------------------------------
   EDITAR PERFIL (diálogo)
--------------------------------------------------------- */

@Composable
fun EditProfileDialog(vm: AppViewModel) {
    val user = vm.currentUser ?: return
    var name by remember { mutableStateOf(user.name) }
    var bio by remember { mutableStateOf(user.bio) }
    var colorIndex by remember { mutableStateOf(user.avatarColorIndex) }

    Dialog(onDismissRequest = { vm.screen = Screen.Profile(user.id) }) {
        Column(
            Modifier
                .background(ColorSurface, RoundedCornerShape(10.dp))
                .border(1.dp, ColorLine, RoundedCornerShape(10.dp))
                .padding(22.dp),
        ) {
            Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Text("Editar perfil", color = ColorAccent, fontWeight = FontWeight.Bold, fontSize = 20.sp)
                IconButton(onClick = { vm.screen = Screen.Profile(user.id) }) {
                    Icon(Icons.Filled.Close, contentDescription = null, tint = ColorMuted)
                }
            }
            Spacer(Modifier.height(10.dp))
            AppTextField("Nome", name, { name = it })
            AppTextField("Bio", bio, { bio = it }, minLines = 3)
            Text("COR DO AVATAR", color = ColorMuted, fontSize = 11.sp)
            Spacer(Modifier.height(6.dp))
            Row {
                AvatarPalette.forEachIndexed { i, c ->
                    Box(
                        Modifier
                            .padding(end = 8.dp)
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(c)
                            .border(2.dp, if (colorIndex == i) ColorText else Color.Transparent, CircleShape)
                            .clickable { colorIndex = i },
                    )
                }
            }
            Spacer(Modifier.height(18.dp))
            Button(
                onClick = {
                    vm.editProfile(name, bio, colorIndex)
                    vm.screen = Screen.Profile(user.id)
                },
                colors = ButtonDefaults.buttonColors(containerColor = ColorAccent, contentColor = ColorBg),
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Salvar alterações")
            }
        }
    }
}
