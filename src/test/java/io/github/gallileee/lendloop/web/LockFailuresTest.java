package io.github.gallileee.lendloop.web;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;

import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.stereotype.Controller;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;

class LockFailuresTest {

	@Controller
	static class Unlucky {

		@PostMapping({ "/groups/1/leave", "/settings/delete" })
		String stopped() {
			throw new CannotAcquireLockException("deadlock detected");
		}
	}

	@Test
	void theDatabaseStoppingOneOfTwoChangesIsNoErrorPage() throws Exception {
		Messages messages = mock(Messages.class);
		when(messages.text("loan.rule.tryAgain")).thenReturn("Try again.");
		MockMvc mvc = MockMvcBuilders.standaloneSetup(new Unlucky()).setControllerAdvice(new LockFailures(messages)).build();
		mvc.perform(post("/groups/1/leave")).andExpect(redirectedUrl("/groups")).andExpect(flash().attribute("error", "Try again."));
		mvc.perform(post("/settings/delete")).andExpect(redirectedUrl("/loans")).andExpect(flash().attribute("error", "Try again."));
	}
}
