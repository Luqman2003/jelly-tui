package api.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.Map;

@JsonIgnoreProperties(ignoreUnknown = true)
public record MediaItem(
        @JsonProperty("Name") String name,
        @JsonProperty("Id") String id,
        @JsonProperty("CollectionType") String collectionType,
        @JsonProperty("Type") String type,
        @JsonProperty("IndexNumber") Integer indexNumber,
        @JsonProperty("ParentIndexNumber") Integer seasonNumber,
        @JsonProperty("ProductionYear") Integer productionYear,
        @JsonProperty("Overview") String overview,
        @JsonProperty("Genres") List<String> genres,
        @JsonProperty("CommunityRating") Double rating,
        @JsonProperty("RunTimeTicks") Long runTimeTicks,
        @JsonProperty("ChildCount") Integer childCount,
        @JsonProperty("UserData") UserData userData,
        @JsonProperty("SeasonId") String seasonId,
        @JsonProperty("SeasonName") String seasonName,
        @JsonProperty("SeriesId") String seriesId,
        @JsonProperty("SeriesPrimaryImageTag") String seriesPrimaryImageTag,
        @JsonProperty("ImageTags") Map<String, String> imageTags,
        @JsonProperty("BackdropImageTags") List<String> backdropImageTags,
        @JsonProperty("ParentBackdropItemId") String parentBackdropItemId,
        @JsonProperty("ParentBackdropImageTags") List<String> parentBackdropImageTags) {

    private static final double TICKS_PER_SECOND = 10_000_000;
    private static final long TICKS_PER_MINUTE = 600_000_000L;

    public boolean isEpisode() {
        return "Episode".equals(type);
    }

    public boolean isMovie() {
        return "Movie".equals(type);
    }

    public boolean isSeries() {
        return "Series".equals(type);
    }

    /** Length in minutes, or null when the server doesn't know it. */
    public Integer minutes() {
        return runTimeTicks == null || runTimeTicks <= 0 ? null
                : (int) Math.max(1, Math.round((double) runTimeTicks / TICKS_PER_MINUTE));
    }

    public boolean isPlayed() {
        return userData != null && userData.played();
    }

    /** How far through it the user is, from 0 to 1. */
    public double progress() {
        if (isPlayed()) return 1;
        return userData == null || userData.playedPercentage() == null ? 0
                : Math.max(0, Math.min(1, userData.playedPercentage() / 100));
    }

    /** Where to continue, in seconds, or 0 to start at the beginning. */
    public double resumeAt() {
        return userData == null ? 0 : userData.playbackPositionTicks() / TICKS_PER_SECOND;
    }

    public int unplayedCount() {
        return userData == null || userData.unplayedItemCount() == null ? 0 : userData.unplayedItemCount();
    }
}
