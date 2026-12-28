package com.monarret.backend.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.cache.CacheManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

import com.monarret.backend.config.AppConfiguration;
import com.monarret.backend.repository.AppConfigRepository;
import com.sun.net.httpserver.HttpServer;

/** The schedule download, with the application's real HTTP client against a local server. */
class GtfsStaticLoaderDownloadTest {

	private static final byte[] ZIP = "zip content".getBytes(StandardCharsets.UTF_8);

	private HttpServer server;
	private GtfsStaticLoader loader;

	@BeforeEach
	void setUp() throws IOException {
		server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		server.start();
		loader = new GtfsStaticLoader(new AppConfiguration().createRestClient(), mock(JdbcTemplate.class),
				mock(AppConfigRepository.class), mock(CacheManager.class), mock(PlatformTransactionManager.class));
		ReflectionTestUtils.setField(loader, "overrideUrl", url("/gtfs.zip"));
	}

	@AfterEach
	void tearDown() {
		server.stop(0);
	}

	private String url(String path) {
		return "http://" + server.getAddress().getAddress().getHostAddress() + ":" + server.getAddress().getPort() + path;
	}

	private void respond(String path, int status, String location, byte[] body) {
		server.createContext(path, exchange -> {
			if (location != null) exchange.getResponseHeaders().add("Location", location);
			exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
			if (body.length > 0) exchange.getResponseBody().write(body);
			exchange.close();
		});
	}

	// What STM's published address answered in December 2026: a 302 with an empty body.
	@Test
	void redirect_isFollowedToTheFile() throws IOException {
		respond("/gtfs.zip", 302, url("/moved/gtfs.zip"), new byte[0]);
		respond("/moved/gtfs.zip", 200, null, ZIP);

		Path zip = loader.downloadGtfsZip();
		try {
			assertThat(Files.readAllBytes(zip)).isEqualTo(ZIP);
		} finally {
			Files.deleteIfExists(zip);
		}
	}

	@Test
	void emptyFile_isRejected() {
		respond("/gtfs.zip", 200, null, new byte[0]);

		assertThatThrownBy(() -> loader.downloadGtfsZip()).hasMessageContaining("GTFS download was empty");
	}

	// 300 is neither an error nor a redirect the client follows, so only the 2xx rule catches it.
	@Test
	void answerThatIsNotSuccess_isRejected() {
		respond("/gtfs.zip", 300, null, "moved".getBytes(StandardCharsets.UTF_8));

		assertThatThrownBy(() -> loader.downloadGtfsZip()).hasMessageContaining("300");
	}

	@Test
	void errorStatus_isRejected() {
		respond("/gtfs.zip", 404, null, "not found".getBytes(StandardCharsets.UTF_8));

		assertThatThrownBy(() -> loader.downloadGtfsZip()).hasMessageContaining("404");
	}
}
