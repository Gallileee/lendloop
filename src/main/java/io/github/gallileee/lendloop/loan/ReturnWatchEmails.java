package io.github.gallileee.lendloop.loan;

import io.github.gallileee.lendloop.group.GroupMemberRepository;
import io.github.gallileee.lendloop.item.Item;
import io.github.gallileee.lendloop.item.ItemRepository;
import io.github.gallileee.lendloop.mail.Mailer;
import io.github.gallileee.lendloop.user.AppUser;
import io.github.gallileee.lendloop.user.AppUserRepository;
import io.github.gallileee.lendloop.user.EmailList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.mail.MailException;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

// Tells everyone who was waiting that an item is back, one after another in the order they asked.
// After the return has committed, and in the background: the owner's page shouldn't wait for other
// people's emails. A failed email is logged and not retried, like the other request emails.
@Component
class ReturnWatchEmails {

	private static final Logger log = LoggerFactory.getLogger(ReturnWatchEmails.class);

	private final AppUserRepository users;
	private final ItemRepository items;
	private final LoanRepository loans;
	private final GroupMemberRepository members;
	private final ReminderMailer mailer;

	ReturnWatchEmails(AppUserRepository users, ItemRepository items, LoanRepository loans,
			GroupMemberRepository members, ReminderMailer mailer) {
		this.users = users;
		this.items = items;
		this.loans = loans;
		this.members = members;
		this.mailer = mailer;
	}

	@Async("applicationTaskExecutor")
	@TransactionalEventListener
	void send(ReturnWatches.ItemBack event) {
		for (Long userId : event.userIds()) {
			try {
				tell(userId, event.itemId());
			}
			catch (MailException e) {
				log.warn("Could not email someone that item {} is back: {}", event.itemId(), Mailer.reason(e));
			}
			// Anything else too: the next person's email doesn't depend on this one.
			catch (RuntimeException e) {
				log.warn("Could not email someone that item {} is back", event.itemId(), e);
			}
		}
	}

	// Everything is read again for each person, because the emails before theirs may have taken a
	// while: they may have left the group or Lendloop, or the item may be out again.
	private void tell(Long userId, Long itemId) {
		Item item = items.findWithOwnerById(itemId).filter(Item::isAvailable).orElse(null);
		AppUser to = users.findById(userId).filter(u -> u.mayBeEmailed(EmailList.REQUESTS)).orElse(null);
		if (item == null || to == null || loans.existsByItemIdAndStatus(itemId, LoanStatus.ACTIVE)
				|| !members.shareAGroup(userId, item.getOwner().getId())) {
			return;
		}
		mailer.sendItemBack(to, item, loans.findTaking(List.of(itemId)));
	}
}
