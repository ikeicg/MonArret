package com.monarret.backend.service;

import java.time.Duration;
import java.time.Instant;
import java.util.function.Supplier;

import org.springframework.stereotype.Component;

import com.monarret.backend.runtime.ActiveTripStateStore;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;

/** Gauges read on demand: the store size, the age of each feed's newest data and the registry's own size. */
@Component
public class FeedMetrics implements MeterBinder {

	private final StmPoller poller;
	private final ActiveTripStateStore store;

	public FeedMetrics(StmPoller poller, ActiveTripStateStore store) {
		this.poller = poller;
		this.store = store;
	}

	@Override
	public void bindTo(MeterRegistry registry) {
		Gauge.builder("trips.active", store, ActiveTripStateStore::getActiveTripCount)
				.description("Trips currently held in the live store")
				.register(registry);
		Gauge.builder("metrics.meters", registry, r -> r.getMeters().size())
				.description("Meters in this registry, to watch against the configured limit")
				.register(registry);
		ageGauge(registry, "vehiclePositions", poller::getLastNewVehiclePositions);
		ageGauge(registry, "tripUpdates", poller::getLastNewTripUpdates);
	}

	private static void ageGauge(MeterRegistry registry, String feed, Supplier<Instant> lastNew) {
		Gauge.builder("feed.age.seconds", () -> {
			Instant last = lastNew.get();
			return last == null ? Double.NaN : Duration.between(last, Instant.now()).toSeconds();
		}).description("Seconds since the feed last brought new data").tag("feed", feed).register(registry);
	}
}
