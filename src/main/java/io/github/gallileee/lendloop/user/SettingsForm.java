package io.github.gallileee.lendloop.user;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

// What the Settings page posts. An unticked checkbox is not sent at all; Thymeleaf's th:field
// adds a hidden "_name" field, so Spring then binds it as false.
public class SettingsForm {

	@NotBlank(message = "{validation.displayName.required}")
	@Size(max = 60, message = "{validation.max60}")
	private String displayName = "";

	private boolean remindBorrowed;

	private boolean notifyLentOverdue;

	private boolean showBookCovers;

	// A Boolean, unlike the boxes above: added later, so a Settings page that was open before
	// (and posts without it) leaves the stored value alone. The box's hidden "_notifyRequests"
	// field makes Spring bind an unticked box as false.
	private Boolean notifyRequests;

	// New requests in one email a day instead of one each. A Boolean for the same reason.
	private Boolean requestDigest;

	// The language of the emails: one of LanguageResolver.SUPPORTED. Left out (null), the
	// stored language stays as it is.
	@Pattern(regexp = "en|cs", message = "{validation.language}")
	private String emailLanguage;

	static SettingsForm of(AppUser user) {
		SettingsForm form = new SettingsForm();
		form.setDisplayName(user.getDisplayName());
		form.setRemindBorrowed(user.isRemindBorrowed());
		form.setNotifyLentOverdue(user.isNotifyLentOverdue());
		form.setNotifyRequests(user.isNotifyRequests());
		form.setRequestDigest(user.isRequestDigest());
		form.setEmailLanguage(user.getLocale().getLanguage());
		form.setShowBookCovers(user.isShowBookCovers());
		return form;
	}

	public String getDisplayName() {
		return displayName;
	}

	public void setDisplayName(String displayName) {
		this.displayName = displayName == null ? "" : displayName;
	}

	public boolean isRemindBorrowed() {
		return remindBorrowed;
	}

	public void setRemindBorrowed(boolean remindBorrowed) {
		this.remindBorrowed = remindBorrowed;
	}

	public boolean isNotifyLentOverdue() {
		return notifyLentOverdue;
	}

	public void setNotifyLentOverdue(boolean notifyLentOverdue) {
		this.notifyLentOverdue = notifyLentOverdue;
	}

	public Boolean getNotifyRequests() {
		return notifyRequests;
	}

	public void setNotifyRequests(Boolean notifyRequests) {
		this.notifyRequests = notifyRequests;
	}

	public Boolean getRequestDigest() {
		return requestDigest;
	}

	public void setRequestDigest(Boolean requestDigest) {
		this.requestDigest = requestDigest;
	}

	public boolean isShowBookCovers() {
		return showBookCovers;
	}

	public void setShowBookCovers(boolean showBookCovers) {
		this.showBookCovers = showBookCovers;
	}

	public String getEmailLanguage() {
		return emailLanguage;
	}

	public void setEmailLanguage(String emailLanguage) {
		this.emailLanguage = emailLanguage;
	}
}
