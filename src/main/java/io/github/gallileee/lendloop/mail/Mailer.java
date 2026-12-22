package io.github.gallileee.lendloop.mail;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import java.util.LinkedHashSet;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.MailException;
import org.springframework.mail.MailPreparationException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientResponseException;

// Sends the app's plain-text emails; every email of the app goes through send(). Two transports
// (lendloop.mail.transport):
// - smtp (the default): Spring Boot only creates a JavaMailSender when spring.mail.host is set;
//   without one (the local default) the email is written to the log instead, so the app runs
//   without a mail server.
// - http: Resend's HTTP API (ResendMailSender), for hosts that block SMTP ports.
@Component
public class Mailer {

	private static final Logger log = LoggerFactory.getLogger(Mailer.class);

	private final ObjectProvider<JavaMailSender> mailSender;
	private final ResendMailSender httpSender;
	private final String from;

	public Mailer(ObjectProvider<JavaMailSender> mailSender, ObjectProvider<ResendMailSender> httpSender,
			@Value("${lendloop.mail.transport:smtp}") String transport, @Value("${lendloop.mail.from}") String from) {
		// A typo must not quietly turn emails into log lines. Empty (MAIL_TRANSPORT set to "") is smtp.
		if (!transport.isBlank() && !transport.equals("smtp") && !transport.equals("http")) {
			throw new IllegalStateException("lendloop.mail.transport (MAIL_TRANSPORT) must be smtp or http, not \""
					+ transport + "\"");
		}
		this.mailSender = mailSender;
		this.httpSender = httpSender.getIfAvailable();
		this.from = from;
	}

	// `unsubscribeUrl` is for notifications (RFC 8058 headers); null for emails someone asked
	// for, like a password reset, which must not be unsubscribable.
	public void send(String to, String subject, String text, String unsubscribeUrl) throws MailException {
		if (httpSender != null) {
			httpSender.send(from, to, subject, text, unsubscribeUrl);
			return;
		}
		JavaMailSender sender = mailSender.getIfAvailable();
		if (sender == null) {
			log.info("Mail is not configured (spring.mail.host), so not sending:\nTo: {}\nSubject: {}\n\n{}", to,
					subject, text);
			return;
		}
		sender.send(toMime(sender, to, subject, text, unsubscribeUrl));
	}

	// A MIME message rather than a SimpleMailMessage, because only it can carry extra headers.
	private MimeMessage toMime(JavaMailSender sender, String to, String subject, String text, String unsubscribeUrl) {
		MimeMessage message = sender.createMimeMessage();
		try {
			MimeMessageHelper helper = new MimeMessageHelper(message, "UTF-8");
			helper.setFrom(from);
			helper.setTo(to);
			helper.setSubject(subject);
			helper.setText(text);
			if (unsubscribeUrl != null) {
				// RFC 2369 + RFC 8058: mail apps show their own "Unsubscribe" button, and the
				// provider POSTs "List-Unsubscribe=One-Click" to the link. Gmail and Yahoo require
				// this of bulk senders. (For providers to trust it, the domain must also sign mail
				// with DKIM, which is set up on the mail server, not here.)
				message.setHeader("List-Unsubscribe", "<" + unsubscribeUrl + ">");
				message.setHeader("List-Unsubscribe-Post", "List-Unsubscribe=One-Click");
			}
		}
		catch (MessagingException e) {
			throw new MailPreparationException("Could not build the email to " + to, e);
		}
		return message;
	}

	// Why an email failed, for the log lines about loans: the types of the errors and the provider's
	// HTTP status, e.g. "MailSendException, UnprocessableContent (HTTP 422)". Never their messages,
	// because mail servers and providers repeat the recipient's address in them, in more forms than
	// a pattern would catch, and the line would still say who a loan was with after that person has
	// deleted their account.
	public static String reason(MailException e) {
		Set<String> reasons = new LinkedHashSet<>();
		addReasons(e, reasons);
		// The SMTP sender keeps what went wrong here, not as the cause.
		if (e instanceof MailSendException failed) {
			for (Exception each : failed.getMessageExceptions()) {
				addReasons(each, reasons);
			}
		}
		return String.join(", ", reasons);
	}

	private static void addReasons(Throwable e, Set<String> reasons) {
		for (int depth = 0; e != null && depth < 10; e = e.getCause(), depth++) {
			reasons.add(e.getClass().getSimpleName() + (e instanceof RestClientResponseException answer
					? " (HTTP " + answer.getStatusCode().value() + ")" : ""));
		}
	}

	// Names and other user input go into subjects; a control character (e.g. a line break)
	// there could start a new mail header.
	public static String singleLine(String text) {
		return text.replaceAll("\\p{Cntrl}+", " ").strip();
	}
}
