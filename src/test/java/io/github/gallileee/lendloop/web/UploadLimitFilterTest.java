package io.github.gallileee.lendloop.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

// Waiting for a free place; the size limits are tested on a running server (ItemPhotoServerTests).
class UploadLimitFilterTest {

	private static MockHttpServletRequest upload(String path) {
		MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
		request.setContentType("multipart/form-data; boundary=x");
		return request;
	}

	private static MockHttpServletResponse send(UploadLimitFilter filter, MockHttpServletRequest request)
			throws Exception {
		MockHttpServletResponse response = new MockHttpServletResponse();
		filter.doFilter(request, response, new MockFilterChain());
		return response;
	}

	@Test
	void withNoFreePlaceTheFormSaysToTryAgain() throws Exception {
		UploadLimitFilter full = new UploadLimitFilter(0, Duration.ofMillis(1));

		assertThat(send(full, upload("/items")).getRedirectedUrl()).isEqualTo("/items/new?photoBusy");
		assertThat(send(full, upload("/items/7")).getRedirectedUrl()).isEqualTo("/items/7/edit?photoBusy");
		assertThat(send(full, upload("/groups")).getStatus()).isEqualTo(503);
		// Ordinary forms don't wait.
		MockHttpServletRequest form = new MockHttpServletRequest("POST", "/items");
		form.setContentType("application/x-www-form-urlencoded");
		assertThat(send(full, form).getStatus()).isEqualTo(200);
	}

	@Test
	void aPlaceIsFreeAgainAfterAnUpload() throws Exception {
		UploadLimitFilter one = new UploadLimitFilter(1, Duration.ofMillis(1));
		for (int i = 0; i < 3; i++) {
			assertThat(send(one, upload("/items")).getRedirectedUrl()).isNull();
		}
	}
}
