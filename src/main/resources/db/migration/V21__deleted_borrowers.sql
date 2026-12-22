-- When a borrower deletes their account, the loans they returned stay in the owner's history, but
-- with nothing about who it was: no user, no name, no message. borrower_deleted says why the
-- borrower is missing. Existing rows are false, which is what they were.
alter table loan add column borrower_deleted boolean default false not null;

-- Before: exactly one of borrower_id and borrower_name. Now also neither, but only for a returned
-- loan whose borrower deleted their account, and then the database refuses to keep their message.
alter table loan drop constraint ck_loan_one_borrower;
alter table loan add constraint ck_loan_one_borrower
    check ((borrower_deleted = false and borrower_id is null and borrower_name is not null)
        or (borrower_deleted = false and borrower_id is not null and borrower_name is null)
        or (borrower_deleted = true and borrower_id is null and borrower_name is null
            and message is null and status = 'RETURNED'));
