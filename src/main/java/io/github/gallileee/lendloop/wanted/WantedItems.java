package io.github.gallileee.lendloop.wanted;

import io.github.gallileee.lendloop.group.GroupMember;
import io.github.gallileee.lendloop.group.GroupMemberRepository;
import io.github.gallileee.lendloop.group.GroupNotFoundException;
import io.github.gallileee.lendloop.item.Item;
import io.github.gallileee.lendloop.user.AppUser;
import io.github.gallileee.lendloop.user.AppUserRepository;
import io.github.gallileee.lendloop.web.Dates;
import io.github.gallileee.lendloop.web.RuleException;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// "Does anyone have…?" on a group's page. Members of the group see the question until the day it is
// needed by; whoever has one adds it as an item of theirs, and the asker gets one email about it
// (WantedEmails). Asking emails nobody: every other email in the app goes to one person about their
// own thing, request or loan, and nobody has agreed to hear about each question in their groups.
//
// Leaving the group and deleting the account need no code here, see V26.
@Service
public class WantedItems {

	private static final Logger log = LoggerFactory.getLogger(WantedItems.class);

	// Open at the same time, in all of a person's groups together.
	static final int MAX_OPEN = 5;

	static final int DEFAULT_DAYS = 14;

	static final int MAX_DAYS = 90;

	private final WantedItemRepository wanted;
	private final WantedAnswerRepository answers;
	private final GroupMemberRepository members;
	private final AppUserRepository users;
	private final Dates dates;
	private final Clock clock;
	private final ApplicationEventPublisher events;

	WantedItems(WantedItemRepository wanted, WantedAnswerRepository answers, GroupMemberRepository members,
			AppUserRepository users, Dates dates, Clock clock, ApplicationEventPublisher events) {
		this.wanted = wanted;
		this.answers = answers;
		this.members = members;
		this.users = users;
		this.dates = dates;
		this.clock = clock;
		this.events = events;
	}

	// The group page's section, with the dates its form allows.
	public record Board(List<Question> questions, LocalDate today, LocalDate suggested, LocalDate latest) {
	}

	public record Question(Long id, Long groupId, String title, String note, LocalDate neededUntil, String askerName,
			boolean mine, boolean answeredByMe, List<Offer> offers) {
	}

	public record Offer(Long itemId, String itemName, String ownerName, boolean mine) {
	}

	// What came of "I have one". `told`: the item answers the question; otherwise the person had
	// answered it before, and this is just another item of theirs.
	public record Answered(Item item, Question question, boolean told) {
	}

	// Published once for each person who has one.
	record NewAnswer(Long answerId) {
	}

	@Transactional(readOnly = true)
	public Board board(Long groupId, Long userId) {
		requireMember(groupId, userId);
		LocalDate today = dates.today();
		List<WantedItem> open = wanted.findOpenInGroup(groupId, today);
		Map<Long, List<Offer>> offers = open.isEmpty() ? Map.of()
				: answers.findVisible(open.stream().map(WantedItem::getId).toList()).stream()
					.collect(Collectors.groupingBy(a -> a.getWanted().getId(),
							Collectors.mapping(a -> offer(a.getItem(), userId), Collectors.toList())));
		return new Board(open.stream().map(w -> question(w, userId, offers.getOrDefault(w.getId(), List.of()))).toList(),
				today, today.plusDays(DEFAULT_DAYS), today.plusDays(MAX_DAYS));
	}

	// The account's row is locked, so two clicks can't both see "4 open" or "not asked yet".
	@Transactional
	public void ask(Long groupId, Long userId, WantedForm form) {
		AppUser asker = users.findAndLock(userId).orElseThrow(() -> new GroupNotFoundException(groupId));
		GroupMember me = members.findByGroupIdAndUserId(groupId, userId)
			.orElseThrow(() -> new GroupNotFoundException(groupId));
		LocalDate today = dates.today();
		LocalDate until = form.getNeededUntil();
		if (until == null || until.isBefore(today) || until.isAfter(today.plusDays(MAX_DAYS))) {
			throw new RuleException("wanted.rule.date", MAX_DAYS);
		}
		String note = form.getNote().isEmpty() ? null : form.getNote();
		List<WantedItem> open = wanted.findOpenBy(userId, today);
		for (WantedItem w : open) {
			if (w.getGroup().getId().equals(groupId) && w.getTitle().equalsIgnoreCase(form.getTitle())) {
				if (Objects.equals(w.getNote(), note) && w.getNeededUntil().equals(until)) {
					return; // the second of two clicks
				}
				throw new RuleException("wanted.rule.alreadyAsked", w.getTitle());
			}
		}
		if (open.size() >= MAX_OPEN) {
			throw new RuleException("wanted.rule.tooMany", MAX_OPEN);
		}
		wanted.saveAndFlush(new WantedItem(me.getGroup(), asker, form.getTitle(), note, until, clock.instant()));
	}

	// The question for the new-item form, or 404 for anyone who can't answer it.
	@Transactional(readOnly = true)
	public Question toAnswer(Long id, Long userId) {
		return question(answerable(id, userId), userId, List.of());
	}

	// Saves the item and the answer together. The question is locked first: it can't be taken back in
	// between, and the second of two clicks waits, finds the first one's item and returns it.
	@Transactional
	public Answered answer(Long id, Long userId, String itemName, Supplier<Item> newItem) {
		wanted.findAndLock(id).orElseThrow(() -> new WantedNotFoundException(id));
		WantedItem question = answerable(id, userId);
		WantedAnswer before = answers.findByWantedAndUser(id, userId).orElse(null);
		if (before != null && before.canBeBorrowed()) {
			boolean sameAgain = before.getItem().getName().equals(itemName.trim());
			return new Answered(sameAgain ? before.getItem() : newItem.get(), question(question, userId, List.of()),
					sameAgain);
		}
		Item item = newItem.get();
		if (before != null) {
			before.replaceItem(item);
		}
		else {
			WantedAnswer answer = answers
				.save(new WantedAnswer(question, users.getReferenceById(userId), item, clock.instant()));
			events.publishEvent(new NewAnswer(answer.getId()));
		}
		return new Answered(item, question(question, userId, List.of()), true);
	}

	// Found or taken back: either way nothing about it is kept. False when it was gone already.
	@Transactional
	public boolean close(Long groupId, Long id, Long userId) {
		requireMember(groupId, userId);
		WantedItem question = wanted.findByIdAndGroupId(id, groupId).orElse(null);
		if (question == null) {
			return false;
		}
		if (!question.getAsker().getId().equals(userId)) {
			throw new AccessDeniedException("Only the asker can do this");
		}
		return wanted.deleteOne(id) > 0;
	}

	// Nobody sees expired questions anyway; this is only so they aren't kept. "-" turns it off.
	@Scheduled(cron = "${lendloop.wanted.cron}")
	@Transactional
	public void deleteExpired() {
		int deleted = wanted.deleteExpired(dates.today());
		if (deleted > 0) {
			log.info("Deleted {} expired question(s)", deleted);
		}
	}

	private WantedItem answerable(Long id, Long userId) {
		return wanted.findToAnswer(id, userId, dates.today()).orElseThrow(() -> new WantedNotFoundException(id));
	}

	private void requireMember(Long groupId, Long userId) {
		if (!members.existsByGroupIdAndUserId(groupId, userId)) {
			throw new GroupNotFoundException(groupId);
		}
	}

	private static Question question(WantedItem w, Long userId, List<Offer> offers) {
		return new Question(w.getId(), w.getGroup().getId(), w.getTitle(), w.getNote(), w.getNeededUntil(),
				w.getAsker().getDisplayName(), w.getAsker().getId().equals(userId),
				offers.stream().anyMatch(Offer::mine), offers);
	}

	private static Offer offer(Item item, Long userId) {
		return new Offer(item.getId(), item.getName(), item.getOwner().getDisplayName(),
				item.getOwner().getId().equals(userId));
	}
}
