# "Does anyone have…?"

Goal: the group page only shows what people thought of listing. Someone who needs a camping stove should be able to ask, and whoever has one should end up with it listed.

Acceptance criteria:
- A member asks one group for a thing: a title, an optional note and the last day it is needed (at most 90 days ahead). At most 5 open questions per person, all groups together.
- Members of that group see it on the group page until that day. For anyone else, seeing or answering it is a 404.
- "I have one" opens the new-item form with the name filled in. Once the item is saved, the asker gets one email with a link to it, and the group page shows it under the question.
- The asker marks it as found or takes it back. Both delete it.
- It goes when the asker leaves, is removed, or deletes the account, and when the group is deleted.

Decisions:
- **Asking emails nobody.** So far every email is about the recipient's own thing, request or loan. Mail to the whole group would be a new kind that nobody agreed to, multiplied by the group's size, and any member could trigger it. The answer is one email to the person who asked, in the "borrow requests" emails, so the switch, the unsubscribe link and the language work as before.
- The question's foreign key points at the membership `(group_id, user_id)`, not at the group and the user. The database then removes it in every case above, also when asking and leaving overlap.
- One answer per person and question, kept without its item when that is deleted. So a double click makes one item and one email, and adding and deleting things can't send the asker one email after another.
- If the question closes while someone fills in the form, they get the form back (404) with what they typed, and nothing is saved. Sending it again adds an ordinary item.
- An answer must be lendable, or the asker couldn't see it.
