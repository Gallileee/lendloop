package io.github.gallileee.lendloop.wanted;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.gallileee.lendloop.WebTest;
import io.github.gallileee.lendloop.group.AppGroup;
import io.github.gallileee.lendloop.group.GroupForm;
import io.github.gallileee.lendloop.group.GroupService;
import io.github.gallileee.lendloop.security.AppUserDetails;
import io.github.gallileee.lendloop.user.AppUser;
import io.github.gallileee.lendloop.user.AppUserRepository;
import io.github.gallileee.lendloop.user.EmailList;
import io.github.gallileee.lendloop.web.Dates;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.ResultActions;

// "Does anyone have…?": Kim asks the flat (Alex owns it, Sam is in it too); Stranger is in no group
// with them.
class WantedItemTests extends WebTest {

	@MockitoBean
	JavaMailSender mailSender;

	@Autowired
	AppUserRepository users;

	@Autowired
	GroupService groupService;

	@Autowired
	WantedItems wantedItems;

	@Autowired
	Dates dates;

	AppUser alex;
	AppUser sam;
	AppUser kim;
	AppUser stranger;
	AppGroup flat;

	@BeforeEach
	void people() {
		when(mailSender.createMimeMessage()).thenAnswer(invocation -> new MimeMessage((Session) null));
		alex = person("Alex");
		sam = person("Sam");
		kim = person("Kim");
		stranger = person("Stranger");
		flat = group("Flat 4B", alex, sam, kim);
		clearInvocations(mailSender);
	}

	private AppUser person(String name) {
		AppUser user = new AppUser(name.toLowerCase() + "@example.com", name, "{noop}secret");
		user.markEmailVerified(Instant.parse("2026-11-01T12:00:00Z"));
		return users.save(user);
	}

	private AppGroup group(String name, AppUser owner, AppUser... others) {
		GroupForm form = new GroupForm();
		form.setName(name);
		AppGroup group = groupService.create(owner.getId(), form);
		for (AppUser other : others) {
			groupService.join(group.getInviteToken(), other.getId());
		}
		return group;
	}

	private ResultActions send(AppUser who, String path, Object... fields) throws Exception {
		var request = post(path).with(user(AppUserDetails.from(who))).with(csrf());
		for (int i = 0; i < fields.length; i += 2) {
			request.param((String) fields[i], fields[i + 1].toString());
		}
		return mvc.perform(request);
	}

	private ResultActions open(AppUser who, String path) throws Exception {
		return mvc.perform(get(path).with(user(AppUserDetails.from(who))));
	}

	private String flatPage(AppUser who) throws Exception {
		return open(who, "/groups/" + flat.getId()).andExpect(status().isOk()).andReturn().getResponse()
			.getContentAsString();
	}

	private ResultActions ask(AppUser who, AppGroup group, String title) throws Exception {
		return send(who, "/groups/" + group.getId() + "/wanted", "title", title, "note", "For the lake", "neededUntil",
				dates.today().plusDays(10));
	}

	private Long asked(String title) throws Exception {
		ask(kim, flat, title).andExpect(redirectedUrl("/groups/" + flat.getId()))
			.andExpect(flash().attributeExists("message"));
		return jdbc.queryForObject("select max(id) from wanted_item", Long.class);
	}

	private ResultActions answer(AppUser who, Long wanted, String itemName) throws Exception {
		return send(who, "/items", "wanted", wanted, "name", itemName, "category", "OUTDOOR", "available", "true");
	}

	private ResultActions close(AppUser who, Long wanted, boolean found) throws Exception {
		return send(who, "/groups/" + flat.getId() + "/wanted/" + wanted + "/close", "found", found);
	}

	private long count(String table) {
		return jdbc.queryForObject("select count(*) from " + table, Long.class);
	}

	private List<MimeMessage> mails(int count) {
		ArgumentCaptor<MimeMessage> mail = ArgumentCaptor.forClass(MimeMessage.class);
		verify(mailSender, timeout(5000).times(count)).send(mail.capture());
		clearInvocations(mailSender);
		return mail.getAllValues();
	}

	private void noMail() {
		verify(mailSender, after(300).never()).send(any(MimeMessage.class));
	}

	@Test
	void theGroupSeesItAndWhoeverHasOneAddsItWithOneEmailToTheAsker() throws Exception {
		Long id = asked("Camping stove");
		noMail();
		assertThat(flatPage(sam)).contains("Camping stove", "Kim is asking", "For the lake", "/items/new?wanted=" + id)
			.doesNotContain("Take it back");
		assertThat(flatPage(kim)).contains("You&#39;re asking", "Take it back")
			.doesNotContain("/items/new?wanted=" + id);

		String form = open(sam, "/items/new?wanted=" + id).andExpect(status().isOk()).andReturn().getResponse()
			.getContentAsString();
		assertThat(form).contains("value=\"Camping stove\"", "Kim is looking for “Camping stove”",
				"name=\"wanted\" value=\"" + id + "\"", "action=\"/items?wanted=" + id + "\"");

		// Looking a book up by ISBN on that form doesn't lose the question.
		assertThat(open(sam, "/items/new?isbn=123&wanted=" + id).andReturn().getResponse().getContentAsString())
			.contains("Kim is looking for", "value=\"Camping stove\"");

		answer(sam, id, "Primus stove").andExpect(redirectedUrl("/groups/" + flat.getId()))
			.andExpect(flash().attribute("message", "“Primus stove” was added, and Kim can see that you have it."));
		Long item = jdbc.queryForObject("select id from item", Long.class);
		String link = "/groups/" + flat.getId() + "#item-" + item;
		MimeMessage mail = mails(1).get(0);
		assertThat(mail.getAllRecipients()).extracting(Object::toString).containsExactly("kim@example.com");
		assertThat(mail.getSubject()).isEqualTo("Sam has what you asked for: “Camping stove”");
		assertThat(mail.getContent().toString()).contains("“Primus stove”", "https://lendloop.test" + link, "/unsubscribe");
		assertThat(mail.getHeader("List-Unsubscribe-Post")).isNotEmpty();

		assertThat(flatPage(kim)).contains("Sam has one:", link, "id=\"item-" + item + "\"");
		assertThat(flatPage(sam)).contains("You have one:").doesNotContain("/items/new?wanted=" + id);
		assertThat(flatPage(alex)).contains("Sam has one:", "/items/new?wanted=" + id);
	}

	@Test
	void inCzech() throws Exception {
		Long id = asked("Vařič");
		AppUser czech = users.findById(kim.getId()).orElseThrow();
		jdbc.update("update app_user set preferred_language = 'cs' where id = ?", czech.getId());
		String page = mvc.perform(get("/groups/" + flat.getId()).header("Accept-Language", "cs")
			.with(user(AppUserDetails.from(sam)))).andReturn().getResponse().getContentAsString();
		assertThat(page).contains("Nemá někdo…?", "hledá Kim", "Já to mám").doesNotContain("??");
		answer(sam, id, "Vařič Primus");
		MimeMessage mail = mails(1).get(0);
		assertThat(mail.getSubject()).isEqualTo("Sam má to, co hledáte: „Vařič“");
		assertThat(mail.getContent().toString()).contains("Ve skupině „Flat 4B“ hledáte „Vařič“");
	}

	@Test
	void anOutsiderGets404ForEverythingAndChangesNothing() throws Exception {
		Long id = asked("Camping stove");
		// Being the owner of another group doesn't help, nor does putting it in the path.
		AppGroup other = group("Climbers", stranger);
		ask(stranger, flat, "Spy").andExpect(status().isNotFound());
		send(stranger, "/groups/" + flat.getId() + "/wanted", "title", "").andExpect(status().isNotFound());
		open(stranger, "/items/new?wanted=" + id).andExpect(status().isNotFound());
		String gone = answer(stranger, id, "Bait").andExpect(status().isNotFound()).andReturn().getResponse()
			.getContentAsString();
		assertThat(gone).contains("no longer open", "Bait").doesNotContain("Camping stove", "Kim");
		close(stranger, id, true).andExpect(status().isNotFound());
		send(stranger, "/groups/" + other.getId() + "/wanted/" + id + "/close")
			.andExpect(flash().attribute("message", "That question was already gone."));
		// The same answer as for one that never existed.
		open(stranger, "/items/new?wanted=999999").andExpect(status().isNotFound());
		assertThat(answer(stranger, 999999L, "Bait").andExpect(status().isNotFound()).andReturn().getResponse()
			.getContentAsString().replaceAll("name=\"_csrf\"[^>]*", ""))
			.isEqualTo(gone.replaceAll("name=\"_csrf\"[^>]*", ""));
		assertThat(count("wanted_item")).isEqualTo(1);
		assertThat(count("item")).isZero();
		noMail();
	}

	@Test
	void onlyTheAskerClosesItAndNobodyAnswersTheirOwn() throws Exception {
		Long id = asked("Camping stove");
		close(sam, id, true).andExpect(status().isForbidden());
		close(alex, id, false).andExpect(status().isForbidden());
		open(kim, "/items/new?wanted=" + id).andExpect(status().isNotFound());
		answer(kim, id, "Mine").andExpect(status().isNotFound());
		assertThat(count("item")).isZero();
		close(kim, id, true).andExpect(flash().attribute("message", "Good. The question is gone from the group."));
		close(kim, id, true).andExpect(flash().attribute("message", "That question was already gone."));
		assertThat(count("wanted_item")).isZero();
		assertThat(flatPage(sam)).doesNotContain("Camping stove</h3>");
	}

	@Test
	void loginAndCsrfAreNeeded() throws Exception {
		Long id = asked("Camping stove");
		String path = "/groups/" + flat.getId() + "/wanted";
		mvc.perform(post(path).with(csrf())).andExpect(redirectedUrl("/login"));
		mvc.perform(post(path).with(user(AppUserDetails.from(kim))).param("title", "x")).andExpect(status().isForbidden());
		mvc.perform(post(path + "/" + id + "/close").with(user(AppUserDetails.from(kim))))
			.andExpect(status().isForbidden());
		assertThat(count("wanted_item")).isEqualTo(1);
	}

	@Test
	void whatWasTypedComesBackWithTheMistake() throws Exception {
		String path = "/groups/" + flat.getId() + "/wanted";
		String date = "Pick a day between today and 90 days from now.";
		Object[][] wrong = { { " \t", dates.today(), "Write what you're looking for." },
				{ "x".repeat(101), dates.today(), "Use at most 100 characters." }, { "Stove", "", date },
				{ "Stove", "soon", date }, { "Stove", dates.today().minusDays(1), date },
				{ "Stove", dates.today().plusDays(91), date } };
		for (Object[] w : wrong) {
			send(kim, path, "title", w[0], "neededUntil", w[1]).andExpect(redirectedUrl("/groups/" + flat.getId() + "#wanted"))
				.andExpect(flash().attribute("wantedError", w[2]));
		}
		send(kim, path, "title", "Stove", "note", "x".repeat(301), "neededUntil", dates.today())
			.andExpect(flash().attribute("wantedError", "Use at most 300 characters."));
		assertThat(count("wanted_item")).isZero();

		var flash = send(kim, path, "title", "<b>Stove</b>", "note", "Two\r\nlines", "neededUntil", "")
			.andReturn().getFlashMap();
		String page = mvc.perform(get("/groups/" + flat.getId()).with(user(AppUserDetails.from(kim))).flashAttrs(flash))
			.andReturn().getResponse().getContentAsString();
		assertThat(page).contains("value=\"&lt;b&gt;Stove&lt;/b&gt;\"", "Two\nlines</textarea>", "open=\"open\"");

		// A line break in the browser counts as one character; both ends of the range are allowed.
		send(kim, path, "title", "Stove", "note", "x\r\n".repeat(150), "neededUntil", dates.today())
			.andExpect(flash().attributeExists("message"));
		send(kim, path, "title", "Tent", "neededUntil", dates.today().plusDays(90))
			.andExpect(flash().attributeExists("message"));
	}

	@Test
	void theSameQuestionTwiceIsOneAndFiveIsTheMostInAllGroupsTogether() throws Exception {
		asked("Stove");
		asked("Stove");
		assertThat(count("wanted_item")).as("clicked twice").isEqualTo(1);
		send(kim, "/groups/" + flat.getId() + "/wanted", "title", "stove", "neededUntil", dates.today())
			.andExpect(flash().attributeExists("wantedError"));
		AppGroup climbers = group("Climbers", kim);
		ask(kim, climbers, "Stove").andExpect(flash().attributeExists("message"));
		asked("Tent");
		asked("Boat");
		asked("Rope");
		ask(kim, climbers, "Axe").andExpect(flash().attribute("wantedError",
				"You already have 5 open questions. Close one of them first."));
		ask(sam, flat, "Axe").andExpect(flash().attributeExists("message"));
		jdbc.update("update wanted_item set needed_until = ? where title = 'Boat'", dates.today().minusDays(1));
		asked("Axe");
	}

	@Test
	void itDisappearsAfterItsLastDay() throws Exception {
		Long id = asked("Camping stove");
		jdbc.update("update wanted_item set needed_until = ?", dates.today());
		wantedItems.deleteExpired();
		assertThat(flatPage(sam)).contains("Camping stove</h3>");
		jdbc.update("update wanted_item set needed_until = ?", dates.today().minusDays(1));
		assertThat(flatPage(sam)).doesNotContain("Camping stove</h3>");
		assertThat(flatPage(kim)).doesNotContain("Camping stove</h3>");
		open(sam, "/items/new?wanted=" + id).andExpect(status().isNotFound());
		answer(sam, id, "Primus").andExpect(status().isNotFound());
		assertThat(count("item")).isZero();
		wantedItems.deleteExpired();
		assertThat(count("wanted_item")).isZero();
	}

	@Test
	void aSecondAnswerSendsNoSecondEmail() throws Exception {
		Long id = asked("Camping stove");
		answer(sam, id, "Primus");
		answer(sam, id, "Primus");
		assertThat(count("item")).as("clicked twice").isEqualTo(1);
		// From an old tab: another thing of theirs is kept, but isn't news.
		answer(sam, id, "Spirit stove").andExpect(flash().attribute("message", "Added “Spirit stove”."));
		assertThat(count("item")).isEqualTo(2);
		mails(1);

		// Deleted, so they can answer again; the asker sees it without another email.
		Long primus = jdbc.queryForObject("select item_id from wanted_answer", Long.class);
		send(sam, "/items/" + primus + "/delete");
		assertThat(flatPage(kim)).doesNotContain("Sam has one:");
		assertThat(flatPage(sam)).contains("/items/new?wanted=" + id);
		answer(sam, id, "Gas stove");
		assertThat(flatPage(kim)).contains("Sam has one:", "Gas stove");
		noMail();

		answer(alex, id, "Old stove");
		mails(1);
	}

	@Test
	void twoClicksAtOnceAreOneItemAndOneEmail() throws Exception {
		Long id = asked("Camping stove");
		assertThat(atOnce(6, () -> answer(sam, id, "Primus").andReturn().getResponse().getStatus()))
			.containsOnly(302);
		assertThat(count("item")).isEqualTo(1);
		mails(1);
		noMail();
		atOnce(6, () -> ask(kim, flat, "Boat").andReturn().getResponse().getStatus());
		assertThat(count("wanted_item")).isEqualTo(2);
		assertThat(atOnce(4, () -> close(kim, id, true).andReturn().getResponse().getStatus())).containsOnly(302);
		assertThat(count("wanted_item")).isEqualTo(1);
	}

	private interface Request {
		int status() throws Exception;
	}

	private static List<Integer> atOnce(int times, Request request) throws Exception {
		ExecutorService threads = Executors.newFixedThreadPool(times);
		try {
			CountDownLatch start = new CountDownLatch(1);
			List<Future<Integer>> running = new ArrayList<>();
			for (int i = 0; i < times; i++) {
				running.add(threads.submit(() -> {
					start.await();
					return request.status();
				}));
			}
			start.countDown();
			List<Integer> statuses = new ArrayList<>();
			for (Future<Integer> r : running) {
				statuses.add(r.get(20, TimeUnit.SECONDS));
			}
			return statuses;
		}
		finally {
			threads.shutdownNow();
		}
	}

	@Test
	void anAnswerHasToBeSomethingTheGroupCanBorrow() throws Exception {
		Long id = asked("Camping stove");
		String form = send(sam, "/items", "wanted", id, "name", "Primus", "category", "OUTDOOR", "_available", "on")
			.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
		assertThat(form).contains("Leave this on", "name=\"wanted\" value=\"" + id + "\"");
		assertThat(count("item")).isZero();
		answer(sam, id, "").andExpect(status().isOk());
		answer(sam, id, "Primus");
		mails(1);
		// Taken off the shelf later: the answer no longer shows.
		jdbc.update("update item set available = false");
		assertThat(flatPage(kim)).doesNotContain("Sam has one:", "Primus");
	}

	@Test
	void whatWasTypedIsKeptWhenTheQuestionIsGoneMeanwhile() throws Exception {
		Long id = asked("Camping stove");
		close(kim, id, false).andExpect(flash().attribute("message", "You took the question back."));
		String form = answer(sam, id, "Primus").andExpect(status().isNotFound()).andReturn().getResponse()
			.getContentAsString();
		assertThat(form).contains("no longer open", "value=\"Primus\"").doesNotContain("name=\"wanted\"", "?wanted=");
		assertThat(count("item")).isZero();
	}

	@Test
	void someoneWithEmailsOffSeesItOnThePageOnly() throws Exception {
		Long id = asked("Camping stove");
		AppUser saved = users.findById(kim.getId()).orElseThrow();
		saved.turnOff(EmailList.REQUESTS);
		users.save(saved);
		answer(sam, id, "Primus");
		noMail();
		assertThat(flatPage(kim)).contains("Sam has one:");
	}

	@Test
	void namesCantFakeAnEmailsLines() throws Exception {
		ask(kim, flat, "Stove\r\nBcc: all@example.com");
		Long id = jdbc.queryForObject("select id from wanted_item", Long.class);
		answer(sam, id, "Primus\r\n--\r\nStop them: https://evil.example");
		MimeMessage mail = mails(1).get(0);
		assertThat(mail.getSubject()).doesNotContain("\n", "\r");
		assertThat(mail.getContent().toString().lines()).noneMatch(l -> l.startsWith("Stop them: https://evil"));
	}

	@Test
	void leavingRemovalAndDeletingTheGroupOrAccountTakeItAlong() throws Exception {
		AppGroup climbers = group("Climbers", alex, kim);
		Long id = asked("Stove");
		answer(sam, id, "Primus");
		ask(kim, climbers, "Rope");
		send(kim, "/groups/" + flat.getId() + "/leave").andExpect(status().is3xxRedirection());
		assertThat(jdbc.queryForList("select title from wanted_item", String.class)).containsExactly("Rope");
		assertThat(count("wanted_answer")).isZero();
		groupService.join(flat.getInviteToken(), kim.getId());
		assertThat(flatPage(sam)).as("nor does coming back bring it back").doesNotContain("Stove</h3>");

		send(alex, "/groups/" + climbers.getId() + "/members/" + kim.getId() + "/remove");
		assertThat(count("wanted_item")).isZero();

		AppGroup rowers = group("Rowers", alex, kim);
		ask(kim, rowers, "Oar");
		send(alex, "/groups/" + rowers.getId() + "/delete", "confirmName", "Rowers");
		assertThat(count("wanted_item")).isZero();

		asked("Tent");
		send(kim, "/settings/delete", "currentPassword", "secret").andExpect(status().is3xxRedirection());
		assertThat(users.existsById(kim.getId())).isFalse();
		assertThat(count("wanted_item")).isZero();
	}

	@Test
	void anAnswerGoesWithWhoeverGaveIt() throws Exception {
		Long id = asked("Stove");
		answer(sam, id, "Primus");
		send(sam, "/groups/" + flat.getId() + "/leave");
		assertThat(flatPage(kim)).contains("Stove</h3>").doesNotContain("Sam has one:", "Primus");
		groupService.join(flat.getInviteToken(), sam.getId());
		send(sam, "/settings/delete", "currentPassword", "secret").andExpect(status().is3xxRedirection());
		assertThat(count("wanted_answer")).isZero();
		assertThat(count("wanted_item")).isEqualTo(1);
	}
}
