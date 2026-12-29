package io.github.gallileee.lendloop.group;

import io.github.gallileee.lendloop.item.Category;
import io.github.gallileee.lendloop.item.Item;
import io.github.gallileee.lendloop.loan.LoanService;
import io.github.gallileee.lendloop.loan.WaitingList;
import io.github.gallileee.lendloop.security.AppUserDetails;
import io.github.gallileee.lendloop.web.Dates;
import io.github.gallileee.lendloop.web.Messages;
import io.github.gallileee.lendloop.wanted.WantedItems;
import jakarta.validation.Valid;
import java.util.stream.Collectors;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

@Controller
@RequestMapping("/groups")
public class GroupController {

	private final GroupService groupService;
	private final LoanService loanService;
	private final WaitingList waiting;
	private final WantedItems wantedItems;
	private final Messages messages;
	private final Dates dates;

	public GroupController(GroupService groupService, LoanService loanService, WaitingList waiting,
			WantedItems wantedItems, Messages messages, Dates dates) {
		this.groupService = groupService;
		this.loanService = loanService;
		this.waiting = waiting;
		this.wantedItems = wantedItems;
		this.messages = messages;
		this.dates = dates;
	}

	@GetMapping
	String list(@AuthenticationPrincipal AppUserDetails me, Model model) {
		model.addAttribute("memberships", groupService.membershipsOf(me.id()));
		if (!model.containsAttribute("form")) {
			model.addAttribute("form", new GroupForm());
		}
		return "groups/list";
	}

	@PostMapping
	String create(@AuthenticationPrincipal AppUserDetails me, @Valid @ModelAttribute("form") GroupForm form,
			BindingResult result, Model model, RedirectAttributes redirect) {
		if (result.hasErrors()) {
			model.addAttribute("memberships", groupService.membershipsOf(me.id()));
			return "groups/list";
		}
		AppGroup group = groupService.create(me.id(), form);
		redirect.addFlashAttribute("message", messages.text("group.flash.created"));
		return "redirect:/groups/" + group.getId();
	}

	@GetMapping("/{id}")
	String show(@AuthenticationPrincipal AppUserDetails me, @PathVariable Long id,
			@RequestParam(required = false) String q, @RequestParam(required = false) String category,
			@RequestParam(required = false) String available, Model model) {
		GroupService.GroupPage page = groupService.page(id, me.id(), ItemFilter.parse(q, category, available));
		model.addAttribute("page", page);
		model.addAttribute("wanted", wantedItems.board(id, me.id()));
		model.addAttribute("categories", Category.values());
		// Which items are out, and which I've already asked for, so each gets the right button.
		LoanService.ItemLoanState state = loanService.stateFor(page.items(), me.id());
		model.addAttribute("loans", state);
		// The days each thing can be asked for.
		model.addAttribute("days", page.items().stream()
			.collect(Collectors.toMap(Item::getId, item -> loanService.requestRange(state, item.getId()))));
		model.addAttribute("today", dates.today());
		WaitingList.GroupState line = waiting.stateFor(state, page.items().stream().map(Item::getId).toList(), me.id());
		model.addAttribute("line", line);
		model.addAttribute("waitingUntold", !line.mine().isEmpty() && !waiting.canTell(me.id()));
		if (page.me().isOwner()) {
			// Absolute, so it can be pasted into a chat. Behind a reverse proxy this needs
			// server.forward-headers-strategy so the public host and https are used.
			model.addAttribute("inviteUrl", ServletUriComponentsBuilder.fromCurrentContextPath()
				.path("/join/{token}")
				.buildAndExpand(page.group().getInviteToken())
				.toUriString());
			// In the page's language and the server's time zone (until users can choose one).
			model.addAttribute("inviteExpiresOn", dates.localDateTime(page.group().getInviteExpiresAt()));
		}
		return "groups/detail";
	}

	@PostMapping("/{id}/invite")
	String replaceInvite(@AuthenticationPrincipal AppUserDetails me, @PathVariable Long id,
			RedirectAttributes redirect) {
		groupService.replaceInvite(id, me.id());
		redirect.addFlashAttribute("message", messages.text("group.flash.newInvite"));
		return "redirect:/groups/" + id;
	}

	// Errors go back as a flash message: the form sits on the group page, which needs its own model.
	@PostMapping("/{id}/rename")
	String rename(@AuthenticationPrincipal AppUserDetails me, @PathVariable Long id,
			@Valid @ModelAttribute("renameForm") GroupForm form, BindingResult result, RedirectAttributes redirect) {
		if (result.hasErrors()) {
			redirect.addFlashAttribute("error", result.getFieldError("name").getDefaultMessage());
			return "redirect:/groups/" + id + "#settings";
		}
		AppGroup group = groupService.rename(id, me.id(), form);
		redirect.addFlashAttribute("message", messages.text("group.flash.renamed", group.getName()));
		return "redirect:/groups/" + id;
	}

	@PostMapping("/{id}/members/{userId}/remove")
	String removeMember(@AuthenticationPrincipal AppUserDetails me, @PathVariable Long id,
			@PathVariable Long userId, RedirectAttributes redirect) {
		try {
			GroupService.Ended removed = groupService.removeMember(id, me.id(), userId);
			redirect.addFlashAttribute("message",
					withClosedRequests(messages.text("group.flash.removed", removed.name()), removed.closedRequests()));
		}
		catch (GroupService.GroupRuleException e) {
			redirect.addFlashAttribute("error", messages.text(e));
		}
		return "redirect:/groups/" + id;
	}

	@PostMapping("/{id}/owner")
	String handOver(@AuthenticationPrincipal AppUserDetails me, @PathVariable Long id, @RequestParam Long userId,
			RedirectAttributes redirect) {
		try {
			String name = groupService.handOver(id, me.id(), userId);
			redirect.addFlashAttribute("message", messages.text("group.flash.handedOver", name));
		}
		catch (GroupService.GroupRuleException e) {
			redirect.addFlashAttribute("error", messages.text(e));
		}
		return "redirect:/groups/" + id;
	}

	@PostMapping("/{id}/delete")
	String delete(@AuthenticationPrincipal AppUserDetails me, @PathVariable Long id,
			@RequestParam(required = false) String confirmName, RedirectAttributes redirect) {
		try {
			GroupService.Ended deleted = groupService.delete(id, me.id(), confirmName);
			redirect.addFlashAttribute("message",
					withClosedRequests(messages.text("group.flash.deleted", deleted.name()), deleted.closedRequests()));
			return "redirect:/groups";
		}
		catch (GroupService.GroupRuleException e) {
			redirect.addFlashAttribute("error", messages.text(e));
			return "redirect:/groups/" + id + "#settings";
		}
	}

	@PostMapping("/{id}/leave")
	String leave(@AuthenticationPrincipal AppUserDetails me, @PathVariable Long id, RedirectAttributes redirect) {
		int closedRequests;
		try {
			closedRequests = groupService.leave(id, me.id());
		}
		catch (GroupService.OwnerCannotLeaveException e) {
			redirect.addFlashAttribute("error", messages.text("group.flash.ownerCannotLeave"));
			return "redirect:/groups/" + id;
		}
		redirect.addFlashAttribute("message", withClosedRequests(messages.text("group.flash.left"), closedRequests));
		return "redirect:/groups";
	}

	// Says so when open requests were closed; adds nothing when there were none.
	private String withClosedRequests(String message, int closedRequests) {
		return closedRequests == 0 ? message
				: message + " " + messages.text("group.flash.requestsClosed", closedRequests);
	}
}
