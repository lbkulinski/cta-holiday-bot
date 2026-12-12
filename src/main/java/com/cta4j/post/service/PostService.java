package com.cta4j.post.service;

import com.cta4j.mapbox.exception.MapboxException;
import com.cta4j.post.model.Post;
import com.cta4j.mapbox.client.MapboxClient;
import com.cta4j.common.geo.Coordinates;
import com.cta4j.train.TrainApi;
import com.cta4j.train.common.model.Arrival;
import com.cta4j.train.common.model.TrainLine;
import com.cta4j.train.follow.model.FollowTrain;
import com.cta4j.train.location.exception.Cta4jLocationsException;
import com.cta4j.train.location.model.LocationTrain;
import com.cta4j.train.location.model.TrainLocations;
import com.rollbar.notifier.Rollbar;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.File;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

@Service
@Slf4j
@NullMarked
public final class PostService {
    private static final ZoneId ZONE = ZoneId.of("America/Chicago");
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("h:mm a");

    private static final String TEXT_TEMPLATE = "%s train to %s will be arriving at %s at %s \uD83C\uDF85\uD83C\uDFFB";
    private static final String ALT_TEMPLATE =
        "Map showing the current location of the %s train to %s, marked with a pin. It is heading to %s.";

    private final TrainApi trainApi;
    private final MapboxClient mapboxClient;
    private final Rollbar rollbar;

    @Autowired
    public PostService(
        TrainApi trainApi,
        MapboxClient mapboxClient,
        Rollbar rollbar
    ) {
        this.trainApi = trainApi;
        this.mapboxClient = mapboxClient;
        this.rollbar = rollbar;
    }

    public @Nullable Post buildPost(String run) {
        Objects.requireNonNull(run);

        FollowTrain followTrain = this.trainApi.follow()
                                               .findByRun(run)
                                               .orElse(null);

        if (followTrain == null) {
            return null;
        }

        List<Arrival> arrivals = followTrain.arrivals();

        if (arrivals.isEmpty()) {
            return null;
        }

        var copy = new ArrayList<>(arrivals);

        copy.sort(Comparator.comparing(Arrival::arrivalTime));

        var arrival = copy.getFirst();

        String text = this.buildText(arrival);

        Coordinates coordinates = followTrain.coordinates();

        if (this.hasNoPosition(coordinates)) {
            List<TrainLocations> trainLocations;

            try {
                trainLocations = arrival.line() == null
                    ? this.trainApi.locations().list()
                    : this.trainApi.locations().findByLine(arrival.line());
            } catch (Cta4jLocationsException e) {
                var message = "Failed to fetch train locations";

                log.error(message, e);
                this.rollbar.error(e, message);

                return new Post(text, null);
            }

            LocationTrain locationTrain = trainLocations.stream()
                                                        .map(TrainLocations::trains)
                                                        .flatMap(List::stream)
                                                        .filter(train -> Objects.equals(train.run(), run))
                                                        .findAny().orElse(null);

            if (locationTrain == null || this.hasNoPosition(locationTrain.coordinates())) {
                return new Post(text, null);
            }

            coordinates = locationTrain.coordinates();
        }

        File file;

        try {
            file = this.mapboxClient.generateMap(coordinates);
        } catch (MapboxException e) {
            var message = "Failed to generate Mapbox image";

            log.error(message, e);
            this.rollbar.error(e, message);

            return new Post(text, null);
        }

        String alt = this.buildAlt(arrival);

        var image = new Post.Image(file, alt);

        return new Post(text, image);
    }

    private boolean hasNoPosition(@Nullable Coordinates coordinates) {
        return coordinates == null
            || (coordinates.latitude().signum() == 0 && coordinates.longitude().signum() == 0);
    }

    private String buildText(Arrival arrival) {
        String trainLabel = trainLabel(arrival.line());

        String arrivalTime = arrival.arrivalTime()
                                    .atZone(ZONE)
                                    .toLocalDateTime()
                                    .format(TIME_FORMAT);

        return TEXT_TEMPLATE.formatted(trainLabel, arrival.destinationName(), arrival.stationName(), arrivalTime);
    }

    private String buildAlt(Arrival arrival) {
        String trainLabel = trainLabel(arrival.line());

        return ALT_TEMPLATE.formatted(trainLabel, arrival.destinationName(), arrival.stationName());
    }

    private static String trainLabel(@Nullable TrainLine line) {
        return line == null
            ? "Holiday"
            : "%s Line".formatted(formatLine(line));
    }

    private static String formatLine(TrainLine line) {
        return switch (line) {
            case RED -> "Red";
            case BLUE -> "Blue";
            case BROWN -> "Brown";
            case GREEN -> "Green";
            case ORANGE -> "Orange";
            case PURPLE -> "Purple";
            case PINK -> "Pink";
            case YELLOW -> "Yellow";
        };
    }
}
