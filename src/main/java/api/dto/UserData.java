package api.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

/** What the user has watched of an item. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record UserData(
        @JsonProperty("Played") boolean played,
        @JsonProperty("PlayedPercentage") Double playedPercentage,
        @JsonProperty("UnplayedItemCount") Integer unplayedItemCount,
        @JsonProperty("PlaybackPositionTicks") long playbackPositionTicks) {}
