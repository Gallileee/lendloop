-- When the owner was emailed about a borrow request (RequestEmails). A borrower who withdraws
-- the request then emails the owner too, but only if the owner heard about it: a withdrawal of
-- a request the owner never got an email about would only confuse. Null for older loans, so
-- their withdrawals stay silent, as they were.
alter table loan add column owner_emailed_at timestamp with time zone;
