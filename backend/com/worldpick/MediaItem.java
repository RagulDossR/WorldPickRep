package com.worldpick;

import java.util.List;

/**
 * Normalized media item returned by the Java backend catalog API.
 */
public class MediaItem {

    public record Review(String author, String score, String comment) {}

    public String id;
    public String source;
    public String title;
    public String originalTitle;
    public String category;
    public String categoryLabel;
    public String type;
    public int year;
    public String releaseDate;
    public double rating;
    public double imdb;
    public String duration;
    public String language;
    public List<String> genres;
    public String poster;
    public String trailerUrl;
    public String[] palette;
    public Integer budgetM;
    public Integer boxOfficeM;
    public String synopsis;
    public List<Review> reviews;
    public int reviewCount;

    public Integer getProfitPct() {
        if (budgetM == null || budgetM <= 0 || boxOfficeM == null || boxOfficeM <= 0) return null;
        return (int) Math.round(((double) (boxOfficeM - budgetM) / budgetM) * 100.0);
    }

    public String toJson() {
        StringBuilder sb = new StringBuilder(512);
        Integer profitPct = getProfitPct();
        sb.append('{')
            .append("\"id\":").append(Json.quote(id)).append(',')
            .append("\"source\":").append(Json.quote(source)).append(',')
            .append("\"title\":").append(Json.quote(title)).append(',')
            .append("\"originalTitle\":").append(Json.quote(originalTitle)).append(',')
            .append("\"category\":").append(Json.quote(category)).append(',')
            .append("\"categoryLabel\":").append(Json.quote(categoryLabel)).append(',')
            .append("\"type\":").append(Json.quote(type)).append(',')
            .append("\"year\":").append(year).append(',')
            .append("\"releaseDate\":").append(Json.quote(releaseDate == null ? "" : releaseDate)).append(',')
            .append("\"rating\":").append(rating).append(',')
            .append("\"imdb\":").append(imdb).append(',')
            .append("\"duration\":").append(Json.quote(duration)).append(',')
            .append("\"language\":").append(Json.quote(language)).append(',')
            .append("\"genres\":[");
        for (int i = 0; i < genres.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(Json.quote(genres.get(i)));
        }
        sb.append("],\"poster\":").append(Json.quote(poster)).append(',')
            .append("\"trailerUrl\":").append(Json.quote(trailerUrl == null ? "" : trailerUrl)).append(',')
            .append("\"palette\":[").append(Json.quote(palette[0])).append(',').append(Json.quote(palette[1])).append("],")
            .append("\"budgetM\":").append(budgetM == null ? "null" : budgetM).append(',')
            .append("\"boxOfficeM\":").append(boxOfficeM == null ? "null" : boxOfficeM).append(',')
            .append("\"profitPct\":").append(profitPct == null ? "null" : profitPct).append(',')
            .append("\"synopsis\":").append(Json.quote(synopsis)).append(',')
            .append("\"reviewCount\":").append(reviewCount).append(',')
            .append("\"reviews\":[");
        for (int i = 0; i < reviews.size(); i++) {
            if (i > 0) sb.append(',');
            Review r = reviews.get(i);
            sb.append('{')
                .append("\"author\":").append(Json.quote(r.author())).append(',')
                .append("\"score\":").append(Json.quote(r.score())).append(',')
                .append("\"comment\":").append(Json.quote(r.comment()))
                .append('}');
        }
        sb.append("]}");
        return sb.toString();
    }
}
