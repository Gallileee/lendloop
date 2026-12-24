package io.github.gallileee.lendloop.item;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.gallileee.lendloop.WebTest;
import io.github.gallileee.lendloop.group.AppGroup;
import io.github.gallileee.lendloop.group.GroupForm;
import io.github.gallileee.lendloop.group.GroupService;
import io.github.gallileee.lendloop.security.AccountDeletionService;
import io.github.gallileee.lendloop.security.AppUserDetails;
import io.github.gallileee.lendloop.user.AppUser;
import io.github.gallileee.lendloop.user.AppUserRepository;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

// Photos of items over HTTP: adding, replacing and removing them, and who gets to see them.
class ItemPhotoTests extends WebTest {

	@Autowired
	AppUserRepository users;

	@Autowired
	ItemRepository items;

	@Autowired
	GroupService groups;

	@Autowired
	AccountDeletionService accountDeletion;

	@Autowired
	EntityManagerFactory entityManagers;

	AppUser alex;
	AppUser sam;
	AppUser stranger;
	AppGroup group;

	@BeforeEach
	void createUsers() {
		alex = users.save(new AppUser("alex@example.com", "Alex", "{noop}secret"));
		sam = users.save(new AppUser("sam@example.com", "Sam", "{noop}secret"));
		stranger = users.save(new AppUser("eve@example.com", "Eve", "{noop}secret"));
		GroupForm form = new GroupForm();
		form.setName("Flat");
		group = groups.create(sam.getId(), form);
		groups.join(group.getInviteToken(), alex.getId());
	}

	private static RequestPostProcessor as(AppUser user) {
		return user(AppUserDetails.from(user));
	}

	private static MockMultipartFile file(byte[] bytes) {
		return new MockMultipartFile("photo", "tent.jpg", "image/jpeg", bytes);
	}

	private static byte[] jpeg() {
		return TestImages.file(TestImages.redBlue(600, 400), "jpeg");
	}

	private MockMultipartHttpServletRequestBuilder form(String path, byte[] photo) {
		MockMultipartHttpServletRequestBuilder request = multipart(path);
		request.file(file(photo)).param("name", "Tent").param("category", "OUTDOOR").param("available", "true")
			.with(csrf());
		return request;
	}

	private Item tentWithPhoto() throws Exception {
		mvc.perform(form("/items", jpeg()).with(as(alex))).andExpect(redirectedUrl("/items"));
		return items.findByOwnerIdOrderByNameAsc(alex.getId()).get(0);
	}

	private Item reloaded(Item item) {
		return items.findById(item.getId()).orElseThrow();
	}

	private static String photo(Item item) {
		return "/items/" + item.getId() + "/photo/" + item.getPhotoVersion();
	}

	private static String thumbnail(Item item) {
		return "/items/" + item.getId() + "/thumbnail/" + item.getPhotoVersion();
	}

	private int storedPhotos() {
		return jdbc.queryForObject("select count(*) from item_photo", Integer.class);
	}

	@Test
	void aPhotoIsShownOnEveryPageOfTheItem() throws Exception {
		Item tent = tentWithPhoto();

		for (String page : new String[] { "/items", "/items/" + tent.getId() + "/edit" }) {
			mvc.perform(get(page).with(as(alex)))
				.andExpect(content().string(containsString("src=\"" + thumbnail(tent) + "\"")))
				.andExpect(content().string(containsString("alt=\"Photo of Tent\"")));
		}
		mvc.perform(get("/items/{id}/history", tent.getId()).with(as(alex)))
			.andExpect(content().string(containsString("src=\"" + photo(tent) + "\"")));
		mvc.perform(get("/groups/{id}", group.getId()).with(as(sam)))
			.andExpect(content().string(containsString("src=\"" + thumbnail(tent) + "\"")));
		mvc.perform(get("/items").with(as(alex)).header("Accept-Language", "cs"))
			.andExpect(content().string(containsString("alt=\"Fotka: Tent\"")));
	}

	@Test
	void itIsServedAsAJpegThatOnlyTheViewersBrowserMayKeep() throws Exception {
		Item tent = tentWithPhoto();

		for (String address : new String[] { photo(tent), thumbnail(tent) }) {
			byte[] body = mvc.perform(get(address).with(as(sam)))
				.andExpect(status().isOk())
				.andExpect(content().contentType("image/jpeg"))
				.andExpect(header().string("X-Content-Type-Options", "nosniff"))
				.andExpect(header().string("Cache-Control", "max-age=86400, private"))
				.andReturn().getResponse().getContentAsByteArray();
			assertThat(TestImages.read(body).getWidth()).isEqualTo(address.equals(photo(tent)) ? 600 : 320);
		}
	}

	@Test
	void onlyPeopleWhoMaySeeTheItemGetThePhoto() throws Exception {
		Item tent = tentWithPhoto();
		for (String address : new String[] { photo(tent), thumbnail(tent) }) {
			mvc.perform(get(address).with(as(alex))).andExpect(status().isOk());
			mvc.perform(get(address).with(as(sam))).andExpect(status().isOk());
			mvc.perform(get(address).with(as(stranger))).andExpect(status().isNotFound());
			mvc.perform(get(address)).andExpect(status().is3xxRedirection());
		}
		mvc.perform(get("/items/{id}/photo/{version}", tent.getId(), "0".repeat(32)).with(as(alex)))
			.andExpect(status().isNotFound());

		// Not offered any more: the group page doesn't show the item, so its photo is gone too.
		jdbc.update("update item set available = false");
		mvc.perform(get(photo(tent)).with(as(sam))).andExpect(status().isNotFound());
		mvc.perform(get(photo(tent)).with(as(alex))).andExpect(status().isOk());
		jdbc.update("update item set available = true");

		groups.leave(group.getId(), alex.getId());
		mvc.perform(get(photo(tent)).with(as(sam))).andExpect(status().isNotFound());
	}

	@Test
	void aNewPhotoGetsANewAddressAndTheOldOneIsGone() throws Exception {
		Item before = tentWithPhoto();
		byte[] wide = TestImages.file(TestImages.redBlue(900, 100), "png");

		mvc.perform(form("/items/" + before.getId(), wide).with(as(alex)).param("removePhoto", "true"))
			.andExpect(redirectedUrl("/items"));

		Item after = reloaded(before);
		assertThat(after.getPhotoVersion()).isNotEqualTo(before.getPhotoVersion());
		assertThat(storedPhotos()).isOne();
		mvc.perform(get(photo(before)).with(as(alex))).andExpect(status().isNotFound());
		byte[] body = mvc.perform(get(photo(after)).with(as(alex))).andReturn().getResponse().getContentAsByteArray();
		assertThat(TestImages.read(body).getWidth()).isEqualTo(900);
	}

	@Test
	void savingWithoutAFileKeepsThePhotoAndTheCheckboxRemovesIt() throws Exception {
		Item tent = tentWithPhoto();

		mvc.perform(form("/items/" + tent.getId(), new byte[0]).with(as(alex))).andExpect(redirectedUrl("/items"));
		assertThat(reloaded(tent).getPhotoVersion()).isEqualTo(tent.getPhotoVersion());

		mvc.perform(form("/items/" + tent.getId(), new byte[0]).with(as(alex)).param("removePhoto", "true"))
			.andExpect(redirectedUrl("/items"));
		assertThat(reloaded(tent).getPhotoVersion()).isNull();
		assertThat(storedPhotos()).isZero();
		mvc.perform(get(photo(tent)).with(as(alex))).andExpect(status().isNotFound());
	}

	@Test
	void thePhotoGoesWithTheItemAndWithTheAccount() throws Exception {
		Item tent = tentWithPhoto();
		mvc.perform(post("/items/{id}/delete", tent.getId()).with(as(alex)).with(csrf()));
		assertThat(storedPhotos()).isZero();

		tentWithPhoto();
		assertThat(storedPhotos()).isOne();
		assertThat(accountDeletion.delete(alex.getId(), "secret", "192.0.2.1"))
			.isEqualTo(AccountDeletionService.Result.DELETED);
		assertThat(storedPhotos()).isZero();
	}

	@Test
	void nobodyElseCanChangeThePhotoAndTheFormNeedsItsToken() throws Exception {
		Item tent = tentWithPhoto();

		mvc.perform(form("/items/" + tent.getId(), jpeg()).with(as(sam))).andExpect(status().isNotFound());
		mvc.perform(multipart("/items/" + tent.getId()).file(file(jpeg())).param("name", "Tent")
			.param("category", "OUTDOOR").with(as(alex))).andExpect(status().isForbidden());

		assertThat(reloaded(tent).getPhotoVersion()).isEqualTo(tent.getPhotoVersion());
	}

	@Test
	void aBadFileIsExplainedAndTheRestOfTheFormKept() throws Exception {
		mvc.perform(form("/items", "<svg onload=alert(1)>".getBytes()).with(as(alex)))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("That isn&#39;t a JPEG or PNG photo.")))
			.andExpect(content().string(containsString("value=\"Tent\"")));
		mvc.perform(form("/items", new byte[PhotoConverter.MAX_BYTES + 1]).with(as(alex)))
			.andExpect(content().string(containsString("role=\"alert\">That file is larger than 10 MB.")));
		mvc.perform(form("/items", TestImages.pngBomb(20_000, 20_000)).with(as(alex))
				.header("Accept-Language", "cs"))
			.andExpect(content().string(containsString("Obrázek má moc pixelů")));
		assertThat(items.count()).isZero();
	}

	@Test
	void anotherMistakeInTheFormAsksForTheFileAgain() throws Exception {
		mvc.perform(multipart("/items").file(file(jpeg())).param("name", "").param("category", "OUTDOOR")
				.with(csrf()).with(as(alex)))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("Choose the photo again")));
		mvc.perform(multipart("/items").file(file(new byte[0])).param("name", "").param("category", "OUTDOOR")
				.with(csrf()).with(as(alex)))
			.andExpect(content().string(not(containsString("Choose the photo again"))));
	}

	// The lists only need the address of a photo; the pictures stay in the database.
	@Test
	void listsNeverLoadThePicturesAndAPhotoCostsOneQuery() throws Exception {
		Item tent = tentWithPhoto();
		Statistics statistics = entityManagers.unwrap(SessionFactory.class).getStatistics();
		statistics.setStatisticsEnabled(true);
		try {
			statistics.clear();
			mvc.perform(get("/items").with(as(alex))).andExpect(status().isOk());
			mvc.perform(get("/groups/{id}", group.getId()).with(as(sam))).andExpect(status().isOk());
			assertThat(statistics.getEntityStatistics(ItemPhoto.class.getName()).getLoadCount()).isZero();
			assertThat(statistics.getQueries()).noneMatch(query -> query.contains("ItemPhoto"));

			statistics.clear();
			mvc.perform(get(thumbnail(tent)).with(as(sam))).andExpect(status().isOk());
			// Whether the session is still valid (SessionVersionFilter), and the thumbnail.
			assertThat(statistics.getPrepareStatementCount()).isEqualTo(2);
		}
		finally {
			statistics.setStatisticsEnabled(false);
		}
	}
}
