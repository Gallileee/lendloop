package io.github.gallileee.lendloop.loan;

import java.util.List;

// Published once by LapsedRequests for each leave, removal or group deletion that closed requests:
// one LAPSED_TO_OWNER or LAPSED_TO_BORROWER per person to tell about each request. RequestEmails
// sends each person one email for all of theirs, instead of one per request.
record RequestsLapsed(List<RequestEvent> lapses) {

	RequestsLapsed {
		lapses = List.copyOf(lapses);
	}
}
