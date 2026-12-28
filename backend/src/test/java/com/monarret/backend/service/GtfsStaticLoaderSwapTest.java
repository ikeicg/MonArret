package com.monarret.backend.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.cache.CacheManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.web.client.RestClient;

import com.monarret.backend.repository.AppConfigRepository;

/**
 * The four renames of the schema swap run in one transaction: committed together, or rolled back together. That
 * PostgreSQL then undoes the renames is its documented behaviour; proving it here would need a real database.
 */
@ExtendWith(MockitoExtension.class)
class GtfsStaticLoaderSwapTest {

	private static final String DROP_OLD = "DROP SCHEMA IF EXISTS gtfs_static_old CASCADE";
	private static final String LIVE_TO_OLD = "ALTER SCHEMA gtfs_static RENAME TO gtfs_static_old";
	private static final String STAGING_TO_LIVE = "ALTER SCHEMA gtfs_staging RENAME TO gtfs_static";
	private static final String OLD_TO_STAGING = "ALTER SCHEMA gtfs_static_old RENAME TO gtfs_staging";

	@Mock
	private RestClient restClient;

	@Mock
	private JdbcTemplate jdbcTemplate;

	@Mock
	private AppConfigRepository appConfigRepository;

	@Mock
	private CacheManager cacheManager;

	@Mock
	private PlatformTransactionManager transactionManager;

	@Mock
	private TransactionStatus transaction;

	private GtfsStaticLoader loader;

	@BeforeEach
	void setUp() {
		when(transactionManager.getTransaction(any())).thenReturn(transaction);
		loader = new GtfsStaticLoader(restClient, jdbcTemplate, appConfigRepository, cacheManager, transactionManager);
	}

	@Test
	void allFourStatementsRunInsideOneTransaction_thenCommit() {
		loader.swapStagingToStatic();

		InOrder order = inOrder(transactionManager, jdbcTemplate);
		order.verify(transactionManager).getTransaction(any());
		order.verify(jdbcTemplate).update(DROP_OLD);
		order.verify(jdbcTemplate).update(LIVE_TO_OLD);
		order.verify(jdbcTemplate).update(STAGING_TO_LIVE);
		order.verify(jdbcTemplate).update(OLD_TO_STAGING);
		order.verify(transactionManager).commit(transaction);
		verify(transactionManager, never()).rollback(any());
	}

	@Test
	void aFailingStatement_rollsBackTheWholeSwap_andStopsThere() {
		// lenient: the statements before it are called with other SQL on purpose
		lenient().when(jdbcTemplate.update(STAGING_TO_LIVE)).thenThrow(new IllegalStateException("lock timeout"));

		assertThatThrownBy(() -> loader.swapStagingToStatic()).hasMessage("lock timeout");

		verify(transactionManager).rollback(transaction);
		verify(transactionManager, never()).commit(any());
		verify(jdbcTemplate, never()).update(OLD_TO_STAGING);
	}
}
