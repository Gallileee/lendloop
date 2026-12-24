-- The same two rules as in V19 and V6, written without "in (...)". H2 turns such a list into a set
-- that compares values with the connection that created the check. The pool closes that connection
-- after 30 minutes, and from then on no loan could be saved until a restart. PostgreSQL never had
-- the problem and stores both spellings the same way. New checks: use "= any (array[...])" too.
alter table loan drop constraint ck_loan_status;
alter table loan add constraint ck_loan_status
    check (status = any (array['REQUESTED', 'ACTIVE', 'RETURNED', 'DECLINED', 'CANCELLED', 'LAPSED']));

alter table loan drop constraint ck_loan_outside_never_requested;
alter table loan add constraint ck_loan_outside_never_requested
    check (borrower_id is not null or status = any (array['ACTIVE', 'RETURNED']));
