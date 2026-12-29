package io.github.gallileee.lendloop.group;

import io.github.gallileee.lendloop.group.GroupMember.Role;
import io.github.gallileee.lendloop.item.Item;
import io.github.gallileee.lendloop.item.ItemRepository;
import io.github.gallileee.lendloop.user.AppUserRepository;
import io.github.gallileee.lendloop.web.RuleException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.Optional;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// Groups and membership. Only members can see a group; only its owner manages it (invite link, name,
// members, handing over, deleting). A non-member gets a 404, a member who isn't the owner a 403.
@Service
public class GroupService {

	// Long enough to share in a chat and for friends to get to it; short enough that an
	// old link found later is useless. The owner can make a new one at any time.
	static final Duration INVITE_VALIDITY = Duration.ofDays(7);

	private final AppGroupRepository groups;
	private final GroupMemberRepository members;
	private final ItemRepository items;
	private final AppUserRepository users;
	private final InviteTokens tokens;
	private final Clock clock;
	private final MembershipEndListener membershipEnds;

	public GroupService(AppGroupRepository groups, GroupMemberRepository members, ItemRepository items,
			AppUserRepository users, InviteTokens tokens, Clock clock, MembershipEndListener membershipEnds) {
		this.groups = groups;
		this.members = members;
		this.items = items;
		this.users = users;
		this.tokens = tokens;
		this.clock = clock;
		this.membershipEnds = membershipEnds;
	}

	// What removing a member or deleting a group did, for the confirmation message: the member's or
	// the group's name, and how many open borrow requests were closed because the people in them no
	// longer share a group.
	public record Ended(String name, int closedRequests) {
	}

	// What a group can borrow, in name order (ignoring case); the id keeps equal names stable.
	// A search then puts the closest matches first and keeps this order within each tier.
	private static final Sort ITEM_ORDER = Sort.by(Sort.Order.asc("name").ignoreCase(), Sort.Order.asc("id"));

	// Everything the group page shows, loaded in one transaction. `items` are the lendable items
	// that match the filter, closest matches first when something was typed (SearchRank);
	// `lendableCount` counts them all, so the page can say "2 of 9" and tell "nothing matches"
	// apart from "nobody has added anything yet". `similar` says the typed text itself found
	// nothing and `items` are the things it finds with a letter wrong (TypoMatch).
	public record GroupPage(AppGroup group, GroupMember me, List<GroupMember> members, ItemFilter filter,
			List<Item> items, long lendableCount, boolean similar) {
	}

	@Transactional
	public AppGroup create(Long userId, GroupForm form) {
		Instant now = clock.instant();
		AppGroup group = groups.save(new AppGroup(form.getName().trim(), tokens.next(), now.plus(INVITE_VALIDITY), now));
		members.save(new GroupMember(group, users.getReferenceById(userId), Role.OWNER, now));
		return group;
	}

	@Transactional(readOnly = true)
	public List<GroupMember> membershipsOf(Long userId) {
		return members.findByUserIdWithGroup(userId);
	}

	@Transactional(readOnly = true)
	public GroupPage page(Long groupId, Long userId) {
		return page(groupId, userId, ItemFilter.NONE);
	}

	@Transactional(readOnly = true)
	public GroupPage page(Long groupId, Long userId, ItemFilter filter) {
		GroupMember me = membership(groupId, userId);
		LocalDate today = LocalDate.now(clock.withZone(ZoneId.systemDefault()));
		Specification<Item> lendable = GroupItemSpecs.lendableInGroup(groupId);
		List<Item> shown = new ArrayList<>(items.findAll(
				lendable.and(GroupItemSpecs.matching(filter, today)).and(GroupItemSpecs.withOwner()), ITEM_ORDER));
		SearchRank.bestFirst(shown, filter);
		boolean similar = false;
		if (shown.isEmpty() && !filter.text().isEmpty()) {
			// Nothing has the typed words: try them with one wrong letter, among the things that
			// pass the other filters. A second query only on a miss, and a group has tens of things.
			shown = TypoMatch.similar(items.findAll(
					lendable.and(GroupItemSpecs.matching(filter.withoutText(), today)).and(GroupItemSpecs.withOwner()),
					ITEM_ORDER), filter);
			similar = !shown.isEmpty();
		}
		long lendableCount = filter.isActive() ? items.count(lendable) : shown.size();
		return new GroupPage(me.getGroup(), me, members.findByGroupIdWithUser(groupId), filter, shown,
				lendableCount, similar);
	}

	@Transactional
	public AppGroup replaceInvite(Long groupId, Long userId) {
		AppGroup group = ownership(groupId, userId).getGroup();
		newInvite(group);
		return group;
	}

	@Transactional
	public AppGroup rename(Long groupId, Long userId, GroupForm form) {
		AppGroup group = ownership(groupId, userId).getGroup();
		group.rename(form.getName().trim());
		return group;
	}

	// Removes someone else from the group. The invite link is replaced too: the removed member
	// knows it and could otherwise just rejoin. Loans already agreed are left alone: the thing still
	// has to come back. Open requests between the removed member and people they no longer share a
	// group with are closed (MembershipEndListener).
	@Transactional
	public Ended removeMember(Long groupId, Long ownerId, Long memberUserId) {
		GroupMember owner = ownership(groupId, ownerId);
		if (ownerId.equals(memberUserId)) {
			throw new GroupRuleException("group.rule.removeSelf");
		}
		users.findAndLock(memberUserId);
		GroupMember member = otherMember(groupId, memberUserId);
		String name = member.getUser().getDisplayName();
		members.delete(member);
		newInvite(owner.getGroup());
		return new Ended(name, membershipsEnded(Set.of(memberUserId), ownerId));
	}

	// Makes another member the owner; the current owner stays in the group as a member (and may
	// then leave). Both rows change in one transaction, so there is never a moment with two
	// owners or none.
	@Transactional
	public String handOver(Long groupId, Long ownerId, Long newOwnerUserId) {
		GroupMember owner = ownership(groupId, ownerId);
		if (ownerId.equals(newOwnerUserId)) {
			throw new GroupRuleException("group.rule.alreadyOwner");
		}
		GroupMember next = otherMember(groupId, newOwnerUserId);
		owner.becomeMember();
		next.becomeOwner();
		return next.getUser().getDisplayName();
	}

	// Deleting needs the group's name typed again, like GitHub does for repositories: a button alone
	// is too easy to press by mistake, and this can't be undone. Items and loans belong to people,
	// not groups, so they stay; only the group and its memberships go, and with them the open
	// requests between former members who now share no other group.
	@Transactional
	public Ended delete(Long groupId, Long ownerId, String typedName) {
		AppGroup group = ownership(groupId, ownerId).getGroup();
		if (typedName == null || !typedName.trim().equals(group.getName())) {
			throw new GroupRuleException("group.rule.confirmName");
		}
		String name = group.getName();
		List<Long> formerMembers = members.findUserIdsByGroupId(groupId);
		formerMembers.forEach(users::findAndLock);
		members.deleteByGroupId(groupId);
		groups.deleteById(groupId);
		return new Ended(name, membershipsEnded(formerMembers, ownerId));
	}

	// The group an invite link leads to, or empty when the token is unknown or expired.
	@Transactional(readOnly = true)
	public Optional<AppGroup> findByValidInvite(String token) {
		return groups.findByInviteToken(token).filter(g -> g.isInviteValidAt(clock.instant()));
	}

	@Transactional(readOnly = true)
	public boolean isMember(Long groupId, Long userId) {
		return members.existsByGroupIdAndUserId(groupId, userId);
	}

	// Following the link again keeps the one membership. Two requests at the same moment can both
	// pass the check; the unique constraint then rejects the second, and the caller treats that
	// DataIntegrityViolationException as "already a member" (it can't be caught in here, because
	// the failed insert has already marked this transaction for rollback).
	@Transactional
	public Optional<AppGroup> join(String token, Long userId) {
		Optional<AppGroup> group = findByValidInvite(token);
		group.filter(g -> !members.existsByGroupIdAndUserId(g.getId(), userId))
			.ifPresent(g -> members.saveAndFlush(
					new GroupMember(g, users.getReferenceById(userId), Role.MEMBER, clock.instant())));
		return group;
	}

	// The owner can't leave, so a group is never left without someone who manages the invite link.
	// Returns how many open borrow requests were closed because the leaver no longer shares a group
	// with the other person.
	@Transactional
	public int leave(Long groupId, Long userId) {
		users.findAndLock(userId);
		GroupMember me = membership(groupId, userId);
		if (me.isOwner()) {
			throw new OwnerCannotLeaveException();
		}
		members.delete(me);
		return membershipsEnded(Set.of(userId), userId);
	}

	// Whoever's membership ends is locked before it does (AppUserRepository.findAndLock), so that no request
	// and no place in a line starts between them and someone else at the same moment (LoanService.request).
	//
	// The deleted memberships are written first, so the "do they still share a group?" queries
	// that follow see the group as it is now.
	private int membershipsEnded(Collection<Long> userIds, Long actorId) {
		members.flush();
		return membershipEnds.membershipsEnded(userIds, actorId);
	}

	private void newInvite(AppGroup group) {
		group.replaceInvite(tokens.next(), clock.instant().plus(INVITE_VALIDITY));
	}

	private GroupMember ownership(Long groupId, Long userId) {
		GroupMember me = membership(groupId, userId);
		if (!me.isOwner()) {
			throw new AccessDeniedException("Only the group owner can do this");
		}
		return me;
	}

	// Another member of the group (with their user loaded for the name), or 404.
	private GroupMember otherMember(Long groupId, Long userId) {
		return members.findByGroupIdAndUserIdWithUser(groupId, userId)
			.orElseThrow(() -> new MemberNotFoundException(userId));
	}

	private GroupMember membership(Long groupId, Long userId) {
		return members.findByGroupIdAndUserId(groupId, userId).orElseThrow(() -> new GroupNotFoundException(groupId));
	}

	public static class OwnerCannotLeaveException extends RuntimeException {

		OwnerCannotLeaveException() {
			super("The owner can't leave their own group");
		}
	}

	// A request the owner may make, but not in this state; shown to them as a flash error.
	public static class GroupRuleException extends RuleException {

		GroupRuleException(String code) {
			super(code);
		}
	}
}
