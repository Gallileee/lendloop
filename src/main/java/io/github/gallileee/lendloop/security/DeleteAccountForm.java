package io.github.gallileee.lendloop.security;

// The "Delete account" form on Settings: only the current password.
public class DeleteAccountForm {

	private String currentPassword = "";

	public String getCurrentPassword() {
		return currentPassword;
	}

	public void setCurrentPassword(String currentPassword) {
		this.currentPassword = currentPassword == null ? "" : currentPassword;
	}
}
