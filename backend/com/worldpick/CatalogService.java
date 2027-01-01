package com.worldpick;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Queries TMDB and AniList on the Java backend by translating category,
 * subcategory, genre, year, IMDb rating range, search query, sort order,
 * and pagination directly into upstream API parameters.
 */
public class CatalogService {

    public static final int PAGE_SIZE = 16;

    private static final List<String> ALL_GENRES = List.of(
        "Action", "Adventure", "Animation", "Comedy", "Crime", "Documentary",
        "Drama", "Family", "Fantasy", "History", "Horror", "Mystery",
        "Romance", "Sci-Fi", "Thriller", "War", "Western"
    );

    private static final List<String> ANILIST_GENRES = List.of(
        "Action", "Adventure", "Comedy", "Drama", "Fantasy", "Horror",
        "Mecha", "Music", "Mystery", "Psychological", "Romance", "Sci-Fi",
        "Slice of Life", "Sports", "Supernatural", "Thriller"
    );

    private static final Map<String, Integer> MOVIE_GENRE_IDS = Map.ofEntries(
        Map.entry("Action", 28),
        Map.entry("Adventure", 12),
        Map.entry("Animation", 16),
        Map.entry("Comedy", 35),
        Map.entry("Crime", 80),
        Map.entry("Documentary", 99),
        Map.entry("Drama", 18),
        Map.entry("Family", 10751),
        Map.entry("Fantasy", 14),
        Map.entry("History", 36),
        Map.entry("Horror", 27),
        Map.entry("Mystery", 9648),
        Map.entry("Romance", 10749),
        Map.entry("Sci-Fi", 878),
        Map.entry("Thriller", 53),
        Map.entry("War", 10752),
        Map.entry("Western", 37)
    );

    private static final Map<String, Integer> TV_GENRE_IDS = Map.ofEntries(
        Map.entry("Action", 10759),
        Map.entry("Adventure", 10759),
        Map.entry("Animation", 16),
        Map.entry("Comedy", 35),
        Map.entry("Crime", 80),
        Map.entry("Documentary", 99),
        Map.entry("Drama", 18),
        Map.entry("Family", 10751),
        Map.entry("Fantasy", 10765),
        Map.entry("Mystery", 9648),
        Map.entry("Sci-Fi", 10765),
        Map.entry("Western", 37)
    );

    private final HttpClient http = HttpClient.newBuilder()
        .version(HttpClient.Version.HTTP_1_1)
        .connectTimeout(Duration.ofSeconds(15))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build();

    private final ExecutorService apiPool = Executors.newFixedThreadPool(16);
    private final Map<String, String> queryCache = new ConcurrentHashMap<>();
    private final Map<String, MediaItem> detailCache = new ConcurrentHashMap<>();
    private final Map<String, MediaItem> itemById = new ConcurrentHashMap<>();

    public boolean isTmdbConfiguredOnServer() {
        String env = System.getenv("TMDB_API_KEY");
        return env != null && !env.isBlank();
    }

    public String queryCatalogJson(
        String category,
        String sub,
        String genre,
        String year,
        String imdbRange,
        String q,
        String sort,
        int page,
        String idsParam,
        String headerTmdbKey,
        boolean loadMore,
        boolean latest
    ) {
        String tmdbKey = resolveTmdbKey(headerTmdbKey);
        boolean tmdbActive = !tmdbKey.isEmpty();
        boolean useAniList = "Animation".equals(category) && !"cartoons".equals(sub);

        if (!useAniList && tmdbKey.isEmpty()) {
            return buildResponseJson(List.of(), 0, 1, 1, false);
        }

        if (idsParam != null && !idsParam.isBlank()) {
            return queryWatchlistJson(idsParam, category, sub, genre, year, imdbRange, q, sort, page, tmdbActive);
        }

        int safePage = Math.max(1, page);
        String search = q == null ? "" : q.trim();
        String safeYear = year == null || year.isBlank() ? "all" : year.trim();
        String cacheKey = String.join("|", category, sub, genre, safeYear, imdbRange, search, sort, String.valueOf(safePage), String.valueOf(latest), useAniList ? "anilist" : tmdbKey);
        String cached = queryCache.get(cacheKey);
        if (cached != null && !loadMore) {
            return cached;
        }

        QueryResult result;
        if (useAniList) {
            result = queryAniList(search, sub, genre, safeYear, imdbRange, sort, safePage, latest);
            if (result.items().isEmpty() && !tmdbKey.isEmpty() && search.isEmpty()) {
                result = discoverTmdbGlobal(category, sub, genre, safeYear, imdbRange, sort, safePage, tmdbKey, latest);
            }
        } else {
            result = !search.isEmpty()
                ? searchTmdbGlobal(search, category, sub, genre, safeYear, imdbRange, sort, safePage, tmdbKey)
                : discoverTmdbGlobal(category, sub, genre, safeYear, imdbRange, sort, safePage, tmdbKey, latest);
        }

        for (MediaItem item : result.items()) {
            itemById.put(item.id, item);
        }

        String json = buildResponseJson(result.items(), result.total(), safePage, result.totalPages(), tmdbActive, useAniList ? ANILIST_GENRES : ALL_GENRES);
        if (!result.items().isEmpty()) {
            queryCache.put(cacheKey, json);
        }
        return json;
    }

    private record QueryResult(List<MediaItem> items, int total, int totalPages) {}

    private QueryResult discoverTmdbGlobal(
        String category,
        String sub,
        String genre,
        String year,
        String imdbRange,
        String sort,
        int page,
        String tmdbKey,
        boolean latest
    ) {
        String ratingParams = buildRatingParams(imdbRange);
        String fromDate = java.time.LocalDate.now().minusDays(60).toString();
        String toDate = java.time.LocalDate.now().plusDays(30).toString();
        String movieYearParams = latest
            ? "&primary_release_date.gte=" + fromDate + "&primary_release_date.lte=" + toDate
            : buildMovieYearParams(year);
        String tvYearParams = latest
            ? "&first_air_date.gte=" + fromDate + "&first_air_date.lte=" + toDate
            : buildTvYearParams(year);
        String effectiveSort = latest && ("rating".equals(sort) || "default".equals(sort)) ? "newest" : sort;
        boolean isRegionalSub = sub != null && !"all".equals(sub) && !"hollywood".equals(sub);
        String movieMinVotes = latest ? "0" : (isRegionalSub ? "5" : "50");
        String tvMinVotes = latest ? "0" : (isRegionalSub ? "5" : "30");

        if ("Movie".equals(category)) {
            StringBuilder q = new StringBuilder();
            q.append("page=").append(page)
             .append("&sort_by=").append(mapMovieSort(effectiveSort))
             .append("&vote_count.gte=").append(movieMinVotes)
             .append(ratingParams)
             .append(movieYearParams);
            if ("northindian".equals(sub) || "bollywood".equals(sub)) q.append("&with_origin_country=IN&with_original_language=hi%7Cgu%7Cbn%7Cmr");
            else if ("hindi".equals(sub)) q.append("&with_origin_country=IN&with_original_language=hi");
            else if ("gujarati".equals(sub)) q.append("&with_origin_country=IN&with_original_language=gu");
            else if ("bengali".equals(sub)) q.append("&with_origin_country=IN&with_original_language=bn");
            else if ("marathi".equals(sub)) q.append("&with_origin_country=IN&with_original_language=mr");
            else if ("southindian".equals(sub)) q.append("&with_origin_country=IN&with_original_language=ta%7Cte%7Cml%7Ckn");
            else if ("tamil".equals(sub)) q.append("&with_origin_country=IN&with_original_language=ta");
            else if ("malayalam".equals(sub)) q.append("&with_origin_country=IN&with_original_language=ml");
            else if ("telugu".equals(sub)) q.append("&with_origin_country=IN&with_original_language=te");
            else if ("kannada".equals(sub)) q.append("&with_origin_country=IN&with_original_language=kn");
            else if ("cmovies".equals(sub)) q.append("&with_original_language=zh");
            else if ("kmovies".equals(sub)) q.append("&with_original_language=ko");
            else if ("hollywood".equals(sub)) q.append("&with_original_language=en");

            Integer gid = MOVIE_GENRE_IDS.get(genre);
            if (gid != null) q.append("&with_genres=").append(gid);

            QueryResult res = fetchDiscoverMoviesPage(q.toString(), tmdbKey, sub, page);
            if ("profit".equals(sort) || "budget".equals(sort)) {
                List<MediaItem> sorted = new ArrayList<>(res.items());
                sorted.sort(buildComparator(sort));
                return new QueryResult(sorted, res.total(), res.totalPages());
            }
            return res;
        }

        if ("Series".equals(category)) {
            StringBuilder q = new StringBuilder();
            q.append("page=").append(page)
             .append("&sort_by=").append(mapTvSort(effectiveSort))
             .append("&vote_count.gte=").append(tvMinVotes)
             .append(ratingParams)
             .append(tvYearParams);
            if ("cdrama".equals(sub)) q.append("&with_original_language=zh");
            else if ("kdrama".equals(sub)) q.append("&with_original_language=ko");
            else if ("wseries".equals(sub)) q.append("&with_original_language=en");
            else if ("iseries".equals(sub)) q.append("&with_origin_country=IN");

            Integer gid = TV_GENRE_IDS.get(genre);
            if (gid != null) q.append("&with_genres=").append(gid).append("&without_genres=16");
            else q.append("&without_genres=16");

            return fetchDiscoverTvPage(q.toString(), tmdbKey, "Series", sub, page);
        }

        if ("Animation".equals(category)) {
            StringBuilder q = new StringBuilder();
            q.append("page=").append(page)
             .append("&sort_by=").append(mapTvSort(effectiveSort))
             .append("&vote_count.gte=").append(latest ? "0" : "25")
             .append(ratingParams)
             .append(tvYearParams);
            if ("anime".equals(sub)) q.append("&with_original_language=ja");
            else if ("donghua".equals(sub)) q.append("&with_original_language=zh");
            else if ("cartoons".equals(sub)) q.append("&with_original_language=en");

            Integer gid = TV_GENRE_IDS.get(genre);
            if (gid != null && gid != 16) q.append("&with_genres=16,").append(gid);
            else q.append("&with_genres=16");

            return fetchDiscoverTvPage(q.toString(), tmdbKey, "Animation", sub, page);
        }

        StringBuilder mq = new StringBuilder();
        mq.append("page=").append(page).append("&sort_by=").append(mapMovieSort(effectiveSort)).append("&vote_count.gte=").append(latest ? "0" : "80").append(ratingParams).append(movieYearParams);
        Integer mGid = MOVIE_GENRE_IDS.get(genre);
        if (mGid != null) mq.append("&with_genres=").append(mGid);

        StringBuilder tq = new StringBuilder();
        tq.append("page=").append(page).append("&sort_by=").append(mapTvSort(effectiveSort)).append("&vote_count.gte=").append(latest ? "0" : "50").append(ratingParams).append(tvYearParams);
        Integer tGid = TV_GENRE_IDS.get(genre);
        if (tGid != null) tq.append("&with_genres=").append(tGid);

        CompletableFuture<QueryResult> moviesFut = CompletableFuture.supplyAsync(
            () -> fetchDiscoverMoviesPage(mq.toString(), tmdbKey, "all", page, 8));
        CompletableFuture<QueryResult> tvFut = CompletableFuture.supplyAsync(
            () -> fetchDiscoverTvPage(tq.toString(), tmdbKey, "Series", "all", page, 8));

        QueryResult mRes = moviesFut.join();
        QueryResult tRes = tvFut.join();

        List<MediaItem> combined = new ArrayList<>();
        combined.addAll(mRes.items());
        combined.addAll(tRes.items());
        if (!"default".equals(sort) && !"popularity".equals(sort) && !"trending".equals(sort)) {
            combined.sort(buildComparator(sort));
        }

        int total = mRes.total() + tRes.total();
        int totalPages = Math.max(1, Math.min(500, Math.max(mRes.totalPages(), tRes.totalPages())));
        return new QueryResult(combined, total, totalPages);
    }

    private QueryResult searchTmdbGlobal(
        String search,
        String category,
        String sub,
        String genre,
        String year,
        String imdbRange,
        String sort,
        int page,
        String tmdbKey
    ) {
        String encoded = URLEncoder.encode(search, StandardCharsets.UTF_8);
        String exactYearMovie = isExactYear(year) ? "&primary_release_year=" + year : "";
        String exactYearTv = isExactYear(year) ? "&first_air_date_year=" + year : "";
        List<MediaItem> collected = new ArrayList<>();
        int total = 0;
        int totalPages = 1;

        boolean wantMovies = "all".equals(category) || "Movie".equals(category);
        boolean wantTv = "all".equals(category) || "Series".equals(category) || "Animation".equals(category);

        CompletableFuture<QueryResult> mFut = wantMovies
            ? CompletableFuture.supplyAsync(() -> fetchSearchMoviesPage("query=" + encoded + "&page=" + page + exactYearMovie, tmdbKey, sub, "all".equals(category) ? 8 : PAGE_SIZE))
            : CompletableFuture.completedFuture(new QueryResult(List.of(), 0, 1));
        CompletableFuture<QueryResult> tFut = wantTv
            ? CompletableFuture.supplyAsync(() -> fetchSearchTvPage("query=" + encoded + "&page=" + page + exactYearTv, tmdbKey, category, sub, "all".equals(category) ? 8 : PAGE_SIZE))
            : CompletableFuture.completedFuture(new QueryResult(List.of(), 0, 1));

        QueryResult mr = mFut.join();
        QueryResult tr = tFut.join();
        collected.addAll(mr.items());
        collected.addAll(tr.items());
        total = mr.total() + tr.total();
        totalPages = Math.max(mr.totalPages(), tr.totalPages());

        boolean hasSecondaryFilter = !"all".equals(sub) || !"all".equals(genre) || !"all".equals(imdbRange) || (!"all".equals(year) && !isExactYear(year));
        List<MediaItem> filtered = new ArrayList<>();
        for (MediaItem item : collected) {
            if (!matchesSubFilter(item, sub)) continue;
            if (!"all".equals(genre) && !item.genres.contains(genre)) continue;
            if (!matchesYearFilter(item.year, year)) continue;
            if (!matchesImdbRange(item.imdb, imdbRange)) continue;
            filtered.add(item);
        }
        filtered.sort(buildComparator(sort));
        int finalTotal = (totalPages <= 1 || (hasSecondaryFilter && totalPages <= 1)) ? filtered.size() : Math.max(filtered.size(), total);
        int finalPages = filtered.isEmpty() && page == 1 ? 1 : Math.max(1, totalPages);
        return new QueryResult(filtered, finalTotal, finalPages);
    }

    private QueryResult fetchDiscoverMoviesPage(String query, String tmdbKey, String sub, int page) {
        return fetchDiscoverMoviesPage(query, tmdbKey, sub, page, PAGE_SIZE);
    }

    private QueryResult fetchDiscoverMoviesPage(String query, String tmdbKey, String sub, int page, int maxItems) {
        String body = tmdbGet("/discover/movie?" + query, tmdbKey);
        if (body == null) return new QueryResult(List.of(), 0, 1);
        Map<String, Object> root = Json.asObject(Json.parse(body));
        int totalResults = Json.asInt(root.get("total_results"), 0);
        int totalPages = Math.min(500, Math.max(1, Json.asInt(root.get("total_pages"), 1)));
        List<Object> results = Json.asArray(root.get("results"));

        int count = Math.min(maxItems, results.size());
        List<CompletableFuture<MediaItem>> tasks = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            int id = Json.asInt(Json.asObject(results.get(i)).get("id"), 0);
            if (id > 0) {
                tasks.add(CompletableFuture.supplyAsync(() -> fetchMovieDetail(id, tmdbKey, sub), apiPool));
            }
        }
        List<MediaItem> out = new ArrayList<>();
        for (CompletableFuture<MediaItem> t : tasks) {
            MediaItem m = t.join();
            if (m != null) out.add(m);
        }
        if (results.size() < maxItems) {
            totalPages = Math.min(totalPages, Math.max(1, page));
        }
        return new QueryResult(out, totalResults, totalPages);
    }

    private QueryResult fetchSearchMoviesPage(String query, String tmdbKey, String sub, int maxItems) {
        String body = tmdbGet("/search/movie?" + query, tmdbKey);
        if (body == null) return new QueryResult(List.of(), 0, 1);
        Map<String, Object> root = Json.asObject(Json.parse(body));
        int totalResults = Json.asInt(root.get("total_results"), 0);
        int totalPages = Math.min(500, Math.max(1, Json.asInt(root.get("total_pages"), 1)));
        List<Object> results = Json.asArray(root.get("results"));

        int count = Math.min(maxItems, results.size());
        List<CompletableFuture<MediaItem>> tasks = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            int id = Json.asInt(Json.asObject(results.get(i)).get("id"), 0);
            if (id > 0) {
                tasks.add(CompletableFuture.supplyAsync(() -> fetchMovieDetail(id, tmdbKey, sub), apiPool));
            }
        }
        List<MediaItem> out = new ArrayList<>();
        for (CompletableFuture<MediaItem> t : tasks) {
            MediaItem m = t.join();
            if (m != null) out.add(m);
        }
        return new QueryResult(out, totalResults, totalPages);
    }

    private QueryResult fetchDiscoverTvPage(String query, String tmdbKey, String type, String sub, int page) {
        return fetchDiscoverTvPage(query, tmdbKey, type, sub, page, PAGE_SIZE);
    }

    private QueryResult fetchDiscoverTvPage(String query, String tmdbKey, String type, String sub, int page, int maxItems) {
        String body = tmdbGet("/discover/tv?" + query, tmdbKey);
        if (body == null) return new QueryResult(List.of(), 0, 1);
        Map<String, Object> root = Json.asObject(Json.parse(body));
        int totalResults = Json.asInt(root.get("total_results"), 0);
        int totalPages = Math.min(500, Math.max(1, Json.asInt(root.get("total_pages"), 1)));
        List<Object> results = Json.asArray(root.get("results"));

        int count = Math.min(maxItems, results.size());
        List<CompletableFuture<MediaItem>> tasks = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            int id = Json.asInt(Json.asObject(results.get(i)).get("id"), 0);
            if (id > 0) {
                tasks.add(CompletableFuture.supplyAsync(() -> fetchTvDetail(id, tmdbKey, type, sub), apiPool));
            }
        }
        List<MediaItem> out = new ArrayList<>();
        for (CompletableFuture<MediaItem> t : tasks) {
            MediaItem m = t.join();
            if (m != null) out.add(m);
        }
        if (results.size() < maxItems) {
            totalPages = Math.min(totalPages, Math.max(1, page));
        }
        return new QueryResult(out, totalResults, totalPages);
    }

    private QueryResult fetchSearchTvPage(String query, String tmdbKey, String category, String sub, int maxItems) {
        String body = tmdbGet("/search/tv?" + query, tmdbKey);
        if (body == null) return new QueryResult(List.of(), 0, 1);
        Map<String, Object> root = Json.asObject(Json.parse(body));
        int totalResults = Json.asInt(root.get("total_results"), 0);
        int totalPages = Math.min(500, Math.max(1, Json.asInt(root.get("total_pages"), 1)));
        List<Object> results = Json.asArray(root.get("results"));

        int count = Math.min(maxItems, results.size());
        List<CompletableFuture<MediaItem>> tasks = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            int id = Json.asInt(Json.asObject(results.get(i)).get("id"), 0);
            if (id > 0) {
                String targetType = "Animation".equals(category) ? "Animation" : "Series";
                tasks.add(CompletableFuture.supplyAsync(() -> fetchTvDetail(id, tmdbKey, targetType, sub), apiPool));
            }
        }
        List<MediaItem> out = new ArrayList<>();
        for (CompletableFuture<MediaItem> t : tasks) {
            MediaItem m = t.join();
            if (m != null) out.add(m);
        }
        return new QueryResult(out, totalResults, totalPages);
    }

    private MediaItem fetchMovieDetail(int id, String tmdbKey, String sub) {
        String dKey = "m-" + id + "-" + (sub == null ? "all" : sub);
        MediaItem cached = detailCache.get(dKey);
        if (cached != null) return cached;

        String detailBody = tmdbGet("/movie/" + id + "?append_to_response=reviews,videos", tmdbKey);
        if (detailBody == null) return null;
        Map<String, Object> d = Json.asObject(Json.parse(detailBody));
        if (!d.containsKey("id")) return null;

        long budget = (long) Json.asDouble(d.get("budget"), 0);
        long revenue = (long) Json.asDouble(d.get("revenue"), 0);
        Integer budgetM = budget > 0 ? (int) Math.round(budget / 1_000_000.0) : null;
        Integer boxOfficeM = revenue > 0 ? (int) Math.round(revenue / 1_000_000.0) : null;

        double vote = d.get("vote_average") != null
            ? Math.round(Json.asDouble(d.get("vote_average"), 8.0) * 10.0) / 10.0
            : 8.0;

        List<MediaItem.Review> reviews = extractReviews(Json.asObject(d.get("reviews")), vote);
        List<String> genres = extractGenres(Json.asArray(d.get("genres")), "Drama");

        String origLang = Json.asString(d.get("original_language"), "en");
        String catId;
        String catLabel;
        String[] palette;
        if ("hindi".equals(sub)) {
            catId = "hindi"; catLabel = "Hindi Movies"; palette = new String[]{"#4a151b", "#f39c12"};
        } else if ("gujarati".equals(sub)) {
            catId = "gujarati"; catLabel = "Gujarati Movies"; palette = new String[]{"#6e2c00", "#f5b041"};
        } else if ("bengali".equals(sub)) {
            catId = "bengali"; catLabel = "Bengali Movies"; palette = new String[]{"#512e5f", "#ec7063"};
        } else if ("marathi".equals(sub)) {
            catId = "marathi"; catLabel = "Marathi Movies"; palette = new String[]{"#784212", "#f39c12"};
        } else if ("northindian".equals(sub) || "bollywood".equals(sub) || ("all".equals(sub) && Set.of("hi", "gu", "bn", "mr").contains(origLang))) {
            catId = "northindian"; catLabel = "North Indian Movies"; palette = new String[]{"#4a151b", "#f39c12"};
        } else if ("tamil".equals(sub)) {
            catId = "tamil"; catLabel = "Tamil Movies"; palette = new String[]{"#5a1e12", "#e67e22"};
        } else if ("malayalam".equals(sub)) {
            catId = "malayalam"; catLabel = "Malayalam Movies"; palette = new String[]{"#1e4620", "#2ecc71"};
        } else if ("telugu".equals(sub)) {
            catId = "telugu"; catLabel = "Telugu Movies"; palette = new String[]{"#4a235a", "#f1c40f"};
        } else if ("kannada".equals(sub)) {
            catId = "kannada"; catLabel = "Kannada Movies"; palette = new String[]{"#7b241c", "#f39c12"};
        } else if ("southindian".equals(sub) || Set.of("ta", "te", "ml", "kn").contains(origLang)) {
            catId = "southindian"; catLabel = "South Indian Movies"; palette = new String[]{"#5a1e12", "#e67e22"};
        } else if ("cmovies".equals(sub) || "zh".equals(origLang)) {
            catId = "cmovies"; catLabel = "Chinese Movies"; palette = new String[]{"#1a2a3a", "#c94b4b"};
        } else if ("kmovies".equals(sub) || "ko".equals(origLang)) {
            catId = "kmovies"; catLabel = "Korean Movies"; palette = new String[]{"#0b486b", "#f56217"};
        } else {
            catId = "hollywood"; catLabel = "Hollywood"; palette = new String[]{"#0f0c29", "#302b63"};
        }

        String posterPath = Json.asString(d.get("poster_path"), "");
        int runtime = Json.asInt(d.get("runtime"), 120);
        String relDate = Json.asString(d.get("release_date"), "");

        MediaItem item = new MediaItem();
        item.id = "tmdb-m-" + id;
        item.source = "TMDB API";
        item.title = Json.asString(d.get("title"), "Untitled");
        item.originalTitle = Json.asString(d.get("original_title"), item.title);
        item.category = catId;
        item.categoryLabel = catLabel;
        item.type = "Movie";
        item.year = relDate.length() >= 4 ? parseYear(relDate.substring(0, 4), 2024) : 2024;
        item.releaseDate = relDate;
        item.rating = vote;
        item.imdb = vote;
        item.duration = (runtime / 60) + "h " + (runtime % 60) + "m";
        item.language = origLang.toUpperCase(Locale.ROOT);
        item.genres = genres;
        item.poster = posterPath.isEmpty() ? "" : "https://image.tmdb.org/t/p/w500" + posterPath;
        item.trailerUrl = extractTrailerUrl(Json.asObject(d.get("videos")));
        item.palette = palette;
        item.budgetM = budgetM;
        item.boxOfficeM = boxOfficeM;
        item.synopsis = Json.asString(d.get("overview"), "Live movie metadata from TMDB.");
        item.reviews = reviews;
        item.reviewCount = Json.asInt(Json.asObject(d.get("reviews")).get("total_results"), reviews.size());
        detailCache.put(dKey, item);
        return item;
    }

    private MediaItem fetchTvDetail(int id, String tmdbKey, String defaultType, String sub) {
        String dKey = "tv-" + id + "-" + (defaultType == null ? "" : defaultType) + "-" + (sub == null ? "all" : sub);
        MediaItem cached = detailCache.get(dKey);
        if (cached != null) return cached;

        String detailBody = tmdbGet("/tv/" + id + "?append_to_response=reviews,videos", tmdbKey);
        if (detailBody == null) return null;
        Map<String, Object> d = Json.asObject(Json.parse(detailBody));
        if (!d.containsKey("id")) return null;

        double vote = d.get("vote_average") != null
            ? Math.round(Json.asDouble(d.get("vote_average"), 8.0) * 10.0) / 10.0
            : 8.0;

        List<MediaItem.Review> reviews = extractReviews(Json.asObject(d.get("reviews")), vote);
        List<String> genres = extractGenres(Json.asArray(d.get("genres")), "Drama");

        boolean isAnim = "Animation".equals(defaultType) || genres.contains("Animation");
        String origLang = Json.asString(d.get("original_language"), "en");
        String type = isAnim ? "Animation" : "Series";
        String catId;
        String catLabel;
        String[] palette;

        if (isAnim) {
            if ("zh".equals(origLang) || "donghua".equals(sub)) {
                catId = "donghua"; catLabel = "Chinese Donghua"; palette = new String[]{"#141e30", "#00d2ff"};
            } else if ("ja".equals(origLang) || "anime".equals(sub)) {
                catId = "anime"; catLabel = "Japanese Anime"; palette = new String[]{"#134e5e", "#71b280"};
            } else {
                catId = "cartoons"; catLabel = "Western Cartoons"; palette = new String[]{"#2c003e", "#ff2e63"};
            }
        } else {
            if ("zh".equals(origLang) || "cdrama".equals(sub)) {
                catId = "cdrama"; catLabel = "Chinese Drama"; palette = new String[]{"#1a2a3a", "#c94b4b"};
            } else if ("ko".equals(origLang) || "kdrama".equals(sub)) {
                catId = "kdrama"; catLabel = "Korean Drama"; palette = new String[]{"#0b486b", "#f56217"};
            } else if ("iseries".equals(sub) || Set.of("hi", "ta", "te").contains(origLang)) {
                catId = "iseries"; catLabel = "Indian Series"; palette = new String[]{"#3d2c2e", "#d4a373"};
            } else {
                catId = "wseries"; catLabel = "Western Series"; palette = new String[]{"#16222a", "#3a6073"};
            }
        }

        String posterPath = Json.asString(d.get("poster_path"), "");
        int seasons = Json.asInt(d.get("number_of_seasons"), 1);
        String airDate = Json.asString(d.get("first_air_date"), "");

        MediaItem item = new MediaItem();
        item.id = "tmdb-tv-" + id;
        item.source = "TMDB API";
        item.title = Json.asString(d.get("name"), "Untitled");
        item.originalTitle = Json.asString(d.get("original_name"), item.title);
        item.category = catId;
        item.categoryLabel = catLabel;
        item.type = type;
        item.year = airDate.length() >= 4 ? parseYear(airDate.substring(0, 4), 2024) : 2024;
        item.releaseDate = airDate;
        item.rating = vote;
        item.imdb = vote;
        item.duration = seasons + (seasons == 1 ? " Season" : " Seasons");
        item.language = origLang.toUpperCase(Locale.ROOT);
        item.genres = genres;
        item.poster = posterPath.isEmpty() ? "" : "https://image.tmdb.org/t/p/w500" + posterPath;
        item.trailerUrl = extractTrailerUrl(Json.asObject(d.get("videos")));
        item.palette = palette;
        item.synopsis = Json.asString(d.get("overview"), "Live TV metadata from TMDB.");
        item.reviews = reviews;
        item.reviewCount = Json.asInt(Json.asObject(d.get("reviews")).get("total_results"), reviews.size());
        detailCache.put(dKey, item);
        return item;
    }

    private String extractTrailerUrl(Map<String, Object> videosObj) {
        String fallbackKey = "";
        for (Object entry : Json.asArray(videosObj.get("results"))) {
            Map<String, Object> v = Json.asObject(entry);
            String site = Json.asString(v.get("site"), "");
            String key = Json.asString(v.get("key"), "");
            String type = Json.asString(v.get("type"), "");
            if ("YouTube".equalsIgnoreCase(site) && !key.isEmpty()) {
                if ("Trailer".equalsIgnoreCase(type)) {
                    return "https://www.youtube.com/watch?v=" + key;
                }
                if (fallbackKey.isEmpty()) {
                    fallbackKey = key;
                }
            }
        }
        return fallbackKey.isEmpty() ? "" : "https://www.youtube.com/watch?v=" + fallbackKey;
    }

    private List<MediaItem.Review> extractReviews(Map<String, Object> revObj, double fallbackScore) {
        List<MediaItem.Review> reviews = new ArrayList<>();
        for (Object rEntry : Json.asArray(revObj.get("results"))) {
            Map<String, Object> r = Json.asObject(rEntry);
            String author = Json.asString(r.get("author"), "TMDB Reviewer");
            Object rVal = Json.asObject(r.get("author_details")).get("rating");
            double rScore = rVal != null ? Json.asDouble(rVal, fallbackScore) : fallbackScore;
            String content = Json.asString(r.get("content"), "");
            if (content.length() > 260) content = content.substring(0, 260) + "…";
            reviews.add(new MediaItem.Review(author, String.format(Locale.ROOT, "%.1f", rScore), content));
            if (reviews.size() >= 5) break;
        }
        return reviews;
    }

    private List<String> extractGenres(List<Object> arr, String fallback) {
        List<String> genres = new ArrayList<>();
        for (Object g : arr) {
            String name = Json.asString(Json.asObject(g).get("name"), "");
            if ("Science Fiction".equals(name)) name = "Sci-Fi";
            if (!name.isEmpty()) genres.add(name);
            if (genres.size() >= 3) break;
        }
        if (genres.isEmpty()) genres.add(fallback);
        return genres;
    }

    private String queryWatchlistJson(
        String idsParam, String category, String sub, String genre, String year, String imdbRange, String q, String sort, int page, boolean tmdbActive
    ) {
        List<MediaItem> matched = new ArrayList<>();
        String searchLower = q == null ? "" : q.trim().toLowerCase(Locale.ROOT);
        for (String id : idsParam.split(",")) {
            MediaItem item = itemById.get(id.trim());
            if (item == null) continue;
            if (!"all".equals(category) && !category.equals(item.type)) continue;
            if (!matchesSubFilter(item, sub)) continue;
            if (!"all".equals(genre) && !item.genres.contains(genre)) continue;
            if (!matchesYearFilter(item.year, year)) continue;
            if (!matchesImdbRange(item.imdb, imdbRange)) continue;
            if (!searchLower.isEmpty() && !item.title.toLowerCase(Locale.ROOT).contains(searchLower)) continue;
            matched.add(item);
        }
        matched.sort(buildComparator(sort));
        int total = matched.size();
        int totalPages = Math.max(1, (int) Math.ceil((double) total / PAGE_SIZE));
        int safePage = Math.max(1, Math.min(page, totalPages));
        int start = (safePage - 1) * PAGE_SIZE;
        List<MediaItem> pageItems = start < total ? matched.subList(start, Math.min(start + PAGE_SIZE, total)) : List.of();
        return buildResponseJson(pageItems, total, safePage, totalPages, tmdbActive);
    }

    private String buildResponseJson(List<MediaItem> pageItems, int total, int page, int totalPages, boolean tmdbActive) {
        return buildResponseJson(pageItems, total, page, totalPages, tmdbActive, ALL_GENRES);
    }

    private String buildResponseJson(List<MediaItem> pageItems, int total, int page, int totalPages, boolean tmdbActive, List<String> genreList) {
        StringBuilder sb = new StringBuilder(4096);
        sb.append('{')
            .append("\"total\":").append(total).append(',')
            .append("\"page\":").append(page).append(',')
            .append("\"totalPages\":").append(totalPages).append(',')
            .append("\"pageSize\":").append(PAGE_SIZE).append(',')
            .append("\"tmdbActive\":").append(tmdbActive).append(',')
            .append("\"counts\":{")
                .append("\"all\":").append(total).append(',')
                .append("\"Series\":").append(total).append(',')
                .append("\"Movie\":").append(total).append(',')
                .append("\"Animation\":").append(total)
            .append("},\"genres\":[");
        for (int i = 0; i < genreList.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(Json.quote(genreList.get(i)));
        }
        sb.append("],\"items\":[");
        for (int i = 0; i < pageItems.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(pageItems.get(i).toJson());
        }
        sb.append("]}");
        return sb.toString();
    }

    private String buildRatingParams(String imdbRange) {
        if (imdbRange == null || imdbRange.isBlank() || "all".equals(imdbRange)) return "";
        String[] parts = imdbRange.split("-");
        if (parts.length != 2) return "";
        return "&vote_average.gte=" + parts[0] + "&vote_average.lte=" + parts[1];
    }

    private String buildMovieYearParams(String year) {
        if (year == null || year.isBlank() || "all".equals(year)) return "";
        if (isExactYear(year)) return "&primary_release_year=" + year;
        if ("before-1980".equals(year)) return "&primary_release_date.lte=1979-12-31";
        String[] parts = year.split("-");
        if (parts.length == 2 && isExactYear(parts[0]) && isExactYear(parts[1])) {
            return "&primary_release_date.gte=" + parts[0] + "-01-01&primary_release_date.lte=" + parts[1] + "-12-31";
        }
        return "";
    }

    private String buildTvYearParams(String year) {
        if (year == null || year.isBlank() || "all".equals(year)) return "";
        if (isExactYear(year)) return "&first_air_date_year=" + year;
        if ("before-1980".equals(year)) return "&first_air_date.lte=1979-12-31";
        String[] parts = year.split("-");
        if (parts.length == 2 && isExactYear(parts[0]) && isExactYear(parts[1])) {
            return "&first_air_date.gte=" + parts[0] + "-01-01&first_air_date.lte=" + parts[1] + "-12-31";
        }
        return "";
    }

    private static boolean matchesSubFilter(MediaItem item, String sub) {
        if (sub == null || sub.isBlank() || "all".equals(sub)) return true;
        String lang = item.language == null ? "" : item.language.toUpperCase(Locale.ROOT);
        return switch (sub) {
            case "northindian", "bollywood" -> Set.of("HI", "GU", "BN", "MR").contains(lang);
            case "hindi" -> "HI".equals(lang);
            case "gujarati" -> "GU".equals(lang);
            case "bengali" -> "BN".equals(lang);
            case "marathi" -> "MR".equals(lang);
            case "southindian" -> Set.of("TA", "TE", "ML", "KN").contains(lang);
            case "tamil" -> "TA".equals(lang);
            case "malayalam" -> "ML".equals(lang);
            case "telugu" -> "TE".equals(lang);
            case "kannada" -> "KN".equals(lang);
            case "cmovies", "cdrama", "donghua" -> "ZH".equals(lang);
            case "kmovies", "kdrama" -> "KO".equals(lang);
            case "hollywood", "wseries", "cartoons" -> "EN".equals(lang);
            case "anime" -> "JA".equals(lang);
            default -> true;
        };
    }

    private static boolean isExactYear(String s) {
        return s != null && s.matches("\\d{4}");
    }

    private static boolean matchesYearFilter(int itemYear, String yearFilter) {
        if (yearFilter == null || yearFilter.isBlank() || "all".equals(yearFilter)) return true;
        if (isExactYear(yearFilter)) return itemYear == parseYear(yearFilter, -1);
        if ("before-1980".equals(yearFilter)) return itemYear < 1980;
        String[] parts = yearFilter.split("-");
        if (parts.length == 2) {
            int min = parseYear(parts[0], 0);
            int max = parseYear(parts[1], 9999);
            return itemYear >= min && itemYear <= max;
        }
        return true;
    }

    private String mapMovieSort(String sort) {
        return switch (sort == null ? "rating" : sort) {
            case "imdb", "rating" -> "vote_average.desc";
            case "boxOffice", "profit", "budget" -> "revenue.desc";
            case "reviews" -> "vote_count.desc";
            case "newest" -> "primary_release_date.desc";
            case "title" -> "title.asc";
            default -> "popularity.desc";
        };
    }

    private String mapTvSort(String sort) {
        return switch (sort == null ? "rating" : sort) {
            case "imdb", "rating" -> "vote_average.desc";
            case "reviews" -> "vote_count.desc";
            case "newest" -> "first_air_date.desc";
            case "title" -> "name.asc";
            default -> "popularity.desc";
        };
    }

    private String resolveTmdbKey(String headerKey) {
        String env = System.getenv("TMDB_API_KEY");
        if (env != null && !env.isBlank()) return env.trim();
        if (headerKey != null && !headerKey.isBlank()) return headerKey.trim();
        return "";
    }

    private boolean matchesImdbRange(double score, String range) {
        if (range == null || range.isBlank() || "all".equals(range)) return true;
        String[] parts = range.split("-");
        if (parts.length != 2) return true;
        try {
            double min = Double.parseDouble(parts[0]);
            double max = Double.parseDouble(parts[1]);
            return max == 10.0 ? (score >= min && score <= max) : (score >= min && score < max);
        } catch (NumberFormatException e) {
            return true;
        }
    }

    private Comparator<MediaItem> buildComparator(String sort) {
        return switch (sort == null ? "rating" : sort) {
            case "imdb" -> Comparator.comparingDouble((MediaItem m) -> m.imdb).reversed();
            case "boxOffice" -> Comparator.comparingInt((MediaItem m) -> m.boxOfficeM == null ? -1 : m.boxOfficeM).reversed();
            case "profit" -> Comparator.comparingInt((MediaItem m) -> {
                    Integer p = m.getProfitPct();
                    return p == null ? Integer.MIN_VALUE : p;
                }).reversed();
            case "budget" -> Comparator.comparingInt((MediaItem m) -> m.budgetM == null ? -1 : m.budgetM).reversed();
            case "reviews" -> Comparator.comparingInt((MediaItem m) -> m.reviewCount).reversed();
            case "newest" -> Comparator.comparingInt((MediaItem m) -> m.year).reversed();
            case "title" -> Comparator.comparing(m -> m.title, String.CASE_INSENSITIVE_ORDER);
            default -> Comparator.comparingDouble((MediaItem m) -> m.rating).reversed();
        };
    }

    private QueryResult queryAniList(
        String search,
        String sub,
        String genre,
        String year,
        String imdbRange,
        String sort,
        int page,
        boolean latest
    ) {
        String gql = """
            query ($page: Int, $perPage: Int, $search: String, $genre: String, $country: CountryCode, $sort: [MediaSort], $startDateGreater: FuzzyDateInt, $startDateLesser: FuzzyDateInt, $averageScoreGreater: Int, $averageScoreLesser: Int) {
              Page(page: $page, perPage: $perPage) {
                pageInfo { total currentPage lastPage hasNextPage }
                media(
                  type: ANIME,
                  isAdult: false,
                  search: $search,
                  genre: $genre,
                  countryOfOrigin: $country,
                  sort: $sort,
                  startDate_greater: $startDateGreater,
                  startDate_lesser: $startDateLesser,
                  averageScore_greater: $averageScoreGreater,
                  averageScore_lesser: $averageScoreLesser
                ) {
                  id
                  title { english romaji native }
                  countryOfOrigin
                  format
                  episodes
                  seasonYear
                  startDate { year month day }
                  averageScore
                  genres
                  description(asHtml: false)
                  coverImage { large extraLarge }
                  trailer { id site }
                  reviews(sort: RATING_DESC, perPage: 5) {
                    nodes {
                      summary
                      score
                      user { name }
                    }
                  }
                }
              }
            }
            """;

        StringBuilder filterVars = new StringBuilder();
        filterVars.append("\"perPage\":").append(PAGE_SIZE);
        if (search != null && !search.isBlank()) {
            filterVars.append(",\"search\":").append(Json.quote(search));
        }
        if (genre != null && !"all".equals(genre) && !"Animation".equals(genre)) {
            filterVars.append(",\"genre\":").append(Json.quote(genre));
        }
        if ("anime".equals(sub)) {
            filterVars.append(",\"country\":\"JP\"");
        } else if ("donghua".equals(sub)) {
            filterVars.append(",\"country\":\"CN\"");
        }

        String aniSort = switch (sort == null ? "default" : sort) {
            case "rating", "imdb" -> "SCORE_DESC";
            case "trending" -> "TRENDING_DESC";
            case "newest" -> "START_DATE_DESC";
            case "title" -> "TITLE_ENGLISH";
            default -> "POPULARITY_DESC";
        };
        if (latest && ("rating".equals(sort) || "default".equals(sort))) aniSort = "START_DATE_DESC";
        filterVars.append(",\"sort\":[").append(Json.quote(aniSort)).append("]");

        if (latest) {
            String from = java.time.LocalDate.now().minusDays(60).toString().replace("-", "");
            String to = java.time.LocalDate.now().plusDays(30).toString().replace("-", "");
            filterVars.append(",\"startDateGreater\":").append(from);
            filterVars.append(",\"startDateLesser\":").append(to);
        } else if (year != null && !"all".equals(year)) {
            if (isExactYear(year)) {
                int y = parseYear(year, 2024);
                filterVars.append(",\"startDateGreater\":").append((y - 1) + "1231");
                filterVars.append(",\"startDateLesser\":").append((y + 1) + "0101");
            } else if ("before-1980".equals(year)) {
                filterVars.append(",\"startDateLesser\":19800101");
            } else {
                String[] parts = year.split("-");
                if (parts.length == 2 && isExactYear(parts[0]) && isExactYear(parts[1])) {
                    int min = parseYear(parts[0], 2000);
                    int max = parseYear(parts[1], 2024);
                    filterVars.append(",\"startDateGreater\":").append((min - 1) + "1231");
                    filterVars.append(",\"startDateLesser\":").append((max + 1) + "0101");
                }
            }
        }

        if (imdbRange != null && !"all".equals(imdbRange)) {
            String[] parts = imdbRange.split("-");
            if (parts.length == 2) {
                try {
                    int minScore = (int) Math.round(Double.parseDouble(parts[0]) * 10);
                    int maxScore = (int) Math.round(Double.parseDouble(parts[1]) * 10);
                    filterVars.append(",\"averageScoreGreater\":").append(Math.max(0, minScore - 1));
                    filterVars.append(",\"averageScoreLesser\":").append(maxScore >= 100 ? 101 : maxScore);
                } catch (NumberFormatException ignored) {}
            }
        }

        String vars = "{\"page\":" + page + ",\"perPage\":" + PAGE_SIZE + filterVars + "}";
        String payload = "{\"query\":" + Json.quote(gql) + ",\"variables\":" + vars + "}";
        String body = postJson("https://graphql.anilist.co", payload);
        if (body == null) return new QueryResult(List.of(), 0, 1);

        Map<String, Object> root = Json.asObject(Json.parse(body));
        Map<String, Object> pageObj = Json.asObject(Json.asObject(root.get("data")).get("Page"));
        Map<String, Object> pageInfo = Json.asObject(pageObj.get("pageInfo"));
        int total = Json.asInt(pageInfo.get("total"), 0);
        int lastPage = Math.max(1, Json.asInt(pageInfo.get("lastPage"), 1));
        boolean hasNextPage = Boolean.TRUE.equals(pageInfo.get("hasNextPage"));
        List<Object> mediaArr = Json.asArray(pageObj.get("media"));

        if (mediaArr.isEmpty() && "trending".equals(sort) && page == 1) {
            String fallbackFilter = filterVars.toString().replace("\"TRENDING_DESC\"", "\"POPULARITY_DESC\"");
            String fbVars = "{\"page\":1,\"perPage\":" + PAGE_SIZE + fallbackFilter + "}";
            String fbBody = postJson("https://graphql.anilist.co", "{\"query\":" + Json.quote(gql) + ",\"variables\":" + fbVars + "}");
            if (fbBody != null) {
                root = Json.asObject(Json.parse(fbBody));
                pageObj = Json.asObject(Json.asObject(root.get("data")).get("Page"));
                pageInfo = Json.asObject(pageObj.get("pageInfo"));
                total = Json.asInt(pageInfo.get("total"), 0);
                lastPage = Math.max(1, Json.asInt(pageInfo.get("lastPage"), 1));
                hasNextPage = Boolean.TRUE.equals(pageInfo.get("hasNextPage"));
                mediaArr = Json.asArray(pageObj.get("media"));
            }
        }

        List<MediaItem> out = new ArrayList<>();
        for (Object entry : mediaArr) {
            Map<String, Object> m = Json.asObject(entry);
            int id = Json.asInt(m.get("id"), 0);
            if (id <= 0) continue;

            Map<String, Object> titleObj = Json.asObject(m.get("title"));
            String eng = Json.asString(titleObj.get("english"), "");
            String romaji = Json.asString(titleObj.get("romaji"), "");
            String nat = Json.asString(titleObj.get("native"), "");
            String title = !eng.isEmpty() ? eng : (!romaji.isEmpty() ? romaji : "Untitled");

            String country = Json.asString(m.get("countryOfOrigin"), "JP");
            boolean isDonghua = "CN".equals(country) || "donghua".equals(sub);
            String catId = isDonghua ? "donghua" : "anime";
            String catLabel = isDonghua ? "Chinese Donghua" : "Japanese Anime";
            String[] palette = isDonghua ? new String[]{"#141e30", "#00d2ff"} : new String[]{"#134e5e", "#71b280"};

            Map<String, Object> sd = Json.asObject(m.get("startDate"));
            int sy = Json.asInt(sd.get("year"), Json.asInt(m.get("seasonYear"), 2024));
            int sm = Json.asInt(sd.get("month"), 0);
            int sday = Json.asInt(sd.get("day"), 0);
            String relDate = sy > 0 && sm > 0 && sday > 0
                ? String.format(Locale.ROOT, "%04d-%02d-%02d", sy, sm, sday)
                : (sy > 0 && sm > 0 ? String.format(Locale.ROOT, "%04d-%02d", sy, sm) : "");

            int avgScore = Json.asInt(m.get("averageScore"), 78);
            double rating = Math.round((avgScore / 10.0) * 10.0) / 10.0;
            int episodes = Json.asInt(m.get("episodes"), 0);
            String dur = episodes > 0 ? episodes + (episodes == 1 ? " Ep" : " Eps") : Json.asString(m.get("format"), "TV");

            List<String> genres = new ArrayList<>();
            for (Object g : Json.asArray(m.get("genres"))) {
                String gStr = Json.asString(g, "");
                if (!gStr.isEmpty()) genres.add(gStr);
                if (genres.size() >= 3) break;
            }
            if (genres.isEmpty()) genres.add("Animation");

            Map<String, Object> cover = Json.asObject(m.get("coverImage"));
            String poster = Json.asString(cover.get("extraLarge"), Json.asString(cover.get("large"), ""));
            String desc = Json.asString(m.get("description"), "Live anime metadata from AniList.")
                .replaceAll("<[^>]+>", " ").replaceAll("\\s+", " ").trim();

            List<MediaItem.Review> reviews = new ArrayList<>();
            Map<String, Object> revObj = Json.asObject(m.get("reviews"));
            for (Object rEntry : Json.asArray(revObj.get("nodes"))) {
                Map<String, Object> r = Json.asObject(rEntry);
                String author = Json.asString(Json.asObject(r.get("user")).get("name"), "AniList User");
                double rScore = Math.round((Json.asInt(r.get("score"), avgScore) / 10.0) * 10.0) / 10.0;
                String summary = Json.asString(r.get("summary"), "");
                if (!summary.isEmpty()) {
                    reviews.add(new MediaItem.Review(author, String.format(Locale.ROOT, "%.1f", rScore), summary));
                }
                if (reviews.size() >= 5) break;
            }

            MediaItem item = new MediaItem();
            item.id = "anilist-" + id;
            item.source = "AniList API";
            item.title = title;
            item.originalTitle = !nat.isEmpty() ? nat : romaji;
            item.category = catId;
            item.categoryLabel = catLabel;
            item.type = "Animation";
            item.year = sy > 0 ? sy : 2024;
            item.releaseDate = relDate;
            item.rating = rating;
            item.imdb = rating;
            item.duration = dur;
            item.language = isDonghua ? "ZH" : "JA";
            item.genres = genres;
            item.poster = poster;
            Map<String, Object> trailerObj = Json.asObject(m.get("trailer"));
            String trailerId = Json.asString(trailerObj.get("id"), "");
            String trailerSite = Json.asString(trailerObj.get("site"), "");
            item.trailerUrl = ("youtube".equalsIgnoreCase(trailerSite) && !trailerId.isEmpty())
                ? "https://www.youtube.com/watch?v=" + trailerId
                : "";
            item.palette = palette;
            item.synopsis = desc;
            item.reviews = reviews;
            item.reviewCount = reviews.size();
            out.add(item);
        }
        if (!hasNextPage || out.size() < PAGE_SIZE) {
            lastPage = Math.max(1, page);
            total = (lastPage - 1) * PAGE_SIZE + out.size();
        } else if (total >= 5000) {
            lastPage = Math.min(lastPage, page + 3);
        }
        return new QueryResult(out, total, lastPage);
    }

    private String postJson(String url, String jsonBody) {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header("User-Agent", "WorldPickApp/1.0")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8))
                .build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                return resp.body();
            }
            System.err.println("AniList HTTP " + resp.statusCode());
        } catch (Exception e) {
            System.err.println("AniList fetch error: " + e.getMessage());
        }
        return null;
    }

    private String tmdbGet(String path, String key) {
        if (key.startsWith("eyJ")) {
            return getUrl("https://api.themoviedb.org/3" + path, "Bearer " + key);
        }
        String sep = path.contains("?") ? "&" : "?";
        return getUrl("https://api.themoviedb.org/3" + path + sep + "api_key=" + URLEncoder.encode(key, StandardCharsets.UTF_8), null);
    }

    private String getUrl(String url, String authHeader) {
        try {
            HttpRequest.Builder b = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(15))
                .header("Accept", "application/json")
                .header("User-Agent", "WorldPickApp/1.0")
                .GET();
            if (authHeader != null && !authHeader.isBlank()) {
                b.header("Authorization", authHeader);
            }
            HttpResponse<String> resp = http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                return resp.body();
            }
            System.err.println("TMDB HTTP " + resp.statusCode() + " for " + url.split("\\?")[0]);
        } catch (Exception e) {
            System.err.println("TMDB fetch error: " + e.getMessage());
        }
        return null;
    }

    private static int parseYear(String s, int def) {
        try { return Integer.parseInt(s); } catch (NumberFormatException e) { return def; }
    }
}
