package io.github.gallileee.lendloop.item;

// Told when an item stops being lent, so other packages can tell those who asked for it.
public interface ItemGoneListener {

	// Runs in the same transaction, with the item's row locked. deleted: the item is deleted right after.
	void itemGone(Item item, boolean deleted);
}
