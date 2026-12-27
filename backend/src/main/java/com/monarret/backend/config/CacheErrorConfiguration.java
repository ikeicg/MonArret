package com.monarret.backend.config;

import org.springframework.cache.annotation.CachingConfigurer;
import org.springframework.cache.interceptor.CacheErrorHandler;
import org.springframework.cache.interceptor.LoggingCacheErrorHandler;
import org.springframework.context.annotation.Configuration;

/**
 * A cache that fails is treated as a miss: the error is logged as a warning and the method runs, so search still
 * answers from PostgreSQL while Redis is down. Spring's default handler rethrows, which made every search a 500.
 * Applies to every cache, the Caffeine health cache included.
 */
@Configuration
public class CacheErrorConfiguration implements CachingConfigurer {

	@Override
	public CacheErrorHandler errorHandler() {
		// One line per failed call, without a stack trace: an outage would otherwise flood the log.
		return new LoggingCacheErrorHandler(CacheErrorConfiguration.class.getName(), false);
	}
}
