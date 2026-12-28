package com.monarret.backend.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.reactive.function.client.WebClient;

import com.google.transit.realtime.GtfsRealtime.FeedHeader;
import com.google.transit.realtime.GtfsRealtime.FeedMessage;
import com.monarret.backend.config.PollProperties;

class StmPollerFeedHealthTest {

	private static final Instant T0 = Instant.parse("2026-10-03T12:00:00Z");

	private StmPoller poller;

	@BeforeEach
	void setUp() {
		poller = new StmPoller(WebClient.builder(), "http://localhost", "key", new PollProperties(Duration.ofSeconds(20)));
	}

	@Test
	void beforeAnyPoll_isStarting() {
		assertThat(poller.getFeedHealth(T0)).isEqualTo(FeedHealth.STARTING);
	}

	@Test
	void bothFeedsRecent_isHealthy() {
		poller.markNewVehiclePositions(T0);
		poller.markNewTripUpdates(T0);

		assertThat(poller.getFeedHealth(T0.plusSeconds(20))).isEqualTo(FeedHealth.HEALTHY);
	}

	@Test
	void exactlyAtTheStaleLimit_isStillHealthy() {
		poller.markNewVehiclePositions(T0);
		poller.markNewTripUpdates(T0);

		assertThat(poller.getFeedHealth(T0.plus(poller.feedStaleAfter()))).isEqualTo(FeedHealth.HEALTHY);
	}

	@Test
	void pastTheStaleLimit_isDown() {
		poller.markNewVehiclePositions(T0);
		poller.markNewTripUpdates(T0);

		assertThat(poller.getFeedHealth(T0.plus(poller.feedStaleAfter()).plusSeconds(1)))
				.isEqualTo(FeedHealth.DOWN);
	}

	@Test
	void oneFeedStale_isDown() {
		Instant now = T0.plusSeconds(120);
		poller.markNewVehiclePositions(now);
		poller.markNewTripUpdates(T0);

		assertThat(poller.getFeedHealth(now)).isEqualTo(FeedHealth.DOWN);
	}

	@Test
	void onlyOneFeedEverReceived_isDown() {
		poller.markNewVehiclePositions(T0);

		assertThat(poller.getFeedHealth(T0)).isEqualTo(FeedHealth.DOWN);
	}

	@Test
	void recoversToHealthy_afterAnOutage() {
		poller.markNewVehiclePositions(T0);
		poller.markNewTripUpdates(T0);
		Instant later = T0.plusSeconds(300);
		assertThat(poller.getFeedHealth(later)).isEqualTo(FeedHealth.DOWN);

		poller.markNewVehiclePositions(later);
		poller.markNewTripUpdates(later);

		assertThat(poller.getFeedHealth(later)).isEqualTo(FeedHealth.HEALTHY);
	}

	@Test
	void staleLimit_isThreeMissedCyclesOfTheConfiguredInterval() {
		StmPoller slower = new StmPoller(WebClient.builder(), "http://localhost", "key",
				new PollProperties(Duration.ofSeconds(30)));
		slower.markNewVehiclePositions(T0);
		slower.markNewTripUpdates(T0);

		assertThat(slower.feedStaleAfter()).isEqualTo(Duration.ofSeconds(90));
		assertThat(slower.getFeedHealth(T0.plusSeconds(90))).isEqualTo(FeedHealth.HEALTHY);
		assertThat(slower.getFeedHealth(T0.plusSeconds(91))).isEqualTo(FeedHealth.DOWN);
	}

	// A frozen feed: STM keeps answering, but with the message it already sent.

	private static FeedMessage message(long headerTimestamp) {
		return FeedMessage.newBuilder()
				.setHeader(FeedHeader.newBuilder().setGtfsRealtimeVersion("2.0").setTimestamp(headerTimestamp))
				.build();
	}

	private static FeedMessage messageWithoutTimestamp() {
		return FeedMessage.newBuilder().setHeader(FeedHeader.newBuilder().setGtfsRealtimeVersion("2.0")).build();
	}

	private void bothFeedsReceive(FeedMessage message, Instant at) {
		poller.receivedVehiclePositions(message, at);
		poller.receivedTripUpdates(message, at);
	}

	@Test
	void sameMessageEveryCycle_isDownAfterThreeCycles() {
		bothFeedsReceive(message(1_000), T0);
		for (int cycle = 1; cycle <= 4; cycle++) {
			bothFeedsReceive(message(1_000), T0.plusSeconds(20L * cycle));
		}

		assertThat(poller.getFeedHealth(T0.plusSeconds(61))).isEqualTo(FeedHealth.DOWN);
	}

	@Test
	void newerMessage_keepsTheFeedHealthy() {
		bothFeedsReceive(message(1_000), T0);
		bothFeedsReceive(message(1_020), T0.plusSeconds(40));

		assertThat(poller.getFeedHealth(T0.plusSeconds(61))).isEqualTo(FeedHealth.HEALTHY);
	}

	// Normal when a poll lands just before STM refreshes: one repeat between new messages changes nothing.
	@Test
	void oneRepeatBetweenNewMessages_staysHealthy() {
		bothFeedsReceive(message(1_000), T0);
		bothFeedsReceive(message(1_000), T0.plusSeconds(20));
		bothFeedsReceive(message(1_040), T0.plusSeconds(40));

		assertThat(poller.getFeedHealth(T0.plusSeconds(60))).isEqualTo(FeedHealth.HEALTHY);
	}

	@Test
	void olderMessage_doesNotCountAsNew() {
		bothFeedsReceive(message(1_000), T0);
		bothFeedsReceive(message(990), T0.plusSeconds(40));

		assertThat(poller.getLastNewTripUpdates()).isEqualTo(T0);
		assertThat(poller.getLastNewVehiclePositions()).isEqualTo(T0);
	}

	@Test
	void messageWithoutTimestamp_countsAsNew() {
		bothFeedsReceive(messageWithoutTimestamp(), T0);
		bothFeedsReceive(messageWithoutTimestamp(), T0.plusSeconds(40));

		assertThat(poller.getLastNewTripUpdates()).isEqualTo(T0.plusSeconds(40));
	}

	// Each feed is judged on its own messages: one frozen feed is enough to be down.
	@Test
	void oneFrozenFeed_isDown() {
		bothFeedsReceive(message(1_000), T0);
		poller.receivedVehiclePositions(message(1_040), T0.plusSeconds(40));
		poller.receivedTripUpdates(message(1_000), T0.plusSeconds(40));

		assertThat(poller.getFeedHealth(T0.plusSeconds(61))).isEqualTo(FeedHealth.DOWN);
	}
}
