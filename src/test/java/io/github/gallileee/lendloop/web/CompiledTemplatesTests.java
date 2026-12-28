package io.github.gallileee.lendloop.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.gallileee.lendloop.WebTest;
import io.github.gallileee.lendloop.book.Isbn;
import io.github.gallileee.lendloop.group.AppGroup;
import io.github.gallileee.lendloop.group.GroupForm;
import io.github.gallileee.lendloop.group.GroupService;
import io.github.gallileee.lendloop.item.Category;
import io.github.gallileee.lendloop.item.Item;
import io.github.gallileee.lendloop.item.ItemRepository;
import io.github.gallileee.lendloop.security.AppUserDetails;
import io.github.gallileee.lendloop.user.AppUser;
import io.github.gallileee.lendloop.user.AppUserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.thymeleaf.spring6.SpringTemplateEngine;

// The templates' expressions are compiled after about 100 evaluations
// (spring.thymeleaf.enable-spring-el-compiler). A page must look the same before and after.
class CompiledTemplatesTests extends WebTest {

	@Autowired
	SpringTemplateEngine templates;

	@Autowired
	AppUserRepository users;

	@Autowired
	ItemRepository items;

	@Autowired
	GroupService groupService;

	@Test
	void pagesLookTheSameOnceTheirExpressionsAreCompiled() throws Exception {
		AppUser alex = users.save(new AppUser("alex@example.com", "Alex", "{noop}irrelevant"));
		AppUser sam = users.save(new AppUser("sam@example.com", "Sam", "{noop}irrelevant"));
		GroupForm form = new GroupForm();
		form.setName("Flat 4B");
		AppGroup group = groupService.create(alex.getId(), form);
		groupService.join(group.getInviteToken(), sam.getId());
		// With and without a description and an ISBN: the same expression gives text or null.
		Item dune = new Item(alex, "Dune", "First edition", Category.BOOK, true);
		dune.setIsbn(Isbn.parse("9780441013593").orElseThrow());
		items.save(dune);
		items.save(new Item(alex, "Drill", null, Category.TOOL, true));
		items.save(new Item(sam, "Tent <4>", "For four", Category.TOOL, true));
		assertThat(templates.getEnableSpringELCompiler()).isTrue();

		for (String path : new String[] { "/groups/" + group.getId(), "/items", "/groups", "/loans", "/settings" }) {
			String first = page(path, sam);
			String asAlex = page(path, alex);
			for (int i = 0; i < 120; i++) {
				page(path, sam);
			}
			assertThat(page(path, sam)).as(path).isEqualTo(first);
			assertThat(page(path, alex)).as(path).isEqualTo(asAlex);
		}
	}

	private String page(String path, AppUser viewer) throws Exception {
		return mvc.perform(get(path).with(user(AppUserDetails.from(viewer))))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString()
			.replaceAll("name=\"_csrf\" value=\"[^\"]*\"", "");
	}
}
