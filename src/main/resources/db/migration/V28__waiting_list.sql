-- "Tell me when it's back" (V24) grows into a waiting list: for a thing as soon as it is free, or for certain
-- days of it (start_date to due_date). Whoever waited before goes on waiting, for "as soon as it is free".
alter table return_watch rename to waiting;
alter table waiting rename column created_at to since;
alter index ix_return_watch_user rename to ix_waiting_user;

alter table waiting add column start_date date;
alter table waiting add column due_date date;
-- The message of the request it came from, so asking again is one press.
alter table waiting add column message varchar(300);
-- It was a request until someone else got the thing (loan status TAKEN).
alter table waiting add column from_request boolean default false not null;
-- It is this person's turn until then: nobody else in their groups can ask for those days before them.
alter table waiting add column turn_until timestamp with time zone;
-- When someone started to send the email about the turn. Set first, so that no two do it; if nothing comes of it
-- (the server stopped), the email is sent again later.
alter table waiting add column claimed_at timestamp with time zone;
-- When that email was sent.
alter table waiting add column told_at timestamp with time zone;
-- We tried to tell them of a turn and couldn't. Until an email gets through, nobody has to wait for them.
alter table waiting add column untold_since timestamp with time zone;

alter table waiting drop constraint uq_return_watch;
-- "Nulls not distinct": somebody waits for "as soon as it is free" once, too. PostgreSQL 15 and later.
alter table waiting add constraint uq_waiting unique nulls not distinct (item_id, user_id, start_date, due_date);
alter table waiting add constraint ck_waiting_days
    check ((start_date is null and due_date is null)
        or (start_date is not null and due_date is not null and start_date <= due_date));
alter table waiting add constraint ck_waiting_told check (told_at is null or turn_until is not null);

-- TAKEN: someone else got the thing for those days, and the request went on the waiting list.
-- "= any (array[...])" instead of "in (...)", see V22.
alter table loan drop constraint ck_loan_status;
alter table loan add constraint ck_loan_status
    check (status = any (array['REQUESTED', 'RESERVED', 'ACTIVE', 'RETURNED', 'DECLINED', 'CANCELLED', 'LAPSED', 'EXPIRED', 'TAKEN']));
