package io.ledgermall.core.spi;

import io.ledgermall.core.model.LogisticsTrackNode;
import io.vertx.core.Future;
import java.util.List;
import java.util.Objects;

/**
 * Stateless async SPI for querying express logistics tracks from upstream providers.
 */
public interface LogisticsTrackingPort {

    record UpstreamTrackResult(
            String trackingState,
            boolean delivered,
            List<LogisticsTrackNode> tracks) {
        public UpstreamTrackResult {
            Objects.requireNonNull(trackingState, "trackingState");
            tracks = tracks == null ? List.of() : List.copyOf(tracks);
        }
    }

    Future<UpstreamTrackResult> queryTracks(String carrierCode, String trackingNo, String phoneTail4);
}
