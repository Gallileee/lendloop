-- New borrow requests in one email a day (RequestDigestJob) instead of one email each. Off by
-- default, also for existing users, so nobody's emails change until they choose it in Settings.
alter table app_user add column request_digest boolean default false not null;
