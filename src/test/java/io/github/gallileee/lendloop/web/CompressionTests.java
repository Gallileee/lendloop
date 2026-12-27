package io.github.gallileee.lendloop.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.util.Properties;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.support.PropertiesLoaderUtils;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

// Against a running Tomcat: it does the compressing, so MockMvc never shows it. The tests have their
// own application.properties, so the setting is read from the one that ships.
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class CompressionTests {

	@LocalServerPort
	int port;

	@DynamicPropertySource
	static void shippedCompression(DynamicPropertyRegistry registry) throws IOException {
		Properties shipped = PropertiesLoaderUtils
			.loadProperties(new FileSystemResource("src/main/resources/application.properties"));
		shipped.stringPropertyNames().stream()
			.filter(name -> name.startsWith("server.compression."))
			.forEach(name -> registry.add(name, () -> shipped.getProperty(name)));
	}

	private final HttpClient browser = HttpClient.newHttpClient();

	@Test
	void theStylesheetIsGzippedAndUnpacksToTheSameBytes() throws Exception {
		byte[] plain = get("/css/app.css", "identity").body();
		HttpResponse<byte[]> gzipped = get("/css/app.css", "gzip");

		assertThat(encoding(gzipped)).isEqualTo("gzip");
		assertThat(gzipped.body().length).isLessThan(plain.length / 2);
		assertThat(unpack(gzipped)).isEqualTo(plain);
	}

	@Test
	void pagesAreGzippedOnlyForBrowsersThatAcceptIt() throws Exception {
		HttpResponse<byte[]> gzipped = get("/login", "gzip");
		HttpResponse<byte[]> plain = get("/login", "identity");

		assertThat(encoding(gzipped)).isEqualTo("gzip");
		assertThat(gzipped.headers().allValues("Vary")).anyMatch(vary -> vary.toLowerCase().contains("accept-encoding"));
		assertThat(new String(unpack(gzipped), StandardCharsets.UTF_8)).contains("name=\"password\"", "</html>");
		assertThat(encoding(plain)).isEqualTo("none");
		assertThat(new String(plain.body(), StandardCharsets.UTF_8)).contains("name=\"password\"", "</html>");
	}

	private HttpResponse<byte[]> get(String path, String acceptEncoding) throws Exception {
		HttpResponse<byte[]> response = browser.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
			.header("Accept-Encoding", acceptEncoding)
			.build(), BodyHandlers.ofByteArray());
		assertThat(response.statusCode()).isEqualTo(200);
		return response;
	}

	private static String encoding(HttpResponse<?> response) {
		return response.headers().firstValue("Content-Encoding").orElse("none");
	}

	private static byte[] unpack(HttpResponse<byte[]> response) throws Exception {
		try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(response.body()))) {
			return in.readAllBytes();
		}
	}
}
