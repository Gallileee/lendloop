package io.github.gallileee.lendloop.demo;

import io.github.gallileee.lendloop.book.Isbn;
import io.github.gallileee.lendloop.group.AppGroup;
import io.github.gallileee.lendloop.group.AppGroupRepository;
import io.github.gallileee.lendloop.group.GroupMember;
import io.github.gallileee.lendloop.group.GroupMemberRepository;
import io.github.gallileee.lendloop.group.InviteTokens;
import io.github.gallileee.lendloop.item.Category;
import io.github.gallileee.lendloop.item.Item;
import io.github.gallileee.lendloop.item.ItemRepository;
import io.github.gallileee.lendloop.item.ItemService;
import io.github.gallileee.lendloop.item.PhotoConverter;
import io.github.gallileee.lendloop.item.UnusablePhotoException;
import io.github.gallileee.lendloop.loan.Loan;
import io.github.gallileee.lendloop.loan.LoanRepository;
import io.github.gallileee.lendloop.loan.Waiting;
import io.github.gallileee.lendloop.loan.WaitingRepository;
import io.github.gallileee.lendloop.user.AppUser;
import io.github.gallileee.lendloop.user.AppUserRepository;
import io.github.gallileee.lendloop.web.Dates;
import io.github.gallileee.lendloop.wanted.WantedItem;
import io.github.gallileee.lendloop.wanted.WantedItemRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

// Three made-up flatmates with a few months of lending behind them, so the app can be tried without
// signing up. Only in the demo profile, whose database is empty at every start (DemoCheck).
//
// All dates count from today. The past is written straight through the entities, because LoanService
// rightly refuses due dates in the past; the loans still move through Loan's own transitions.
@Component
@Profile("demo & !prod")
class DemoData implements ApplicationRunner {

	// Public on purpose: it is on the demo's login page and in the README.
	static final String PASSWORD = "demo-only-password";

	public record Person(String name, String email) {
	}

	// .example is reserved (RFC 2606), so no email to these addresses can reach anyone.
	private static final Person ANNA = new Person("Anna", "anna@lendloop.example");
	private static final Person MARTIN = new Person("Martin", "martin@lendloop.example");
	private static final Person PETRA = new Person("Petra", "petra@lendloop.example");

	static final List<Person> PEOPLE = List.of(ANNA, MARTIN, PETRA);

	private final AppUserRepository users;
	private final AppGroupRepository groups;
	private final GroupMemberRepository members;
	private final ItemRepository items;
	private final LoanRepository loans;
	private final ItemService itemService;
	private final PhotoConverter photoConverter;
	private final WaitingRepository waiting;
	private final WantedItemRepository wanted;
	private final InviteTokens tokens;
	private final PasswordEncoder passwordEncoder;
	private final Dates dates;
	private final Clock clock;

	DemoData(AppUserRepository users, AppGroupRepository groups, GroupMemberRepository members, ItemRepository items,
			LoanRepository loans, WaitingRepository waiting, WantedItemRepository wanted, ItemService itemService,
			PhotoConverter photoConverter,
			InviteTokens tokens, PasswordEncoder passwordEncoder, Dates dates,
			Clock clock) {
		this.users = users;
		this.groups = groups;
		this.members = members;
		this.items = items;
		this.loans = loans;
		this.itemService = itemService;
		this.photoConverter = photoConverter;
		this.waiting = waiting;
		this.wanted = wanted;
		this.tokens = tokens;
		this.passwordEncoder = passwordEncoder;
		this.dates = dates;
		this.clock = clock;
	}

	@Override
	@Transactional
	public void run(ApplicationArguments args) {
		AppUser anna = user(ANNA);
		AppUser martin = user(MARTIN);
		AppUser petra = user(PETRA);

		AppGroup flat = groups.save(new AppGroup("Flat 4B", tokens.next(), daysAgo(-7), daysAgo(120)));
		members.save(new GroupMember(flat, anna, GroupMember.Role.OWNER, daysAgo(120)));
		members.save(new GroupMember(flat, martin, GroupMember.Role.MEMBER, daysAgo(118)));
		// Petra left and came back, which is what closed Martin's request for her waffle maker.
		members.save(new GroupMember(flat, petra, GroupMember.Role.MEMBER, daysAgo(50)));

		Item drill = item(anna, "Cordless drill", "18 V, two batteries, a box of bits.", Category.TOOL);
		Item dune = book(anna, "Dune", "Frank Herbert. Paperback, a bit worn.", "9780441013593");
		Item catan = item(anna, "Catan", "Base game, 3 to 4 players.", Category.GAME);
		Item tent = item(anna, "Tent for two", "3 kg, packs down to 45 cm.", Category.OUTDOOR);
		Item grill = item(anna, "Raclette grill", "Eight pans.", Category.KITCHEN);
		Item camera = items.save(new Item(anna, "Film camera", "In for repair until spring.", Category.ELECTRONICS, false));
		Item projector = item(martin, "Projector", "Full HD, HDMI cable included.", Category.ELECTRONICS);
		Item trains = item(martin, "Ticket to Ride", "Europe edition.", Category.GAME);
		Item programmer = book(martin, "The Pragmatic Programmer", "20th anniversary edition.", "9780135957059");
		Item sleepingBag = item(petra, "Sleeping bag", "Comfortable down to 0 °C.", Category.OUTDOOR);
		Item sewingMachine = item(petra, "Sewing machine", "Thread is in the drawer.", Category.OTHER);
		Item waffles = item(petra, "Waffle maker", null, Category.KITCHEN);

		photo(drill, DemoPhotos.drill());
		photo(catan, DemoPhotos.boardGame());
		photo(tent, DemoPhotos.tent());
		photo(waffles, DemoPhotos.waffles());

		// History, oldest first. Due dates and returns are days from today; negative is the past.
		returned(drill, petra, "Putting up shelves.", 104, -90, 91);
		returned(trains, anna, "Game night with my sister.", 80, -66, 68);
		Loan waffleRequest = request(waffles, martin, "Sunday breakfast?", 66);
		waffleRequest.lapse(daysAgo(62));
		request(sleepingBag, anna, "For a weekend in the mountains.", 45).decline(daysAgo(44));
		Loan drillAgain = lent(drill, martin, null, 40, -30);
		drillAgain.askForExtension(today().minusDays(23), "The kitchen shelf is taking longer.");
		drillAgain.acceptExtension();
		drillAgain.markReturned(daysAgo(23));
		request(camera, martin, "For a photo walk.", 30).cancel(daysAgo(29));

		// Lent out now: overdue, due tomorrow, and with time left.
		lent(dune, martin, "I've finally seen the film.", 26, -5);
		lent(projector, anna, "Movie night.", 6, 1);
		lent(programmer, petra, null, 10, 4);
		// Waiting for Anna's answer.
		lent(tent, petra, "Camping by the lake.", 5, 9)
			.askForExtension(today().plusDays(16), "They promise sun a week later. Could we keep it until then?");
		loans.save(Loan.toOutsider(catan, "Grandma", today().plusDays(20), daysAgo(8)));

		// Waiting for an answer.
		request(grill, martin, "For dinner on Saturday, back on Sunday.", 1);
		request(sewingMachine, anna, "I need to shorten some curtains.", 1);

		// The older loans of the same things are written first: one open request per thing and person.
		loans.flush();
		// Agreed for later: Petra's sleeping bag for Anna, and the drill for Petra. Martin asks for the
		// tent for days after it is back, and nobody came for the grill in the autumn.
		reserved(sleepingBag, anna, "For the weekend in the hut.", 12, 15);
		reserved(drill, petra, "The balcony shelf.", 6, 7);
		loans.save(new Loan(tent, martin, "A trip to the Bohemian Switzerland.", today().plusDays(30), today().plusDays(34),
				daysAgo(1)));
		Loan missed = loans.save(new Loan(grill, petra, "Birthday dinner.", today().minusDays(50), today().minusDays(48), daysAgo(60)));
		missed.reserve(daysAgo(59));
		missed.expire(daysAgo(47));

		// In line. Martin's own overdue loan of Dune is what Petra waits for, and it has just become her turn to
		// ask for Ticket to Ride. Martin asked for the drill, too, for the days Petra got.
		waiting.save(new Waiting(dune, petra, null, daysAgo(3)));
		waiting.save(new Waiting(programmer, anna, null, daysAgo(1)));
		waiting.save(new Waiting(trains, petra, null, daysAgo(4)).withTurn(now().plus(Duration.ofDays(1)), now()));
		Loan late = loans.save(new Loan(drill, martin, "New shelves in the hall.", today().plusDays(5), today().plusDays(8), daysAgo(3)));
		waiting.save(Waiting.insteadOf(late));
		late.markTaken(daysAgo(2));

		// Nobody has listed one, so Anna and Petra can answer "I have one".
		wanted.save(new WantedItem(flat, martin, "Camping stove", "For a weekend by the lake. Gas or spirit, either is fine.",
				today().plusDays(12), daysAgo(1)));
	}

	private AppUser user(Person person) {
		AppUser user = new AppUser(person.email(), person.name(), passwordEncoder.encode(PASSWORD));
		user.markEmailVerified(daysAgo(120));
		return users.save(user);
	}

	private Item item(AppUser owner, String name, String description, Category category) {
		return items.save(new Item(owner, name, description, category, true));
	}

	private Item book(AppUser owner, String name, String description, String isbn) {
		Item book = item(owner, name, description, Category.BOOK);
		book.setIsbn(new Isbn(isbn));
		return book;
	}

	private void photo(Item item, byte[] file) {
		try {
			itemService.addPhoto(item, photoConverter.convert(file));
		}
		catch (UnusablePhotoException e) {
			throw new IllegalStateException("A demo picture can't be converted", e);
		}
	}

	private Loan request(Item item, AppUser borrower, String message, int requestedDaysAgo) {
		return loans.save(new Loan(item, borrower, message, daysAgo(requestedDaysAgo)));
	}

	private void reserved(Item item, AppUser borrower, String message, int fromInDays, int untilInDays) {
		loans.save(new Loan(item, borrower, message, today().plusDays(fromInDays), today().plusDays(untilInDays), daysAgo(3)))
			.reserve(daysAgo(2));
	}

	private Loan lent(Item item, AppUser borrower, String message, int daysAgo, int dueInDays) {
		Loan loan = request(item, borrower, message, daysAgo);
		loan.approve(today().plusDays(dueInDays), daysAgo(daysAgo - 1));
		return loan;
	}

	private void returned(Item item, AppUser borrower, String message, int daysAgo, int dueInDays, int returnedDaysAgo) {
		lent(item, borrower, message, daysAgo, dueInDays).markReturned(daysAgo(returnedDaysAgo));
	}

	private Instant now() {
		return clock.instant();
	}

	private LocalDate today() {
		return dates.today();
	}

	// Six in the evening, in the server's time zone like every date in the app.
	private Instant daysAgo(int days) {
		return today().minusDays(days).atTime(18, 0).atZone(ZoneId.systemDefault()).toInstant();
	}
}
