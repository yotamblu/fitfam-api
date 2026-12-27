# fitfam-api

Spring Boot backend for FitFam. Java 21, Spring Boot 4.1.1, Maven (wrapper included). Base package `com.fitfam.api`.

This repo is PUBLIC. Never commit secrets, and keep code, tests, README and commit messages free of business details
(real plan names, level names, pricing, strategy, customer data). Use neutral placeholders in tests. Business context
may exist in a private `../CLAUDE.md` outside this repo; never copy it here.

## Architecture rules
- This service is the ONLY thing that talks to the database. Frontends are pure clients of this API.
- All business logic lives here. Any AI provider call must be made here, server-side.
- Postgres (Supabase) via Spring Data JPA; Hibernate runs in `validate` mode. Schema changes are Flyway migrations in
  `src/main/resources/db/migration/` (`V1__init.sql` was applied by hand, Flyway baselines at 1; add `V2__...sql`, never
  edit an applied migration). Keep migrations structure-only (no business seed data in git).
- Row Level Security is on for every table with no policies. Every table references `users.id`.

## Auth (Google only, invite-only)
- `POST /auth/google` verifies the Google ID token (`google-api-client`: signature, `aud`, `iss`, `exp`) and requires
  `email_verified`. Google only proves the email. It is accepted only if that email already exists in `users`
  (otherwise 403 `not_invited`, nothing created). No `google_sub`, no Google tokens stored.
- Session: own HS256 JWT (user id only) in an HttpOnly `ff_session` cookie, SameSite=Lax, 30 days for customers (sliding: `SessionAuthFilter` re-issues the cookie when it is over a day old; never for admins or logout), 12 hours for admins. `SessionAuthFilter`
  reloads the user from the DB on every request. Never put tokens in localStorage or responses.
- `/admin/**` requires `role = 'admin'`. CSRF protection relies on SameSite=Lax + the CORS allowlist + JSON-only
  bodies; keep state-changing endpoints POST/PUT/DELETE with JSON.
- Errors are `{"error": "<code>"}` via `ApiException` / `ApiExceptionHandler`.
- `GET /admin/waitlist` (admin only) reads `waitlist_signups`, a table written by a separate public waitlist site in
  the same database. `WaitlistService` only ever SELECTs, with plain SQL via `JdbcTemplate` (not a JPA entity), so a
  change to that table cannot stop the API from starting; it returns 503 `waitlist_unavailable` if the table is gone.
  Never expose its `ip_hash` or `user_agent` columns. Page size is clamped to 200. Search/status/sport filters are built
  from fixed SQL fragments with bound `?` parameters only (search uses `position()`, so `%` and `_` are not wildcards);
  keep it that way. The response includes a `summary` (whole-list totals) next to the filtered page.

## Training content (package `com.fitfam.api.training`, migration V3)
- Plain SQL via `JdbcTemplate` (no JPA entities for these tables), values always bound. Tables: `exercises` (bank, optional
  `youtube_id`, archived flag), `workouts` (extended in V3: sport, status draft/published/archived, goal, content tree
  in `details` jsonb), `workout_progress`, `challenge_attempts`.
- `WorkoutContentValidator` checks and cleans the content tree (sections > blocks > lines); the allowed fields of a line
  depend on its exercise's `measure`. Errors are `invalid_content` with a `detail` path (`ApiException` has an optional
  detail). `YouTubeLinks` accepts only https YouTube hosts and keeps just the 11-char id.
- `StepExpander` is the one place that unfolds a workout into the flat step list for the guided player. `ProgressService`
  holds the customer rules (strict order within the current level, higher levels locked, completed workouts read-only,
  unfinished regular workouts in levels skipped past are state `open`: playable in any order and counted like any completed workout, while that level's challenge stays `skipped`; challenge pass moves up one level or skips ahead). Keep `compute` free of the
  database; it is unit tested in `RoadmapRulesTests`.
- Admin endpoints live in `AdminTrainingController` (`/admin/exercises`, `/admin/training/plans`,
  `/admin/levels/{id}/workouts[/order]`, `/admin/workouts/{id}[/publish|unpublish|archive|restore|duplicate|steps]`);
  customer endpoints in `TrainingController` (`/me/plans`, `/me/plans/{slug}/roadmap`, `/workouts/{id}[/steps|/progress|/complete]`,
  `/challenges/{id}/attempt`). A level has at most one live challenge and it is always last in the order.
- Block style `endurance` (plain running / swimming): its lines have NO bank exercise. A line is `{activity: run|swim, reps?
  (repeat), distanceM XOR durationSec (one required), zone 1-5, rpe 1-10, restSec, notesHe}`; `enduranceLine` in the validator
  enforces it and `StepExpander.endurance` unfolds it (repeat + rest steps, target named by the built-in ref `builtin:run` /
  `builtin:swim` with measure distance/duration), so clients play it like any other work step.
- `GET /workouts/{id}` also returns `levelNumber` and `levelSport` (the sport most of that level's published workouts carry), which the customer app uses to paint the venue behind the workout.
- `GET /exercises/{id}` (customer, any signed-in user) returns one exercise for the exercise page: name, sport, measure, equipment, muscles, description, cues, video id; nothing from the admin bookkeeping.
- `StatsService` (`GET /me/stats`) derives the game layer from completed workouts, nothing extra stored: 100 points per
  workout, 300 per passed challenge, account level n starts at 150 * n * (n - 1) / 2 points, a Sunday-Saturday (Israel
  time) weekly streak, a default weekly goal of 3, the last 6 weeks. `compute` is a pure function with unit tests.
- The challenge of any level below the top can always be attempted (it is also the skip-ahead test: passing it moves up
  one level); the top level's challenge needs everything before it (`canAttempt` in `ProgressService.compute`).
- Personal running paces (migration V4: `users.five_k_sec` 720-4200 s, `five_k_updated_at`; not on the JPA entity). `PaceService`
  turns the customer's 5 km time into four paces with the Daniels-Gilbert fitness score (VDOT) and a share of it per pace (easy 62-66 %, threshold 86-88 %, interval 95-98 %; the 5 km pace is the time / 5), rounded to 5 s per km; a distance repeat also gets a target time per
  repeat (nearest second). The 5 km time is stored, plus optional own ranges for easy/threshold/interval (migration V11 `pace_overrides`, one row per user and kind; `PaceProfile` carries both into `StepExpander`; a different 5 km time deletes them). Endpoints: `GET/PUT/DELETE /me/pace`, `PUT/DELETE /me/pace/zones/{kind}` and `DELETE /me/pace/zones` (own range / back to calculated; 409 `five_k_required` without a time) (`needed` = no time yet and the customer follows a plan flagged `plans.uses_paces` (migration V6, set by hand in the database), or a plan with a published running-sport workout or a workout containing a run segment). An endurance line may carry `pace` (`easy|threshold|interval|fivek`,
  run only) and `activity` may be `walk`; `StepExpander.expand(content, paceProfile)` fills `target.pace` (kind, Hebrew label and
  feel, fast/slow sec per km, repeat times; numbers null without a 5 km time). `GET /workouts/{id}/steps` uses the caller's time.
- Workout `type` is `regular`, `checkpoint` or `challenge` (migration V5). A checkpoint is a regular workout with a star on the
  roadmap (marks the end of a phase inside a level); every rule treats it like `regular` (only `challenge` is special). Admin
  update may switch regular <-> checkpoint; the challenge type is fixed.
- First-run tour (migration V12 `users.onboarded_at`, package `onboarding`): `GET /me/onboarding` -> `{done}`, `POST /me/onboarding/complete` (keeps the first time). Everyone starts with null, so every existing account is shown the tour once; skipping counts as done; replaying it from the profile changes nothing.
- Workout log (migration V10 `set_logs`, `WorkoutLogService`): optional weight (kg, 0-1000) and reps per set of one exercise in one workout, one row per (user, workout, exercise, set number), either value may be missing, a set with neither is deleted. `GET /workouts/{id}/log` returns the caller's sets, `editable` (only while the workout is `current` or `open`; a finished workout is read-only, 409 `log_closed`) and, per exercise, `previous` = the sets of the most recent OTHER workout where the caller logged it. `PUT /workouts/{id}/log` saves one set (`exerciseId` must be used by that workout, else 400 `exercise_not_in_workout`). Both need current consents. Cascades with the user; included in `/me/export` as `workoutLog`. Keys are exercise + set number, so an exercise used in two lines of one workout would share rows (accepted).
- Legal side (package `com.fitfam.api.legal`, migration V7 `user_consents`): `ConsentService` stores append-only acceptances
  (`terms`: terms + privacy versions; `health_declaration`: one versioned declaration (no per-condition answers are stored, on purpose), confirmations, typed name, 2-year
  `expires_at`). `LegalVersions` holds the current versions; the web app holds the texts and must be bumped
  together. Both requests carry `ageConfirmed` (a self-declared minimum age; nothing is verified) and the versions must match `LegalVersions` (409 `version_outdated`). Endpoints: `GET /me/consents`, `POST /me/consents/terms|health`, `GET /me/export` (the caller's data),
  `DELETE /me` (deletes the customer, cascades, also removes their waitlist signup, clears the cookie; admins cannot self-delete).
  `ConsentService.requireCurrent` (403 `consent_required`) guards steps, progress, complete and challenge attempts; admins are NOT exempt (the team goes through the same steps, to test them).
  Health answers are special-category data: never log them, never return them to other users, never use them for anything else.
- Fitbot, the AI assistant (package `com.fitfam.api.fitbot`, migrations V8: `chat_threads`, `chat_messages`, `fitbot_knowledge`, `user_consents.kind = 'ai_chat'`; V9: `chat_threads.workout_id`). `ChatModel` is the only thing that knows the provider; `GeminiChatModel` calls Google Gemini `generateContent` over HTTPS (key in the `x-goog-api-key` header, never logged; prompts and answers are never logged; non-streaming; echoes the model's own tool-call turns back untouched because they can carry provider bookkeeping). `FitbotService` builds each answer from fixed rules (`FitbotPrompts`, generic, no business text), the coaches' text sections (`KnowledgeService`, table `fitbot_knowledge`, edited in the admin app through `/admin/fitbot/knowledge`; their total is capped at 24,000 characters), a short customer context, and the last 20 messages. `FitbotTools` gives the model read-only tools (`get_my_progress`, `get_next_workout`, `get_workout`, `get_roadmap`, `get_exercise`, `get_paces`) that run as the signed-in customer (the user id comes from the session; workouts open through `ProgressService`, so locked ones stay locked); at most 4 model rounds per message. Markers in the model's text: `[[NUTRITION]]` becomes the fixed disclaimer, `[[open_workout:<id>]]` becomes a button only if a tool returned that workout in the same turn. No database transaction is held while the model works (small pool). A failed answer deletes the question again (clean history, quota not used). Endpoints: `GET /me/chats` (overview: `available`, `aiConsent`, daily limit and use, chats), `POST /me/chats/consent`, `POST /me/chats`, `GET /me/chats/{id}`, `POST /me/chats/{id}/messages`, `POST /me/chats/{id}/title` (a second small model call after the first answer; falls back to the first words), `PUT /me/chats/{id}` (rename), `DELETE /me/chats/{id}`, `POST /me/chats/after-workout/{workoutId}` (the conversation about a finished workout: Fitbot writes the first message from an engineered prompt, `FitbotPrompts.afterWorkout`, given the workout as the customer saw it plus whether it was finished or, for a level challenge, passed; the model gets a synthetic first customer turn `AFTER_WORKOUT_OPENER` that is never stored; one such conversation per customer and workout, asking again returns it, nothing is saved if the model fails, 409 `workout_not_completed` unless the workout was completed or a challenge attempted; every later message of that conversation also carries the workout context, and `startWithCustomer` keeps Fitbot's opening answer in the history). Sending needs current legal consents, the `ai_chat` consent (403 `ai_consent_required`) and stays under 30 messages per day (Israel day, 429 `daily_limit`). `FitbotRetentionJob` deletes conversations untouched for 100 days. Chats are in `/me/export` and cascade on account deletion. Switches: `FITBOT_ENABLED`, `FITBOT_ADMINS_ONLY` (default false = open to every signed-in account since 2026-10-30; set true to limit it to admins, e.g. while the provider is on a free tier, because free-tier prompts may be used by the provider), `FITBOT_DAILY_MESSAGES`, `FITBOT_RETENTION_DAYS`. Errors the client explains: `fitbot_unavailable` (503), `fitbot_busy` (429, provider rate limit), `fitbot_failed` / `fitbot_empty` (502).
- Known quirk: live, a logged-in non-admin on `/admin/**` receives 401, not 403 (error dispatch loses the session); the
  MockMvc test sees 403. Access is denied either way.

## Nutrition estimates (package `com.fitfam.api.nutrition`)
- Migration V13 (`foods`, `food_aliases`, `food_measures`, per-user nutrition tables, consent kind `nutrition`, `pg_trgm`). Catalog rows come from a local, gitignored import, never from a migration.
- Endpoints under `/me/nutrition` (`NutritionController` -> `NutritionService` -> `NutritionStore`): overview, consent, profile, foods search and request, pantry and free-text parse (matched in Java, not by the model), generate, latest, swap one meal, remove a food (no model call), favorites, dislikes (`GET/PUT /me/nutrition/dislikes`); `PUT /pantry` also takes `excludedBasics`. Fitbot's prompt points menu questions to the app's tab only for users who can open it. Admins only by default (`NUTRITION_ADMINS_ONLY`, also `NUTRITION_ENABLED`, `NUTRITION_DAILY_MENUS`). The model (`ChatModel.completeJson`) only picks dishes from the allowed food ids; `Dishes` validates them (one retry). Allergy, diet and energy-floor rules are never relaxed.
- Calculation: `NutritionRules` (every number), `TargetCalculator` (daily energy and macros; no targets under 18; never below resting energy or the fixed floor), `GramSolver` (sets the grams of given ingredients within per-food limits, rounds to steps, recomputes totals, reports why a target cannot be reached).

## Config (env vars; locally from the gitignored `.env`)
`DB_URL`, `DB_USER`, `DB_PASSWORD`, `GOOGLE_CLIENT_ID`, `JWT_SECRET` (>= 32 bytes), `GEMINI_API_KEY` + `GEMINI_MODEL` (Fitbot; without them Fitbot reports itself unavailable and the app hides it), optional `FITBOT_*` (see above), `COOKIE_SECURE` (`false` for local
http), `CORS_ALLOWED_ORIGINS` (default `http://localhost:3000,http://localhost:3001`), `PORT` (default 8081).
`application.properties` holds only `${ENV}` references. `.gitignore` covers `.env*`, key files, `application-local*`,
logs and `/db-local/`.

## Commands
- Run: `./mvnw -Djava.version=17 spring-boot:run` (PowerShell: `.\mvnw.cmd ...`); check `curl localhost:8081/health`.
  Drop `-Djava.version=17` once JDK 21 is installed (this machine has only JDK 17; the code needs nothing newer).
- Test: `./mvnw -Djava.version=17 test` (152 tests; mocks only, no real DB, Google or AI provider needed).

## Deployment (Render free plan)
- Render builds from GitHub using `Dockerfile` + `render.yaml` (Blueprint: free plan, Frankfurt, `/health`). The image
  must never contain secrets: `.dockerignore` excludes `.env*`, `db-local`, keys. Settings come from environment
  variables (`DB_URL`, `DB_USER`, `DB_PASSWORD`, `GOOGLE_CLIENT_ID`, `CORS_ALLOWED_ORIGINS`; `JWT_SECRET` is generated
  by Render; `COOKIE_SECURE=true`). `PORT` is set by Render and read by `server.port`.
- `CORS_ALLOWED_ORIGINS` must be https-only in production or the app refuses to start (intended).
- Free plan facts: sleeps after 15 min idle (about a minute to wake), 512 MB RAM, small CPU share, 750 free hours per
  month per workspace. JVM flags for that are in `render.yaml` (`JAVA_TOOL_OPTIONS`). Keep memory under ~400 MB.
- The Docker image is built by Render itself (there is no Docker on the dev machine); the service has been live since
  2026-10-08. Every push to `main` redeploys it, and Flyway runs any new `V*.sql` migration on startup (a migration
  that was already applied by hand must not be changed: Flyway checks its checksum).

## Windows gotchas
- `PKIX path building failed` while Maven downloads: run Maven with
  `MAVEN_OPTS="-Djavax.net.ssl.trustStoreType=Windows-ROOT -Djavax.net.ssl.trustStore=NUL"`. Only needed when new
  dependencies must be downloaded.
- The same problem broke fetching Google's keys at runtime (login returned 503 `google_unavailable`). The
  `windows-truststore` profile in `pom.xml` fixes it for `spring-boot:run` on Windows; Linux/production is unaffected.
- Port 8080 is taken by IIS on the dev machine, hence the default 8081.

## Security rules (audited 2026-10-07)
- Keep every new route under authentication by default (`anyRequest().authenticated()`); put admin-only routes under
  `/admin/**`. Never expose more Actuator endpoints than `health`. Never return exception messages to clients.
- Admin sessions are short (`app.session.admin-hours`, 12) because tokens cannot be revoked server-side; the user and
  role are reloaded per request, so deleting or demoting a user is an instant lockout.
- Keep the response headers in `SecurityConfig` (CSP, frame, referrer, HSTS). `requireSafeCorsForProduction` makes the
  app refuse to start with secure cookies plus a non-https/localhost CORS origin; set `CORS_ALLOWED_ORIGINS` in prod.
- Migrations must keep `anon`/`authenticated` without any access (V2). New tables get no grants for them by default
  (default privileges are revoked). Do not alter `flyway_schema_history` inside a migration (it deadlocks on Flyway's
  own lock): enable its RLS manually on a new database.
- All SQL via bound parameters. No string-concatenated user input, ever.

## Before pushing
Scan the commits for real secret values and business details. Do not push without being asked.

## Testing against a throwaway database
An in-memory Postgres (PGlite with its socket server) can stand in for the real one: apply the migration files to it directly and start the app with `SPRING_FLYWAY_ENABLED=false` and a pool size of 1 (Flyway itself deadlocks on it). Start the app from a folder without `.env`.
