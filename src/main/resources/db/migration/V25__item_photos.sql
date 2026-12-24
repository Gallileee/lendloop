-- One photo per item, re-encoded by PhotoConverter before it gets here (never the uploaded file).
-- In a table of its own, so that no query for items ever loads the pictures.
create table item_photo (
    item_id   bigint primary key references item (id) on delete cascade,
    picture   bytea not null,
    thumbnail bytea not null
);

-- Random, new with every upload, and null without a photo. Lists know from it which items have one,
-- and it is part of the photo's address, so a browser never shows a replaced photo from its cache.
alter table item add column photo_version varchar(32);
