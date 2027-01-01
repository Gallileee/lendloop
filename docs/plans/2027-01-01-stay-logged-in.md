# A restart logs nobody out

Sessions live in the server's memory. The live instance restarts with every deploy and whenever the free host moves it,
and each time everyone is logged out and a form that was open can't be sent. Sessions also end when the browser closes.

**Goal:** whoever ticks *Keep me logged in on this device* stays logged in for 30 days, over restarts of the server and
the browser, and a form opened before a restart can still be sent after it.

## Decisions

| Option | Survives a restart | *Log out everywhere else* ends it | Cost |
|---|---|---|---|
| Spring Session in the database | yes | yes | a dependency, serialized Java objects in a table, a write on every request |
| Spring's signed cookie (`TokenBasedRememberMeServices`) | yes | no, only a password change | logging out can't take back a copied cookie |
| Spring's table (`PersistentTokenBasedRememberMeServices`) | yes | no | the token is stored readable; two tabs that come back at once can look like a theft and log the person out |
| **A table of our own behind Spring's `RememberMeServices`** | yes | yes | about 150 lines to keep |

- **The cookie is a random key, the database has only its hash** (`OneTimeTokens`, as for emailed links). V29
  `remembered_login`: user, hash, session version, expiry.
- **The row has the account's `session_version`,** so everything that ends sessions today (password change, reset, new
  email, *Log out everywhere else*) ends remembered logins too, and so will whatever is added later.
  The browser that made the change gets a new key with the same expiry. Nothing else gives a new key: it carries the
  newest session version, so a name saved on a lost phone at the wrong moment would bring that phone back.
- **The key doesn't change on each use.** Changing it would detect some thefts, but tabs opening together after a
  restart would log people out. It ends after 30 days from the login, not from the last visit.
- **The CSRF token moves from the session to a cookie** (`CookieCsrfTokenRepository`), otherwise the person is back but
  their form is refused. It is kept as long as a remembered login, for tabs the browser restores. The token in
  pages is still masked anew each time. In production both cookies have the `__Host-` prefix, so a neighbouring
  subdomain can't plant one, which is the known weak spot of this method.
- **Coming back from the cookie doesn't change the CSRF token.** Spring changes it at every login; here it would make
  the first tab break the others. The session id still changes.
- **A remembered browser can always be logged out.** If the token of the *Log out* button is stale, in an old tab for
  example, the person is logged out anyway. The cookie is `SameSite=Lax`, so another site can't send that request with it.
- **Off unless ticked,** because people use shared computers. The demo's buttons don't remember anyone.

Out of scope: a list of remembered devices, a different length.

## Tasks

1. `RememberedLoginTests` with a small `Browser` (cookies, session, the token from the page; `serverRestarts()` drops
   the session). Red first.
2. V29, `RememberedLogin`, `RememberedLoginRepository`, `RememberedLogins` (`RememberMeServices` + `LogoutHandler`,
   `replace(user, request, response)`), wired in `SecurityConfig`; `CurrentSession.refresh` calls `replace`; deleting
   the account clears the cookie; `StaleFormHandler` for `/logout`.
3. The checkbox on `/login` in both languages.
4. `container-smoke.sh`: cookie names and `Secure`, and a remembered login over a real `docker restart`.

## Done when

- Remembered: after a restart `/items` opens, and a form opened before it is saved, also from a second tab.
- Not remembered: as before.
- Each of these ends it: log out (also with a stale token), 30 days, password change or reset elsewhere, *Log out
  everywhere else* elsewhere, a deleted account, someone else logging in in the same browser. A copy of the old cookie
  is worth nothing afterwards.
- A remembered person's POST without a valid CSRF token changes nothing.
- `./mvnw verify` green with PostgreSQL; the page checked at 375 and 1440 px.
