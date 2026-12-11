# Ready to deploy: prod profile, container image, Render blueprint

> **For agentic workers:** executed inline (native) in the scheduled run; steps use checkboxes.

**Goal:** anyone with the repo can put Lendloop on a free host by following one page, and a
misconfigured deployment refuses to start instead of losing data or emails.

**Architecture:** a `prod` Spring profile (`application-prod.properties`) turns on what a
deployment behind a proxy needs; `ProductionCheck` (only in `prod`) lists every missing setting
and stops startup. A multi-stage `Dockerfile` builds the jar and runs it as a non-root user with
`SPRING_PROFILES_ACTIVE=prod`. CI builds the image and runs it against PostgreSQL and Mailpit.
`render.yaml` describes the free web service; the database is external (Neon free tier), because
Render's free PostgreSQL is deleted after 30 days.

**Tech Stack:** Spring Boot 4.1, Java 17, Docker (CI only; no Docker on the dev machine), GitHub Actions, Render Blueprint.

**Spec:** PROGRESS.md next step 2 ("Deployment on a free tier (set `UNSUBSCRIBE_SECRET` and a mail server)").

## Global Constraints

- No new Maven dependencies. Secrets only through environment variables; nothing real in Git.
- Actions pinned to a commit SHA (workflow-guard runs on the workflow).
- The actual deployment (accounts at Render, Neon and a mail provider) is the owner's: it creates accounts.

## Acceptance criteria

1. With the `prod` profile, startup fails with one message naming every problem among: H2 datasource,
   no `SPRING_MAIL_HOST`, `BASE_URL` not `https://`, no `UNSUBSCRIBE_SECRET`. With none, it starts.
2. Without the profile (local runs, tests) nothing changes.
3. In `prod`: the session cookie is `Secure`; the client IP comes from `X-Forwarded-For` when the
   request comes from a private-network proxy (Tomcat's `native` strategy), so the login limit per IP
   works behind the host's proxy and can't be faked from a public address.
4. CI builds the image; the container (a) exits non-zero with the problem list when started bare,
   (b) with PostgreSQL + Mailpit serves `/login` with a `Secure` cookie, signs up a user and the
   confirmation email arrives in Mailpit, (c) logs a forwarded IP in the login-limit warning.
5. `docs/DEPLOY.md` walks through Render + Neon + SMTP, with the free tier's limits stated.

## Review Focus

- `BASE_URL` with a trailing slash or upper-case `HTTPS://`: accepted (case-insensitive prefix).
- Blank-but-present values (`UNSUBSCRIBE_SECRET=` from a copied .env): treated as missing.
- `SPRING_DATASOURCE_URL` given as `jdbc:h2:mem:`: also refused (data gone on restart).
- The image must not contain `data/`, `.env` or `target/` from the build machine (`.dockerignore`).
- The free instance sleeps after 15 idle minutes, so the 08:00 reminder job may not run: documented.

---

### Task 1: ProductionCheck (TDD)

**Files:** Create `src/main/java/io/github/gallileee/lendloop/ProductionCheck.java`,
`src/main/resources/application-prod.properties`; Test `src/test/java/io/github/gallileee/lendloop/ProductionCheckTest.java`.

**Interfaces:** `static List<String> ProductionCheck.problems(String datasourceUrl, String mailHost, String baseUrl, String unsubscribeSecret)`;
constructor with the four `@Value`s throws `IllegalStateException` listing them; `@Component @Profile("prod")`.

- [ ] Tests: all good → empty; each bad value → exactly one problem naming its variable; all bad → four, and the constructor message contains all four names; `HTTPS://X/` passes; blank strings count as missing.
- [ ] Run, see them fail (class missing). Implement. Run, pass.
- [ ] `application-prod.properties`: `server.forward-headers-strategy=native`, `server.servlet.session.cookie.secure=true`.

### Task 2: Image and CI smoke test

**Files:** Create `Dockerfile`, `.dockerignore`, `scripts/container-smoke.sh`; Modify `.github/workflows/ci.yml` (job `container`).

- [ ] Multi-stage: `eclipse-temurin:17-jdk` runs `./mvnw -B -DskipTests package`; `eclipse-temurin:17-jre` copies the jar, user `app`, `ENV SPRING_PROFILES_ACTIVE=prod`, `JAVA_TOOL_OPTIONS=-XX:MaxRAMPercentage=75`, `EXPOSE 8080`.
- [ ] Smoke script checks acceptance criterion 4 (a)–(c); run with `bash` in CI (no exec bit from Windows).

### Task 3: Blueprint and docs

**Files:** Create `render.yaml`, `docs/DEPLOY.md`; Modify `README.md` (deploy section, config table: forward-headers note), `PROGRESS.md`.
