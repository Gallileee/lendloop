package io.github.gallileee.lendloop.wanted;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

// The same for a question that never existed, is over, or is asked in a group the user isn't in.
@ResponseStatus(HttpStatus.NOT_FOUND)
public class WantedNotFoundException extends RuntimeException {

	WantedNotFoundException(Long id) {
		super("Wanted item not found: " + id);
	}
}
