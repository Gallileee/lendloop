-- The secret part of a user's calendar link (/calendar/{token}.ics), null until they make one. Stored
-- as it is, so Settings can show the link again: it opens nothing that this database doesn't hold.
alter table app_user add column calendar_token varchar(43);
alter table app_user add constraint uq_app_user_calendar_token unique (calendar_token);
