-- A request can be for certain days, start_date to due_date, and an approved one waits as RESERVED until
-- the owner hands the thing over. Null: a request for "now", as all were before. The days stay on the loan.
alter table loan add column start_date date;
-- When the owner agreed to a reservation. It stays when the reservation ends in another way, so it can be
-- told that the owner had agreed.
alter table loan add column reserved_at timestamp with time zone;

-- EXPIRED: the days passed without an answer, or without anyone coming for the thing.
-- "= any (array[...])" instead of "in (...)", see V22.
alter table loan drop constraint ck_loan_status;
alter table loan add constraint ck_loan_status
    check (status = any (array['REQUESTED', 'RESERVED', 'ACTIVE', 'RETURNED', 'DECLINED', 'CANCELLED', 'LAPSED', 'EXPIRED']));

alter table loan add constraint ck_loan_days
    check (start_date is null or (due_date is not null and start_date <= due_date));
-- When a borrower deletes their account, their returned loans keep nothing that could be matched with an
-- email (V21): neither the days they asked for nor the moment they were promised.
alter table loan add constraint ck_loan_deleted_days
    check (borrower_deleted = false or (start_date is null and reserved_at is null));
alter table loan add constraint ck_loan_reserved
    check (status <> 'RESERVED' or (start_date is not null and reserved_at is not null));
