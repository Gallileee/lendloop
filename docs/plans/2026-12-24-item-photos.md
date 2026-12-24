# Photos of items and search on My things

Goal: people recognise a thing before they ask for it, and find their own things in a long list.

Acceptance criteria:
- The item form takes one photo, which can be replaced and removed. It shows on My things, the group page and the item's page (loan history), and goes with the item and the account.
- Whoever may see the item sees the photo: the owner, and while it is lendable, people who share a group with the owner. Everyone else gets a 404.
- Only new JPEGs made from the pixels are stored: no EXIF, GPS or anything hidden, and the right way up.
- A file that is too large, has too many pixels or isn't a JPEG or PNG gets its reason in the form, also when the server's own limit refuses it first.
- A photo upload fits into the 512 MB of the free host.
- My things can be searched by text and filtered by category and state, all in the address, 20 on a page. No list loads picture data or runs a query per item.

Decisions:
- **JPEG and PNG only.** The JDK decodes them; WebP and HEIC would need a native library. Browsers on iPhones convert HEIC when the file field asks for JPEG.
- **The file is cut down before it is decoded** (`ImageFile`): only the parts needed to draw it are kept. That drops colour profiles too, so photos in wide colour (Display P3) come out slightly paler.
- **In the database, in its own table** (V25), since the free host's disk is temporary. `item.photo_version` says whether there is a photo and is part of its address.
- **Two sizes**, 1200 and 320 px on the longer side, each at most 500 kB.
- **My things keeps name order** in a search. The group page's "closest first" ranks in memory, which doesn't work with pages.
