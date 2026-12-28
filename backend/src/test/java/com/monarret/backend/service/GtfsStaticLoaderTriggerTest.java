package com.monarret.backend.service;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.cache.CacheManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import com.monarret.backend.entity.AppConfig;
import com.monarret.backend.repository.AppConfigRepository;

/** A schedule load that fails, at startup or at midnight, is logged and never takes the app down. */
@ExtendWith(MockitoExtension.class)
class GtfsStaticLoaderTriggerTest {

	private static final String NEXT_CHECK = "gtfs_next_check";

	@Mock
	private RestClient restClient;

	@Mock
	private JdbcTemplate jdbcTemplate;

	@Mock
	private AppConfigRepository appConfigRepository;

	@Mock
	private CacheManager cacheManager;

	private GtfsStaticLoader loader;

	@BeforeEach
	void setUp() {
		loader = new GtfsStaticLoader(restClient, jdbcTemplate, appConfigRepository, cacheManager,
				mock(PlatformTransactionManager.class));
	}

	private void nextCheck(String date) {
		when(appConfigRepository.findById(NEXT_CHECK))
				.thenReturn(Optional.of(AppConfig.builder().key(NEXT_CHECK).value(date).build()));
	}

	private void stmUnreachable() {
		when(restClient.get()).thenThrow(new ResourceAccessException("STM unreachable"));
	}

	// First deployment: no schedule has ever been loaded, so a load is due.
	@Test
	void failedLoadAtStartup_doesNotStopTheApp() {
		when(appConfigRepository.findById(NEXT_CHECK)).thenReturn(Optional.empty());
		stmUnreachable();

		assertThatCode(() -> loader.run()).doesNotThrowAnyException();

		verify(restClient).get();
	}

	@Test
	void failedNightlyLoad_doesNotEscapeToTheScheduler() {
		nextCheck("2020-01-01");
		stmUnreachable();

		assertThatCode(() -> loader.scheduledRun()).doesNotThrowAnyException();

		verify(restClient).get();
	}

	@Test
	void loadNotDue_downloadsNothing() {
		nextCheck("2999-01-01");

		loader.run();

		verify(restClient, never()).get();
	}
}
