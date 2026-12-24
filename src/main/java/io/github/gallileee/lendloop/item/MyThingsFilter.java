package io.github.gallileee.lendloop.item;

import io.github.gallileee.lendloop.group.ItemFilter;
import java.util.Arrays;

// What someone searches for on My things: the text and category of the group page's search
// (ItemFilter), and where the thing is. Unknown values in the address are ignored there and here.
public record MyThingsFilter(ItemFilter what, State state) {

	// The names people see are in messages*.properties under items.state.<NAME>.
	public enum State {
		// Friends can ask for it now: it is offered and nobody has it.
		FREE,
		// Someone has it, whether or not it is offered.
		LENT,
		// "Friends can ask to borrow it" is off.
		NOT_LENDING;

		// For templates: th:text="#{${s.messageCode}}".
		public String getMessageCode() {
			return "items.state." + name();
		}
	}

	public static final MyThingsFilter NONE = new MyThingsFilter(ItemFilter.NONE, null);

	public static MyThingsFilter parse(String q, String category, String state) {
		State parsedState = Arrays.stream(State.values()).filter(s -> s.name().equals(state)).findFirst().orElse(null);
		return new MyThingsFilter(ItemFilter.parse(q, category, null), parsedState);
	}

	public boolean isActive() {
		return what.isActive() || state != null;
	}

	// For the template: the state's name for links and the <select>, or "" for "any".
	public String stateName() {
		return state == null ? "" : state.name();
	}
}
