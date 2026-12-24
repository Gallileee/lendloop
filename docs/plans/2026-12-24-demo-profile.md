# Demo profile

**Goal.** Someone looking at the project sees it with believable data within a minute, without signing up.

## Acceptance criteria

1. One command (Maven, jar or Docker) starts the app with the `demo` profile: three people, one group, things of every kind, and a loan in every status, including an overdue one and one due tomorrow. Dates count from today.
2. The login page lists the demo logins, with a button that logs in as each person, only in this profile.
3. `demo` together with `prod` doesn't start, in either order and with a complete production setup.
4. `demo` on a database that isn't in memory doesn't start, even when `SPRING_DATASOURCE_URL` is set in the environment.
5. Without the profile there are no demo users and no trace of the demo on the login page.

## Decisions

- **A fixed, public password** instead of a generated one. The login page has to show it anyway, so a random one would only look safer. What protects real data is that the accounts can't exist outside the profile (criteria 3 to 5). The name, `demo-only-password`, says what it is.
- **The check runs before any bean** (`DemoCheck`, like `ProductionCheck`), so a wrong database is never migrated. The components also carry `@Profile("demo & !prod")`.
- **Data through the entities**, not SQL or `LoanService`: the service refuses due dates in the past, while the entities still enforce the order of the steps, and a change to them breaks the build rather than the demo.
- **Addresses end in `.example`**, which is reserved, so no email can reach anyone.
- **English data in both languages.** What people type isn't translated anywhere else in the app either.
