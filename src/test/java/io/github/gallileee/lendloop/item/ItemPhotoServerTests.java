package io.github.gallileee.lendloop.item;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.gallileee.lendloop.user.AppUser;
import io.github.gallileee.lendloop.user.AppUserRepository;
import java.io.ByteArrayOutputStream;
import java.net.CookieManager;
import java.net.Socket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;

// Uploads to a running Tomcat. MockMvc has no upload limits and no multipart parsing, so it can't
// show what someone sees when the server itself refuses a file.
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class ItemPhotoServerTests {

	private static final String BOUNDARY = "----lendloop-test";
	private static final Pattern CSRF = Pattern.compile("name=\"_csrf\" value=\"([^\"]+)\"");

	@LocalServerPort
	int port;

	@Autowired
	AppUserRepository users;

	@Autowired
	ItemRepository items;

	private final HttpClient browser = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
	private AppUser alex;

	@BeforeEach
	void logIn() throws Exception {
		alex = users.save(new AppUser("server@example.com", "Alex", "{noop}server password"));
		HttpResponse<String> response = send(HttpRequest.newBuilder(uri("/login"))
			.header("Content-Type", "application/x-www-form-urlencoded")
			.POST(BodyPublishers.ofString("email=server%40example.com&password=server+password&_csrf="
					+ URLEncoder.encode(csrf("/login"), StandardCharsets.UTF_8))));
		assertThat(location(response)).endsWith("/items");
	}

	@AfterEach
	void deleteUser() {
		users.delete(alex);
	}

	private URI uri(String path) {
		return URI.create("http://localhost:" + port + path);
	}

	private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
		return browser.send(request.build(), BodyHandlers.ofString());
	}

	private static String location(HttpResponse<String> response) {
		return response.headers().firstValue("Location").orElse("no redirect, but " + response.statusCode());
	}

	private String csrf(String page) throws Exception {
		Matcher token = CSRF.matcher(send(HttpRequest.newBuilder(uri(page))).body());
		assertThat(token.find()).isTrue();
		return token.group(1);
	}

	private HttpResponse<String> upload(String path, String csrf, byte[] photo) throws Exception {
		ByteArrayOutputStream body = new ByteArrayOutputStream();
		String[][] fields = { { "_csrf", csrf }, { "name", "Tent" }, { "category", "OUTDOOR" } };
		for (String[] field : fields) {
			body.writeBytes(("--" + BOUNDARY + "\r\nContent-Disposition: form-data; name=\"" + field[0] + "\"\r\n\r\n"
					+ field[1] + "\r\n").getBytes(StandardCharsets.UTF_8));
		}
		body.writeBytes(("--" + BOUNDARY + "\r\nContent-Disposition: form-data; name=\"photo\"; filename=\"a.jpg\"\r\n"
				+ "Content-Type: image/jpeg\r\n\r\n").getBytes(StandardCharsets.UTF_8));
		body.writeBytes(photo);
		body.writeBytes(("\r\n--" + BOUNDARY + "--\r\n").getBytes(StandardCharsets.UTF_8));
		return send(HttpRequest.newBuilder(uri(path))
			.header("Content-Type", "multipart/form-data; boundary=" + BOUNDARY)
			.POST(BodyPublishers.ofByteArray(body.toByteArray())));
	}

	@Test
	void aPhotoIsUploadedWithTheFormsToken() throws Exception {
		byte[] jpeg = TestImages.file(TestImages.redBlue(600, 400), "jpeg");

		assertThat(upload("/items", "wrong", jpeg).statusCode()).isEqualTo(403);
		assertThat(location(upload("/items", csrf("/items/new"), jpeg))).endsWith("/items");

		assertThat(items.findByOwnerIdOrderByNameAsc(alex.getId())).singleElement()
			.satisfies(item -> assertThat(item.getPhotoVersion()).hasSize(32));
	}

	// Anyone can send a body slowly, also without an account; that must not hold up the others.
	@Test
	void slowUploadsDontHoldUpSaving() throws Exception {
		List<Socket> slow = new ArrayList<>();
		try {
			for (int i = 0; i < 12; i++) {
				Socket socket = new Socket("localhost", port);
				slow.add(socket);
				socket.getOutputStream().write(("POST " + (i % 2 == 0 ? "/login" : "/items") + " HTTP/1.1\r\nHost: x\r\n"
						+ "Content-Type: multipart/form-data; boundary=b\r\nContent-Length: 100000\r\n\r\n--b\r\n")
					.getBytes(StandardCharsets.US_ASCII));
			}
			Thread.sleep(500);
			byte[] jpeg = TestImages.file(TestImages.redBlue(600, 400), "jpeg");
			long start = System.nanoTime();
			assertThat(location(upload("/items", csrf("/items/new"), new byte[0]))).endsWith("/items");
			assertThat(location(upload("/items", csrf("/items/new"), jpeg))).endsWith("/items");
			assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(10));
		}
		finally {
			for (Socket socket : slow) {
				socket.close();
			}
		}
	}

	@Test
	void aBrokenMultipartRequestIsABadRequest() throws Exception {
		for (String type : new String[] { "multipart/form-data", "multipart/form-data; boundary=" }) {
			assertThat(send(HttpRequest.newBuilder(uri("/items")).header("Content-Type", type)
				.POST(BodyPublishers.ofString("name=x"))).statusCode()).isEqualTo(400);
		}
	}

	@Test
	void aFileOverThePhotoLimitIsExplainedInTheForm() throws Exception {
		HttpResponse<String> response = upload("/items", csrf("/items/new"), new byte[11 * 1024 * 1024]);

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.body()).contains("That file is larger than 10 MB.", "value=\"Tent\"");
	}

	@Test
	void aFileOverTheServersLimitIsExplainedToo() throws Exception {
		String csrf = csrf("/items/new");
		HttpResponse<String> response = upload("/items", csrf, new byte[30 * 1024 * 1024]);

		assertThat(location(response)).endsWith("/items/new?photoTooLarge");
		assertThat(send(HttpRequest.newBuilder(uri("/items/new?photoTooLarge"))).body())
			.contains("role=\"alert\">That file is larger than 10 MB.");
		assertThat(location(upload("/items?wanted=5", csrf, new byte[30 * 1024 * 1024])))
			.endsWith("/items/new?photoTooLarge&wanted=5");
		assertThat(location(upload("/items?wanted=5&x=//evil.example", csrf, new byte[30 * 1024 * 1024])))
			.endsWith("/items/new?photoTooLarge");
		assertThat(location(upload("/items/7", csrf, new byte[30 * 1024 * 1024]))).endsWith("/items/7/edit?photoTooLarge");
		assertThat(upload("/groups", csrf, new byte[30 * 1024 * 1024]).statusCode()).isEqualTo(413);
		assertThat(items.countByOwnerId(alex.getId())).isZero();
	}
}
