package api.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/** Tells the server where the user is in a video. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record PlaybackReport(
        @JsonProperty("ItemId") String itemId,
        @JsonProperty("PlaySessionId") String playSessionId,
        // Never leave this out: the server takes a missing position to mean that the video was watched to the end
        @JsonProperty("PositionTicks") long positionTicks,
        @JsonProperty("IsPaused") Boolean isPaused,
        @JsonProperty("CanSeek") Boolean canSeek,
        @JsonProperty("PlayMethod") String playMethod) {}
