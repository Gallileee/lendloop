package io.github.gallileee.lendloop.wanted;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import org.springframework.format.annotation.DateTimeFormat;

// "Ask the group" on a group's page. The date's range is checked in WantedItems, which knows today.
public class WantedForm {

	@NotBlank(message = "{validation.wanted.title.required}")
	@Size(max = 100, message = "{validation.max100}")
	private String title = "";

	@Size(max = 300, message = "{validation.max300}")
	private String note = "";

	@DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
	private LocalDate neededUntil;

	public String getTitle() {
		return title;
	}

	// One line: it becomes an email's subject and the name in the new-item form.
	public void setTitle(String title) {
		this.title = title == null ? "" : title.replaceAll("\\p{Cntrl}+", " ").strip();
	}

	public String getNote() {
		return note;
	}

	// Browsers count a line break as one character but send two.
	public void setNote(String note) {
		this.note = note == null ? "" : note.replace("\r\n", "\n").replaceAll("[\\p{Cntrl}&&[^\n]]", " ").strip();
	}

	public LocalDate getNeededUntil() {
		return neededUntil;
	}

	public void setNeededUntil(LocalDate neededUntil) {
		this.neededUntil = neededUntil;
	}
}
