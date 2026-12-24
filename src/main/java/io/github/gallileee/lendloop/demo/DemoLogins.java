package io.github.gallileee.lendloop.demo;

import io.github.gallileee.lendloop.web.PageController;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

// Puts the demo logins on the login page. Without the profile the model has no "demo" and login.html
// leaves the section out.
@ControllerAdvice(assignableTypes = PageController.class)
@Profile("demo & !prod")
class DemoLogins {

	public record Demo(List<DemoData.Person> people, String password) {
	}

	@ModelAttribute("demo")
	Demo demo() {
		return new Demo(DemoData.PEOPLE, DemoData.PASSWORD);
	}
}
