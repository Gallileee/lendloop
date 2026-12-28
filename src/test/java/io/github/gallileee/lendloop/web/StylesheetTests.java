package io.github.gallileee.lendloop.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.gallileee.lendloop.WebTest;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.util.DigestUtils;

class StylesheetTests extends WebTest {

	private static final Pattern LINK = Pattern.compile("<link rel=\"stylesheet\" href=\"([^\"]+)\">");

	private final byte[] stylesheet = read();

	@Test
	void pagesLinkTheStylesheetByItsContentAndBrowsersKeepIt() throws Exception {
		Matcher link = LINK.matcher(mvc.perform(get("/login")).andReturn().getResponse().getContentAsString());

		assertThat(link.find()).isTrue();
		assertThat(link.group(1)).isEqualTo("/css/app-" + DigestUtils.md5DigestAsHex(stylesheet) + ".css");
		mvc.perform(get(link.group(1)))
			.andExpect(status().isOk())
			.andExpect(content().bytes(stylesheet))
			.andExpect(header().string("Cache-Control", "max-age=31536000, public, immutable"));
	}

	// Another version's address must not give this version's file, or a browser would keep the wrong one.
	@Test
	void anAddressWithAnotherHashIsNotFound() throws Exception {
		mvc.perform(get("/css/app-00000000000000000000000000000000.css")).andExpect(status().isNotFound());
	}

	// That address stays the same when the content changes, so a browser must not keep it.
	@Test
	void theAddressWithoutAHashIsNotKept() throws Exception {
		mvc.perform(get("/css/app.css"))
			.andExpect(status().isOk())
			.andExpect(content().bytes(stylesheet))
			.andExpect(header().string("Cache-Control", containsString("no-store")));
	}

	@Test
	void pagesAreStillNeverStored() throws Exception {
		mvc.perform(get("/login")).andExpect(header().string("Cache-Control", containsString("no-store")));
	}

	private static byte[] read() {
		try {
			return new ClassPathResource("static/css/app.css").getContentAsByteArray();
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}
}
