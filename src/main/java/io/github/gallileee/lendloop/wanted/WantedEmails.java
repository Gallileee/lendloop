package io.github.gallileee.lendloop.wanted;

import io.github.gallileee.lendloop.item.Item;
import io.github.gallileee.lendloop.mail.Mailer;
import io.github.gallileee.lendloop.user.AppUser;
import io.github.gallileee.lendloop.user.EmailList;
import io.github.gallileee.lendloop.user.UnsubscribeLinks;
import io.github.gallileee.lendloop.web.Messages;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.MailException;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

// Tells the asker that someone has what they asked for, and where. After the item has been saved, and
// in the background. A failed email is logged and not retried; the answer is on the group page too.
// Part of the "borrow requests" emails, like "Tell me when it's back".
@Component
class WantedEmails {

	private static final Logger log = LoggerFactory.getLogger(WantedEmails.class);

	private final WantedAnswerRepository answers;
	private final Mailer mailer;
	private final Messages messages;
	private final UnsubscribeLinks unsubscribeLinks;
	private final String baseUrl;

	WantedEmails(WantedAnswerRepository answers, Mailer mailer, Messages messages, UnsubscribeLinks unsubscribeLinks,
			@Value("${lendloop.base-url}") String baseUrl) {
		this.answers = answers;
		this.mailer = mailer;
		this.messages = messages;
		this.unsubscribeLinks = unsubscribeLinks;
		this.baseUrl = baseUrl.replaceAll("/+$", "");
	}

	@Async("applicationTaskExecutor")
	@TransactionalEventListener
	void send(WantedItems.NewAnswer event) {
		try {
			// Read again: by now the question may be closed or the item gone.
			answers.findForEmail(event.answerId())
				.filter(a -> a.getWanted().getAsker().mayBeEmailed(EmailList.REQUESTS))
				.ifPresent(this::tell);
		}
		catch (MailException e) {
			log.warn("Could not email the asker about answer {}: {}", event.answerId(), Mailer.reason(e));
		}
	}

	private void tell(WantedAnswer answer) {
		WantedItem wanted = answer.getWanted();
		AppUser to = wanted.getAsker();
		Locale lang = to.getLocale();
		Item item = answer.getItem();
		// Names and titles are user input: on one line they can't fake a header or the footer.
		String owner = Mailer.singleLine(item.getOwner().getDisplayName());
		String title = Mailer.singleLine(wanted.getTitle());
		String link = baseUrl + "/groups/" + wanted.getGroup().getId() + "#item-" + item.getId();
		String unsubscribeUrl = unsubscribeLinks.urlFor(to.getId(), EmailList.REQUESTS);
		String text = messages.in(lang, "mail.greeting", Mailer.singleLine(to.getDisplayName())) + "\n\n"
				+ messages.in(lang, "mail.wanted.body", owner, title, Mailer.singleLine(item.getName()),
						Mailer.singleLine(wanted.getGroup().getName()), link)
				+ "\n\n" + messages.in(lang, "mail.signature") + "\n--\n"
				+ messages.in(lang, "mail.footer", messages.in(lang, EmailList.REQUESTS.getMessageCode()),
						unsubscribeUrl, baseUrl + "/settings")
				+ "\n";
		mailer.send(to.getEmail(), messages.in(lang, "mail.wanted.subject", owner, title), text, unsubscribeUrl);
	}
}
