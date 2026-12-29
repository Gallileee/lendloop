package io.github.gallileee.lendloop.security;

import io.github.gallileee.lendloop.group.AppGroupRepository;
import io.github.gallileee.lendloop.group.GroupMemberRepository;
import io.github.gallileee.lendloop.item.ItemRepository;
import io.github.gallileee.lendloop.loan.DeletedAccountRequests;
import io.github.gallileee.lendloop.loan.LoanRepository;
import io.github.gallileee.lendloop.loan.LoanService;
import io.github.gallileee.lendloop.loan.WaitingList;
import io.github.gallileee.lendloop.user.AppUser;
import io.github.gallileee.lendloop.user.AppUserRepository;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// A user deleting their own account from Settings (GDPR Art. 17). Two things block it, because
// deleting would hurt someone else: a group they own that has other members (it would be left
// without an owner; hand it over or delete it first), and a loan with another account that isn't
// back yet (the other person's record of it would vanish). Loans to people outside the app are
// the owner's own notes and don't block.
//
// Everything else goes with the account: groups they are alone in, their memberships, their items
// with every loan and request about them, their own requests, and their tokens (on delete cascade).
// Only the loans they returned stay, in the owners' history, with nothing left that says whose they
// were (LoanService.forgetBorrower). Other sessions end on their next request: SessionVersionFilter ends
// sessions of accounts that no longer exist. The other person on an open request is told by email
// after the commit (DeletedAccountRequests).
@Service
public class AccountDeletionService {

	private static final Logger log = LoggerFactory.getLogger(AccountDeletionService.class);

	private final AppUserRepository users;
	private final GroupMemberRepository members;
	private final AppGroupRepository groups;
	private final LoanRepository loans;
	private final ItemRepository items;
	private final LoanService loanService;
	private final DeletedAccountRequests openRequests;
	private final WaitingList waiting;
	private final PasswordEncoder passwordEncoder;
	private final LoginThrottle loginThrottle;

	public AccountDeletionService(AppUserRepository users, GroupMemberRepository members, AppGroupRepository groups,
			LoanRepository loans, ItemRepository items, LoanService loanService, DeletedAccountRequests openRequests, WaitingList waiting, PasswordEncoder passwordEncoder,
			LoginThrottle loginThrottle) {
		this.users = users;
		this.members = members;
		this.groups = groups;
		this.loans = loans;
		this.items = items;
		this.loanService = loanService;
		this.openRequests = openRequests;
		this.waiting = waiting;
		this.passwordEncoder = passwordEncoder;
		this.loginThrottle = loginThrottle;
	}

	// What stops the account from being deleted now: groups to hand over or delete, by name, and
	// how many loans with other accounts are still out.
	public record Blockers(List<String> ownedGroupsWithOthers, long activeLoans) {

		public boolean any() {
			return !ownedGroupsWithOthers.isEmpty() || activeLoans > 0;
		}
	}

	public enum Result {
		DELETED, WRONG_PASSWORD, TOO_MANY_ATTEMPTS, BLOCKED
	}

	@Transactional(readOnly = true)
	public Blockers blockers(Long userId) {
		return new Blockers(members.findOwnedGroupNamesWithOthers(userId), loans.countActiveWithOtherAccounts(userId));
	}

	// The password is asked for, as for a password change: an open session on someone else's
	// screen isn't enough. Wrong guesses count like failed logins. The rules are checked again
	// here, in the same transaction as the delete, since the page was shown.
	@Transactional
	public Result delete(Long userId, String currentPassword, String ip) {
		// Locked first, so a request of theirs can't be approved between the check for blockers and
		// the delete (LoanService.approve).
		AppUser user = users.findAndLock(userId).orElse(null);
		if (user == null) {
			// Pressed twice: this one waited until the other was done.
			return Result.DELETED;
		}
		if (loginThrottle.blockedFor(user.getEmail(), ip).isPresent()) {
			return Result.TOO_MANY_ATTEMPTS;
		}
		if (currentPassword == null || !passwordEncoder.matches(currentPassword, user.getPasswordHash())) {
			loginThrottle.recordFailure(user.getEmail(), ip);
			return Result.WRONG_PASSWORD;
		}
		if (blockers(userId).any()) {
			return Result.BLOCKED;
		}
		// Before the account's own row goes: an owner may be giving a thing to someone else right now and putting
		// this person's request on the waiting list, which needs that row.
		loans.lockOpenOf(userId);
		items.lockOf(userId);
		for (Long groupId : members.findGroupIdsWhereAlone(userId)) {
			members.deleteByGroupId(groupId);
			groups.deleteById(groupId);
		}
		openRequests.accountIsBeingDeleted(userId);
		waiting.accountIsBeingDeleted(userId);
		loanService.forgetBorrower(userId);
		users.deleteAccount(userId);
		log.info("User {} deleted their account", userId);
		return Result.DELETED;
	}
}
