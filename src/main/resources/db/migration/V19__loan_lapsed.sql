-- A request closes as LAPSED when its borrower and the item's owner stop sharing a group
-- (one of them left or was removed, or the group was deleted) before anyone answered it.
alter table loan drop constraint ck_loan_status;
alter table loan add constraint ck_loan_status
    check (status in ('REQUESTED', 'ACTIVE', 'RETURNED', 'DECLINED', 'CANCELLED', 'LAPSED'));
