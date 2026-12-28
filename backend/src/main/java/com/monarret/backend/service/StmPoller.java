package com.monarret.backend.service;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Supplier;

import jakarta.annotation.PreDestroy;

import com.monarret.backend.config.PollProperties;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpHeaders;
import org.springframework.http.codec.protobuf.ProtobufDecoder;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;

import com.google.transit.realtime.GtfsRealtime.FeedMessage;

import lombok.extern.slf4j.Slf4j;
import reactor.core.Disposable;
import reactor.core.Disposables;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.util.retry.Retry;

@Slf4j
@Service
public class StmPoller {

    private final WebClient webClient;
    private final String apiKey;
    private final PollProperties pollProperties;
    private final Duration transitFeedPollInterval;

    // WebClient's default cap is 256 KB, below the size of the tripUpdates feed.
    static final int MAX_FEED_BYTES = 16 * 1024 * 1024;

    // Feed health follows the arrival of new data, not of responses: a feed that keeps answering with the same
    // message is as stale as one that does not answer.
    static final int STALE_AFTER_MISSED_CYCLES = 3;
    private volatile Instant lastNewVehiclePositions;
    private volatile Instant lastNewTripUpdates;
    private final AtomicLong newestVehiclePositionsHeader = new AtomicLong(-1);
    private final AtomicLong newestTripUpdatesHeader = new AtomicLong(-1);

    private final Disposable.Composite polling = Disposables.composite();

    private final Sinks.Many<FeedMessage> vehiclePositionSink = Sinks.many().multicast().directBestEffort();
    private final Sinks.Many<FeedMessage> tripUpdateSink = Sinks.many().multicast().directBestEffort();

    public StmPoller(
            WebClient.Builder webClientBuilder,
            @Value("${stm.api.url:https://api.stm.info/pub/od/gtfs-rt/ic/v2}") String stmApiUrl,
            @Value("${stm.api.key}") String apiKey,
            PollProperties pollProperties) {
        
        this.apiKey = apiKey;
        this.pollProperties = pollProperties;
        this.transitFeedPollInterval = pollProperties.interval();
        this.webClient = webClientBuilder
            .baseUrl(stmApiUrl)
            .codecs(configurer -> {
                configurer.defaultCodecs().maxInMemorySize(MAX_FEED_BYTES);
                configurer.defaultCodecs().protobufDecoder(new ProtobufDecoder());
            })
            .build();
    }

    @EventListener(ApplicationReadyEvent.class)
    public void startPolling() {
        log.info("Polling both feeds every {} s: {} of the {} requests STM allows per day",
                transitFeedPollInterval.toSeconds(), pollProperties.requestsPerDay(), PollProperties.STM_DAILY_QUOTA);
        if (pollProperties.exceedsRecommendedMax()) {
            log.warn("A poll interval above {} s leaves too few positions in the 120 s window for the off-route rule",
                    PollProperties.MAX_RECOMMENDED_SECONDS);
        }
        poll("/vehiclePositions", feed -> receivedVehiclePositions(feed, Instant.now()));
        poll("/tripUpdates", feed -> receivedTripUpdates(feed, Instant.now()));
    }

    @PreDestroy
    public void stopPolling() {
        polling.dispose();
    }

    // One loop per feed, so a failing feed cannot cancel or delay the other.
    private void poll(String endpoint, Consumer<FeedMessage> onMessage) {
        polling.add(pollingLoop(endpoint, transitFeedPollInterval, onMessage).subscribe());
    }

    // Every message is passed on; LiveStateEngine skips the repeats. Only a newer one counts for feed health.
    void receivedVehiclePositions(FeedMessage feed, Instant at) {
        vehiclePositionSink.tryEmitNext(feed);
        if (isNewData(feed, newestVehiclePositionsHeader)) markNewVehiclePositions(at);
    }

    void receivedTripUpdates(FeedMessage feed, Instant at) {
        tripUpdateSink.tryEmitNext(feed);
        if (isNewData(feed, newestTripUpdatesHeader)) markNewTripUpdates(at);
    }

    // New when its header timestamp is later than any seen before on this feed. Compared with the previous message,
    // not with our clock, so a difference between STM's clock and ours cannot raise a false alarm. A message
    // without a timestamp cannot be told apart from the last one and counts as new, as in LiveStateEngine.
    static boolean isNewData(FeedMessage feed, AtomicLong newestHeaderTimestamp) {
        if (!feed.getHeader().hasTimestamp()) return true;
        long timestamp = feed.getHeader().getTimestamp();
        return timestamp > newestHeaderTimestamp.getAndAccumulate(timestamp, Math::max);
    }

    // At most one fetch at a time: a tick that arrives while the previous fetch is still running is skipped.
    Flux<FeedMessage> pollingLoop(String endpoint, Duration interval, Consumer<FeedMessage> onMessage) {
        return selfHealing(endpoint, () -> Flux.interval(Duration.ZERO, interval)
                .onBackpressureDrop(tick -> log.warn("Skipping a poll of {}: the previous one is still running", endpoint))
                .flatMap(tick -> fetchGtfsFeed(endpoint), 1)
                .doOnNext(onMessage));
    }

    // Failed fetches are already absorbed in fetchGtfsFeed. This restarts the loop if the stream itself ever errors.
    static <T> Flux<T> selfHealing(String name, Supplier<Flux<T>> source) {
        return Flux.defer(source).retryWhen(Retry.backoff(Long.MAX_VALUE, Duration.ofSeconds(1))
                .maxBackoff(Duration.ofSeconds(30))
                .transientErrors(true)
                .doBeforeRetry(signal -> log.error("Polling of {} stopped ({}), restarting",
                        name, signal.failure().toString())));
    }

    private Mono<FeedMessage> fetchGtfsFeed(String endpoint) {
        return webClient.get()
                .uri(endpoint)
                .header("apiKey", apiKey)
                .header(HttpHeaders.ACCEPT, "application/x-protobuf")
                .retrieve()
                .bodyToMono(byte[].class)
                .map(bytes -> {
                	try {
                		 return FeedMessage.parseFrom(bytes);
                	}
                	catch (Exception e) {
                		throw new RuntimeException("Invalid GTFS-RT protobuf", e);
                	}
                }) 
                .timeout(Duration.ofSeconds(10))
                .onErrorResume(ex -> {
                    log.error("Failed to fetch STM GTFS data from {}: {}", endpoint, ex.getMessage());
                    return Mono.empty(); 
                });
    }

    // Three poll cycles without new data
    Duration feedStaleAfter() {
        return transitFeedPollInterval.multipliedBy(STALE_AFTER_MISSED_CYCLES);
    }

    void markNewVehiclePositions(Instant at) {
        lastNewVehiclePositions = at;
    }

    void markNewTripUpdates(Instant at) {
        lastNewTripUpdates = at;
    }

    // When the feed last brought new data, or null before the first message.
    public Instant getLastNewVehiclePositions() {
        return lastNewVehiclePositions;
    }

    public Instant getLastNewTripUpdates() {
        return lastNewTripUpdates;
    }

    public FeedHealth getFeedHealth() {
        return getFeedHealth(Instant.now());
    }

    public FeedHealth getFeedHealth(Instant now) {
        Instant vehicles = lastNewVehiclePositions;
        Instant updates = lastNewTripUpdates;
        if (vehicles == null && updates == null) return FeedHealth.STARTING;
        if (vehicles == null || updates == null) return FeedHealth.DOWN;

        Instant cutoff = now.minus(feedStaleAfter());
        return vehicles.isBefore(cutoff) || updates.isBefore(cutoff) ? FeedHealth.DOWN : FeedHealth.HEALTHY;
    }

    public Flux<FeedMessage> getVehiclePositionsPublisher() {
        return vehiclePositionSink.asFlux();
    }

    public Flux<FeedMessage> getTripUpdatesPublisher() {
        return tripUpdateSink.asFlux();
    }
}