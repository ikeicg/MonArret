package com.monarret.backend.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.concurrent.ConcurrentMapCache;
import org.springframework.cache.support.SimpleCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

// Goes through the real caching proxy with a cache that fails like Redis does when it is down.
@SpringJUnitConfig(CacheErrorConfigurationTest.Config.class)
class CacheErrorConfigurationTest {

	static class FailingCache extends ConcurrentMapCache {

		FailingCache(String name) {
			super(name);
		}

		@Override
		public ValueWrapper get(Object key) {
			throw new RedisConnectionFailureException("Redis is down");
		}

		@Override
		public void put(Object key, Object value) {
			throw new RedisConnectionFailureException("Redis is down");
		}
	}

	// Read the count through a method: the bean is a caching proxy, and a field read on a proxy sees the proxy's
	// own empty field, not the real object's.
	static class Lookup {

		private final AtomicInteger calls = new AtomicInteger();

		public int calls() {
			return calls.get();
		}

		@Cacheable("routes")
		public String route(String id) {
			calls.incrementAndGet();
			return "route " + id;
		}
	}

	@Configuration
	@EnableCaching
	@Import(CacheErrorConfiguration.class)
	static class Config {

		@Bean
		CacheManager cacheManager() {
			SimpleCacheManager manager = new SimpleCacheManager();
			manager.setCaches(List.of(new FailingCache("routes")));
			return manager;
		}

		@Bean
		Lookup lookup() {
			return new Lookup();
		}
	}

	@Autowired
	private Lookup lookup;

	@Test
	void cacheDown_methodStillAnswers() {
		assertThat(lookup.route("36")).isEqualTo("route 36");
	}

	@Test
	void cacheDown_everyCallReachesTheMethod() {
		int before = lookup.calls();

		lookup.route("51");
		lookup.route("51");

		assertThat(lookup.calls() - before).isEqualTo(2);
	}
}
