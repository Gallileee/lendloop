package io.github.gallileee.lendloop.item;

// An upload that can't become a photo; the reason is shown at the file field.
public class UnusablePhotoException extends Exception {

	public enum Reason {
		TOO_MANY_BYTES("validation.photo.bytes"),
		TOO_MANY_PIXELS("validation.photo.pixels"),
		NOT_JPEG_OR_PNG("validation.photo.type"),
		UNREADABLE("validation.photo.unreadable"),
		BUSY("validation.photo.busy");

		private final String messageCode;

		Reason(String messageCode) {
			this.messageCode = messageCode;
		}

		public String messageCode() {
			return messageCode;
		}
	}

	private final Reason reason;

	UnusablePhotoException(Reason reason) {
		super(reason.name());
		this.reason = reason;
	}

	public Reason getReason() {
		return reason;
	}
}
