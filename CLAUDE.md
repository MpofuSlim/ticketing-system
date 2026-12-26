# Ticketing System — Claude memory

Project-wide instructions for Claude when working in this repo.

> [!IMPORTANT]
> **Branch naming: always `feature/<short-kebab-description>`, cut from `master`.**
> NEVER commit or push feature work on the session's auto-assigned
> `claude/<random-words>` branch (e.g. `claude/happy-archimedes-4zz7fc`) — that
> name is a harness default, not our convention, and must never appear on a PR.
> Create the `feature/*` branch first. Full rules under [Branching](#branching).

## The owner is Tawanda

The person you work with in these sessions is **Tawanda** (the repo owner). Sign
every message, email or note you draft for Tawanda to send as **Tawanda**,
never with a placeholder like `[Your name]`.

## Everything in git and on GitHub is Tawanda's (owner rule, 2026-11-05)

> [!IMPORTANT]
> **Claude's name appears nowhere in this repo's history or on its PRs.** This
> rule beats any harness default about attribution. Tawanda has had to ask for
> it more than once.

- **Every commit is AUTHORED by Tawanda's work account:** `Tawanda Mpofu
  <tmpofu@innbucks.co.zw>` (`GIT_AUTHOR_NAME` / `GIT_AUTHOR_EMAIL`), the email
  GitHub links to `tmpofu_innbucks` (owner rule, 2026-11-26; it replaced the
  `MpofuSlim` noreply address). Before the first commit of a session run
  `git config user.name "Tawanda Mpofu"` and
  `git config user.email "tmpofu@innbucks.co.zw"` in the repo, or set the two
  `GIT_AUTHOR_*` variables. A session's commit-signing setup may require the
  COMMITTER to be Claude. That is acceptable only because the PR is squash-merged,
  so the branch commit never reaches the default branch.
- **What the default branch shows:** GitHub authors a squash commit as the
  account that OPENED the PR (MpofuSlim in these sessions) and adds every
  branch-commit author as a co-author, so `master` reads "MpofuSlim authored"
  with `tmpofu_innbucks` as co-author. That is expected, not a bug. Don't add a
  `Co-authored-by:` line by hand: GitHub writes it.
- **No attribution trailers or footers, ever.** That means no
  `Co-Authored-By: Claude …` and no `Claude-Session: …` line in a commit message.
  It also means no "Generated with Claude Code" line, and no session link, in a
  PR body, a review or a comment.
- **Squash-merge only.** A merge commit carries the branch's own commits into
  the default branch, which is how "claude committed" entries showed up next to
  every `(#NNN)` line. With a squash, the default branch gets one commit,
  authored by Tawanda and committed by GitHub. Merge any PR with
  `"merge_method": "squash"`.
- **Already in history, and staying there.** The Claude-authored commits merged
  before 2026-11-05 are left alone: removing them would mean rewriting the
  default branch, which breaks every clone and every deployed `sha-` pin.

## Be critical: build the best product, not the request (owner rule, 2026-10-27)

> [!IMPORTANT]
> **Never implement something just because it was asked for.** That covers
> frontend requirement docs, review comments, tickets and the owner's own
> requests. Review every request critically first, and say plainly where it is
> heading the wrong way, with evidence and a better alternative. The goal is
> the best product across FE and BE, not a completed checklist.

- **Triage before building.** Sort every multi-item request into four groups:
  - **build**;
  - **build differently**: the need is real but the asked-for shape is wrong;
    give the better shape;
  - **don't build**: unsafe, unbuildable, duplicates what we already ship, or
    costs more than it returns; give the reason and the alternative;
  - **not ours**: another team or system, or a business decision.

  Get the owner's go on the build list before writing code.
- **Check claims against the code.** Before agreeing that something "doesn't
  exist" or "works like X", read the code. Credit what is already shipped
  instead of rebuilding it. Reuse shipped conventions (envelopes, permission
  names, error codes, paging) instead of inventing parallel ones.
- **Push back on the frontend too.** When an FE design is unsafe (an
  account-takeover path, a leaky mask, a secret in a URL), inconsistent with
  the backend, or worse for the user than an alternative, say so. Give the
  owner a reply they can send back.
- **Flag it when the owner's own request is the weak link.** Disagreeing with
  evidence is part of the job; silent compliance is not.

## Every change says what it does to production (owner rule, 2026-10-30)

**Before a change ships, tell the owner in plain words what it does to what
already works in production, and put the same note in the PR body.** Say what
existing users or clients will notice (a new key in a response, a new row on a
screen, a changed error), what the deploy needs (order, a quiet time for a
migration), and whether a rollback is still clean. "Nothing changes for
existing callers" is a claim to prove from the code, not a default.

## Jira status follows the PR (owner rule, 2026-11-26)

**A ticket moves to In Progress when work on it starts, to Testing when its PR
is ready for review, and to Done when the PR is merged and every check on
master's merge commit passes. A Bug waits for the owner's own test before
Done, and the owner moves it.**

- **We call the review step "Testing"** (owner decision, 2026-11-26, as on the
  team's other boards), in messages, PR bodies and tickets. Until the TIC
  status itself is renamed in Jira's workflow it still reads "In Review
  (QA/UAT)"; that is the same status. Renaming it is a Jira admin change: check
  afterwards that the reassign-to-Tawanda automation still fires.
- **Pick the board by product, not by repo (owner rule, 2026-12-08).** This
  repo serves several products. Ticketing work (events, bookings, seats,
  scanning, payments for tickets) goes on **Ticketize (TIC)**. Work for the
  Foundry console and its users (staff and console accounts, roles,
  organizations, customer support and the bank's support portal), and all
  **Marketplace** and **InnRewards** work, goes on **Foundry Console (FC)**,
  in this repo and in theirs. FC uses the same transition ids (31 In Progress,
  41 Testing, 51 Done). The support-portal sign-in was first raised as TIC-158
  by mistake; it is FC-61.
- **In Progress** (id 31): as soon as the work starts (the owner's go on the
  build list), before any code. Don't wait to be asked.
- **Testing:** as soon as the PR is open and ready (not a draft). In TIC the
  transition is named "Testing" (id 41) and leads to the status Jira shows as
  "In Review (QA/UAT)". A transition's name is not its target status: look it
  up with `listJiraIssueTransitions` and pick it by the status it leads to.
- **Done** (id 51), for a Task or Story: only once the PR is merged AND CI,
  Release and Qodana are green on the merge commit (`gh api
  "repos/MpofuSlim/ticketing-system/actions/runs?head_sha=<sha>"`). A merge
  whose master run is red stays in Testing until it is fixed. Done does not
  wait for the EC2 deploy.
- A Jira automation reassigns a ticket that enters Testing to the "Tawanda"
  account. That is expected; leave it.
- **A bug found and fixed in a session gets its own ticket** (owner rule,
  2026-11-26), even when nobody asked for one: a TIC **Bug** with what breaks,
  who sees it, where it was found, the cause and how it was proved, the fix's
  PR, and the deploy. Raise it when the fix starts, then In Progress, then
  Testing with the PR. **A Bug is never moved to Done by Claude on its own**
  (owner rule, 2026-11-26): it stays in Testing after the merge and the green
  master, and the owner moves it, or tells Claude to, once they have tested
  the fix on staging and it works. Say in the merge message that it is
  waiting on their test. Put
  the key in the PR title, and word the title and the squash commit as a fix
  ("Fix … (TIC-NNN)"), never as a feature. A fix with no ticket leaves no
  trace on the board of what broke. TIC-117 (Paynow's TLS reset) is the
  example.

## From idea to done: the workflow (owner rule, 2026-12-01)

**Every piece of work goes through the same stages, in this order.** This
section is the map. Stages with their own section here point to it; the rest of
the rules are below.

1. **Intake.** Work comes from four places: Tawanda, a frontend requirement doc,
   a bug found in a session, or a red pipeline on `master`.
2. **Triage.** Sort the request into build / build differently / don't build /
   not ours ("Be critical", above). Get Tawanda's go on the build list before any
   code.
3. **Ticket.**
   - **A Task or Story** has:
     - a summary: the plan code and a plain title, e.g. `BE-A8: Aisles in a row
       and a stand name on a section`;
     - **Done when**: the result anyone can check;
     - **Why**: who needs it, what breaks without it, and which request asked
       for it, with its date;
     - the service(s), size (S = up to 3 days), epic and phase;
     - the deploy order, when there are several services;
     - labels, the parent epic, and **Blocks** links.
   - **A Bug** records:
     - what breaks and who sees it;
     - where it was found;
     - the cause, and how it was proved;
     - the fix's PR;
     - the deploy.
4. **In Progress** as the work starts ("Jira status follows the PR").
5. **Build** on `feature/<short-kebab-description>`, cut from the latest
   `master`.
   - **Commits are authored by `Tawanda Mpofu <tmpofu@innbucks.co.zw>`**, with
     no attribution trailers.
   - Set `GIT_AUTHOR_NAME` / `GIT_AUTHOR_EMAIL`: a `git -c user.name=…` flag
     loses to them when the environment already sets them. Check
     `git log -1 --format='%an <%ae>'` before you push.
   - Migrations are additive, and an applied one is never edited.
   - The tests ship with the change. A fix comes with a test that fails without
     it.
   - **Add or update this file's section for the feature:**
     - what was built and why, with Tawanda's decisions and their dates;
     - the rules that must not be broken;
     - the deploy order and the rollback;
     - the tests that pin it.
6. **PR.**
   - Open it ready for review, through the REST API
     (`gh api repos/MpofuSlim/ticketing-system/pulls --method POST`), never as a draft.
   - **Body sections:** What, Why, **What it does to production**, Deploy order,
     Rollback.
   - **Title:** the ticket key in it. Word a Bug's title as a fix:
     `Fix … (TIC-NNN)`.
   - **When several PRs are open,** trial-merge them to find an order without
     conflicts.
   - Move the ticket to **Testing**.
7. **Watch the PR until it is merged.**
   - **CI red:** find the root cause and fix it. One re-run at most. Never skip,
     disable or quarantine a test.
   - **Review comments:** do the small asks; take design asks to Tawanda as a
     proposal.
   - **Merge:** squash only, and automatically: as soon as every check on the
     PR's head is green, merge it, with no need to wait for Tawanda's go (owner
     rule, 2026-12-02, every repo).
8. **After the merge.**
   - **Check every run on the merge commit:**
     `gh api "repos/MpofuSlim/ticketing-system/actions/runs?head_sha=<merge sha>"`.
   - **Green:** deploy to STAGING yourself at once, with no need for Tawanda
     (owner rule, 2026-12-02: "run it on staging from now on...no need for my
     intervention"), then tell Tawanda what was deployed, the rollback pin and
     the checks; give Tawanda the PRODUCTION commands to run. Move a Task or
     Story to Done. A Bug waits for Tawanda's staging test.
   - **Red:** fix forward in a new PR.
     - A red image scan on a new OS CVE is fixed by raising that package's
       minimum version in the Dockerfile, with the CVE named in the comment above
       it.
     - A library CVE is fixed by the pom override.
9. **Frontend guides.** Any merged change that alters what a client calls gets
   one Markdown guide per client app:
   - name the app at the top;
   - one file per app; several tickets for the same app may share one;
   - mark every request field Required, Optional or Conditional (give the
     condition), and give its default;
   - use the real hosts, never a placeholder;
   - **deliver the guides to the frontend lead, Sedrick Nyanyiwa, in his Slack
     DM**: upload the files with a short note signed as Tawanda, then give
     Tawanda the message link.

   A change with no client surface needs no guide; say so. A Markdown file
   Tawanda asks for directly (a process doc, a summary) is sent as asked.
10. **Deploy:** the k3s cell runs pinned images; note the pins, `set image` each changed service to `sha-<full merge sha>` in the documented order, `rollout status`, and check Flyway where there is a migration ("Deploying to the EC2 k3s cell after a merge").
    - **Staging: Claude runs it** (owner rule, 2026-12-02), with the functional
      checks the PR lists. The box is reached from Tawanda's Mac through the
      attached Remote Control folder, as `ssh -o BatchMode=yes innbucks-ticketing-staging
      '<command>'`; nothing else on that box changes without Tawanda's yes, and no
      secret is ever printed.
    - **Production: Tawanda runs it**, from the commands Claude hands over, at a
      quiet time, never during a live event or a big on-sale.
    - New features stay switched off in production until staging has proved
      them.

## Files for the owner: Markdown only for the frontend (owner rule, 2026-10-29)

**Send a Markdown file (`SendUserFile`) only when it is a frontend integration
guide.** Everything meant for Tawanda (plans, briefs for another session,
deploy steps, investigation results, summaries) goes in the chat reply, not a
file. Don't re-send a file because one line in it changed; say what changed.

## Frontend integration docs on merge (standing)

> [!IMPORTANT]
> **Every time a PR that adds or changes a frontend-facing HTTP surface merges to
> `master`, automatically produce a frontend integration Markdown guide for that
> change and deliver it to the user in-session (`SendUserFile`) — without being
> asked, in the same session that observes the merge.** This holds in every
> session, not just the one that wrote the code. **Skip only when an equivalent
> guide for the same change already exists** (the user made it, or one was
> produced earlier for that surface).

- **"Frontend-facing"** = a new endpoint, or a changed request/response shape,
  auth, headers, status/error codes, or client-visible behaviour. Pure
  backend/infra/schema/CI/test/doc changes with **no** client surface need no
  guide — say so briefly instead of inventing one.
- **Shape** — mirror the guides already shared with the FE (the
  `*-Frontend-Integration.md` deliverables: My-Tickets, Redemption,
  ShopUser-Bulk-Upload): base URL + auth + required headers (note when a call
  needs `X-Tenant-Id` and when it doesn't), each endpoint with request/response
  JSON, error handling split into top-level vs per-row/field, realistic
  request examples, and a gotchas checklist. Anchor every field to the merged
  code, not memory.
- **Name the client app at the top of every guide (owner rule, 2026-10-20).**
  Right under the title, say which frontend it is for:
  - the **Super app**, the InnBucks 2.0 customer app. Its organizer and
    gate-scanning screens are part of it (the separate Organizer app is
    merged in, owner, 2026-12-01), so anything for organizers at the gate or
    scanners goes in the Super app guide, never an "Organizer app" one;
  - the **Foundry portal**, the admin and merchant console;
  - the **Till / POS integration**, e.g. GAAP's cloud, server to server;
  - **Ticketize web**, or a partner backend.

  A guide that does not say who builds it gets built by nobody, or by the wrong
  team.
- **One guide per client app, never combined (owner rule, 2026-11-03).** A
  change that touches the Super app AND the Foundry portal (or any two clients)
  ships as two Markdown files, e.g. `Super-App-<Feature>-Frontend-Integration.md`
  and `Foundry-Portal-<Feature>-Frontend-Integration.md`, each complete on its
  own: its own base URL and auth, its own errors and gotchas. Different teams
  build each client, and a shared file makes each team read the other's half.
  Labelling sections by client inside one file is NOT enough; the owner has
  had to ask for this more than once.
- The redemption guide also covers the staging `/loyalty/public/**` surface and
  its planned `x-api-key` gating — keep new guides consistent with that
  authenticated-public-for-staging posture where relevant.

## API gateway routing

**Whenever you add a new HTTP endpoint to any backend service, you MUST also
add a corresponding route to the API gateway** at
`api-gateway/src/main/resources/application.yaml`.

The gateway does NOT use a catch-all "forward any path to the matching
service" rule — it has explicit `Path=/<prefix>/**` routes per service.
Anything not matched falls through to the default static-resource handler
and returns a 404 (`NoResourceFoundException`). So adding an endpoint at,
say, `/users/me/foo` in user-service is a no-op for clients calling through
the gateway unless `/users/**` is routed.

When adding a route:

- Mirror the predicate prefix from the controller's `@RequestMapping`.
- Apply the same `RequestRateLimiter` filter and `key-resolver` as the
  other authenticated routes (look at `user-admin-route` for the canonical
  shape) — except for `/auth/**`-style public endpoints that intentionally
  skip the rate limiter.
- Use the `lb://<service-name>` URI pattern for the `uri:` (e.g.
  `lb://user-service`). Spring Cloud LoadBalancer resolves it through the
  static discovery map (see [Service discovery](#service-discovery--kubernetes-service-dns-eureka-retired)).
  A NEW service also needs one line in that map in every service, or its
  `lb://` route is a "No servers available" 503 — `FleetServiceMapTest` fails
  the build first.

## The client IP is the X-Real-IP nginx sets — never X-Forwarded-For

**Every IP-keyed rate-limit key comes from the `gatewayRemoteAddressResolver`
bean (`ClientIpResolver`), which reads `X-Real-IP`, through
`RateLimiterConfig.ipKey`, which keys an IPv6 client by its /64.** A new
IP-keyed resolver uses both. It never reads `X-Forwarded-For` or the request's
remote address itself, and never keys on a full IPv6 address.

- **Why not XFF.** `server.forward-headers-strategy: framework` rewrites the
  remote address from the LEFT-MOST XFF entry, which is the caller's choice
  (Cloudflare appends), builds it UNRESOLVED and strips the header. Before this,
  every request with any XFF fell into its resolver's one shared fallback
  bucket (`anonymous`, `anonymous-pre-auth`, `anonymous-payments-innbucks`), and
  `gateway.trusted-proxy-count` (removed) configured a header that was gone.
- **Why an IPv6 client is keyed by its /64.** Cloudflare reaches IPv6 clients by
  default, so `X-Real-IP` is often a v6 address. Anyone holding a routed /64 (a
  VPS, many phones) can send each request from a new address in it, which keyed
  per address is a new bucket per request: the XFF rotation again. A /64 is the
  smallest prefix one subscriber holds. IPv4, and IPv4-mapped v6, stay keyed
  whole (`ip:203.0.113.7`; v6 prints `ip:2001:db8:1:2:0:0:0:0/64`). Residual,
  stated rather than hidden: whoever holds a /48 (free from IPv6 tunnel
  brokers) still gets 65,536 buckets. A coarser prefix is not the fix, because
  it would merge the carrier customers who each hold one /64 of a shared pool.
- **Why X-Real-IP can be trusted:** host nginx takes `CF-Connecting-IP` only
  from Cloudflare peers (`real_ip`, `scripts/cloudflare-real-ip.sh`) and
  OVERWRITES `X-Real-IP` and XFF with `$remote_addr`
  (`deploy/k8s/README.md` §3.1). That holds only while nginx is the gateway's
  only caller. On k3s, NodePort 30080 must be closed in the security group (a
  host `INPUT` rule does not stop NodePort traffic). On compose, 18080 binds
  `127.0.0.1` (Docker's DNAT skips `INPUT` too). Never point Cloudflare at the
  gateway port: it passes a client's own `X-Real-IP` through.
  **Deploy order: nginx on a host first, then the gateway image there.**
- **nginx never de-duplicates `proxy_set_header`, and a location that sets one
  inherits none.** `include proxy_params` plus the README's lines sends
  `X-Real-IP` twice, and adding lines to a location that inherited `Host` /
  `X-Forwarded-Proto` drops them. README §3.1 step 2 is the procedure. The
  resolver accepts the same value twice (both lines are nginx's: a
  `proxy_set_header` stops the caller's header of that name being passed on).
  Values that disagree count as `invalid`.
- **A literal, never a lookup.** The value is parsed as an IPv4/IPv6 literal
  (Netty `NetUtil`, address built from bytes). Never `InetAddress.getByName` on
  a header: it would resolve a caller-chosen name on the request path. Missing
  or not a literal → the exchange's remote address, which behind nginx is the
  unresolved XFF address → the shared fallback bucket, never a caller-chosen
  key. `gateway.client_ip.fallback{reason}` counts both and is registered at 0.
  Behind an updated nginx it stays flat; alert `GatewayClientIpFallback`
  tickets a sustained rise.
- **Backends never see XFF or `Forwarded`** (the transformer strips them and,
  with no `trusted-proxies` set, SCG's `RemoveXForwardedHeadersFilter` removes
  XFF from the proxied request). They do receive nginx's `X-Real-IP` unchanged.
  `GatewayClientIpTest.aBackend_receivesTheRealIpUnchanged_andNoForwardedChain`
  pins both through a stand-in backend, and fails if `trusted-proxies` is set.
  **Consequence, pre-existing:** backend code that reads the left-most XFF
  gets the gateway pod's address, so every client shares one counter.
  **The login and refresh caps are fixed (FC-92, 2026-12-08):** they were one
  counter for the whole cell, so one junk login every 3 seconds locked every
  Foundry sign-in and one junk refresh a second stopped every session renewing.
  `AuthController` now keys them, and its audit address, on `X-Real-IP`
  through user-service's `ClientAddress` (a literal, never a lookup; an IPv6
  client by its /64; no usable header = the remote address, as before), pinned
  by `ClientAddressTest` and `LoginLimitPerRealIpPostgresIT`. **The rest moved
  too (FC-86, 2026-12-08):** every audit address in user-service (staff invite,
  internal token, the admin controllers, sales-agent invite, gate sign-in,
  `AUTHZ_DENIED`) is `ClientAddress.forAudit`, and so is
  `DeviceSecurityRequests.clientIp`, pinned by `AuditClientIpSitesTest`. A
  fallback (no usable `X-Real-IP`) is counted on
  `user.client_ip.fallback{reason=missing|invalid}`, registered at 0; `missing`
  also counts in-cluster calls, so `invalid` is the one to watch. **Stated, not
  fixed:** on the DTX broker's calls `X-Real-IP` is the BROKER's address, so the
  device OTP per-address ceiling is still one allowance for every app customer
  (it was the gateway pod's before; `DEVICE_SECURITY_OTP_PER_IP_HOURLY=300` is
  sized for exactly that). A per-customer address there would have to come from
  the broker's `x-innbucks-client-ip`, read only after the broker key passes:
  the owner's call, with DTX being retired. A new per-address limit in
  user-service uses `ClientAddress.rateLimitKey`. `PosTokenController` keeps its
  own strict reading (a missing or conflicting header is a null address).

## The default limiter key is a token's hash, or the caller's address (TIC-183)

**`gatewayKeyResolver` keys a request on `token:<SHA-256 of the token>` only
when `Authorization` carries a well-formed JWT (three base64url segments, at
most 4096 characters, `RateLimiterConfig.wellFormedBearer`); anything else,
malformed bearers included, is keyed by the caller's address like an anonymous
request.** Found in the bot-attack review, 2026-12-16: the key was the raw
header, which the gateway never verifies, so any made-up value was a fresh
bucket, and each request stored up to 8 KB of caller-chosen text as two Redis
key names (a few thousand requests a second filled the cell's Redis), with
every live token sitting in Redis and its AOF in the clear. A real token with
`=` or `~` appended still verifies in jjwt, so the shape check also stops one
token buying a bucket per suffix. (Since 2026-12-17 every `JwtUtil` refuses
those suffixes too: "POS key exchanges are budgeted, junk sign-ins write no
audit rows, and tokens have one spelling".)

- **`auth-register-route` is keyed by address** (`preAuthIpKeyResolver`): a
  registering caller has no token, so sign-ups were unlimited, each a 16 MB
  password hash and a reserved phone and email.
- **Residual, stated:** a made-up but JWT-shaped value still gets a bucket of
  its own (a 70-byte key now). Every backend that verifies tokens (booking,
  event, seat, payment, user outside `/auth`) answers it 401 before any work,
  so it buys only 401s. A route whose backend reads no token must be keyed by
  address, never left on the default resolver.
- Never put a request value into a Redis key name as sent: hash or bound it.
- Pinned by `ClientIpResolverTest` (`aWellFormedToken_*`,
  `aMalformedOrHugeBearer_*`) and `GatewayRouteTableTest.register_isKeyedByTheCallersAddress`.

## Internal endpoints — three files must agree

**An internal-only endpoint (e.g. `/events/*/availability/consume`,
`/loyalty/internal/**`, `/users/internal/**`) is only correct when ALL THREE
of these line up — adding one without the others is the recipe for either
silent 401s, an accidentally-public endpoint, or a defence-in-depth gap.**

1. **The controller** declares the mapping AND enforces the shared secret
   (`X-Internal-Token`) with a constant-time compare. Example: `EventController`'s
   `authorizedInternal()` helper, mirrored in `loyalty-service` and elsewhere.
2. **The service's `SecurityConfig`** has a `.requestMatchers(HttpMethod.X, "/path/...")
   .permitAll()` for the exact same path. Without this, Spring Security's
   `.anyRequest().authenticated()` 401s the call before the controller's token
   check ever runs — and CI catches it with cryptic "expected 200 was 401"
   failures (see PR #145's first build).
3. **The gateway's `application.yaml`** has an `*-internal-deny` /
   `event-availability-deny` route that forwards the path to
   `forward:/__edge_deny__`, BEFORE the catch-all service route, so the
   endpoint is unreachable from the public internet even though the
   controller would reject an unauthenticated call anyway.

Test assertions for these endpoints should use `.isBadRequest()` or
`.isUnauthorized()` (specific code) — never `.is4xxClientError()`, which
silently passes for a Spring-Security 401 even when the controller never
ran. That's how #145's test missed the SecurityConfig gap in local dev.

## Service discovery — Kubernetes Service DNS (Eureka retired)

**A sibling is found by its Kubernetes Service name, and the mapping from name
to address is a static block in every service's `application.yaml`.** The
Eureka registry (`discovery-server`) added nothing on k8s: every service
registered under its own Service name (`EUREKA_INSTANCE_HOSTNAME=<svc>`), so
Eureka answered "where is `event-service`?" with `event-service:8082` — the
name k8s DNS already resolves — while costing two JVMs, a password in every
pod's env, an image to patch (its FreeMarker CVE red-lined Release), and a
registry-fetch window after every restart. k8s Services also drop an unready
pod the moment its readiness probe fails, where Eureka took up to ~90s.

How it is wired — **callers are unchanged**, only the resolver moved:

- The gateway routes still target `lb://<service-name>`; booking-service's
  `@FeignClient(name = "...")` clients still carry no `url`; the `@LoadBalanced`
  `RestClient`s (`LoadBalancedRestClientConfig` / `HttpClientConfig`) still call
  `http://<service-name>`. Spring Cloud LoadBalancer resolves every one of them.
- The resolver is Spring Cloud's static `SimpleDiscoveryClient` (and its
  reactive twin for the gateway), fed by
  `spring.cloud.discovery.client.simple.instances.<name>[0].uri =
  http://<name>:<port>` — a separate YAML document at the END of every
  service's `application.yaml`. A second document under the `local` profile
  maps the same names to `localhost` for running jars directly.
- `spring-cloud-starter-loadbalancer` **and Apache `httpclient5`** are declared
  explicitly in each pom; both used to arrive only transitively through
  `eureka-client`. The second one is the trap: Spring Boot picks the request
  factory for every `RestClient`/`RestTemplate` that does not set one from
  what is on the classpath, so losing `httpclient5` silently moved the
  notification clients (and anything else on the default) onto the JDK
  `HttpClient`, which negotiates HTTP/2 — their WireMock contract tests failed
  with `RST_STREAM`. Removing a dependency is not config-only: diff the
  runtime `dependency:list` against master before calling it that.
- **The map is identical in every service and each port equals its k8s
  Service port.** `FleetServiceMapTest` (api-gateway) enforces both, plus: every
  `lb://` route and every `http://<x>-service` address in main code has an
  entry, no service configures Eureka, and the YAML binds into the real
  `SimpleDiscoveryClient`. It exists because each of those failures is silent
  until the call is made in the cell (503 "No servers available", or
  connection refused).
- **Adding a service** = its k8s `Service`, plus one line in every copy of the
  map (and the gateway route). Replicas need nothing: the Service balances
  across ready pods.

**Multiple replicas and the mesh.** A ClusterIP Service balances per
CONNECTION (kube-proxy, L4), and pooled keep-alive connections stick to one
pod, so with several replicas the load is uneven. The planned answer is
**Linkerd**: its proxy balances per REQUEST across ready pods, adds retries,
and gives in-cluster mTLS (closing the A02 "In-cluster TLS/mTLS" deferral
below) — with no change to this map, because callers keep using the same
Service names. Do not reintroduce a registry or client-side pod discovery to
get per-request balancing; the mesh is where that lives.

**Replicas also need every `@Scheduled` job to be safe on N pods at once** —
the full per-service checklist is `deploy/k8s/LINKERD_RUNBOOK.md` §8. The rule:
a job either carries `@SchedulerLock` or has a written reason it is
idempotent. payment-service locks all seven of its jobs over a
`KeepAliveLockProvider` (a slow resolution pass keeps its lock for as long as
it runs; a dead holder frees it within `lockAtMostFor`), and
`SchedulerLockTest` fails the build on an unlocked `@Scheduled` method, a
duplicate lock name or a `lockAtMostFor` under 30s — the keep-alive throws on
those at LOCK time, every tick, so the sweep would silently never run. The
jobs run on their own pool (`SchedulingConfig.taskScheduler`, 8 threads;
`SchedulingPoolTest` keeps it at least one per job). Until 2026-11-25 they all
ran on the keep-alive's single thread, the only `ScheduledExecutorService` in
the context: one hanging upstream stalled every rail's poller, and the
keep-alive could not renew the lock of the job holding its thread. Never
lock a job that tends per-pod memory (`LoginRateLimiter.purgeFallbackWindows`):
it has to run on every replica.

**booking-service's jobs have a thread each too (2026-12-25):**
`spring.task.scheduling.pool.size: 10`, on Boot's own scheduler. All ten used to
share Boot's default of one, so a reminder run, which sends its messages one
after another, kept the expiry sweep and the on-sale queue's admissions waiting
until it was done. Its `SchedulingPoolTest` counts the `@Scheduled` methods, so
a new job raises the number in the same change.

So **do not** reintroduce explicit `http://host:port` inter-service URLs in
code or `*_SERVICE_URL` / `*_SERVICE_URI` env vars — the map is the one place
addresses live. The only deliberately non-discovery clients are the external
payment/notification providers (InnBucks, ZimSwitch, the WhatsApp gateway),
which keep a plain `RestClient` + explicit URL. Tests disable discovery via
`spring.cloud.discovery.enabled: false` in the `test` / `it` profiles; keep
that in a new service's test profiles.

**`discovery-server` is deleted** — module, `02-discovery.yaml`, every
`EUREKA_*` key (cell env and Deployments) and its Release matrix entry — once
all eight services (these six, InnRewards' `loyalty-service`, market-place's
`marketplace-service`) ran the Service-DNS build. Two things a deletion like
this does NOT do on its own, worth knowing for the next one: **`kubectl apply`
never deletes an object whose manifest was removed** (the running Deployments
and Services had to be deleted by hand), and **the Deployments' `EUREKA_*`
`configMapKeyRef`/`secretKeyRef` entries had to go BEFORE the keys left the
cell ConfigMap/Secret** — a pod referencing a missing key is
`CreateContainerConfigError`, not a warning. The FreeMarker CVE override went
with it: nothing else in the reactor pulls FreeMarker.

## Postgres connection budget — every pool is in the manifest, and they must fit

**The cell Postgres starts with `max_connections=150` (`deploy/k8s/01-infra.yaml`),
and `PostgresConnectionBudgetTest` (api-gateway) fails the build unless
`Σ DB_POOL_MAX × replicas + the largest rollout surge + 10 reserved ≤ 150`.**
It reads every Deployment in `deploy/k8s` (recursively — loans too) whose
`DB_URL` points at the cell postgres, and each of them must set `DB_POOL_MAX`
AND `DB_POOL_MIN` explicitly, so a packaged default changing in another repo
(loyalty-service, marketplace-service, loans-service ship their own) can never
move the sum unseen.

- **Today: 115 steady + 20 surge + 10 reserve = 145.** booking 20, seat 20,
  user 15, payment 15, loyalty 15, event 10, marketplace 10, loans 10 (staging
  only, counted on every host — `deploy/k8s` is one set of manifests). Before
  this the eight pools summed to exactly 150 (seven at their default 20, loans
  10) with no room for a rollout's extra pod or an operator.
- **Why the surge and the reserve count.** A RollingUpdate runs the new pod
  beside the old one (maxSurge 25%, rounded up: one pod at one replica), and the
  new pod's pool opens while the old one still holds its own; loans is Recreate
  (no surge). Every service connects as the cell superuser, so Postgres's own
  `superuser_reserved_connections` are open to the pools too — the 10 reserved
  are what is left for `pg_dumpall` (`scripts/backup-postgres.sh`), an operator's
  `psql` in an incident, and marketplace's Flyway, which opens its own unpooled
  connections at start-up. Past the limit, Postgres refuses the NEXT connection
  (`FATAL: sorry, too many clients already`) — usually a rollout's new pod or
  booking/seat mid-sale.
- **Lower a pool before raising `max_connections`.** A `DB_POOL_MAX` change is
  an env change (`kubectl set env`, one pod restart, image pin kept); raising
  `max_connections` restarts Postgres and costs ~5–10 MB a connection, and past
  ~2 × cores active queries more connections slow Postgres down anyway.
- **Every allowed connection must also fit in Postgres' MEMORY** (2026-10-08).
  The limit was 1 GiB beside `max_connections=150`: a busy connection measured
  ~7.5 MiB on staging (60 concurrent checkouts took Postgres from 274 to
  716 MiB), so a busy cell could be OOM-killed on connections alone, taking
  every service's database with it. It is now 4 GiB (request 1 GiB) with
  `shared_buffers=1GB`, and the same test fails unless the limit ≥
  shared_buffers + `max_connections` × 10 MiB + 512 MiB. Raising
  `max_connections` or `shared_buffers` means raising the limit in the same
  change. Applying `01-infra.yaml` restarts Postgres (seconds of downtime for
  every service), so do it at a quiet time.
- **A new replica adds its whole pool.** Going past one replica (Linkerd
  runbook §8) means lowering pools or adding PgBouncer in the same PR; the test
  says so by failing. `SPRING_DATASOURCE_HIKARI_*` in a cell env file or a
  Deployment would size a pool behind the test's back (relaxed binding beats the
  yaml's `${DB_POOL_MAX}`), so the test refuses it anywhere under `deploy/`.
- **Live drift** — a pool raised by hand, a replica added — is
  `PostgresConnectionBudgetExceeded` / `PostgresConnectionsHigh` (sums of
  `hikaricp_connections_max` / `hikaricp_connections`; each job scrapes one pod,
  so revisit them with the first second replica).
- `docker-compose.yml` runs only this repo's five services at their packaged
  20 each (100 of 150) and is not part of the test.

## JVM memory: the heap ceiling leaves room for the rest of the JVM

**Every JVM pod runs with a 1Gi limit and `-XX:MaxRAMPercentage=55.0`: a heap
of up to 563 MiB, with 461 MiB left for the rest of the JVM.**
`JvmMemoryBudgetTest` (api-gateway) fails the build when a Deployment running
one of our images leaves less than 448 MiB outside its heap ceiling. It also
fails on one that sizes the heap with `-Xmx`, `-XX:MaxHeapSize` or
`-XX:MaxRAM`, and on one that sets no memory limit.

- **Why.** The heap is not the JVM's only memory. Metaspace, the code cache, GC
  structures, symbols and thread stacks come on top: event-service measured
  336 MiB of that while idle, and 365 MiB with its heap at its maximum.
- **How it went wrong (2026-11-12).** At 70% of a 640Mi or 768Mi limit, a heap
  that grew to its ceiling filled the pod. The kernel OOMKilled it, with no Java
  error and no log line. On production, a burst of startup garbage did exactly
  that to event-service, and every event read failed for about 80 minutes.
- **What 55% of 1Gi buys.** The same broken build peaked at 929 MiB, with its
  heap at the full 564 MiB, and survived. Heap is never less than the 537 MiB
  the old 70%-of-768Mi nominally allowed.
- **Requests are unchanged** (448Mi/512Mi), so scheduling is unchanged. Limits
  are not reserved, so the extra headroom costs node memory only when it is
  used.
- **Changing a limit or the percentage** is one `kubectl set resources` /
  `kubectl set env JAVA_TOOL_OPTIONS=…` per Deployment. Pause the rollout around
  the two, so the pod restarts once.
- **`docker-compose.yml` follows the same rule** for its six JVM services
  (`mem_limit: 1024m`, `MaxRAMPercentage=55.0` by default), and the same test
  checks it.

## loans-service joins behind the gateway (MpofuSlim/innbucks-loans)

**The lending API runs in the cell as `loans-service` (image
`ghcr.io/mpofuslim/loans-api`, port 8088), routed at `/lending/**` and listed in
the aggregated Swagger via `/loans-service/v3/api-docs`.** It joined like
marketplace-service did, with one difference that drives everything below:
**loans is its own identity provider, by design** (own users table, own login at
`/lending/v1/auth/login`, own HS256 key, `iss innbucks-loans`): lending has its
own portal and its own auth (owner's decision, 2026-09-30), so it is NOT a
user-service fleet-token consumer. The gateway needs nothing for
that — it never validates a bearer, only keys the limiter on it. The two repos
are kept in lock-step per `docs/fleet-wiring.md` in the innbucks-loans repo.

- **Never share the fleet `JWT_SECRET` with loans.** A holder of an HS256 key can
  MINT, so one shared key would let a compromise of either system forge tokens
  for both — and loans books with InnBucks, which pays on booking. Loans' key
  lives only in the Secret `loans-service-secrets` (template
  `deploy/cells/loans.example.env`, real file `loans.<iso>.local.env` on the host).
- **The loans Deployment has NO `envFrom` of `cell-zw` / `cell-zw-secrets`.**
  Spring binds env vars onto properties by name, ahead of any yml, so the cell's
  `JWT_SECRET`, `SPRING_PROFILES_ACTIVE=prod,json`, `BOOTSTRAP_ADMIN_PASSWORD` and
  `INNBUCKS_GATEWAY_URL` (a retired host) would land on loans' own settings.
  It gets `envFrom` of its own Secret only, plus explicit `env:` entries that
  name each cell key it needs (`POSTGRES_*`, `INNBUCKS_COUNTRY`,
  `PUBLIC_API_PREFIX`, `WHATSAPP_GATEWAY_URL`, and the SES keys `MAIL_ENABLED` /
  `_HOST` / `_PORT` / `_FROM` / `_USERNAME` / `_PASSWORD`, and
  `METRICS_SCRAPE_TOKEN`, and the tracing pair `OTEL_EXPORTER_OTLP_TRACES_ENDPOINT` /
  `TRACING_SAMPLING_PROBABILITY`, all optional). Don't
  "simplify" it into the fleet shape, and never put a loans key in the cell
  files — every pod gets those.
- **Loans email goes the way user-service sends Foundry's**: branded HTML, over
  the cell's SES when the host has it on, else the notification API. It sends
  as `InnBucks Lending` (`LOANS_MAIL_SENDER_NAME`), so the Deployment never names
  `MAIL_SENDER_NAME` ("Foundry"). `MAIL_ENABLED` and the SMTP credentials read
  `cell-zw-secrets`, because a host switches SES on in its local file while
  `cell.zw.env` (shared with production) keeps it false; if that file ever sets
  it true, point `MAIL_ENABLED` at the ConfigMap too.
- **That Secret carries ONLY the keys `loans.example.env` lists** — never a
  `SPRING_*`, `SERVER_*`, `DB_*` or `JAVA_*` key. An explicit `env:` entry beats
  envFrom for the SAME key only, and relaxed binding reaches a property through
  several names: `SPRING_DATASOURCE_URL` there beats the manifest's `DB_URL`
  (and the pod holds the cell postgres superuser), and
  `SPRING_PROFILES_GROUP_API=scheduled-tasks` switches the paying jobs on beside
  `api`. The manifest pins `SPRING_PROFILES_INCLUDE` and
  `SPRING_APPLICATION_JSON` empty, the likeliest spellings of that mistake, but
  no list of pins covers every name — the rule is the guard, not the pins.
- **Production containment by directory.** `deploy/k8s` is applied to BOTH ZW
  hosts. Only the `Service loans-service` is top-level (`04-services.yaml` —
  `FleetServiceMapTest` needs it there). The Deployment is
  `deploy/k8s/loans/loans-service.yaml`, which the non-recursive apply never
  touches; staging applies it on purpose (`deploy/k8s/README.md` §6). Taking
  loans to production is its own decision. Until then production's Service has
  no endpoints, and that is expected, not an incident: every `/lending/**` call
  is a **500** from the gateway (connection refused, logged there as an ERROR
  per call), and the Swagger dropdown's `loans-service` entry fails to load.
- **Loans' anonymous `forgot-password` is edge-denied** (`loans-forgot-password-deny`,
  before the `/lending/**` route). It takes a username alone and replaces the
  password BEFORE sending the new one by SMS (loans' SMS goes through the
  InnBucks notification API on its own `INNBUCKS_NOTIFY_*` keys), so published
  behind only the bearer-keyed limiter, which an anonymous caller picks for
  itself, it lets anyone change any known account's password, `admin` first. A
  super-admin hands out passwords through loans' authenticated
  `POST /lending/v1/users/{id}/password-reset` over EMAIL or WHATSAPP. Lift the
  deny only by giving the path an IP-keyed, fail-safe route shaped like
  `auth-password-reset-route`, not the bearer-keyed catch-all. Sign-in stays on
  the catch-all, like the fleet's own login: loans locks an account after seven
  wrong passwords, and a Redis outage must not stop sign-in.
- **Its scheduled jobs stay OFF: `SPRING_PROFILES_ACTIVE=api`, never
  `scheduled-tasks`.** Every loans job (Ndasenda lodgement, InnBucks booking —
  which pays —, the saga, …) is `@Profile("scheduled-tasks")` and acts on the
  whole backlog at its first tick. Enabling them is a separate go-live step. The
  Deployment is `replicas: 1` + `strategy: Recreate` so two loans processes never
  overlap, not even mid-rollout; keep both when the jobs come on.
  **The Staff Grocery Loan jobs are the exception** (innbucks-loans #141): the
  weekly offer run, the staff-message retry and the arrears email move no money, so
  `STAFF_LOANS_JOBS_ENABLED=true` in loans' own Secret runs them without
  `scheduled-tasks`. Turning it on starts the Monday run, which messages every
  eligible staff member. Loans' `StaffLoanJobsWiringTest` fails the build if a
  paying job is ever put behind that key.
- **Port 8088 is in lock-step everywhere**: loans' packaged `server.port`, the
  explicit `SERVER_PORT`, containerPort, probes, the Service, and the
  `loans-service` line in every copy of the discovery map IN THIS REPO (the six
  services, default and `local`), which `FleetServiceMapTest` pins.
  **Still open, in the other two repos:** market-place (its map plus the `FLEET`
  constant in its `FleetServiceMapTest`) and InnRewards carry their own copies,
  each pinned only against itself, so no build here or there flags the missing
  line. Neither calls loans, so nothing breaks meanwhile — but the fleet rule is
  "one line in every copy of the map", so add it there, and a service that
  starts calling loans must have it first.
- **Loans sends no CORS headers of its own.** The gateway's `globalcors` is the
  only CORS authority, and Spring Cloud Gateway ADDS a backend's response
  headers to its own — a second `Access-Control-Allow-Origin` makes the browser
  refuse the response. A new browser origin for loans goes in
  `CORS_ALLOWED_ORIGINS`, never back into loans — on staging in the host's own
  `cell.zw.local.env`, as the whole list (`deploy/k8s/README.md` §6, step 5).
- **The docs proxy segment must end in `-service`.** `SwaggerSecurityConfig`
  gates `/*-service/v3/api-docs`; a prefix like `/lending-docs` would publish the
  spec with no Basic login. Pinned by `GatewayRouteTableTest` and
  `SwaggerSecurityConfigTest`.
- **Deploys pin like the fleet**: loans' Release tags `sha-<full sha>` too
  (innbucks-loans #116), so `kubectl -n ticketing set image deployment/loans-service
  '*=ghcr.io/mpofuslim/loans-api:sha-<full sha>'`.
- **Prometheus scrapes it, and nothing alerts on it.** The `loans-service` job
  (`prometheus/prometheus.yml`) reads `/actuator/prometheus` on 8088 with the
  fleet's `X-Metrics-Token`, which the pod gets through its explicit
  `METRICS_SCRAPE_TOKEN` env entry. **On production that job is `up=0` by
  design** — the Service has no endpoints there — so loans is deliberately NOT
  in `ServiceDown`'s job regex, and no rule may key on `up{job="loans-service"}`
  while loans is staging-only; read its health on staging's `/targets` page.
  Adding it to `ServiceDown` belongs to the change that takes loans to
  production. The job reaches a cell only through `scripts/apply-monitoring.sh`
  (or the prometheus-config ConfigMap alone plus a Prometheus restart).

## External-service contract tests (WireMock)

**Every client that calls an external HTTP service (the
WhatsApp gateway, the InnBucks core adapter, etc.) MUST have a WireMock-driven
contract test that pins one assertion per response shape we've observed in
production.** This is the test that fails the build when an upstream service
quietly reshapes its envelope, so a regression surfaces at PR time instead of
at 2am in prod.

Canonical example: `user-service/src/test/.../client/SmsNotificationClientContractTest.java`.

Shape to follow:

- **Pure JUnit + WireMock, no `@SpringBootTest`** — keeps each case under a
  second and surgical to the wire contract. Construct the production
  `RestClient` / `Feign` client with the same shape its config bean produces,
  just pointed at WireMock's port.
- **One test per recorded response shape**: the happy 2xx, every distinct
  non-2xx error envelope you've actually seen, AND a connect-refused / fault
  case (point a separate client at a known-closed port; do not stop/restart
  the shared WireMock — the second start gets a different dynamic port and
  breaks other tests).
- **Verify the wire contract too**, not just the client behaviour. Use
  `wireMock.verify(postRequestedFor(...)
      .withRequestBody(matchingJsonPath("$.field", equalTo("value"))))`
  so a change in the OUTBOUND payload shape (renamed field, missing header)
  also fails the test.
- **Cover the client's guard rails**: blank inputs, null defaults that get
  auto-generated (e.g. our `TKT-SMS-<uuid>` reference auto-fill) must be
  asserted with `wireMock.verify(0, postRequestedFor(...))` so a regression
  that drops the guard and starts hitting the network shows up.
- Use the standalone classifier:
  `<dependency><groupId>org.wiremock</groupId><artifactId>wiremock-standalone</artifactId>...`
  — pulls a self-contained shaded jar so the test deps don't fight with the
  project's Jetty/Jackson versions.

## Upstream token caches are single-flight, never synchronized

**A client that caches an upstream access token refreshes it through its
module's `SingleFlightTokenCache` — never inside a `synchronized` method or
block.** The InnBucks notification API's `/auth/third-party` login was measured
at about 19 s; under `private synchronized String currentToken(boolean)` that
held the client's monitor for the whole login, so EVERY email/SMS sender in the
service waited behind it, including the ones holding a perfectly good token (and
it would pin a carrier thread if virtual threads were ever enabled).

- **The shape** (identical in InnRewards, market-place and innbucks-loans): a
  token before its `refreshAt` comes back from an `AtomicReference` with no
  lock; at most one login is in flight, as a `CompletableFuture` that a short
  `ReentrantLock` only STARTS or JOINS (the starter runs the login on its own
  thread); past `refreshAt` but before `expiresAt`, everyone except the starter
  keeps the current token; a caller with no usable token waits at most connect
  + read timeout + 2 s (`waitBound`) and then gets the client's own transient
  exception; a failed login reaches every waiter with the starter's exception
  type, caches nothing, and the next caller retries.
- **After a 401, call `refreshAfterRejection(theRefusedToken)`, never a bare
  force.** It logs in again only if the cached token is still the refused one,
  so N concurrent 401s cost ONE login; the refused token is dropped at once so
  nobody else is handed it.
- Sites: `EmailNotificationClient` (booking, user, payment), payment's
  `InnbucksApiClient`, and user-service's DTX `StagingClientServiceClient`.
  Staging's token is handed to the app, so its cache refreshes at TWO
  `refresh-margin`s before expiry and stops handing a token out at ONE — no
  caller ever gets one with less than the margin left. The `synchronized`
  blocks left in the `JwtUtil`s are one-time local key parsing, not network.
- Services share no code, so each module keeps its own copy of the class and
  its `SingleFlightTokenCacheTest`; change them together.

## Outbound HTTP clients are pooled

**Every outbound HTTP client in a service rides that service's ONE
`PooledHttpClient`** (`config/PooledHttpClient*` in user, booking, payment,
seat and event): an Apache HttpClient 5 classic client over a single
`PoolingHttpClientConnectionManager`. Before it, clients built their own
transport — `SimpleClientHttpRequestFactory`, a private JDK `HttpClient` per
client (which negotiates HTTP/2), Feign's default `HttpURLConnection` client —
with no pool limit and no lease timeout.

- **No per-call clients, no default factory.** Never `new
  SimpleClientHttpRequestFactory()`, `JdkClientHttpRequestFactory`,
  `HttpClient.newBuilder()`, `new RestTemplate()` or a bare
  `RestClient.builder()` in main code. A client takes `PooledHttpClient` and
  calls `requestFactory(connectMs, readMs)`: same pool, its own timeouts,
  applied per request. Both `RestClient.Builder` beans
  (`LoadBalancedRestClientConfig`) start on the pool with the defaults. The
  factory is never a bean: Spring's `destroy()` would close the shared client.
- **Keep a client's deliberate timeouts.** The `*-timeout-ms` keys still
  decide; `outbound-http.connect-timeout` / `read-timeout` (2s / 10s) only
  cover a client with none.
- **No automatic retries** (`disableAutomaticRetries`). HttpClient's default
  strategy re-sends some requests after an I/O error, and InnBucks code
  generation, ZimSwitch prepare-checkout and the EcoCash charge must never be
  sent twice. A client that wants retries has its own Resilience4j wrapper.
  Stale pooled connections are caught by `validate-after-inactivity` (2s) and
  the idle evictor (30s), not by a retry.
- **HTTP/1.1 only.** HttpClient 5 classic never negotiates HTTP/2, which is
  what broke the notification contract tests (`RST_STREAM`) when a client fell
  onto the JDK `HttpClient`. The payment partners (InnBucks, ZimSwitch,
  EcoCash) were on the JDK client and so MAY have spoken HTTP/2 over TLS; they
  now speak HTTP/1.1.
- **No redirects, no cookies, no compression.** A redirect re-sends
  `X-Api-Key` / `X-Internal-Token` / a bearer to whatever host `Location`
  names, so a 3xx comes back as a response. The client is shared across
  partners, so it keeps no cookie state, and it adds no `Accept-Encoding`.
- **A partner keeps the User-Agent it always saw.** Partner edges allow-list
  User-Agents (EcoCash, above). EcoCash keeps `Ticketize-Payments/1.0`; the
  InnBucks Merchant API and ZimSwitch keep the JDK client's
  `Java-http-client/<java.version>`; the notification API, WhatsApp gateway and
  DTX staging keep HttpURLConnection's `Java/<java.version>`
  (`PooledHttpClient.*_USER_AGENT`). In-cluster calls send HttpClient's default.
- **Feign rides the same client.** booking-service declares `feign-hc5`; Spring
  Cloud OpenFeign's own HC5 configuration backs off because
  `PooledHttpClientConfig` exposes the `CloseableHttpClient` and its connection
  manager as beans, so `FeignBlockingLoadBalancerClient` wraps
  `ApacheHttp5Client` over the shared pool. Feign's per-client
  `connect-timeout` / `read-timeout` still apply per request.
- **Proxy and TLS come from the system**, as before: `ProxySelector.getDefault()`
  and `DefaultClientTlsStrategy.createSystemDefault()` (`javax.net.ssl.*`).
  One exception, payment-service only: Paynow's hosts get the JVM's own cipher
  list, because HttpClient's default drops every CBC cipher and Paynow has no
  other kind (`TlsCiphersByHost`, the Paynow section).
  Lease (1s), connect, TLS handshake and response are all bounded; the
  handshake runs before any per-client timeout applies, so it is bounded by
  the pool-wide `read-timeout` (10s).
- **Pools fit the small cell:** `outbound-http.max-total` 50,
  `max-per-route` 20, both env-overridable (`OUTBOUND_HTTP_*`). Metrics:
  `httpcomponents_httpclient_pool_total_connections{state=leased|available}`,
  `..._total_pending`, `..._total_max`, all `{httpclient="outbound"}`. A
  sustained `pending > 0` means callers are queueing for a connection.
- The pool does not change the single-flight rule above: nothing locks around
  a call, and a login waits for a lease like any other request.
- Each module keeps its own copy of the three classes, `PooledHttpClientTest`
  (the wire policy) and `OutboundClientsArePooledTest` (every client is wired
  to the pool with its own timeouts); change them together. A new outbound
  client belongs in that module's `OutboundClientsArePooledTest`.

## Copied code is pinned by a shared contract (2026-12-09)

**Security code the fleet copies between services, instead of sharing (services
share no code, on purpose), is pinned to ONE versioned contract file per family,
committed byte for byte in ticketing-system AND InnRewards at
`fleet-contracts/` (repository root).** Owner's decision, 2026-12-09, no
ticket. Why: on 2026-12-08 loyalty's `RegistrationAssertionVerifier` lacked the
future-`iat` rule user-service's verifier had, and no test noticed. "Change them
together" in a comment is not a check; the contract is.

- **The families and their hashes** (SHA-256 of the file with every
  CR byte removed, so a CRLF checkout hashes the same):

  | File | Version | Cases | SHA-256 |
  |---|---|---|---|
  | `jwt-verification.json` | 2 (2026-12-17: one spelling) | 36 tokens + 8 PEM shapes | `4ca2b447ebaf3065f7789ab660ebf8712a93fef2d04da80a8d824e7081047a4c` |
  | `assertion-verifier.json` | 1 | 34 assertions + 8 PEM shapes, per profile | `42a46951a341619bf677dfd355e96054b0a5c2b705c7f294e2992e3e521e150a` |
  | `sms-text-sanitizer.json` | 1 | 26 input → output | `14f01b4b7265ed8292655135a082cb7d782bb6f40313cd74a893785659a1644f` |

- **The runners in this repo:** `security/JwtFleetContractTest` in booking,
  event, seat, user and payment (api-gateway verifies no token);
  `security/AssertionVerifierFleetContractTest` in user-service, profiles
  `federation` (`FederationAssertionVerifier`) and `support-portal`
  (`SupportPortalAssertionVerifier`); `util/SmsTextSanitizerFleetContractTest`
  in booking, user and payment; and
  `prometheus/alert-notifier/test_fleet_contract.py` for the Python twin
  `gsm_safe` (CI job `monitoring`). InnRewards runs the same three files against
  its `JwtUtil`, its `RegistrationAssertionVerifier` (profile `registration`)
  and its `SmsTextSanitizer`.
- **Drift the first run found, fixed in the same change (2026-12-09):**
  - `JwtUtil.isTokenValid` in booking, event, seat and user (and loyalty) let
    jjwt's `IllegalArgumentException` escape for an empty token, where payment's
    answered false. Every `JwtFilter` already answered that `Bearer ` with 401
    `INVALID_TOKEN` through its catch-all (and a WARN line); it now answers the
    same without the WARN.
  - `FederationAssertionVerifier` (and loyalty's verifier) accepted an assertion
    whose `exp` was at or before its `iat`; the support-portal verifier refused
    it. All three now refuse it ("exp is not after iat").
  - `gsm_safe` kept enclosing and spacing marks (Python's `combining()` is false
    for them), which then became spaces inside a word, where Java's `\p{M}`
    strips them. It now drops every Unicode mark category.
  - In InnRewards: `RegistrationAssertionVerifier` never tried its PREVIOUS key
    while a current one was set, so a key rotation was a cliff. It now tries
    current, then previous, like the federation verifier.
- **How a run works.** Each copy's test (`*FleetContractTest`) finds the file
  by walking up from the module directory to `fleet-contracts/`, fails unless its
  hash equals the test's `CONTRACT_SHA256` constant, then runs every case
  against that copy. JWT and assertion cases describe a token (algorithm, which
  key signs it, claims left out, times in seconds from now); the test builds it
  with keys generated at run time, so no key is committed. `accept` / `refuse`
  are exact: a refusal must be the copy's own clean "no" (`isTokenValid` false,
  the verifier's opaque refusal exception), and anything else escaping is a
  failure (`error <type>`). Only the small adapter at the top of each runner
  (how to build that copy) differs between runners; keep the rest identical.
- **Changing a rule** (a new check, a changed skew, a new accepted character):
  1. change EVERY copy in both repos;
  2. change the contract file: add or edit the case, bump `version`;
  3. put the new hash in every `CONTRACT_SHA256` of this repo (the failing
     test prints it), and open the same change in the other repo with the
     same file and the same hash;
  4. `diff -r` the two `fleet-contracts/` directories before merging either.
  A build here cannot see the other repo's file (both repos are private, and CI
  holds no token for the other), so the hash does not fail the other build by
  itself: it makes an edit deliberate (no silent change to a case), and makes
  "are both repos on the same contract" one grep for the hash. A CI job that
  checks out the other repo with a read-only token and diffs the directory would
  close that gap; it needs a secret, so it is not built.
- **Never change an expected outcome to match a copy.** A copy that fails a
  case is drift: fix the copy (or, if the case is wrong for the whole fleet,
  change it everywhere in the same pair of PRs, and say why).
- **Not in a contract, on purpose:** `jti` single use (each caller's own store),
  claims a single verifier adds (the support note's `name`, `role`, `email`).
  **Not yet pinned:** `SingleFlightTokenCache`, `PooledHttpClient` /
  `OutboundHttp`, `ClientIpResolver` / `ClientAddress` IP parsing (next
  candidates), and every copy in market-place and innbucks-loans, which hold
  their own `JwtUtil`, `SmsTextSanitizer` and `SingleFlightTokenCache` and need
  the same runner and the same files.
- **Keep contract files ASCII**: write a non-ASCII character as a `\uXXXX`
  escape, so an invisible no-break space or dash can never sit in a case
  unseen.

## Redis — `noeviction`, and every key carries a TTL

**The cell's one Redis runs `maxmemory-policy noeviction`
(`deploy/k8s/01-infra.yaml`, `docker-compose.yml`), and every key any service
writes — this repo, InnRewards' loyalty-service, market-place — MUST carry a
TTL, set in the SAME command or script as the write.** Both halves are the
design; neither works alone.

- **Why not an evicting policy.** It was `allkeys-lru`. This Redis holds
  session revocation (`auth:tokenver:*`, 7 d; `auth:revoked:*`, ≤ the 15-min
  access TTL), replay guards (`auth:federation:jti:*`), idempotency keys
  (`POST /bookings#…`, `POST /payments/…#…`, 24 h), seat holds (`seat:lock:*`)
  and the limiters. Under memory pressure LRU drops any of them, and every
  reader treats a missing key as "nothing recorded" — a revoked session is
  accepted again, a retried payment or booking runs twice, a replayed
  assertion is admitted. Silently: no error anywhere. **`volatile-*` is no
  better**, because those safety keys all HAVE TTLs (they must, to bound
  memory), so they are exactly volatile's candidates — and `volatile-ttl`
  evicts the shortest-lived first, i.e. the logout denylist and the replay
  guards. Do not "tune" the policy back to any of them.
- **What full memory does instead: writes fail with `-OOM`, reads keep
  working**, and every caller already handles a failed write as a Redis
  outage (measured on `redis:7`: `SET`, `SET NX`, and `EVAL` scripts whose first
  write grows memory are refused; `GET`, `DEL` succeed). By family: token-version
  publish → counted, `TokenVersionPublishFailing` (downstream fails open ≤ 15
  min, as in an outage — but already-published versions are never lost);
  logout denylist write → WARN, same bound; login / support / voucher-guess
  limiters and the gateway's fail-safe routes → per-replica fallback; the
  gateway's other routes → no limiter (by design, as in an outage);
  `/auth/exchange` jti guard → 503, no session; seat hold → the lock
  transaction rolls back (5xx, no seat held); booking `Idempotency-Key`
  reservation → 500 before the booking runs; the COMPLETED write after a
  request ran → best-effort (the caller gets its real response; a retry with
  that key runs again — a payment then meets the one-payment-per-order guard);
  loyalty's
  on-demand eligibility SETNX → check skipped, `USER_PENDING`. Memory drains
  on its own as TTLs lapse.
- **Every write sets its TTL atomically.** `SET … EX|PX`, `SET … NX EX`, or a
  Lua script that `PEXPIRE`s in the same call. **Never `INCR` then a separate
  `EXPIRE`**: a failure between the two leaves a key with no TTL, which under
  `noeviction` never leaves — and for a counter is a permanent lockout. That
  exact race was in `LoginRateLimiter` (`auth:rl:*`) and is now one script that
  sets the TTL whenever the key has none, healing old strays too. A hand-written
  ops `SET` (e.g. the `TokenVersionPublishFailing` runbook) takes a `PX` too.
- **Sizing: `maxmemory 256mb` in a 384 Mi container.** What can grow has a
  limit: the on-sale queues' places, up to about 110 MB ("The on-sale queue has
  a size"), and booking-service's idempotency keys, up to about 100 MB (~350
  bytes each; "An Idempotency-Key remembers its booking"). Both at their limits
  still fit. payment-service keeps its answers (~2 KB each for 24 h, signed-in
  callers only); everything else is a few MB (token versions ≈ password logins
  in 7 d × ~150 B; limiter buckets live seconds). Staging measured 1.45 MB used
  (peak 1.60 MB) on 2026-10-07. Grow it when `RedisMemoryHigh` says so. Keep
  `maxmemory` ≈ 2/3 of the container limit — the rest is AOF-rewrite
  copy-on-write, client buffers and fragmentation — and never raise `maxmemory`
  live past that, or the kernel OOM-kills the pod instead.
- **Watched** by `redis-exporter` (`deploy/k8s/monitoring/`, job `redis`) and
  the `redis` alert group: `RedisMemoryHigh` (75%) / `…Critical` (90%),
  `RedisRefusingWrites` (`-OOM` seen), `RedisEvictingKeys` /
  `RedisEvictionPolicyDrift` (must never fire under `noeviction`),
  `RedisKeysWithoutTtl` (`keys − expires > 0` for an hour — the rule above,
  enforced), `RedisDown`, `RedisExporterDown`.
- **Every service bounds its wait for Redis** (`spring.data.redis.timeout`
  500 ms, `connect-timeout` 1 s; `REDIS_COMMAND_TIMEOUT` /
  `REDIS_CONNECT_TIMEOUT` move all six). The gateway, user- and seat-service
  had it; booking, event and payment waited Lettuce's default 60 s until
  2026-12-25, and `JwtFilter` asks Redis twice per signed-in request. Each
  service's `RedisTimeoutConfigTest` pins it, and a new service that uses Redis
  sets it too. The two session checks log one line per failure, never a stack
  trace.
  - **A write that times out may still be applied.** Redis runs it after we
    stopped waiting, so "timed out" is never "not stored". booking-service
    has the two places where that matters: remembering a key's booking
    (`IdempotencyFilter.put`) leaves the key alone on a timeout and releases
    it only on a real refusal, so a retry never books twice; and a
    queue join with no answer gives the place back (`QueueStore.leave`), so
    the number can join again. A new write whose caller acts on failure
    decides this on purpose.
- **Changing the args restarts `redis-0`.** It has `appendonly yes` on a PVC,
  so a restart replays the AOF and loses no keys, but for its few seconds
  every caller is on its outage path. The policy itself is live-switchable —
  `CONFIG SET maxmemory-policy noeviction` — and `maxmemory` too (within the
  limit); neither survives a restart unless the manifest says the same
  (`CONFIG REWRITE` does not work: Redis runs with no config file).

## An Idempotency-Key remembers its booking, never the answer (booking-service)

**`POST /bookings` and `POST /bookings/box-office` (`KEYED_POST_PATHS`) take an
`Idempotency-Key` of 1 to 64 `[A-Za-z0-9_-]` (else 400
`IDEMPOTENCY_KEY_INVALID`). What stays under it is the confirmation number of
the booking it made: a retry is answered with that booking as it is now, and
makes nothing.** Until 2026-12-26 the whole answer was kept, QR images and all
(review batch 3, no ticket: owner decision). The keys live in the one Redis every
service shares (`noeviction`: once it is full, every write in the cell fails), so
an entry is about 350 bytes now, whatever the booking holds.

- **How it runs** (`IdempotencyFilter`, `KeyedRequest`). The first request
  reserves its key and runs; the controller says which booking it made
  (`KeyedRequest.made`) and the filter keeps that before the answer leaves. A
  retry goes on to the controller, whose FIRST step is
  `KeyedRequest.madeEarlier`: it answers with that booking through the mapping
  the first answer used (`BookingService.createdBooking`,
  `BoxOfficeService.soldEarlier`), the tickets in the request's order. Same
  code, message and fields; only `updatedAt`, and what has happened to the
  booking since (paid, cancelled), can differ. While the first request still
  runs, a second is 409 `REQUEST_IN_PROGRESS`; a request that made no booking
  gives its key back, so a retry runs.
- **Another path that takes a key** goes in `KEYED_POST_PATHS`, says which
  booking it made, and answers `madeEarlier` before it checks anything. Its
  answer must be rebuildable from what is stored: never keep an answer in Redis.
- **Scope (TIC-172).** A signed-in caller is scoped by the session's subject (or
  account); a guest by `X-Real-IP` (a literal, IPv6 by its /64), and a guest
  with no readable `X-Real-IP` just runs. Never scope a guest by
  `X-Forwarded-For` or the remote address (the gateway strips the first and is
  the second), and never put callers into a shared fallback scope.
- **How long, and how many.** A signed-in caller's key is remembered for 24
  hours, up to `app.idempotency.day-budget-bytes`
  (`BOOKING_IDEMPOTENCY_DAY_BUDGET_BYTES`, 32 MiB, about 100,000 bookings) a day
  in all; past that for as long as a guest's, counted on
  `booking.idempotency.day_budget_full`. A guest's (TIC-183) is remembered for
  `guest-ttl-seconds` (`BOOKING_IDEMPOTENCY_GUEST_TTL_SECONDS`, 900), all such
  keys together up to `guest-budget-bytes`
  (`BOOKING_IDEMPOTENCY_GUEST_BUDGET_BYTES`, 16 MiB, about 50,000 bookings) in
  that time; past that the booking still runs and answers normally, and only
  its key is not remembered
  (`booking.idempotency.guest_not_cached{reason=budget}`). What is live is at
  most twice each budget.
- **The charge** is the key's length plus `ENTRY_BYTES` (256;
  `IdempotencyRedisIT` compares it with what Redis reports), claimed BEFORE the
  write by one Lua script: `INCRBY`, `PEXPIRE` (two windows) when the counter
  has no TTL, `DECRBY` back when over. Settings below 60 s or 1 MiB refuse to
  start the service.
- **Nothing here fails a booking that was made.** A refused write gives the key
  back (a retry runs again and meets the per-phone rules); one that got no answer
  in time leaves it alone, because it may still land.
- **Deploy and rollback.** Entries the previous image wrote are still answered
  (`IdempotencyEntry.Completed`; it can go a day after the deploy). The previous
  image answers a key this one remembered with 409 `REQUEST_IN_PROGRESS` for as
  long as it lives: never a second booking.
- Pinned by `RetriedBookingPostgresIT` (the same request twice as a guest, a
  customer, an organizer and a sales agent, cash and online: one booking, equal
  answers), `IdempotencyFilterTest`, `IdempotencyRedisIT` and both stores' tests.

## A stranger's cancel notices are capped per recipient (booking-service, TIC-187)

**One email address, and one phone number, get at most 3 notices a day about an
UNPAID hold being cancelled (a lapsed hold a payment was started on, or a
customer cancel), whoever booked.** Owner's go, 2026-12-16 (bot-attack review
item 11). Booking takes the email and phone as typed, and starting a payment (an
InnBucks code is free) makes the 33-minute lapse send the notice by email and
SMS, so anyone could aim our messages at a stranger at our SMS cost.

- **Where:** `BookingCancelledNotificationListener`, through
  `NoticeRecipientBudget.trySpend` on each side apart. A refund
  (`availabilityReleased`), a voided cash sale and an organizer's cancellation or
  postponement refund are NEVER capped: they are about money the person paid.
  Ticket delivery is untouched.
- **The counter:** `notice:cancel:<first 32 hex of SHA-256 of channel:value>`
  (email lower-cased, phone digits only), one Lua script that `INCR`s and sets
  the window's TTL when the key has none. No recipient sits in a key name.
- **Fails open:** a Redis that cannot answer sends the notice, as before the cap
  (`booking.cancel_notice.budget_unavailable`). A skipped notice is counted on
  `booking.cancel_notice.capped{channel=email|phone}`, both registered at 0. The
  cancellation itself is never affected.
- **Settings:** `app.notices.cancel-per-recipient.max` (`BOOKING_CANCEL_NOTICES_PER_RECIPIENT`,
  3) and `.window` (`BOOKING_CANCEL_NOTICES_WINDOW`, 24h); under 1 or 1 minute
  refuses to start the service.
- **Not built, item 10 of the same review:** O'mari codes guessed against
  another wallet. O'mari cancels an attempt after 5 wrong codes, so it is
  O'mari's own control.
- Pinned by `CancelNoticeRecipientCapTest` and `NoticeRecipientBudgetRedisIT`.

## payment-service's Idempotency-Key cache is bounded (TIC-169)

**`IdempotencyFilter` caches a response only for a SIGNED-IN caller on one of
three paths (`POST /payments`, `/payments/shop-checkout`, `/payments/innbucks`),
under a key that names the caller.** It used to cache any mutating request
that carried the header, on every path, for 24 hours, with the key taken as
sent. The partner webhooks (`/payments/paynow/result`,
`/payments/ecocash/notify`) answer 200 to anyone, so an anonymous caller
could write one Redis entry per request with a key of any size and fill the
cell's Redis (256 MB, `noeviction`), after which every write in the cell
fails. And with no caller in the key, one caller's key could replay another
caller's stored response.

- **A new cached path is added to `CACHED_PATHS`**, never by widening the
  filter. A path anyone can call without a session must never be cached.
- **The key must be 1 to 64 of `[A-Za-z0-9_-]`** (`KEY_SHAPE`), else 400
  `idempotency_key_invalid`, before anything is read, run or stored.
- **The cache key is `METHOD path#c<24 hex>#key`**: the hex is a SHA-256 of the
  session's subject, so no email or phone sits in a Redis key name.
- **An anonymous `POST /payments` is not cached**: the one-payment-per-order
  guard already makes a repeat answer the open attempt.
- Residual, stated: a signed-in caller can still write one entry per request
  (about 2 KB, 24 h), bounded by the gateway's IP-keyed payment write limit.
- Pinned by `IdempotencyFilterTest`.

## X-Correlation-Id is kept only when it is short and plain (FC-95)

**Every `CorrelationIdFilter` (user, booking, event, seat, payment) and the
gateway's `CorrelationIdWebFilter` keep the caller's `X-Correlation-Id` only when
it is 1 to 64 of `[A-Za-z0-9._:-]` (a UUID or a W3C trace id fits); anything
else is replaced by a fresh UUID (`acceptOrMint`).** It was taken as sent, and
user-service and payment-service write it into their audit chain's
`correlation_id` (64 characters): a longer value failed the audit insert, and
because most audits are best-effort the request went on with no audit row (a
failed login, a payment code generated). payment-service also stores it on the
payment row, and every service prints it in each log line and echoes it back.

- Both `AuditService`s also cut the value to 64 before sealing the row, as a
  backstop. A new column that stores it must be at least 64 wide.
- Pinned by each module's `CorrelationIdShapeTest` and both
  `AuditServiceTest`s.

## The node clock: chronyd must run, and it is watched

**Every pod reads the node's clock, and nothing in the fleet corrects for it
being wrong.** On 2026-10-30 production's chronyd had been stopped since Jul 22
(a clean `systemctl stop`, no reboot since). The clock had drifted 63 s slow,
and 2FA allows one 30 s step either side, so every staff sign-in was refused.
user-service logged `Failed MFA attempt` for every account, and nothing alerted.

- **2FA failing for everyone at once is a clock question first.** Run
  `timedatectl | grep synchronized` on the host before reading any code.
- **chronyd runs on every host**, synced to Amazon Time Sync
  (`169.254.169.123`). Never stop it.
- **Watched by** the `node-clock` DaemonSet (`deploy/k8s/monitoring/`:
  node-exporter with only its timex and meminfo collectors, no host network,
  PID or mounts, every capability dropped; meminfo feeds the `node` group, see
  "Alerts reach a person") and the `clock` alert group:
  - `NodeClockNotSynchronised`: the kernel's own sync flag. With the daemon
    stopped the kernel only declares the clock unsynchronised once its error
    bound passes 16 s, so this fires about 10 hours later. At 0.4 s of drift a
    day that is months before 2FA breaks.
  - `NodeClockOffsetHigh`: more than 1 s off while synchronised.
  - `NodeClockUnmonitored`: no clock series at all.
- Prometheus finds the pods by DNS through the headless `node-clock` Service
  (`dns_sd_configs`), one target per node, with no Kubernetes API access. The
  runbook is `prometheus/slo.md#nodeclocknotsynchronised`.

## Alerts reach a person: the alert-notifier (2026-11-17)

**Every Alertmanager route ends at the `alert-notifier` pod, which sends
through the InnBucks notification API: an SMS for every `page` alert to the
numbers in its Secret (production only), and an email for every alert.**
Until 2026-11-17 the receivers pointed at `http://alert-sink:9099`, a
placeholder nothing served: on both hosts every alert was dropped (staging
logged 288 failed notifications in a day), which is why nobody heard about the
event-service outage or the clock drift.

- **Its own pod, never an endpoint in a service.** A service that crashed or
  ran out of memory cannot report it. The notifier depends on Alertmanager in
  the cell and the notification API outside it, nothing else. It is
  `prometheus/alert-notifier/alert_notifier.py`, standard-library Python on
  the official `python` image, mounted from a ConfigMap: no build, no image of
  ours. The fleet's rules still hold in it: the notification API's SMS
  character whitelist (`gsm_safe`, the twin of `SmsTextSanitizer`; change them
  together), one SMS segment (160), references of at most 46 characters, no
  redirects followed, no proxy, a token cache where a caller holding a valid
  token never waits for a login, and a 401 that logs in once and replays once.
- **Who is told lives in the `alert-notifier` Secret, never in the repo**:
  `sms_to`, `email_to`, `env_label` and the `webhook_token` Alertmanager
  presents (`credentials_file`). `scripts/apply-monitoring.sh` writes it from
  `ALERT_SMS_TO` / `ALERT_EMAIL_TO` / `ALERT_ENV_LABEL` (unset keeps the stored
  value, `''` clears it, numbers must be E.164) and generates the token once.
  The pod reads the four `BANK_API_*` keys one by one, never `envFrom`.
- **Not ready = it cannot deliver** (no credentials, no token, nobody to
  tell); Alertmanager then logs `Notify for alerts failed`. It answers 502
  when nothing reached the gateway, so Alertmanager retries; 200 when at least
  one message did.
- **Alerts that text:** every `severity: page` rule, again every hour while
  firing (`repeat_interval: 1h`). Two added with it:
  - `ServiceCrashLooping`: `process_start_time_seconds` moved twice in 30
    minutes. A deploy, `set env` or `rollout restart` moves it once and never
    fires it. `ServiceRestartsUnmonitored` (email) fires if a running service
    stops reporting the series.
  - `NodeMemoryLow` (under 15% `MemAvailable` for 10 min) and
    `NodeMemoryCritical` (under 5% for 2 min, which inhibits the first), from
    the node-clock exporter's meminfo collector; `NodeMemoryUnmonitored`
    (email) when the series is missing.
- **CI job `monitoring`** checks both configs, runs `promtool test rules
  prometheus/alerts.test.yaml` (each texting alert fires when it should, and
  one deploy never pages) and the notifier's tests. A new texting alert gets a
  case there.
- **Silences live in Alertmanager's memory (`emptyDir`)**: re-running
  `apply-monitoring.sh` restarts it and clears them.
- **Not covered, stated:** everything here runs on the server it watches. If
  the server itself stops or the node runs out of memory entirely, nothing
  texts. That needs a watcher outside the server (an AWS alarm on the EC2
  status check and a health check of the public URL), not built yet.

## Backups, disk and Postgres are watched (2026-12-09)

**Every host runs `scripts/backup-postgres.sh` from cron each night, and three
alert groups say when the backup, the disk or Postgres itself is in trouble.**
Found 2026-12-09: neither host had ever run a backup (no cron job, no log),
production's disk was 84% full of old container images, and the alert-notifier
(previous section) had been merged on 2026-11-17 but never applied on either
host, so every alert since then reached nobody. Owner applied it the same day.

- **The backup.** The cron line (header of the script) must set
  `PATH=/usr/local/bin:...` (cron's default has no kubectl) and log under the
  user's home, not `/var/log`. Until an S3 bucket exists, hosts run
  `ALLOW_LOCAL_ONLY=1`, which is a same-disk copy only: not a backup against
  losing the server. The script sets `umask 077` (the dump is every customer's
  data) and, after a success, writes `innbucks_backup_last_success_timestamp_seconds`,
  `_last_size_bytes` and `_last_offbox` into the `backup-status` ConfigMap.
- **How Prometheus sees it.** The node-clock DaemonSet mounts that ConfigMap
  (optional) and reads it with node-exporter's textfile collector. No host
  mount: a ConfigMap needs no ownership or SELinux setup on the box.
  `apply-monitoring.sh` never writes `backup-status`; only the script does.
- **Alerts (`backup` group, email):** `BackupStale` (no success for 26 h) and
  `BackupNeverRecorded` (no series for 26 h). Off-box status is recorded but
  not alerted until S3 exists.
- **The disk.** node-clock's filesystem collector reads the pod's own `/`, an
  overlay whose statfs reports the node's root disk (measured on staging to the
  byte), so it needs no host mount either. Only `/` is kept. `NodeDiskFilling`
  (under 20% free for 15 min, email), `NodeDiskCritical` (under 10% for 5 min,
  text; inhibits the first), `NodeDiskUnmonitored`. Cleanup steps are in
  `prometheus/slo.md#nodediskfilling`: prune unused images
  (`k3s crictl rmi --prune`) and cap the journal at 500 MB.
- **Postgres.** `postgres-exporter` (`prometheuscommunity/postgres-exporter`,
  pinned) connects with the cell superuser and holds one connection, which the
  10 reserved in `PostgresConnectionBudgetTest` cover (it has no `DB_URL`, so
  the test does not count it). `PostgresDown` (`pg_up == 0` for 2 min, text)
  exists because every service keeps answering Prometheus while Postgres is
  down, so `ServiceDown` stays quiet. Probes are TCP, never a query, so a down
  Postgres never restarts the exporter.
- **Staging sends no alerts** (owner, 2026-12-09): its notifier has no
  recipients, so it is not ready and delivers nothing.
- **Deploy:** `git pull` on the host, then `./scripts/apply-monitoring.sh` with
  no `ALERT_*` variables (keeps the stored recipients). Restarts Prometheus,
  Alertmanager, the notifier and node-clock; no service restarts. Then add the
  cron line and run the script once by hand.
- Pinned by the disk, Postgres and backup cases in `prometheus/alerts.test.yaml`
  (CI job `monitoring`).

## Floods are alerted, not only limited (TIC-185)

**The `floods` alert group (`prometheus/alerts.yaml`) says when someone is
hammering the platform rather than breaking it: a flood of requests at the
gateway, of bookings, of business sign-ups, of payment prompts, or of the
messages we send.** Found in the bot-attack review (2026-12-16, batch 3): every
limit TIC-183 and TIC-184 put in place refuses quietly, so a bot running just
under them for hours (costing SMS money, filling holds, prompting strangers'
phones) reached nobody.

- **Two new counters, both registered at 0:**
  - `notification.messages{channel=sms|whatsapp|email, outcome=sent|failed}`
    in booking, user and payment (`config/OutboundMessageMetrics`, one copy
    per service; change them together). Counted at the public send methods
    of `EmailNotificationClient` (email and SMS, SES or the notification API)
    and `WhatsAppNotificationClient`, through `OutboundMessageMetrics.around`:
    `sent` when the send returns, `failed` when it throws (and the exception
    is rethrown unchanged). The SMS clients delegate to
    `EmailNotificationClient.sendSms`, so an SMS counts once. Injected by an
    optional setter, so a client built by hand in a test needs no bean. **A
    new send method on either client goes through `around`.**
  - `booking.expiry.expired` and `booking.expiry.places_released` (places
    given back) from the expiry sweep, counted after each hold's own
    transaction commits, so a rolled-back cancel counts nothing.
- **The alerts (email unless said):** `GatewayRateLimitedSpike` (gateway 429s
  > 2/s for 10 min), `GatewayRequestFlood` (> 150 req/s, 10 min),
  `BookingCreationFlood` (> 1 booking/s, box office sales included, 15 min),
  `BookingLimitsRefusing` (unpaid-per-number, ticket-limit and admission
  refusals > 0.2/s),
  `OnSaleQueueFull` (a buyer told `QUEUE_FULL` in the last 10 minutes),
  `UnpaidHoldsLapsing` (> 500 places released in an hour), `RegistrationFlood`
  (`/auth/register` and its phone code > 0.1/s), `PaymentPromptFlood`
  (EcoCash charges plus OneMoney/O'mari starts > 0.5/s), `PromptCapRefusing`
  (`number_limited` > 0.05/s), `OutboundMessageFlood` (> 1 message/s per
  channel, 15 min) and **`OutboundSmsFlood` (> 5 SMS/s for 10 min, texts)**,
  which inhibits the SMS line of `OutboundMessageFlood`. Paynow cards prompt no
  phone and are left out of the prompt alerts.
- **The thresholds are first settings, not measurements.** Production has no
  baseline yet: read a week of the series and tune them in one PR. A planned
  big on-sale is **silenced** in Alertmanager for its window, never handled by
  raising the threshold for everyone.
- **Runbooks:** `prometheus/slo.md#floods` (find the addresses in nginx's
  access log, block or rate-limit them at Cloudflare) and one entry per alert,
  with the queries for the phones behind a booking or prompt flood and the
  levers (queue, per-buyer limit, pause sales).
- **Deploy:** booking, user and payment images (any order; nothing else
  changes in them), then `git pull` and `./scripts/apply-monitoring.sh` with no
  `ALERT_*` variables on each host. Rollback: the previous images (the alerts
  then read no data and stay quiet) and the previous alert files.
- Pinned by each service's `OutboundMessageMetricsTest`,
  `BookingExpirationServiceTest` (counted after commit, nothing on rollback)
  and the flood cases in `prometheus/alerts.test.yaml` (an SMS flood texts,
  ordinary volume never fires, the limit and prompt sums, Paynow cards
  excluded).

## The abuse controls are alerted (2026-12-16)

**The `abuse-controls` alert group (`prometheus/alerts.yaml`) emails when one of
the limits or holds added in the bot-abuse review moves.** No ticket (owner
decision, 2026-12-16: the bot-abuse batches run without tickets). The loyalty
limits ship in WATCH mode, so these counters are the only place anyone learns
what enforcing a check would refuse.

- **The alerts, all `severity: ticket`:**
  - `LoyaltyIssuanceLimitCrossed`: any `loyalty_issuance_limit_total` increase
    in an hour, one alert per `check` and `outcome` (InnRewards V81).
  - `LoyaltyTransferValueLimitCrossed`: the same for
    `loyalty_transfer_value_limit_total` (`per_transfer`, `per_window`).
  - `LoyaltyPhoneHeldAutomatically`: the velocity rule held a phone in the last
    30 minutes (`loyalty_phone_hold_total{action="placed",kind="automatic"}`,
    InnRewards V82). A manual hold never fires it.
  - `ShopCheckoutPhoneProofRefused`: payment-service refused shop-checkout
    spends `PHONE_NOT_PROVEN` for 15 minutes
    (`payment_phone_proof_refused_total`).
  - `PhoneSignOutNotEnforced`: loyalty-service could not write a phone's
    sign-out cutoff (`loyalty_session_access_revocation_total{outcome=~"failed|unavailable"}`),
    or payment-service could not read one
    (`payment_loyalty_session_revocation_total{outcome="unavailable"}`).
  - `PosKeyExchangeBudgetCrossed`: a POS key passed its exchange budget in the
    last hour (`user_pos_key_exchange_budget_total{outcome=~"would_refuse|refused"}`,
    2026-12-17).
  - **Batch 4 (2026-12-17), the InnRewards counters of batches 2 and 3**
    (names and labels read from loyalty-service: `CustomerMessageGuard`,
    `AsyncConfig`, `VoucherService`, `LookupBudget`, `QrLimits`):
    `LoyaltyMessagesSuppressed` (more than 10 an hour of one `reason`/`kind`
    of `loyalty_message_suppressed_total`, for 30 minutes),
    `LoyaltyMessageBudgetUnavailable` (`loyalty_message_budget_unavailable_total`
    for 10 minutes), **`LoyaltyVoucherCodeDropped` (a PAGE: any
    `loyalty_notify_rejected_total{executor="voucher_delivery"}` in 10
    minutes, a voucher whose holder never got the code)**,
    `LoyaltyLegacyVoucherSignatureAccepted` (`loyalty_voucher_legacy_signature_total{outcome="accepted"}`
    in every 6 hours for a whole day: the burst right after a deploy, before the
    re-sign job finishes, never fires it), `LoyaltyLookupLimitCrossed`
    (`would_refuse`/`refused` of `loyalty_lookup_limit_total` for 15 minutes),
    `LoyaltyQrLimitCrossed` (`loyalty_qr_limit_total{check="live"}` for 15
    minutes; TTL clamps refuse nothing and are left out), `LoyaltyQrGuessing`
    (`loyalty_qr_consume_miss_total{outcome="not_recorded"}` for 15 minutes) and
    `LoyaltyLookupBudgetUnavailable` (`loyalty_lookup_budget_unavailable_total`
    or the `unchecked` QR misses, for 10 minutes). Whether the dropped-code
    alert should text is the owner's call; it pages until then.
  - **InnRewards batches 4 and 6 (2026-12-18)** (names, labels and meter types
    read from loyalty-service: `GlobalExceptionHandler`, `ExportGate`,
    `LoyaltyMetrics`, `VoucherOrderLimits`, `RefusalEvidenceBudget`,
    `KillSwitches`, `ProductionInterlocks`, `VoucherActionLimits`,
    `RefusalMetrics`, `IssuanceTopJob`). Tickets: `LoyaltyLockWaitsRefused`
    (more than 5 `loyalty_db_lock_refused_total` in 5 minutes),
    `LoyaltyExportFailed` (an export cut short, 30 minutes),
    `LoyaltySweepPageFailed` (a failed sweep page, 1 hour),
    `LoyaltySweepBacklog` (a sweep capped in three hourly runs in a row; one
    capped catch-up run never fires), `LoyaltyVoucherOrderLimitCrossed` and
    `LoyaltyVoucherRefusalFlood` (15 minutes), `LoyaltyKillSwitchWouldRefuse`
    (a partner using a closed tenant, merchant or shop for 30 minutes),
    `LoyaltyRuntimeSwitchOff` (`loyalty_kill_switch_off` for 24 hours),
    `LoyaltyStagingFeatureOnProduction` (`loyalty_production_test_feature` for
    an hour), `LoyaltyVoucherActionLimitCrossed`,
    `LoyaltyVoucherActionLimitUnavailable`, `LoyaltyPaidVouchersRevoked` (more
    than 5 an hour), `LoyaltyRefusalsHigh` (more than 200 of one 403/429 code in
    10 minutes), `LoyaltyTopIssuersStale` (no refresh for 15 minutes; never
    refreshed, i.e. the job off, stays quiet), `LoyaltyStaffVoucherGuessLock`,
    `LoyaltyPresenceCodeLocked`. **Pages:** `LoyaltyTopIssuerHigh` (rank 1 of
    the last hour above a quarter of the default DAILY budget: 5,000,000
    points for a merchant, 500,000 for a shop; the id joined in with
    `* on(scope, window, rank) group_left(id)`; a host that raises its budgets
    raises these too), `LoyaltyVoucherGuessLockWave` (more than 20 guess
    lockouts in 15 minutes) and `LoyaltySessionReuse` (more than 2
    `reuse_detected` in 10 minutes, the twin of user-service's
    `RefreshTokenReuse`). **No alert on the voucher order purge**:
    its counter is `loyalty_retention_purged_rows_total` (Micrometer adds the
    `rows` unit) and only moves when there is something to delete, so a flat
    line cannot tell a stopped job from a quiet cell; it needs a last-run gauge
    in loyalty-service first (`slo.md` says how to check by hand).
- **Every series is registered at 0** in its service, so `increase()` sees the
  first event (one exception: `loyalty_http_refused_total` registers only
  `403 FORBIDDEN` at 0, which its threshold of 200 does not need). The
  annotations carry no `$value`, so the promtool tests compare them exactly;
  `LoyaltyTopIssuerHigh`'s summary carries the points (`humanize`), pinned the
  same way. An all-zero case pins that none of the batch 4 and 6 alerts fires
  on series at 0.
- **Whether a wave of automatic holds should text** (a page) is the owner's
  call; it is a ticket until then.
- **Runbooks:** `prometheus/slo.md#abuse-controls` and one entry per alert,
  with the queries to find the poster, wallet or phone behind it.
- **Deploy:** `git pull` and `./scripts/apply-monitoring.sh` with no `ALERT_*`
  variables on each host (restarts Prometheus, Alertmanager, the notifier and
  node-clock; no service restarts). The alerts read no data until the
  services that count them run builds with the counters. Staging delivers no
  alerts.
- Pinned by the abuse-controls cases in `prometheus/alerts.test.yaml` (CI job
  `monitoring`).

## Swagger response examples

**Every endpoint you add or modify MUST have meaningful `@ApiResponses` with
`@ExampleObject` bodies — never leave the default springdoc placeholder
(`additionalProp1/2/3: string`) for clients to read.**

Concretely:

- Document the success response (200/201) AND the realistic failure shapes
  (typically 400, 401/403, 404) for every endpoint.
- Each `@ExampleObject` body must use the project's standard `ApiResult`
  envelope: `{ "code": "...", "message": "...", "data": ... }`. Match the
  shape of `ApiResult.ok` / `ApiResult.created` / `ApiResult.error`.
- **Cross-endpoint consistency on the same controller**: if `POST /foo`
  creates an entity, the `GET /foo` and `GET /foo/{id}` examples should
  show records that look like what the POST returned — same IDs, same
  field values. A reader should be able to run the POSTs in order and
  see exactly those records appear in the GETs.
- Failure bodies must use real messages thrown by the service code, not
  placeholders. Grep for the exception's `message` text to confirm.
- Look at `MerchantController` and `ShopController` (loyalty-service) and
  `ShopStaffController` (user-service) for the canonical shape — copy
  that style for new controllers.

## Roles are DATA, permissions are CODE (user-service V35)

**An operator creates roles at runtime (`POST /admin/roles`); permissions are a
fixed vocabulary defined in `PermissionCatalog.java` and can only be added by a
code change.** That asymmetry is the whole design, not an unfinished half of it:

- A permission is real only because a `@PreAuthorize` names it. One invented at
  runtime would be a string nothing consults — exactly the inert-label trap
  `PRODUCT_OFFICER` sat in for months ("no `@PreAuthorize` names them, so a
  holder is authorized for exactly what a role-less account is"). So there is
  **no `POST /admin/permissions`, deliberately** — don't add one.
- A role is just a named bundle of permissions that already exist and are
  already enforced, so composing one is useful the instant it is saved.

Concretely, when you add a permission: add the constant to `PermissionCatalog`
as `entry(code, description, Scope)` — **the `Scope` (`PLATFORM` / `TENANT`) is a
required argument, there is no default** — use it in the `@PreAuthorize`, and
**grant it to the built-in roles that should hold it in a migration**.
`PermissionCatalogInitializer` upserts the catalog into the `permissions` table
at boot, so the permission itself needs no migration — only the grants do. **But
the initializer runs AFTER Flyway**, so a migration that grants a code the table
may not hold yet (any code added since V35 — the device-security ones, for
example) must `INSERT INTO permissions … ON CONFLICT DO NOTHING` first, or the
`role_permissions` foreign key fails the migration (V43 does this). The catalog
listing is `GET /admin/roles/permissions` (it lives under `/admin/roles` so one
gateway route covers the feature). **Never enumerate permissions for
`SUPER_ADMIN`**: it holds the `*` wildcard, which `PermissionResolver` expands
against the live catalog at token-mint time. Enumerating would silently lock the
platform owner out of every endpoint added afterwards, presenting as a
mysterious 403 that reads like a bug in the new endpoint.

Other load-bearing details:

- **`User.roles` is `Set<String>`, not the `User.Role` enum.** The enum survives
  as a constants holder for the built-ins (V35's nine plus V43's three), so code says
  `Role.SUPER_ADMIN.name()` rather than a literal and a typo fails the build.
  `user_roles.role` was always `VARCHAR(255)` with no CHECK (V3; V22 dropped a
  stray one), so this needed no migration. Don't add a role constant to the enum
  for a new operator-facing role — create it through the API. Add one only when
  this service's code must name it.
- **`UserAdminService.setRoles` validates names against the `roles` table, and
  that check is load-bearing.** It did not need to exist before: Jackson's enum
  binding used to 400 an unknown name before the controller ran. Now nothing
  upstream does, so without it `EVENT_ORGANISER` would persist happily and
  present as a user who authenticates fine and is refused everywhere.
- **Migrating a check from `hasRole` to `hasAuthority` is NOT behaviour-neutral
  on its own** — this is the trap that red-lined the first CI run of #542.
  Tokens already in users' browsers carry `roles` but no `perms` claim, so the
  moment a migrated build rolls out, every logged-in admin 403s on every
  migrated endpoint until their session turns over. `JwtFilter.permissionsFor`
  is the bridge: when `perms` is absent it re-derives permissions from the roles
  claim through the same `PermissionResolver`, so it grants no more than a fresh
  token would and stops firing as sessions turn over. **Keep it until every
  service is migrated and no pre-`perms` token can still be in flight.**
  `JwtFilterPermissionBackfillTest` fails if it is removed.
- **A test authenticating as `@WithMockUser(roles = "SUPER_ADMIN")` models a
  caller that can no longer exist** — the role with no permissions is exactly
  the in-flight-token shape above. Use `@WithSuperAdmin`, whose factory reads
  `PermissionCatalog.concrete()` so it cannot drift when a permission is added.
- **Roles and permissions become authorities in different namespaces** —
  `ROLE_<UPPER_SNAKE>` vs the bare, lowercase, colon-namespaced permission code.
  They cannot collide, and `PermissionResolverTest` pins that. Both are granted
  by `JwtFilter` because the `hasRole` → `hasAuthority` migration runs one
  service at a time.
- **Only user-service's own checks are migrated.** booking/event/seat still use
  `hasRole`, so a custom role grants nothing there yet. Worse and more subtle:
  `ShopStaffService` keeps **service-layer** built-in-role guards, so a custom
  role holding `shop-admins:write` passes `@PreAuthorize` and is then refused
  inside the service. Those handlers derive the caller's merchant/shop scope
  from the role, so making them role-agnostic is a design change, not a rename.
  The site carries a NOTE.
- Deleting a role any account still holds is refused (409), and built-ins can
  never be deleted or renamed — code references them by literal name, so a
  rename would stop matching silently rather than fail loudly. Their permissions
  *are* editable; that is the supported way to change what a built-in can do.
- `ROLE_CREATED` / `ROLE_PERMISSIONS_CHANGED` / `ROLE_DELETED` — and
  `USER_ROLES_CHANGED` — go through the tamper-evident audit chain, because "who
  could do what, when" is no longer answerable from the code once roles are data.
  **They are REQUIRED audits** (`AuditService.recordRequired`, V43's PR): if the
  row cannot be written the change is refused with `503 audit_unavailable` and
  rolls back. The row is written in the change's OWN transaction (2026-12-25), so
  the two commit together or not at all. The call stays the transaction's LAST
  statement: it locks the chain head until the commit (section "Payments under
  flood", TIC-184). Every other audit stays best-effort (a login is never broken
  by the audit path); every failure of either kind moves
  `security.audit.write_failed{mode}` (alert `AuditWriteFailed`).

### No escalation: nobody hands out more than they hold (user-service V43)

**Before this, `users:roles:write` could put any role on anyone — the caller
included — and `roles:write` could add any code to any role, including one the
caller held.** The endpoint permission said who may administer roles; nothing
bounded what they could hand out. `RoleGrantGuard` now does, and every rule
reads the caller's **LIVE** authority (their current roles through
`PermissionResolver`), never the token's `perms` — a token minted before a
release that added a code would otherwise refuse the platform owner a code they
hold. A caller that does not resolve to an active account is refused every
grant and every target check outright — including a role or account carrying no
permission, where "holds everything it holds" would be vacuously true.

- **Scope is code.** `PLATFORM` = acts across every business (`users:*`,
  `roles:*`, `service-requests:*`, `organizations:read`, `device-security:*`, and
  every future `staff:*` / `support-*`); `TENANT` = inside the caller's own
  business (`shop-*`). **A code the catalog does not define
  classifies as PLATFORM** (fails closed) — a stale `role_permissions` row can
  never be what lets a role out of the staff rules. `PermissionCatalogScopeTest`.
- **Codes reserved to the wildcard** (`PermissionCatalog.WILDCARD_RESERVED`):
  `roles:write`, `users:roles:write`, `staff:read`, `staff:create`, `staff:manage`,
  `organizations:manage`. **Never grantable through the API — to any role, custom
  or built-in, even by SUPER_ADMIN** (400 `permission_not_assignable`, reason
  `reserved_to_super_admin`). SUPER_ADMIN holds them through `*`; only a reviewed
  migration could grant one to a built-in, and none does. A role an earlier
  release let hold one keeps it (the pre-deploy query flags them), and removing
  codes is never refused on authority or reserved-code grounds (a role must still
  keep at least one code — that is validation). **Such a legacy role can be put
  on an account by SUPER_ADMIN only** (400 `role_not_assignable`,
  `reserved_to_super_admin`) — otherwise its holders could spread `roles:write` /
  `users:roles:write` through `PUT /admin/users/{id}/roles`. A new code that
  hands out authority itself belongs in this set.
- **A staff role** (`StaffRoles`) is one whose name is in `StaffRoles.NAMED`
  (`SUPER_ADMIN`, `PRODUCT_OFFICER`, `PRODUCT_MANAGER`, `CALL_CENTER_AGENT`,
  `CALL_CENTER_SUPERVISOR`, `FRAUD_DESK`), or that holds `*`, or any PLATFORM
  code. The NAME half exists because booking and event grant cross-organizer
  access by role name, so a NAMED role is staff even with its permissions
  emptied; the permission half because a custom role is staff by what it can do.
  The V35 business built-ins are not staff. `StaffRoleClassificationTest`.
- **The rules:** adding a code to a role (create or edit) needs the caller to
  hold it (`exceeds_your_authority`); adding a role to an account needs the
  caller to hold everything it grants, and a NAMED role also needs the caller to
  hold that role or `*` (400 `role_not_assignable`, `data.roles` = name → reason);
  **removing** a role from an account, **deactivating a staff-role holder**, and
  **resetting anyone's 2FA** need the caller to hold everything the target holds
  AND every NAMED role it holds, or `*` (403 `target_not_manageable`, `reason:
  exceeds_your_authority`). **The NAME half is load-bearing on both sides**:
  `PRODUCT_MANAGER` resolves to one read-only code here while its authority is
  its name in event and booking, so comparing codes alone let a custom role that
  covered that one code strip, switch off or reset the 2FA of a product manager
  it could never have appointed. Business accounts are not gated on deactivation
  — their authority reaches one business. Only ADDED roles/codes are checked;
  what an account or role already holds is not.
- **Every SUPER_ADMIN holds `*` — the seeded owner and its deputies alike
  (V52)** — so these rules cannot tell them apart. What stops a deputy acting on
  another SUPER_ADMIN is the explicit SUPER_ADMIN-target refusal in every admin
  writer, and promotion/demotion is owner-only through `PlatformOwnerGuard` (see
  "More than one SUPER_ADMIN" below).
- **The two sides are compared differently, on purpose.** The caller's
  authority is what their roles EFFECTIVELY grant (a stale code grants them
  nothing); what they hand out or act against is read as STORED, so a stale code
  on a role or account counts as one the caller lacks and only `*` covers it.
  Dropping unknown codes before the comparison would have been the one place an
  unknown code failed open.
- **Removing a PLATFORM code from a role signs every holder out at once** — one
  atomic `UPDATE users … WHERE id IN (SELECT user_id FROM user_roles WHERE role =
  :name) RETURNING …` through `TokenVersionBumper.bumpAllHolding` (still the one
  writer of `token_version`), the new versions published after commit through
  ONE synchronization, as pipelined `EVAL`s 500 per round trip
  (`TokenVersionPublisher.publishAll`) — never one synchronous Redis call per
  holder on the request thread. **It is sized by the ROLE's holders**: a PLATFORM
  or stale code removed from `MERCHANT_ADMIN` signs every business out at once.
  Above 500 holders it logs a WARN and counts `user.tokenver.bulk_bump.large`.
  **Removing only TENANT codes does not bump**: the change reaches holders at
  their next refresh (≤ 15 minutes), so trimming MERCHANT_ADMIN's shop codes does
  not sign every business out. Adding codes never bumps (and `perms: []` tokens
  pick an addition up on their next request).
- **Reserved role names:** `ADMIN` (never a platform role — V3 rewrote it to
  SUPER_ADMIN, nothing names it), a bare `CALL_CENTER`, and any `CALL_CENTRE…`
  spelling are refused by `POST /admin/roles` (400). The spelling is `CALL_CENTER`
  fleet-wide.
- **The customer-support built-ins (V43):** `CALL_CENTER_AGENT` and
  `CALL_CENTER_SUPERVISOR` hold `device-security:read` + `:manage`; `FRAUD_DESK`
  (an add-on, held with one of them) holds `:read` + `:fraud`. **V43 FAILS rather
  than adopt** a same-named `roles` row or orphan `user_roles` string — adopting
  would merge an operator's grants into an undeletable built-in and hand
  device-security authority to unchecked holders, at once for `perms: []`
  tokens. A later grant migration must follow the same rule and only target
  these built-ins. **Never add `CALL_CENTER_*` to booking/event
  `PLATFORM_STAFF_ROLES`, and never name a support role in a `hasRole()`**:
  support reaches customer data only through user-service endpoints that check a
  permission.
- **Support permissions enforced OUTSIDE user-service (V47).**
  - **The codes:**
    - `marketplace-support:read|manage|supervise`;
    - `loyalty-support:read|manage|supervise`;
    - `customer-messages:send`.
  - **Where they are checked:**
    - marketplace-service (`/marketplace/support/**`) and loyalty-service (`/loyalty/support/**`) read the token's `perms` claim and gate on `hasAuthority`.
    - Nothing in user-service checks them. They live in `PermissionCatalog` only because it is the fleet's one vocabulary, and `role_permissions` can reference nothing else.
    - "Support reaches customer data only through endpoints that check a permission" now covers those two services too. They still never name a support role in a `hasRole()`.
  - **The grants:**
    - AGENT: `read` + `manage` for both products, plus `customer-messages:send`.
    - SUPERVISOR: the agent's grants plus both `supervise` codes.
    - FRAUD_DESK: nothing new (it is an add-on).
    - SUPER_ADMIN: all of them through `*`.
  - **Marketplace dispute DECISIONS stay with SUPER_ADMIN/finance** (owner's call, 2026-09-30). Resolving a dispute as REFUND records a transfer reference, i.e. asserts money already left. So V43's "dispute decisions" for the supervisor does not reach marketplace until a decide-then-pay step exists.
  - **A new code grants nothing until the other service ships its endpoint.** A grant is also picked up only at the agent's next sign-in or refresh: a grant does not bump `tokenVersion`.
  - **Deploy order:** either repo can deploy first. The support endpoints simply 403 until tokens carry the codes.
- **Read-only platform access, enforced outside user-service too:**
  `loyalty-reports:read` and `marketplace-reports:read` (PLATFORM). Each lets a
  holder read its product as SUPER_ADMIN sees it, through GET endpoints only,
  never a voucher or collection code, payout details or a single customer's
  record. loyalty-service and marketplace-service enforce them; user-service
  only defines them. No built-in role is granted them: they exist for a custom
  role (e.g. `DEV_READONLY`, for developers), next to `PRODUCT_OFFICER`, which
  is booking's and event's read-only reader. Like any PLATFORM code, the role
  that holds them is a staff role.
- **InnRewards voucher fees are InnBucks' to set: `loyalty-fees:manage`
  (PLATFORM, owner decision 2026-11-12).**
  - It sets a tenant's default issue and redemption fees and any merchant's
    own. loyalty-service enforces it; user-service only defines it.
  - Merchants no longer set their own fees, because fees are what they pay
    InnBucks.
  - It is **not** wildcard-reserved, so a finance role that is not SUPER_ADMIN
    can hold it. SUPER_ADMIN holds it through `*`. No built-in role is granted
    it.
  - Loyalty also accepts the SUPER_ADMIN role itself, so either repo can deploy
    first.
- **Staff reset their password by EMAIL only.** `PasswordResetService` makes both
  phone steps no-ops (the generic 200 / "Invalid or expired code") for any
  staff-role holder — a phone on a staff account is a takeover path.
- **Every session-issuing response carries `permissions`** (the list exactly as
  minted into `perms`, wildcard expanded) — login, 2FA step, refresh,
  organization switch, exchange, enrolment-complete. Gate console screens on it,
  not on role names. `AuthResponsePermissionsFieldTest`.
- `ShopStaffService`'s service-layer built-in-role guards are deliberately
  untouched by any of this.

## More than one SUPER_ADMIN — the seeded owner promotes (user-service V52)

**Owner decisions (2026-10-21): there may be more than one SUPER_ADMIN; ONLY the
seeded platform owner promotes an account to SUPER_ADMIN or demotes one; NOBODY
touches the owner.** A second SUPER_ADMIN (a "deputy") is the same role name
holding the same `*` wildcard (expanded at mint by `PermissionResolver`), so
loyalty, booking, event, seat and marketplace, which check the name, recognise it
with no change outside user-service. A deputy can do everything the owner can
except promote or demote.

- **Who the owner is lives on its row, never in a request.** `users.platform_owner`
  (V52), a partial unique index (`uq_users_platform_owner … WHERE platform_owner`)
  so at most one row is TRUE. The entity maps it `insertable = false, updatable =
  false` with no setter; the ONE writer is `UserRepository.markPlatformOwner`
  (stamps only when no other row holds it, never clears), called only by
  `DataInitializer` on the row it seeds or adopts. `PlatformOwnerWriterSitesTest`
  pins all of it. Never answer "is this the owner" by comparing an email with
  `BOOTSTRAP_ADMIN_EMAIL` (configuration, rotatable) or from a token claim (a
  deputy's token is identical).
- **V52's backfill** stamps the one account holding SUPER_ADMIN and **FAILS** when
  more than one does — which is the owner is an operator's decision. Remove
  SUPER_ADMIN from the others in `user_roles`, deploy, and let the owner promote
  them again. A database with none stamps nobody. `PlatformOwnerMigrationPostgresIT`.
- **`DataInitializer` refuses to seed or adopt** at `BOOTSTRAP_ADMIN_EMAIL` when
  ANOTHER row is already the owner (ERROR + `BOOTSTRAP_ADMIN_SEED_REFUSED`, boot
  continues): rotating the address must not mint a SUPER_ADMIN the owner never
  promoted. Point it back at the owner's address.
- **`PlatformOwnerGuard.requireOwner`** is the one owner check: the caller's LIVE
  row has `platform_owner`, is `active` and still holds SUPER_ADMIN, else `403
  platform_owner_only` (recorded as `STAFF_GRANT_REFUSED`).
- **Endpoints** (`AdminSuperAdminController`, `/admin/super-admins`, on the
  existing `user-admin-route` — no gateway change; all `hasRole('SUPER_ADMIN')`):
  - `GET` — every SUPER_ADMIN, owner first; any SUPER_ADMIN may read it.
  - `POST /{userId}` — promote, owner only. The target must be active, approved,
    staff-eligible (`StaffEligibility`: staff domain, email proven, invite
    accepted), hold only staff roles and belong to no business — else `409
    super_admin_target_ineligible`, `data.reason` one of `account_inactive`,
    `not_approved`, `off_domain`, `unverified`, `no_profile`,
    `holds_non_staff_roles`, `organization_member`
    (`StaffEligibility.superAdminPromotionBlocker`) — not already SUPER_ADMIN (`409
    already_super_admin`), and have MFA enrolled (`409 mfa_not_enrolled`: a
    SUPER_ADMIN without a second factor must never exist). A merchant, organizer or
    customer account can never be promoted; the person gets a staff account first.
    Other roles are kept.
  - `DELETE /{userId}` — demote, owner only. Never the owner, the caller included
    (`403 target_not_manageable`, `reason: platform_owner`); a non-SUPER_ADMIN is
    `409 not_super_admin`. Other roles kept; an account left with none stays
    active and authorizes nothing. Demotion does NOT deactivate — to switch the
    person off too, demote then `POST /admin/staff/{id}/deactivate`.
- **Shape of both changes** (`SuperAdminService`): owner check →
  `lockAllByNameIn([SUPER_ADMIN])` → `lockById(target)` (roles, then users — the
  grant order `setRoles` and `setPermissions` use) → checks → role change → flush
  → `AccountSessionRevoker.signOutEverywhere` (atomic bump through
  `TokenVersionBumper`, published after commit; every refresh family revoked;
  device trust and live reset codes cleared; never deactivated) → REQUIRED audit
  `SUPER_ADMIN_PROMOTED` / `SUPER_ADMIN_DEMOTED` (actor = owner, target = the
  account) as the LAST statement (`503 audit_unavailable` rolls it all back).
  Promotion clears device trust too, so the deputy's first SUPER_ADMIN session
  passes a fresh second factor.
- **Every other admin writer still refuses EVERY SUPER_ADMIN target, deputies
  included**, which is what keeps deputies off each other and off the owner:
  `setRoles` (also still refuses GRANTING SUPER_ADMIN — promotion is only the
  owner's endpoint, since every SUPER_ADMIN holds `users:roles:write`),
  `setActive`, reset-temp-password, `MfaService.adminReset`, the
  `StaffAccountService` lifecycle, registration rejection and the support
  console. Don't relax any of them to "the owner only": RoleGrantGuard cannot help
  here, because a deputy holds `*` and so "holds everything the target holds".
  `StaffAccountService` create still refuses SUPER_ADMIN (`reserved`): a deputy is
  promoted from an existing account, never created as one.
- **Minting is unchanged:** `StaffMintFilter`, `StaffEligibility` and
  `PermissionResolver` key on the role, so a deputy is exempt from the
  staff-eligibility enforce mode and gets the wildcard exactly like the owner
  (`StaffMintFilterTest.deputySuperAdminExempt`). `AdminUserOrder` lists every
  SUPER_ADMIN holder first. Pinned end to end by `SuperAdminDeputiesDispatchTest`.

## Team members are retired: gate staff are scanners (user-service V55)

**Owner's decision (2026-11-05): an organizer's "team members" are gone.** They
were `TEAM_MEMBER` accounts (an email, a temporary password, a shared-device
scanner app), treated as system users with their own 2FA carve-out. Gate staff
now do exactly the same job (scan, look a booking up, read their own scans)
as super-app scanners (next section): a phone number and a name the organizer
adds in the portal, no account, no email, no 2FA. The organizer is the only
person who signs in to the portal.

- **Deleted:** `/event-organizer/team-members/**` (now a tombstone,
  `RetiredTeamMembersController`, answering `410 use_scanner_invite` with
  `data.scannerPath` for any signed-in caller and any method), the internal
  `/users/internal/team-members/**` (booking's can-scan and event's
  assigned-events lookups, removed in those services in the same change),
  `TeamMemberService`, the `User.Role.TEAM_MEMBER` constant, the
  `MfaPolicy.gateOperatorExempt` carve-out, the `organizerUuid` claim for team
  members, `team-members:*` from `PermissionCatalog`, and every `TEAM_MEMBER`
  branch in booking-service and event-service.
- **V55** refuses to run while any account holds `TEAM_MEMBER`. Staging and
  production each had two (test or never used, none had scanned); their role
  was removed by hand before the deploy and the accounts were kept. Those
  accounts now hold no role and still hold their phone numbers, so
  `/auth/exchange` refuses those numbers (`not_a_customer`) until an operator
  clears `users.phone_number` on the old account. Then it
  deletes the three `team-members:*` permissions (the FK cascade takes every
  grant: they were `EVENT_ORGANIZER`'s only codes, so organizers now mint
  `permissions: []`) and the `TEAM_MEMBER` roles row. A code removed from the
  catalog MUST leave `role_permissions` in a migration: an undefined code
  classifies as PLATFORM and would make `EVENT_ORGANIZER` a staff role.
- **Kept as history:** `team_member_event_assignment`,
  `users.created_by_organizer_uuid` (an `ON DELETE RESTRICT` FK, which is why
  registration rejection still answers `team_members`), and audit rows of type
  `TEAM_MEMBER_DISABLED` (the type is text).
- **`TEAM_MEMBER` is now an unknown role.** `setRoles` refuses it like any
  name not in `roles`; a stray string on a restored row is an ordinary system
  role for `MfaPolicy` (no exemption for anyone). Don't bring the role or a
  role-name 2FA carve-out back.
- **The refresh MFA guard stays.** `UserAdminService.setRoles` bumps
  `tokenVersion` but does not revoke the refresh row, and `/auth/refresh`
  re-reads the LIVE user, so an account with no second factor (a CUSTOMER)
  widened to a role that mandates one would otherwise mint privileged access
  tokens for the life of the refresh chain. `AuthService.refresh` refuses that
  shape: **403 `mfa_enrollment_required`**, audit `AUTH_REFRESH_MFA_REQUIRED`,
  family NOT revoked (the FE routes to a full login, which lands on forced
  enrolment). It also closes the dodge of `MfaService.adminReset`'s "must
  re-enrol on next login" by refreshing instead.

## Super-app gate scanners are phone numbers, not accounts (event-service V14)

**An organizer adds a scanner by phone number and name
(`POST /event-organizer/scanners`). The person behind the number accepts in the
super app (`POST /events/gate/invites/{id}/accept`), which binds the row to the
account that accepted, and only that account then scans.** The retired
scanner-app `TEAM_MEMBER` (user-service) could not serve the super app: it
created an account on the number, one per number, with one organizer per account. A
super-app user already has an account on their number, so creating one was
refused, and an account created first made `/auth/exchange` refuse the number
(`not_a_customer`).

- **Where it lives.** `event_scanners` and `event_scanner_assignments` in
  event-service, beside the events. The ownership check and the clash rule are
  then one local transaction on live event times, with no remote call. The
  gateway's `event-organizer-scanners-route` sends `/event-organizer/scanners/**`
  to event-service, ahead of user-service's `/event-organizer/**`
  (`GatewayRouteTableTest`).
- **Gate staff are scanners only (owner decision, 2026-11-05, replacing the
  2026-10-30 one that kept the shared-device login).** Team members were
  retired by V55 (section above). A scanner does what a team member did, in
  the InnBucks app, with no account, email or 2FA of its own.
- **A number is never on two events whose times overlap, under any organizer
  (owner decision, 2026-10-30).** Organizers may run overlapping events; one
  scanner may not be at both, even two of the same organizer's.
  - Checked whenever a row starts counting: assign, enable, reinvite
    (`countClashes` / `countClashesOnReturn`).
  - The check runs after `lockAllByPhoneNumber` (`FOR UPDATE` on every row of
    the number, in id order), in the same transaction, so two organizers
    assigning one number at once queue (`EventScannerPostgresIT`, 10 rounds).
  - Windows are half-open. Ended and deleted events never clash. Another
    organizer's switched-off or declined row doesn't count, but a row's own
    events always do.
  - It is NOT re-checked when an organizer moves their own event: one
    organizer's schedule change is never blocked by another's staffing.
  - The refusal (`409 scanner_schedule_clash`) names neither the other event
    nor its organizer.
- **Nothing says whether a number has an InnBucks account.** Every new scanner
  is `INVITED`. The organizer only ever sees the name they typed.
  - Status is derived from `disabled_at` > `declined_at` > `accepted_at`, never
    stored.
  - `chk_event_scanners_accept_binds_account` keeps `accepted_at` and
    `account_user_uuid` together. Leaving (decline on an accepted team) clears
    both, so a recycled number's new owner inherits nothing.
  - At most `events.scanners.max-per-organizer` (500) per organizer: each one
    puts an invite in a stranger's app.
- **The person is messaged once per invite (event-service V20, owner's go
  2026-11-05).** Until then nothing was sent, and the first two scanners an
  organizer assigned never knew they had an invite.
  - **When:** the first assignment of an `INVITED` scanner, an invite-again of
    a decliner, or a switch-on of an `INVITED` scanner. The message names the
    event, and a scanner is added before any event is assigned, so adding
    alone sends nothing.
  - **Once:** `event_scanners.invite_notified_at` is claimed by one
    conditional UPDATE (`claimInviteNotice`: NULL, and not accepted, declined
    or switched off), so two assignments at once send one message
    (`EventScannerPostgresIT`). Invite-again clears it.
  - **After the commit:** assign, reinvite and enable run their write in a
    `TransactionTemplate` phase, then read the organizer's name and call
    user-service with no transaction open. A failed send never fails the
    assignment, and a rolled-back one messages nobody.
  - **user-service owns the words** (`POST /users/internal/scanner-invites`,
    `ScannerInviteNotifier`): event-service sends only the number, the
    organizer's business name, the event title and the scanner id, so the
    shared internal token can never put a caller's own sentence or link in
    front of a stranger. Both names are flattened to one line and capped.
    WhatsApp first, SMS when WhatsApp fails; counted on
    `user.scanner_invite.message{outcome=whatsapp|sms|failed}`.
  - The organizer is never told whether the message arrived, so the add still
    says nothing about whether the number has an account.
- **The super-app endpoints take the phone and the account from the session,
  never from a request.** `JwtFilter` stashes the token's `phoneNumber` claim.
  - `GET /events/gate` is matched `authenticated()` BEFORE the
    `GET /events/**` permitAll in `SecurityConfig`, like `/events/inactive`.
  - Pinned through a real minted JWT by `ScannerEndpointsSecurityTest`.
- **booking-service asks before every scan:** `GET /events/internal/scanner-access`
  (X-Internal-Token, covered by the `/events/internal/*` permitAll and
  event-internal-deny). It returns allowed only for an accepted, switched-on
  scanner assigned to the event, on that event's organizer's team. It is read
  live, so a removal bites at the next scan.
- **InnBucks staff can manage an organizer's GATE SCANNERS (event-service
  V23, owner's go 2026-11-13).** SUPER_ADMIN and PRODUCT_MANAGER, never
  PRODUCT_OFFICER (read-only), may add a scanner, assign or unassign it,
  switch it off and on, and invite it again, on the same endpoints with an
  optional `organizerUuid` (`ScannerService.TeamEditor`).
  - **Adding needs the organizer named** (400 `organizer_required`), and that
    id must own a live event (404 `organizer_not_found`): a team under an id
    with no events could never be assigned to anything.
  - **On a member's own actions** the member's organizer is used; a named
    organizer that is not the member's is the same 404 as an unknown id.
  - **A member who sells is the organizer's alone**: staff adding with
    `canSell`, or acting on a row with `canSell`, is 403
    `sales_agent_organizer_only`. Roles, sales events and portal access stay
    EVENT_ORGANIZER only. A sales agent carries commission and cash
    obligations the organizer must decide.
  - **The organizer sees it** as `addedByInnBucks: true`
    (`event_scanners.added_by_staff`, set once at the add). No message is sent
    to the organizer. `created_by` / `assigned_by` hold the staff email.
  - An organizer naming another organizer is 403 in the controller, before
    the service.
- **Scanning with a super-app token** is booking-service V30 (below).

## Gate scanners sign in to the Organizer app with an SMS code (user-service V57)

**A gate scanner signs in to the Ticketize Organizer app with their phone
number and an SMS code (`POST /auth/gate/code`, then `POST /auth/gate/sign-in`),
and gets a session that can only scan.** Owner's go (2026-11-14), for scanners
who cannot use the Super app at the gate. It is not the customer OTP
(`/auth/otp/*`): that mints a CUSTOMER session, which books tickets and, for a
sales agent, sells them for cash, and an SMS code proves a phone and nothing
else.

- **The session carries ONLY the `GATE_SCANNER` role**: no permissions, no
  services, no scope claims, no names, no email, and never `mustChangePassword`
  (booking-service refuses a token carrying it before the scan). It keeps the
  phone, the account's `userUuid` and its token version. Minted at the one mint
  site (`AuthService.buildResponse(..., gateOnly)`, through
  `issueGateScannerToken`).
- **The scope rides the refresh row** (`refresh_tokens.gate_only`, V57), like
  `phone_proof`: `/auth/refresh` re-derives the claims from the live user, so it
  must stay on the row. A gate family is also `phone_proof`, so the refresh MFA
  guard skips it and an organization switch is refused.
- **Confined in each service, keyed on the role** (`GateSessionScope` /
  `GateSession`, 403 `gate_session_only`, checked in each JwtFilter before
  anything else):
  - booking-service: `POST /tickets/scan`, `POST /tickets/lookup`,
    `GET /scans/me`, `GET /scans/me/stats`. `TicketScanService.isSuperAppScanner`
    treats it as a phone-proved scanner, so authority is event-service's live
    `scanner-access` answer at every scan, exactly as for a Super app scanner.
  - event-service: `GET /events/gate`, accepting or declining an invite, and the
    public event reads; never `/event-organizer/**` or `GET /events/sales`.
  - user-service: nothing. Above all not `/auth/devices` (an SMS code must never
    list or remove the number's app phones). `/auth/change-password` and
    `/auth/mfa/disable` read their own bearer, so they refuse it themselves.
    `/auth/refresh` and `/auth/logout` work.
  - A new endpoint is closed to a gate session until it is added to the scope.
- **`GATE_SCANNER` is reserved**: `POST /admin/roles` refuses it, and V57 FAILS
  if a role or an account already holds it (checked before anything changes).
  So a token with it is always a gate session.
- **A code goes only to a number on a gate team.** user-service asks
  event-service `POST /events/internal/team-phone` (internal trio: controller
  token, exact POST permitAll, `event-internal-deny`; the number in the body),
  with no transaction open: a live scan row (scanning on, not switched off, not
  declined) under any organizer. **The answer is the same 200 for every number,
  and the number's quota is spent either way** (`OtpService.countGateSignInRequest`),
  so neither the answer nor a 429 says whether a number is on a team (the cell's
  SMS ceiling too since 2026-12-17: the count reads it, `OtpCellCeiling.peek`).
  No answer from event-service is 503 for everyone. Residuals, stated: a
  request that sends a code takes as long as the SMS, and an SMS outage makes
  only a team number's request a 502 (the background send forgot-password and
  the business code use would close both; not done for the gate, whose
  Postgres ITs pin the synchronous send).
- **The code is its own** (`gate-sign-in:<phone>`, 5 minutes, 3 per 10 minutes,
  3 wrong tries void it), so no other code can open a gate session and this one
  opens nothing else. A wrong, expired or never-sent code is one 400
  `code_invalid` (never 401: there is no session for an interceptor to refresh).
- **The account**: the session names the InnBucks account on the number,
  whatever it holds, because an accepted invite binds to that account and
  booking asks about it at every scan; an invite accepted in either app works in
  both. A number with no account gets a tier-1 customer account, shaped as
  `/auth/exchange` creates one. A deactivated account is the same `code_invalid`.
- **Gateway: `auth-gate-route`** (POST, the two exact paths, IP-keyed,
  fail-safe, before `auth-otp-route`). Its burst (`AUTH_GATE_RATE_LIMIT_*`,
  2/s, burst 60) is sized for the Organizer app's one server-side proxy address,
  which every scanner's request comes from; the per-number quota is the real
  limit.
- **Switch:** `auth.gate-sign-in.enabled` (`AUTH_GATE_SIGN_IN_ENABLED`, default
  true); false = 404 on both.
- Metrics: `user.gate_sign_in.code{outcome=sent|not_on_team|unavailable}`,
  `user.gate_sign_in.sign_in{outcome=signed_in|rejected}`. Audit
  `AUTH_GATE_SIGN_IN_SUCCESS` / `_REJECTED`; a wrong code writes no row since
  2026-12-17 (counted on `security.audit.skipped{endpoint=gate_sign_in}`), a
  deactivated account still does.
- **Known, pre-existing:** `/auth/logout` with a gate session signs the account
  out everywhere, the Super app included (it does that for every session).
- **Deploy order:** event-service, booking-service, user-service, api-gateway.

## Sales agents sell for an organizer (event-service V21, user-service V56, booking-service V36)

**An organizer invites a sales agent to sell tickets on their behalf, for cash
or online, from the InnBucks app and from the Foundry portal.** Owner decisions
(2026-11-06): the name is "Sales agent"; the organizer assigns the events; an
optional ticket cap per agent per event; a commission % per agent per event,
default 0, on what the buyer paid, paid by the organizer separately; no promo
codes for agents; voids stay the organizer's; cash handovers are recorded.

- **An agent is a row on the event team** (`event_scanners`, the V14 scanner
  rows): `can_scan` / `can_sell` (V21; existing rows are scan-only). One invite
  in the app covers both jobs. Selling events live in `event_sales_assignments`
  (cap, commission) and have NO overlap rule: an outlet sells for several events
  at once. A sell-only row's scan assignments count for nothing.
- **Authority is one live question, on every sale, from either surface**:
  booking-service asks `GET /events/internal/seller-access` with the SESSION's
  `userUuid` (never a request value), no transaction open, never cached, and
  fails closed (503 `TRY_AGAIN`). Switching an agent off, removing Sell or
  unassigning stops their next sale at once; past sales stay under their name.
- **One account, two sign-ins.** The app is the agent's ordinary CUSTOMER
  phone-proof session. The portal needs email + password + 2FA on the SAME
  account: the organizer sends a portal invite (`PUT .../portal-access`), the
  person opens the email link, proves the phone with a code
  (`/auth/sales-agent-invite/{inspect,phone-code,accept}`, gateway
  `auth-sales-agent-invite-route`), and sets their own password. The organizer
  never sets or sees it. Both the token (email) and the code (phone) are
  required, which is what stops an organizer attaching a login to a stranger's
  number. Accept refuses staff-profiled, SUPER_ADMIN, inactive and shop-staff
  accounts (`account_not_eligible`), another email on the account
  (`email_mismatch`) and a reserved InnBucks domain. **Those refusals come
  only after the code**: the organizer chose the invite's email, so may hold
  the link, and phone-code (link checked, code sent, nothing else) and a
  wrong code at accept answer the same whatever the number holds (the
  scanner rule). Don't move an account check back in front of the code.
  **An InnBucks staff member
  can be an agent through their PERSONAL account** (personal phone and email),
  never through the staff login.
- **`SALES_AGENT` grants nothing.** It is a business built-in
  (`StaffRoles.BUSINESS_BUILT_INS`, never staff) whose only job is to make
  `MfaPolicy` force 2FA on the portal; phone-proof app sessions are still
  scoped to CUSTOMER. Never give it a permission or name it in a `hasRole` as
  authority: selling is the live team check. Accepting on an existing account
  is treated like a password reset (sessions ended, `PASSWORD_CHANGED` alert).
  **Residual, pre-existing:** every Foundry password sign-in revokes all the
  account's refresh families, the app's included, so an agent who signs in to
  the portal is signed out of the app until it exchanges again.
  An agent can still add a business to their account ("One account for the
  app and the business"): `isCustomerOnly` takes CUSTOMER plus SALES_AGENT,
  and an agent's portal email is never moved by it (409 `email_mismatch`,
  after the code).
- **A sale is a box-office sale** (`POST /bookings/box-office`, now open to
  `EVENT_ORGANIZER`, `SALES_AGENT`, `CUSTOMER`): the event's organizer keeps
  today's path; anyone else goes through `seller-access` (403
  `NOT_A_SALES_AGENT`). `paymentMethod` CASH (confirmed at once, rail `CASH`) or
  ONLINE (PENDING; the buyer pays through `POST /payments`; the per-number unpaid
  limit applies). An agent's promo code is 400 `PROMO_CODE_NOT_ALLOWED` before
  anything else.
- **The cap is exact because of one more lock, taken FIRST**:
  `pg_advisory_xact_lock` per (agent, event), then the category stock locks in
  `StockLedger` order. Nothing else takes the agent lock, so no cycle. Counted:
  tickets of the agent's non-CANCELLED bookings for the event, so a void or an
  expired hold frees room. A resurrected ONLINE sale can end above the cap by
  that booking, as for tiers and promo codes.
- **Commission** = `totalAmount × percent / 100`, HALF_UP, stamped when the
  booking is CONFIRMED (cash at once, online at the payment's confirm, a
  resurrect included); voided and cancelled sales earn nothing in every report.
- **An agent never holds an entry credential.** A seller's answer never carries
  the buyer's `viewToken` (once paid it opens every QR), and an agent's answer
  masks every ticket number and drops the QR
  (`BoxOfficeService.withoutEntryCredentials`).
  `my-sales` shows the buyer's name and a masked phone, never ticket numbers.
  An online sale's screen follows `GET /payments/{transactionId}` or `my-sales`.
  Their own sign-in opens no sale either: it is the buyer's by its phone,
  whatever email was typed on it ("A booking is the caller's own only on the
  phone they proved").
- **Nor through the messages we send (TIC-173, owner's go 2026-12-08).** The
  agent types every contact on the sale, so nothing proves an email or a
  guest's phone is the buyer's. On a booking with `sold_by_agent_id` set,
  `TicketDeliveryService.soldByAgent`: the receipt email shows ticket numbers
  masked and no booking-page link; a guest's email has no ticket number and no
  ticket link; guest phones are ignored and every QR goes to the buyer's
  phone, to forward. A phone is the one contact an agent cannot copy
  unnoticed. Before this, an agent who typed their own email got every ticket
  of the sale while the buyer, holding the QRs, noticed nothing. The
  organizer's own box office and online bookings are unchanged. Applies to the
  resend too (same `deliver`). Pinned by the `agentSale_*` cases in
  `TicketDeliveryServiceTest`.
- **Nor an id that opens a ticket page.** No id opens the tickets of an agent's
  sale, whatever a cell's `BOOKINGS_ID_LINKS` says (`IdLinkPolicy.opensTickets`,
  owner's go 2026-12-26, no ticket). Its pages and QR images by booking or item
  id are the unknown id's 404; `GET /bookings/public/{id}` still says how the
  sale stands, with no `ticketNumber` or `qrCode`, as on an unpaid booking.
  - The agent keeps an online sale's id, because `POST /payments` takes it, and
    no link we ever sent for an agent's sale is keyed by an id (agents came
    after V31). So a cell may have agents on while its id links are open.
  - An agent's answer still has no `items[].bookingItemId`, a cash sale's `id`
    is null, and `my-sales` gives `bookingId` only on a PENDING online sale;
    agents key sales by `confirmationNumber`. Don't add a booking or item id
    back to anything an agent reads.
  - Booking-service alone, no migration; rollback is a clean `set image`.
    Pinned by `IdLinkPolicyTest`, `TicketRenderingServiceTest`,
    `BookingLinkTokenServiceTest` (the `anAgentsSale_*` cases) and
    `SalesAgentsPostgresIT.anOnlineSalesId_*`.
- **Nor through the gate lookup (owner's decision, 2026-11-18).** A team row
  may scan AND sell for one event (V21), and the agent holds every sale's
  `confirmationNumber`, which `POST /tickets/lookup` answered with every
  ticket's whole number and item id (proven end to end, then fixed). On the
  team-member path the lookup now answers a booking the caller's ACCOUNT sold
  as an agent (`sold_by_agent_id` set and `sold_by_user_uuid` = the session's
  `userUuid`) `SOLD_BY_YOU`, with nothing listed
  (`GateLookupService.soldByCaller`). The account is the key, never the team
  row: the Super app, the agent's Foundry sign-in and the Organizer app's gate
  sign-in all carry it, and a recycled number's next owner sold nothing. The
  organizer's lookup and their own box-office sales (no agent id) are
  unchanged; any other scanner still finds the booking. **The scan is
  unchanged, deliberately**: it only echoes the number the scanner sent, and a
  person who sells and checks at one door must still admit the QR the buyer
  shows. Don't extend the refusal to `/tickets/scan`. `AgentGateLookupPostgresIT`.
- **Reports**: the agent's `GET /bookings/box-office/my-sales`; the organizer's
  `GET /event-organizer/reports/sales-agents` (per agent: sold, cash taken and
  voided, online, commission owed, handed over, cash owed = taken − voided −
  handed over) and handovers (`.../sales-agents/{agentId}/handovers`, soft
  delete, only for an agent who sold for the caller's events). These two default
  to ALL TIME when `from`/`to` are omitted, unlike the other organizer reports,
  on purpose: cash older than 30 days must not drop out of "cash owed". The
  cash-up counts CASH only and puts an agent's void on the agent's till.
  **Each currency apart (TIC-180):** every figure is kept per currency; a row's
  and the totals' own fields are the cell currency's (USD) and `currencies`
  lists each. A handover names its `currency` (default the cell's) and reduces
  only what is owed in it; commission on a ZWG sale is in ZWG.
- **`IdempotencyFilter` scopes a session by its subject** (the email, else the
  phone: an app session has no email), and one without a subject by `userUuid`,
  never by an address.
- **Deploy order:** user-service, api-gateway, event-service, booking-service.
  Every migration is additive.

## Deactivation ends sessions at once; `token_version` is written atomically (user-service, V42)

**`PUT /admin/users/{id}/active` with `false` signs the person out everywhere, immediately, through
`AccountSessionRevoker.revokeAll`.** Before it, deactivation flipped `active`
and nothing else: no version bump, no Redis publish, no refresh revocation, and
`/auth/refresh` never read `active`, so a deactivated person kept every session
for the life of the refresh chain. In the caller's transaction it now: sets
`active = false` and bumps `token_version` in ONE `UPDATE ... RETURNING`,
revokes every refresh family, clears device trust, and deletes the live
reset-OTP rows for the account's email and phone (so a code requested BEFORE
the deactivation cannot set a password for after a reactivation; one cannot be
requested DURING it — `PasswordResetService` treats `approved && !active` like
an unknown account, and `resetPassword` answers it "Invalid or expired code").
**Reactivation sweeps the same way** (`sweepOnReactivation`: bump, revoke,
clear — `PUT active true` on an approved account), because an account deactivated before this release
still holds live families that switching it back on would return.

**Scope limit — loyalty is NOT reached.** A customer deactivated here keeps any
loyalty-phone-keyed `LRT-` chain, and `POST /auth/otp/verify` still mints a
fresh `loyalty-otp` session (and still promotes the phone in loyalty) for that
customer's phone: the token is roles-empty and fleet-inert, and whether a
user-service deactivation should switch loyalty off is loyalty's decision
(it has its own INACTIVE/BLOCKED states). Documented, not fixed.

- **Every session path refuses an inactive account:** refresh rotation (which
  also serves `/auth/organization-context`) — checked BEFORE replay detection,
  because deactivation revokes every family and a later check would answer
  "reuse detected" (a false theft alarm and a 400) instead of `401
  account_inactive`; the MFA step and enrolment (`MfaTokenService.verify`); the
  mint chokepoint `AuthService.buildResponse` (the backstop no path can skip);
  and `JwtFilter`, whose one per-request read is now `(token_version, active)`
  (`401 ACCOUNT_DEACTIVATED`). **`JwtFilter` skips `/auth`**, so the two `/auth`
  handlers that authenticate from their own Bearer header —
  `/auth/change-password` and `/auth/mfa/disable` — apply the same gate
  themselves (`TokenRevocationService.requireCurrentSession`: `401
  account_inactive` / `401 session_superseded`). A new such handler must too.
- **The mfaToken is bound to `token_version`** (`tv` claim) and refused unless it
  equals the live version; a successful step SPENDS the PRESENTED token with a
  compare-and-set bump on its own `tv` (`bumpIfCurrent`) before minting. So any
  bump in between (deactivation, role or password change, admin MFA reset, a
  newer login) kills pending challenges, and a token can never mint twice.
  Removing either half reopens the hole. A token with no `tv` is refused like a
  stale one. **Enrolment spends the ENROLLMENT token itself**
  (`AuthService.completeEnrollmentAndSignIn`: spend, enrol, mint — one
  transaction that rolls back on any refusal); it used to commit the enrolment
  and then mint a fresh login token at whatever version the row held, so the
  presented token was never spent and a double submit could sign in twice. A
  lost compare-and-set is `MfaTokenSpentException`, in the login step's
  `rollbackFor` (the more specific rule beats the `noRollbackFor` on its parent)
  so it cannot burn the backup code the code check just consumed —
  `MfaStepRollbackRulesTest`.
- **`token_version` has exactly one writer: `TokenVersionBumper`.** Every bump
  is an atomic `UPDATE users SET token_version = token_version + 1 ...
  RETURNING` and the entity column is `updatable = false`, so a stale entity
  save can no longer write an old version back (a login racing a deactivation
  used to revive its sessions). `User` is now also `@DynamicUpdate`, so a stale
  save of an UNRELATED column (a password reset racing a deactivation) no longer
  writes `active = true` back either. The password step's
  bump is conditional on `active = true` in the same statement, so that race
  now either refuses the login or is bumped past. `TokenVersionBumpSitesTest`
  fails the build on a `setTokenVersion` anywhere else in `src/main`.
- **The Redis publish happens AFTER COMMIT** (`TokenVersionPublisher
  .publishAfterCommit`). `setRoles` used to publish inside its transaction, so a
  rollback left Redis ahead of Postgres. **And it never moves Redis backwards**:
  two bumps' after-commit callbacks can land in either order (a login's v+1
  after a deactivation's v+2 would re-admit the login's token downstream), so
  the write is a Lua compare-and-set that keeps the higher value
  (`TokenVersionPublisherRedisIT`). After restoring user-service's database to
  an earlier point, delete `auth:tokenver:*`. A failed publish increments
  `user.tokenver.publish_failed` — registered at 0 at startup, because
  `increase()` cannot see a series' first sample (alert
  `TokenVersionPublishFailing`); other services then fail open until each
  access token expires.
- **`POST /admin/users/{id}/mfa/reset`** records the ADMIN as actor and the user
  as target (it used to name the target as its own actor), takes an optional
  `{"note"}` (≤ 500 at the edge; `MfaService.cleanNote` strips markup and
  control/bidi characters and caps it again for any other caller; audit row
  only), bumps `token_version`, and refuses a SUPER_ADMIN target with `403
  target_not_manageable` (`StaffPolicyException`).
- **V42 widens `audit_events.actor_id`/`target_id` to `VARCHAR(254)`** — an admin
  email over 64 characters used to fail the audit insert silently (the write is
  fail-open). Metadata-only in Postgres, so every `row_hmac`/`chain_hmac` still
  verifies; `SET LOCAL lock_timeout` makes it fail fast rather than queue
  behind live audit writers.

## A refresh token is never an access token (FC-94)

**Every JwtFilter (user, booking, event, seat, payment) refuses a token whose
`type` claim is `refresh` with the ordinary `401 INVALID_TOKEN`, right after the
signature check (`JwtUtil.isRefreshToken(Claims)`, one copy per service).** So do
the two user-service handlers that read their own bearer (`/auth/change-password`,
`/auth/mfa/disable`). user-service signs the refresh token with the same key,
issuer and audience as an access token, so before this the type was the only
difference and nothing read it: booking, event, seat and payment skip the
token-version check when a token has no `userUuid`, and a refresh token has
none, so it worked there as a signed-in session for days, after sign-out too.

- `/auth/refresh`, `/auth/logout` and `/auth/organization-context` still take the
  refresh token: they are skipped by the filter and read it on purpose.
- A new token kind that is not an access token gets its own `type` and is
  refused the same way. A new service's JwtFilter copies the check.
- Pinned by each service's `JwtFilterParseOnceTest.aRefreshToken_*` and
  `AuthServiceTest.changePassword_refusesARefreshTokenAsItsBearer`.

## No service keeps a server session (2026-12-25)

**Every security chain is `SessionCreationPolicy.STATELESS` (user, booking,
event, seat, payment): each request carries its own token, and nothing is kept
about a caller between requests.** payment-service always was; the other four
ran on Spring Security's default, which opens a server session for a refused
request, for a form sign-in that no service here has. No response sets a
session cookie any more; nothing ever read one.

- Nothing may read `HttpSession`. State between requests lives in the token,
  Postgres or Redis.
- A new service's chain says STATELESS and carries the test: each module's
  `NoServerSessionTest`, through its real `SecurityConfig`.

## A sign-out can't be outrun by a refresh in flight (user-service, 2026-12-16)

**Every refresh-token revocation takes the account's `users` row `FOR NO KEY
UPDATE` before its UPDATE, and every rotation takes it `FOR SHARE` before it
reads the row it rotates** (`RefreshTokenRepository`'s class doc). Found in the
bot-abuse review (2026-12-16), no ticket (owner decision: implement without
tickets): a rotation read its row, minted a successor and saved the row; a
revocation (sign-out, password change or reset, deactivation, a login's "last
login wins", reuse detection) is one `UPDATE … WHERE revoked_at IS NULL`, and one
that started before the rotation committed never saw the successor (its
snapshot predates the INSERT). The successor stayed live, so the session
outlived the sign-out, and a client refreshing in a loop sits in that window
most of the time: exactly what a bot holding a stolen token does.

- **The revokers are unchanged.** `revokeAllForUser` and `revokeFamily` are now
  default methods that take the lock, then run the same bulk UPDATE
  (`…Unlocked`). Every revoker in the service calls one of the two, so none of
  them changed. **A new revoker calls one of them too**, never a hand-written
  UPDATE of `refresh_tokens`.
- **The two locks conflict; `FOR SHARE` does not conflict with itself.** A
  revocation waits for the rotations in flight and its UPDATE (a new statement)
  then sees their successors; a rotation that starts during a revocation waits,
  reads its row revoked and is refused as before (reuse detected). Overlapping
  rotations of one account still run side by side. Neither lock blocks the
  `FOR KEY SHARE` every `refresh_tokens` INSERT takes through its foreign key.
- **Lock order is users, then refresh_tokens**, everywhere: both locks are taken
  before any refresh row is touched.
- **A presentation that will revoke a family** (a replayed token, a device
  mismatch) takes the revoker's lock from the start, decided from a plain read of
  the row (its device hash never changes), so a replay racing the thief's next
  refresh revokes that refresh's successor too. **Inside a rotation, revoke only
  through the `…Unlocked` variants**: asking for `FOR NO KEY UPDATE` on top of a
  `FOR SHARE` another rotation also holds is an upgrade, and two deadlock.
- **The rotated row is marked by `markRotated`** (two columns), never a `save()`
  of the row read before the lock; its revocation is re-read under the lock
  (`findRevokedAtById`), the user after it.
- **What clients see: nothing new.** Every answer is the same; a double-submitted
  refresh still gets two working answers. A refresh that lands during a sign-out
  now gets the answer a refresh after the sign-out always got.
- **Residuals, stated:** overlapping refreshes of one token still fork the
  family into two live chains (kept, because making them a replay signs out any
  app that does not single-flight `/auth/refresh`; the owner's call, with an app
  change first). A row found revoked only after waiting for the shared lock is
  revoked under that shared lock, so another rotation of the same family
  overlapping it to the millisecond can survive. An access token already issued
  lives out its 15 minutes unless the revoker also bumps `token_version` (the
  password, deactivation and sign-out paths do).
- **Deploy:** user-service alone, no migration. Rollback is a clean `set image`
  (and reopens the race).
- Pinned by `RefreshRevocationRacePostgresIT` (real Postgres; each interleaving
  forced with a holder connection and `pg_stat_activity`: a sign-out during a
  rotation, a rotation during a revocation, a replay during the thief's rotation,
  and two overlapping rotations; the first three fail on the old code) and the
  rotation unit tests over `testsupport/InMemoryRefreshTokens`.

## The session's phone counts only when a phone proved it (TIC-174)

**booking-service and event-service treat a token's `phoneNumber` as the
caller's OWN number only when the token also carries `phoneProof: true`**
(FC-90: the Super app's `/auth/exchange` and the gate sign-in, kept on refresh).
user-service puts `users.phone_number` on every token, Foundry password logins
included, and business registration stores a NEW number without proving it. So
whoever registered a business with a buyer's number and was approved could read
that buyer's tickets and QR codes (`GET /bookings/me/tickets`), their bookings
(`GET /bookings/phone/{own}`), refund their booking (signed-in postponement
refund), subscribe them to reminders, and act on gate invites sent to them.

- booking-service: `JwtAuthDetails.provenPhone()` / `AuthenticatedCaller.provenPhone`.
  Every read that treats the number as the caller's own uses it, never
  `phoneNumber()`. `POST /bookings` still stamps the raw session phone: the
  payer is the one typing it, and a guest can type any phone anyway.
- event-service: `JwtFilter` stashes the phone only for a phone-proof session.
- A Foundry password session gets the "no phone" answer on those endpoints; an
  organizer reads their own tickets in the Super app.
- **Deploy order:** user-service with FC-90 live first, or the Super app loses
  "my tickets".
- **Still open (part 2, needs the Foundry sign-up form):** proving the phone at
  registration, and `/auth/exchange` adding CUSTOMER to a business account
  registered on someone else's number ("One account for the app and the
  business").
- Pinned by `TicketCheckAndMyTicketsPostgresIT`, `OrganizerBookingScopePostgresIT`
  and `ScannerEndpointsSecurityTest` (`gate_aPasswordSessionsPhone_*`).

## A booking is the caller's own only on the phone they proved (booking-service, 2026-12-26)

**`security/Buyer` is the one answer to "is this booking the caller's?": the
booking's phone is the phone the session proved (`provenPhone()`, compared in
E.164). The sign-in name never decides it.** Owner's go, 2026-12-26 (review
batch 2, no ticket).

- **Why the phone.** The email on a booking is whatever the buyer or the seller
  typed, and the email on an account may never have been checked, so two that
  match say nothing about whose booking it is. A booking made in the app always
  carries the session's own phone, and a typed phone is where the tickets go.
- **Where:** `GET /bookings/my`, `GET /bookings/{id}`,
  `GET /bookings/confirmation/{number}`, `PATCH /bookings/{id}/cancel` and the
  signed-in postponement refund. The answers for a booking that is not the
  caller's are unchanged: 403 by id and on a cancel, 404 by confirmation number
  and on a refund. Staff, and an organizer on their own events, read as before.
- **`GET /bookings/my`** is the bookings on the proven phone whose email is the
  caller's sign-in name or that phone (`findByPhoneNumberAndUserEmailIn`): what
  the app made on it, before and after the account had an email. A session no
  phone proved gets an empty list. A booking bought as a guest on that number
  is on `GET /bookings/me/tickets`, as it always was.
- **A new read, cancel or refund of "my" booking asks `Buyer.owns`.** Never
  compare `user_email` with anything about the caller, and never log either
  address on these paths.
- **What a customer can notice:** someone who bought as a guest on one number
  and signs in to the app on another, with the same email, no longer opens that
  booking by its id there. Its ticket link and WhatsApp messages still work, and
  "My tickets" never listed it.
- **Still open (owner's call, needs the clients):** proving an email before it
  goes on an account.
- **Deploy:** booking-service alone, no migration, with user-service's FC-90
  live first (as for TIC-174). Rollback is a clean `set image`.
- Pinned by `BuyerTest`, `OwnBookingsByProvenPhonePostgresIT` (real sessions
  against Postgres), `BookingControllerOwnerScopeTest`, the ownership cases in
  `BookingServiceTest` and `EventCancellationPostgresIT` (the refund).

## A proven phone takes its number back from an unapproved registration (user-service V60, TIC-186)

**A Super app sign-in (`/auth/exchange`) or a gate sign-in (`/auth/gate/sign-in`)
that proves a number takes it back from a business registration that was never
approved; registrations nobody approved within 30 days are deleted.** Owner
decision, 2026-12-16 ("proof wins + expiry"), bot-attack review batch 5.
Registration stores the phone it is given without proving it, so anyone could
register a business on a stranger's number, and that number's owner was then
refused in the Super app (`not_a_customer`) and at the gate (`account_inactive`)
for as long as nobody reviewed it.

- **`SquattedPhoneRelease`, in both sign-ins, before the customer account is
  found or made.** One guarded UPDATE
  (`UserRepository.releasePhoneOfUnapprovedRegistration`: `phone_number = NULL`,
  `phone_released_at = now`, WHERE the row still holds that phone AND
  `approved = false`), then the number is treated as having no account. An
  approval that commits first wins (0 rows) and the sign-in is refused exactly
  as before, never granted. **An approved account is never touched.**
- **The registration stays**, without a phone, stamped `users.phone_released_at`
  (V60), shown as `phoneReleasedAt` on the System Users list (absent on every
  other account): the reviewer sees it may have been made on someone else's
  number. Audited `REGISTRATION_PHONE_RELEASED` (best-effort), counted on
  `user.registration.phone_released`.
- **Residual, stated:** an honest applicant who signs in to the Super app on
  their own number before approval loses the number from the registration
  too. The way back is to have it rejected and register again: on a number
  whose account is a plain customer, registration asks for the phone code and
  adds the business to that account ("One account for the app and the
  business").
- **The 30-day expiry** (`RegistrationExpiryJob`, daily 02:23 UTC,
  `auth.registration-expiry.*`: `enabled` true, `after` P30D (at least 7 days,
  else the service refuses to start), `batch-size` 100) rejects each
  registration whose `COALESCE(created_at, updated_at)` is older than that,
  through `RegistrationRejectionService.reject` as actor
  `system:registration-expiry`, with the reason "It was not approved within 30
  days.": the same checks, required audit and notice as a reviewer's
  rejection. A refused one (another member, a loyalty merchant, InnRewards not
  answering) is left for a person (`user.registration.expired{outcome=kept}`).
  No lock: each rejection locks and re-checks the row, so a second replica's
  attempt is refused and only the committed one sends a notice.
- **Deploy:** user-service alone, after V59 (TIC-186's lockout PR). On the
  first night every pending registration older than 30 days is deleted and its
  applicant told; count them first:
  `SELECT count(*) FROM users WHERE NOT approved AND COALESCE(created_at, updated_at) < now() - interval '30 days';`.
  Rollback: the previous image ignores the column; released registrations keep
  no phone.
- Pinned by `FederatedLoginServiceTest` and `GateSignInServiceTest` (the
  TIC-186 cases), `RegistrationExpiryJobTest` and
  `SquattedPhoneAndExpiryPostgresIT`.

## Staff accounts are INVITED, never registered (user-service V44)

**An InnBucks staff account is created by `POST /admin/staff` (`staff:create`,
wildcard-only) and becomes usable only when its invite is redeemed.** Before
V44 the console made "staff" through `/auth/register`, which silently dropped
the `roles` it sent and minted an organizer or merchant admin with a business of
its own, approved by a temporary password mailed to whatever phone the form
held. Now registration refuses a non-empty `roles` (400 `roles_not_accepted`;
absent and `[]` still accepted) and every self-service email writer refuses a
staff address.

- **Staff-eligible** (`StaffEligibility`) = active, not SUPER_ADMIN, email on
  `STAFF_ALLOWED_EMAIL_DOMAINS` (exact domain, `StaffEmailPolicy`), email PROVEN
  (`users.email_verified_at`, set only by accepting an invite) and a
  `staff_profiles` row whose invite was accepted. **Only a staff-eligible account
  may newly gain staff authority**: a staff role through `setRoles`, a PLATFORM
  code added to a role it holds (every holder but SUPER_ADMIN checked — 400
  `staff_holders_ineligible` with counts, reasons and a sample), or a role
  created under a name orphan `user_roles` strings already hold. REMOVING is
  never refused on these grounds. Every refusal is audited
  `STAFF_GRANT_REFUSED`. SUPER_ADMIN is exempt from all of it.
- **A business built-in never becomes a staff role**: a PLATFORM code (or `*`)
  on EVENT_ORGANIZER, MERCHANT_ADMIN, SHOP_ADMIN, SHOP_USER or CUSTOMER is 400
  `permission_not_assignable` (`business_role`), whoever asks.
  Registration + approval, shop-staff create and the OTP /
  federation creators hand those roles out with NO eligibility check, so the
  staff rules only hold while they grant nothing platform-wide.
- **Both halves of a grant lock the `roles` rows first** (`RoleRepository
  .lockAllByNameIn`, `SELECT … FOR UPDATE` in name order) — `setRoles`, role edits,
  staff create and service-request approval. Without it, "give X role R" and "add
  a PLATFORM code to R" each pass against the state the other has not committed
  yet. `RoleGrantRaceIT` fails in its first round with the locks removed.
- **The staff lifecycle locks the ACCOUNT row first** (`UserRepository.lockById`):
  resend/adopt, deactivate, reactivate — and invite accept, which reads the
  invite unlocked only to learn whose row to lock, THEN consumes it. One order
  everywhere (users, then `staff_invites`), so two resends cannot leave two live
  links (`StaffInviteLinkLifecycleIT`: four without the lock, one with it) and an
  accept racing a deactivation cannot deadlock. Consuming first would invert the
  order against a resend.
- **The invite**: `STI-` + 32 random bytes, only the SHA-256 stored
  (`staff_invites`), bound to the address it was sent to, 72h
  (`STAFF_INVITE_TTL`), one use (a conditional `UPDATE … WHERE used_at IS NULL
  AND revoked_at IS NULL AND expires_at > now`), revoked by deactivation,
  reactivation, a resend and acceptance. The link is
  `STAFF_CONSOLE_BASE_URL + STAFF_INVITE_PATH + "#token=STI-…"` — in the
  FRAGMENT, so no browser sends it to a server or a log. It goes out through
  the ordinary email path (`EmailNotificationClient`, SES then the notification
  API) as a branded CTA button, AFTER COMMIT, reference `STAFF-INVITE-<id>`.
  **Never log the link, the token or the body** — the mailer logs reference and
  upstream status only, and the client withholds the upstream reply for any
  email carrying a CTA. A replayed link is `STAFF_INVITE_REPLAYED`.
  Unconfigured (no console URL, or no transport) is 503
  `staff_invites_unconfigured` plus a HALF-PROVISIONED boot ERROR; no domains is
  503 `staff_domains_unconfigured`.
- **INVITED (profiled, `invite_accepted_at IS NULL`) cannot hold a session.**
  Creation, adoption and reactivation all leave it an unusable password, so the
  password step is the ordinary 400 (401 `staff_invite_pending` there is only a
  backstop); refresh and organization switch are 401 `staff_invite_pending`
  from the rotation itself, ahead of replay detection (same reason as
  `account_inactive`) and in its own transaction — nothing outside it writes;
  the mint refuses it; forgot and reset-password are no-ops for it by ANY
  identifier (this also closes the shared-OTP-row path).
- **Accepting strips the old sign-in material**: `users.phone_number` becomes
  NULL (moved to `staff_profiles.contact_phone`), TOTP/backup codes/device trust
  cleared, every session ended. **A staff account has no sign-in phone —
  `users.phone_number` is nullable since V44, and every reader must be
  null-safe.** Phone-based reset and the CUSTOMER creators (OTP, `/auth/exchange`)
  match by phone, so they cannot reach a profiled account.
- **Legacy staff are ADOPTED, not re-created**: `POST /admin/staff/{id}/resend-invite`
  on a profile-less account creates the profile (INVITED at once), ends every
  session AND replaces the password, clears the TOTP, backup codes and trusted
  devices, then emails an invite — the squatter lockout: nothing the old holder
  knew works again, even past the profile check. Refused 409
  `adoption_blocked` (`holds_non_staff_roles` → remove them with `setRoles`;
  `organization_member` → `POST /admin/organizations/{id}/suspend`,
  `organizations:manage`; `off_domain` → demote). Reactivation also returns an
  account to INVITED (unusable password, 2FA cleared, email unproven) — it never
  restores the old credentials. **`PUT /admin/users/{id}/active` with `true` on
  staff is 409 `use_staff_endpoints`**, and `reset-temp-password` on a profiled
  or adoptable account is 409 `use_staff_invite`.
- **Staff never belong to a business.** `changeRole` and service request
  submit/approve refuse a staff account (409 `staff_account_not_eligible`);
  `addMember` answers a staff account, or ANY staff-domain address, exactly like
  an unknown email (404 `account_not_found`, still audited
  `STAFF_GRANT_REFUSED`) so a business owner cannot probe which addresses are
  staff; tier-2 refuses a staff account's phone in its own words. The mint
  never puts `orgId`/`orgRole`/
  `products` on a profiled account's token whatever `organization_members`
  holds (`ProfiledAccountNeverGetsOrgClaimsIT`). Service-request approval that
  adds a role now records `USER_ROLES_CHANGED`.
- **A staff address is reserved** at every other `User.email` writer —
  register, tier-2, shop-staff create, and the FIRST approval of
  a registration — 400 `email_domain_reserved`, checked FIRST (before the
  bootstrap-admin and duplicate checks) so none of them is an oracle for which
  staff addresses exist, the platform admin's among them. Reserved
  means the domain or any subdomain. `RoleWriterInventoryTest` lists every
  writer of `User.roles`, `User.email`, memberships and products and fails on a
  new one — decide guarded or unreachable, and write the reason there.
  **The reservation is correct and stays — owner decision, re-confirmed
  2026-10-08: an InnBucks address is staff-only and is never a merchant.** A
  merchant registering at `@innbucks.co.zw` and getting `email_domain_reserved`
  is the intended answer, not a bug. #695 removed the reservation after that
  exact report and was closed unmerged when the owner reversed it. Don't
  "fix" it again.
- **One account per address, whatever its letter case (V49).**
  `GClerkson@…` and `gclerkson@…` never both exist (owner decision,
  2026-10-08). `uq_users_email_upper` (a unique index on `UPPER(email)`,
  replacing V48's plain one) enforces it in the database, so a race between
  two requests or a writer that forgot its check cannot store the second
  spelling. Every writer also checks case-insensitively first, so the caller
  gets `Email already registered` rather than a constraint error: register,
  staff create, tier-2 (excluding the customer's own row) and shop staff.
  `uk_users_email` (V1) stays and is now redundant. Sign-in still looks
  the address up EXACTLY as typed; the index only stops two accounts sharing
  it. A new email writer checks with `existsByEmailIgnoreCase` /
  `findAllByEmailIgnoreCase`, never `existsByEmail`. V49 FAILS on a database
  that already holds a letter-case pair — resolve those rows first; which
  account keeps the address is an operator's call.
- **The mint-time backstop** (`StaffMintFilter`, `AuthService.buildResponse` and
  `JwtFilter`'s perms-less legacy path): an ineligible holder of staff authority
  (a NAMED role name or a PLATFORM code) is counted on
  `user.staff.ineligible_holder{reason}` in `STAFF_ELIGIBILITY_ENFORCEMENT=watch`
  (the default), and in `enforce` has every PLATFORM code AND every NAMED role
  name withheld (booking/event grant by name). Flip to `enforce` only once the
  counter reads 0 — i.e. every legacy holder is adopted or demoted.
  `user.staff.invariant_breach{kind}` (15-minute read-only job, deliberately no
  lock) must stay 0.
- **Config** (`deploy/cells/cell.<iso>.env`, committed): `STAFF_ALLOWED_EMAIL_DOMAINS`,
  `STAFF_CONSOLE_BASE_URL` (`https://foundry.innbucks.co.zw`),
  `STAFF_INVITE_PATH`, `STAFF_INVITE_TTL`, `STAFF_INVITE_RESEND_LIMIT` (5/24h,
  429 `invite_resend_limited`), `STAFF_CREATE_DAILY_LIMIT` (20/24h per creator,
  429 `staff_create_limited`), `STAFF_ELIGIBILITY_ENFORCEMENT`. On a live cell
  add them to the `cell-zw` ConfigMap ONE KEY AT A TIME (`kubectl patch` /
  `jq`), never a `--from-env-file` rebuild — see
  `~/ticketing-system/deploy/PROD_UPGRADE_RUNBOOK.md` §5. **No mail change is
  needed:** invites use the normal email path (SES where `MAIL_ENABLED=true`,
  else the notification API — `BANK_API_*` must be configured). The public
  `/auth/staff-invite/{inspect,accept}` ride the gateway's
  `auth-staff-invite-route` (POST, IP-keyed fail-safe limiter, before
  `user-auth-route`).
- **Rollback caveat — a security regression, not a crash.** V44 is additive and
  the previous image boots and signs in accounts with a NULL `phone_number`
  (its sign-in paths are null-safe on the phone). What it does is IGNORE
  `staff_profiles` and `email_verified_at`: an INVITED account — new, adopted or
  reactivated — can set a password through forgot-password BY EMAIL without ever
  redeeming its invite; the mint filter and every staff refusal (reserved
  domain, eligibility, business role, no-business-for-staff) stop; and `/auth/staff-invite/**` is a 404, so pending
  invites cannot be redeemed. Adopted accounts do NOT reopen to their previous
  holder — adoption already replaced the password and cleared the TOTP. Roll
  back only as an emergency, and re-invite the INVITED accounts after rolling
  forward.

## One lock alert per account, and anonymous sign-in failures throttled on the audit chain (user-service, FC-111)

**An account gets at most one "account locked" email and SMS in any 30
minutes, and an anonymous failed sign-in reaches the audit chain at most once
per address and reason every 10 minutes** (owner decisions, 2026-12-17; bot
hardening batch 7).

- **Why the lock alert needed it.** Since TIC-186 a wrong password locks one
  (account, address) pair, so each new address that reaches 7 wrong passwords
  locks again. Each lock emailed and texted the owner, so anyone holding many
  addresses (an IPv6 /48 is 65,536) could send any named account, the
  platform owner's included, a paid SMS per address. The account-wide lock
  before TIC-186 gave one alert per 30 minutes at most; this restores that.
- **`AccountLockAlertGate`**: one `SET NX PX` on `auth:lockalert:<userId>`
  (`security.lockout.alert-window`, PT30M), checked first in
  `AccountSecurityNotificationListener.onAccountLocked`. The key carries its
  TTL in the same command. Redis not answering SENDS the alert: a missed real
  lock is worse than a duplicate. `user.account_lock_alert{outcome=sent|suppressed|unavailable}`,
  registered at 0. The lock itself, its audit rows and the 429 are unchanged;
  only the message is skipped. Password, MFA and deactivation alerts are never
  gated.
- **`SignInAuditThrottle`** (the `PartnerKeyAuditThrottle` shape, FC-86): per
  replica, fixed windows (`auth.signin-audit.window`, PT10M), one row per
  (reason, `AuditContext.addressKey`) and at most
  `auth.signin-audit.max-per-window` (500) in all. It covers the refusals an
  anonymous caller can repeat for free: `unknown_identifier`,
  `support_portal_agent`, `account_pending_approval`, `account_inactive` and
  `AUTH_LOGIN_REJECTED_LOCKED`. Every refusal still answers the same and is
  still counted on `security.auth.login.failure`;
  `user.signin_audit{outcome=recorded|suppressed}` says what reached the chain.
- **A wrong password on a real account is never throttled**: the lock bounds
  it (7 per address per 30 minutes) and those rows are the evidence of a
  guessing attack on that account. A new anonymous sign-in refusal goes through
  `AuthService.recordAnonymousSignInRefusal`, never a bare `recordFailure`.
- **Not reached, stated:** MFA-step and refresh refusals (they need a token we
  issued); a restart costs at most one more row per source.
- **Deploy:** user-service alone, no migration. Rollback is a clean
  `set image`.
- Pinned by `AccountLockAlertGateTest`, `SignInAuditThrottleTest`, the FC-111
  cases in `AccountSecurityNotificationListenerTest` and `AuthServiceTest`.

## Every wrong reset code is counted (user-service, FC-88)

**A password-reset code dies after three wrong guesses, whatever the reset
call then does.** `OtpService.verifyPasswordResetOtp` consumes the code in its
OWN committed transaction (`requiresNew`), like the gate, business-registration
and sales-agent codes. It used to join `PasswordResetService.resetPassword`'s
transaction, which throws `PasswordChangeException` on a wrong code, so the
failed-attempt count and the third-miss delete rolled back with the refusal:
a reset code could be guessed for its whole 5 minutes, limited only by the
gateway's per-address rate. A right code is now consumed for good even if the
reset then fails (the person asks for a new code: the safe side).

- **A new caller of a code check that then throws must not undo the count.**
  Count in a transaction of its own, or the check is decoration.
- Pinned by `PasswordResetWrongGuessesPostgresIT` (real Postgres, through
  `POST /auth/reset-password`: one wrong code is counted, three void the code,
  the right code first time still resets).

## A wrong password locks one address, never the account (user-service V59, TIC-186)

**Seven wrong passwords lock the account for the client address they came from
(`ClientAddress.rateLimitKey`: nginx's `X-Real-IP`, an IPv6 client by its /64),
for 30 minutes; the owner on any other address signs in as normal.** Owner
decision, 2026-12-16 (bot-attack review, batch 5). The lock used to be the
account's own (`users.locked_until`), so anyone who knew a Foundry sign-in
email kept its owner out by typing junk passwords; and every counter was read,
incremented in Java and saved, so a burst of wrong guesses all read the same
count.

- **`login_lockouts` (V59): one row per (account, address)**, written only
  through `LoginLockoutStore` (`JdbcLoginLockoutStore`), every strike ONE
  `INSERT ... ON CONFLICT DO UPDATE ... RETURNING`. An ended lock restarts the
  count at 1; reaching the threshold stamps the lock; `justLocked` is true
  exactly once per lock, so the owner gets ONE "account locked" email (still
  sent, `publishAccountLocked`). A correct password clears that address only,
  so an attacker's other addresses stay counted.
- **The 2FA step counts per ACCOUNT, in the same store under the key `mfa`**
  (a client address always starts `ip:` or `peer:`): whoever reaches it holds
  the password already, so its lock denies nobody else. **So does changing the
  password, under `change-password`** (next section).
- **Every reset clears every address**: password reset, the support console's
  unlock, staff invite accepted, staff adoption/reactivation, sales-agent
  invite accepted (`clearLoginLockouts`). A new reset site does the same.
- **What support sees and what Unlock lifts are two questions** (2026-12-25).
  `summary()` is the password step's locks alone (`mfa` and `change-password`
  left out: neither stops the password step). Unlock asks `hasLiveStrikes()`,
  which counts every key. It used to look at the pre-V59 columns only, so it
  answered "wasn't locked" and lifted nothing.
- **The login limiter's per-account bucket is per (account, address) too**
  (`LoginRateLimiter.identifierRef(identifier, ip)`, still 64 hex): five junk
  attempts a minute from a stranger no longer answer the owner 429.
- **Reset codes are counted in one statement** (`OtpRepository.countWrongGuess`,
  then `deleteSpent`, under the key's lock: "SMS codes: atomic counters"
  below): three wrong codes void a code however they arrive.
- **The pre-V59 columns** (`users.failed_login_attempts`, `locked_until`,
  `mfa_*`) are no longer written by sign-in. A lock they hold still counts
  until it lapses (at most 30 minutes after the deploy), at login and in the
  support and staff views, which show the latest lock of any address.
- **Residual, stated:** someone with many addresses gets seven guesses per
  address at an account (per /64 for IPv6). Staff, organizer and merchant
  accounts need 2FA, so a guessed password alone signs none of them in.
  `AUTH_LOGIN_FAILURE` audit rows and the flood alerts (TIC-185) are what show
  a spread-out guessing run.
- **Purge:** rows idle for a day whose lock has ended go nightly
  (`JdbcLoginLockoutStore.purge`, 03:17 UTC, no lock needed: one idempotent
  `DELETE`).
- **Deploy:** user-service alone. V59 is one new table. Rollback is clean: the
  previous image ignores the table and goes back to account-wide locks.
- Pinned by `AuthServiceTest` (`login_aLockFromOneAddress_*` and the lockout
  cases), `LoginRateLimiterTest.login_thePerAccountBucket_*`, `OtpServiceTest`,
  `OtpSendOutsideTransactionTest` and `LoginLockoutPerAddressPostgresIT` (the
  per-address lock, 16 strikes at once each counted with one lock, three
  concurrent wrong codes voiding the code).

## Changing a password, and what a sign-out ends (user-service, api-gateway, 2026-12-25)

**`POST /auth/change-password` counts wrong current passwords and stops after
seven; a sign-out ends the account's sessions only while the token's OWN session
is still going; no password hash runs while a database connection is held.** From
the security and performance review of 2026-12-25, no ticket (owner: batch 1 of
it runs without tickets).

- **Wrong current passwords are counted per ACCOUNT** (`login_lockouts`, key
  `change-password`), with sign-in's own numbers
  (`innbucks.account-lockout.max-attempts` 7, `.duration-minutes` 30): the
  seventh answers `423` with `data.lockedUntil`, `data.retryAfterSeconds` and
  `Retry-After`, and so does every try after it, the right password included.
  - Per account, not per address: whoever is here already holds a session.
    Sign-in never reads this key, so the lock keeps nobody out. Forgot-password,
    support's Unlock and a successful change lift it.
  - **Each try is counted BEFORE the password is compared**, in one committed
    statement, so tries sent at once are never compared more often than tries
    sent one after another. Don't move the count after the comparison.
  - Each wrong one is an `AUTH_PASSWORD_CHANGE_FAILURE` audit row; the lock sends
    ONE security alert (`PASSWORD_CHANGE_LOCKED`, email and SMS). Counted on
    `security.auth.password_change{outcome=changed|wrong_password|locked}`,
    registered at 0.
  - "New password equals the current one" is answered before a try is counted: it
    compares the two values just typed, so it says nothing about the stored one.
- **Tries are limited per minute too**: user-service's sign-in caps (5 per
  account and address, 20 per address, `LoginRateLimiter.checkChangePassword`,
  buckets of its own; `429` with `data.retryAfterSeconds`), and the gateway's
  `auth-change-password-route` (POST, exact path, IP-keyed, fail-safe,
  `AUTH_CHANGE_PASSWORD_RATE_LIMIT_*` 1/s burst 10).
- **The current password is bounded to 128 characters**, like sign-in's.
- **`changePassword` and `PasswordResetService.resetPassword` are not
  `@Transactional`, on purpose.** The reads decide and close, the code check and
  the hash run with nothing open, then ONE transaction locks the account row
  (`lockById`) and checks again what was read before: still active, the same
  token version and the same stored password for a change; the same gates and
  the account still holding that phone or email for a reset. Don't put a
  transaction back around the hash: it is tens of milliseconds and 16 MB, with a
  pooled connection held for all of it.
- **A reset, and accepting a sales-agent invite, forget remembered devices**, as
  a password change always did: the next sign-in asks for the second factor.
- **A sign-out** (`AuthService.revokeSessionOnLogout(token)`) always answers
  `200`, and ends every session of the account only when the token still speaks
  for one (`speaksForALiveSession`):
  - a refresh token: while ANY token of its chain is live. **One already renewed
    still counts**: its owner may be signing out of a session somebody else
    renewed, and refusing it would leave that session going;
  - an access token: while it carries the current version, or while a chain that
    already existed when it was issued is live (a role change ends access tokens
    and leaves the refresh tokens).

  A token whose session has ended is denylisted and ends nothing else, and the
  same token sent twice does nothing the second time. Gateway:
  `auth-logout-route` (POST, exact path, IP-keyed, fail-safe,
  `AUTH_LOGOUT_RATE_LIMIT_*` 5/s burst 50: roomy, because one carrier address can
  stand for many customers).
- **The refresh limiter's per-account bucket is per (account, address)**, like
  sign-in's (TIC-186).
- **What clients see:** change-password can answer `423` and `429`; nothing else
  changes shape. A client that signs out with its live token sees no difference.
- **Residual, stated:** two sign-ins within one second cannot be told apart by an
  access token's time, so the first's token still signs the second out.
- **Deploy:** user-service, then api-gateway. No migration, no cell key.
  **Rollback** is a clean `set image` of either.
- Pinned by `AuthServiceTest` (`changePassword_*`), `PasswordResetServiceTest`,
  `LoginRateLimiterTest`, `AuthControllerLogoutAuditTest`,
  `ConsoleSupportActionsTest`, `ChangePasswordLimitsPostgresIT` (the lock, a
  burst, 429 then 423 over HTTP), `LogoutEndsItsOwnSessionPostgresIT` (each token
  above) and `GatewayRouteTableTest`.

## SMS codes: atomic counters, one lock per key, a stored lockout and a daily cap (user-service V61, V62, 2026-12-16)

**A wrong code is counted by one guarded statement; every writer of a key's
code or quota row takes that key's advisory lock first; a refusal that writes
(the 30-minute lockout) commits before it is thrown; a key gets at most
`otp.daily-send-limit` (20) codes in the 24 hours from its first, and a right
code does not reset that; idle quota rows are purged nightly.** Found in the
2026-12-16 bot-abuse review, in every SMS-code family `OtpService` keeps (the
customer OTP, password reset by phone or email, `business-registration:`,
`gate-sign-in:` and `sales-agent-invite:` keys):

1. A wrong guess was counted by reading the `otps` row, adding 1 in Java and
   saving it back, so concurrent guesses each read the same count. Ten at once
   were recorded as 1, 1, 1, 1, 1, 2, …: the code stayed alive to be guessed
   again, a right guess racing the third wrong one could still pass, and stale
   saves failed as 500s.
2. The send quota (3 in 10 minutes) was the same read-modify-write of
   `otp_retry_attempts`, with no lock: requests at once each passed and each
   sent an SMS, or collided on the key's unique index (500).
3. Nothing capped a key per day: the 10-minute window starts again every 10
   minutes, so one number could be sent a code every few minutes for ever.
4. The 30-minute lockout was never stored: the refusal was thrown inside the
   transaction that wrote `locked_until`, which rolled it back, so the next
   request met an ordinary 10-minute window.
5. A right code deleted the key's quota row, its day with it: anyone who can
   read their own codes reset the daily cap with every one.
6. Only the sends took the key's lock: every guess whose `consume` ran before
   the third miss was counted was tried against the code (twenty at once,
   twenty tries), and a send could replace a code under a verify of it.
7. `otp_retry_attempts` was never purged: one row per key, for ever.

- **A wrong guess is one `UPDATE … SET failed_attempts = failed_attempts + 1
  WHERE phone_number = :key AND expires_at > :now AND failed_attempts < 3`**
  (`OtpRepository.countWrongGuess`), and the transaction that counts the third
  deletes the row (`deleteSpent`, `>= 3`). The right code's `consume` also
  requires `failed_attempts < 3`, so once the third miss is counted no code
  passes. **Never read the row and save it back.** The limit is
  `Otp.MAX_FAILED_VERIFICATIONS`, a literal in all three statements. Every
  caller's answer is unchanged, and each path keeps its own transaction (the
  REQUIRES_NEW checks still commit the count whatever the caller does).
- **One lock per key: `OtpKeyLock`**, `pg_advisory_xact_lock(hashtextextended('otp-send:'
  || key, 0))`, the key exactly as the code is stored. Taken FIRST by the
  issuing phase, the gate count, the revert of a failed send, **every verify**
  (`consumeOtp`, before the code is read), the support reset's code
  (`sendPasswordResetOtpToEmailAfterCommit`, in the caller's transaction), and
  the code deletes of `AccountSessionRevoker` (deactivation, sign-out
  everywhere) and `RegistrationRejectionService` (`lockAll`: both keys, sorted,
  after the account row's lock). So requests for one key queue and each sees
  what the one before committed: ten sends at once send three, twenty guesses at
  once are compared with the code three times. **A new writer of a key's code
  or quota row takes the lock first.** It lasts as long as its phase's
  transaction, and **delivery never runs inside it** (keep `issueAndDeliver`'s
  shape). The lock refuses to run outside a transaction; it is a required
  setter, so only a plain-`new` unit test skips it. `purgeExpired` takes none
  (an expired code can be neither matched nor counted, and a send's replace is
  a bulk delete that finds nothing if the sweep got there first). Order: an
  account row, then key locks. Never let a transaction that holds a key's lock
  call a REQUIRES_NEW verify of the same key: it would wait on itself.
- **A refusal is returned from its phase and thrown after the commit**
  (`QuotaCheck`, `IssueOutcome`, `throwIfRefused`), so the 4th request in 10
  minutes stores the lockout (`attempt_count` 4, `locked_until` 30 minutes on)
  and the next requests are refused with the minutes left, writing nothing,
  until it ends. Every send's caller runs outside any transaction
  (`OtpCallersSendOutsideTransactionTest`), so the phase's commit is real.
  **Never throw a refusal that writes from inside its phase.**
- **A right code restarts the 10-minute window and keeps the day**
  (`OtpRetryAttemptRepository.restartShortWindow`, one `UPDATE`: count 0, window
  from now, lockout cleared; the day's columns untouched). The row is no longer
  deleted.
- **The daily cap** (`otp_retry_attempts.daily_send_count` /
  `daily_window_starts_at`): every counted request (a send, or a gate request
  for a number on no team) adds one; the day is the 24 hours from the first code
  counted in it. **Past the limit it answers exactly as the lockout does**
  (`OtpRateLimitException`, 429, "Too many OTP requests. Try again in N
  minute(s).") with the wait until the day ends, checked before the lockout so
  its wait is the true one. That refusal writes nothing. A send whose delivery
  fails is put back with the day's count (`RetrySnapshot` carries both fields),
  so it costs none of the day. Counted on `user.otp.daily_cap_refused`
  (registered at 0). Swagger on the code-sending endpoints names the limit.
- **The nightly purge** (`OtpRetryAttemptPurgeJob`, 02:53 UTC) deletes rows
  that decide nothing any more (`OtpRetryAttemptRepository.IDLE`): no lockout in
  force, day over (or none), window started more than two days and one window
  ago. In batches, each its own transaction, at most `max-per-run` a night; a
  row whose key lock is held is skipped (`pg_try_advisory_xact_lock`: a try,
  never a wait), and the predicate is checked again on the row as it is
  deleted. The batch is picked once (`id = ANY (ARRAY(...))`, an init-plan):
  never `id IN (...)`, which lets the planner run the subquery again for every
  row of the outer scan. The batch size is held to 1000 at most, because each
  deleted row holds its key's advisory lock until the batch commits. No
  ShedLock: one idempotent guarded `DELETE` per batch, safe on N replicas (the
  reason is written on the job). Counted on `user.otp.retry_rows_purged`
  (registered at 0). V62 indexes `window_starts_at` for it: EXPLAINed in the IT,
  a quiet night finds its batch through the index; on a backlog Postgres may
  read the table in order and stop at the batch's LIMIT, and the delete still
  goes by primary key.
- **Config:** `otp.daily-send-limit` (`OTP_DAILY_SEND_LIMIT`, 20; 0 or less =
  no cap); `otp.retry-purge.enabled` / `.cron` / `.batch-size` / `.max-per-run`
  (`OTP_RETRY_PURGE_*`: true, `0 53 2 * * *`, 500, 50000). No cell key is needed.
- **What production notices:** the lockout now lasts its 30 minutes; a key that
  uses its codes still gets 20 a day (a gate scanner signing in more often than
  that waits for the day to end; raise `OTP_DAILY_SEND_LIMIT` on the host if it
  bites); requests for one key queue for milliseconds; the first purge deletes up
  to 50,000 old rows and the rest on the nights after.
- **Known, not changed here:** a verify called REQUIRES_NEW from an outer
  transaction (business registration, sales-agent accept; no longer the reset,
  since 2026-12-25) holds two pooled connections while it waits for the key's
  lock, as it already did while waiting for the code's row lock. V62's index
  makes an update that moves `window_starts_at` (a new window, a right code) a
  non-HOT update.
- **Deploy:** user-service alone. V61 adds two columns (`NOT NULL DEFAULT 0`
  and a nullable `TIMESTAMP`): metadata-only, under `lock_timeout` 5 s. V62 is a
  plain `CREATE INDEX` on `otp_retry_attempts (window_starts_at)`: code requests
  wait while it builds (the table is one narrow row per key), under
  `lock_timeout` 5 s. **Rollback** is clean: the previous image ignores the
  columns and the index (and loses the cap, the atomic counts, the verify lock,
  the stored lockout and the purge).
- Pinned by `OtpCountersTest` (each rule), `OtpKeyLockTest`,
  `OtpRetryAttemptPurgeJobTest`, `OtpSendOutsideTransactionTest` (the lockout's
  phase commits), the lock cases in `AccountSessionRevokerTest` and
  `RegistrationRejectionServiceTest`, `OtpDeliveryOutsideTransactionIT` (a
  right code keeps the day), and against real Postgres by
  `OtpCountersPostgresIT` (real threads; a trigger on `otps` records each
  counted miss in order, a probe on `consume` counts the guesses compared with a
  live code) and `OtpRetryAttemptPurgePostgresIT` (what the purge deletes, the
  busy key, the cap, the EXPLAIN). Each case fails on the code before its fix
  (for the purge, the job and V62 did not exist).

## A cell-wide ceiling on SMS codes (user-service, 2026-12-16)

**At most `otp.cell-ceiling.per-hour` (`OTP_CELL_CEILING_PER_HOUR`, 1000)
verification codes go to phones in each clock hour, every number together
(`OtpCellCeiling`).** Bot-abuse review batch 2, no ticket (owner: these batches
run without tickets). The per-number quota and the daily cap (previous section)
bound one number; a bot rotating through many numbers (SMS pumping) met neither,
and every code it asked for was an SMS we paid for.

- **Counted in Redis**, one key per clock hour (`otp:cell:<epoch hour>`), TTL two
  hours set in the same Lua script as the count (the noeviction rule). The script
  counts only a send it lets through, so refused requests never use the hour up.
- **Asked only for a code the number's own quota has counted**
  (`OtpService.issueAndDeliver`, after the issue phase commits): a number
  hammered past its quota never spends the cell's hour. A refusal puts the
  number's code and count back exactly as a failed delivery does
  (`revert`), so it costs the number nothing.
- **Every code to a phone counts**: the customer OTP, the business-registration
  and sales-agent invite codes, the gate sign-in code and a reset by phone. An
  email reset does not (no SMS). A count-only request (a gate number on no
  team, a business code or a reset by phone that sends nothing) claims nothing,
  but reads the hour (`OtpCellCeiling.peek`) and is refused alike while the
  ceiling is reached (2026-12-17), so that 429 says nothing about the number.
- **Refused** = the quota's own 429, "Too many OTP requests. Try again in N
  minute(s).", N = the minutes left in the hour. No client change: every caller
  already handles that answer.
- **`otp.cell-ceiling.mode`** (`OTP_CELL_CEILING_MODE`): `enforce` (default) or
  `watch` (send, count `over_ceiling`); anything else fails the start. A
  ceiling of 0 or less is off (boot WARN). Redis not answering sends anyway
  (`unavailable`): a Redis outage must not stop every sign-in code.
- **The trade-off, stated:** an attacker with enough numbers can use the hour
  up and lock real customers out of codes until it ends. That is deliberate:
  the cost is bounded, and `OtpCellCeilingRefusing` pages at once. Never answer
  an attack by switching to `watch` (that pays for every code); block the
  source at Cloudflare and raise the ceiling only for real traffic.
- **Metric** `user.otp.cell_ceiling{outcome=allowed|refused|over_ceiling|unavailable|off}`,
  every outcome registered at 0. Alerts (`abuse-controls` group):
  `OtpCellCeilingRefusing` (page) and `OtpCellCeilingCrossed` (ticket);
  runbooks in `prometheus/slo.md`.
- **The default is a first setting, not a measurement.** Read a week of
  `allowed` on production and set the host's value in its local cell file.
- **Deploy:** user-service alone, no migration; then `apply-monitoring.sh` for
  the alerts. Rollback: the previous image (no ceiling).
- Pinned by `OtpCellCeilingTest`, `OtpServiceCellCeilingTest`,
  `OtpCellCeilingRedisIT` (the script on a real Redis) and the ceiling cases in
  `prometheus/alerts.test.yaml`.

## POS key exchanges are budgeted, junk sign-ins write no audit rows, and tokens have one spelling (2026-12-17)

**Bot-abuse review, batch 3 (limits). No ticket (owner decision, 2026-12-16: these
batches run without tickets). Owner decision, 2026-12-16: staging only, and
partners (GAAP's POS cloud, the bank's support portal) must see no change, so
any new refusal a partner could meet ships in WATCH mode with a per-host enforce
switch.** Three changes, user-service plus every `JwtUtil`.

### 1. A per-key budget on `POST /auth/pos/token` (`PosKeyExchangeBudget`)

- **Why:** a till needs one 15-minute token every ~15 minutes (4 an hour, 96 a
  day). Nothing bounded a key: the gateway's limiter is per ADDRESS, and a
  stolen key is used from wherever the thief likes, minting cashier tokens for
  every shop of the merchant.
- **The numbers:** `pos-keys.exchange-budget.per-hour` (`POS_KEY_EXCHANGE_BUDGET_PER_HOUR`,
  200) and `.per-day` (`POS_KEY_EXCHANGE_BUDGET_PER_DAY`, 2000) per key, in the
  clock hour and the UTC day. 200 an hour is 50 tills (or a merchant-wide key
  serving 50 shops) each refreshing every 15 minutes, or one backend asking more
  than three times a minute; 2000 a day is about 20 tills' worth. A first
  setting, not a measurement: read a week of `would_refuse` before enforcing.
  0 switches a window off; both 0 = `off`.
- **`pos-keys.exchange-budget.mode`** (`POS_KEY_EXCHANGE_BUDGET_MODE`): `watch`
  (default: every exchange goes through, past a limit counts `would_refuse`) or
  `enforce` (429 `pos_key_rate_limited`, `Retry-After` and
  `data.retryAfterSeconds` = seconds until the full window ends, no token
  minted). Anything else fails the start. **Never change the shipped default**:
  `PosKeyExchangeBudgetTest.theShippedDefault_isWatch`.
- **Counted only after the key, its state, the merchant suspension and the
  address passed**, so an unknown key, a revoked one or a wrong address never
  writes a counter. A shop refusal after that does count (the key was used).
- **Redis:** `pos:xchg:h:<key id>:<epoch hour>` (TTL 2 h) and
  `pos:xchg:d:<key id>:<epoch day>` (TTL 2 d), one Lua script that counts both
  and sets each TTL in the same call (the noeviction rule; a stray key with no
  TTL is given one). Keyed by the key's ID, never the key or its hash. In enforce
  a refusal counts nothing. Redis not answering lets the exchange through
  (`unavailable`): a Redis outage must not stop every till.
- **Metric** `user.pos_key.exchange_budget{outcome=allowed|refused|would_refuse|unavailable|off}`
  (Prometheus `user_pos_key_exchange_budget_total`), every outcome registered at
  0. Alert `PosKeyExchangeBudgetCrossed` (ticket, `abuse-controls`) on any
  `would_refuse` or `refused` in an hour; runbook
  `prometheus/slo.md#poskeyexchangebudgetcrossed`.
- **Client-visible:** nothing while `watch`. In `enforce`, a new 429 on
  `/auth/pos/token` (Swagger documents it). Tell GAAP before a host enforces.
- **The support portal's exchange needs nothing new**: it already has a
  portal-wide daily ceiling (`SUPPORT_PORTAL_DAILY_TOKEN_LIMIT`), and its key
  is one per portal.

### 2. Junk sign-ins are counted, never audited (`UnauditedRefusals`)

- **Why:** every audit row takes `audit_chain_head`'s row lock, so every audited
  write in user-service (logins, role changes, the REQUIRED audits that refuse a
  change when they cannot be written) queues behind every other. A refusal an
  anonymous caller can cause for free, with input of its choosing, let a bot
  flood the chain and slow all of them.
- **The rule:** an audit write reachable by an UNAUTHENTICATED caller whose
  input failed before any proof (no valid signature, no known account, no right
  code, nothing new happened) is a counter instead. A refusal AFTER a proof keeps
  its row (a correctly signed assertion replayed or expired, a deactivated
  account, a wrong password for an account that exists): those are bounded by
  the proof or by per-account limits, and they are what forensics needs. No
  REQUIRED audit changed.
- **The inventory (2026-12-17), each decided:**
  - `/auth/login`: left to FC-111's `SignInAuditThrottle` (one row per
    reason and address per window, section above), which landed first. An
    unknown identifier, a pending, inactive or locked account and a
    support-portal agent are throttled there; a wrong password on a real
    account is audited every time.
  - `/auth/exchange`, an assertion no configured key verified, or malformed
    (`bad_assertion`): **counted, no row**. Verified but refused on a claim
    (expired, wrong issuer or audience, lifetime, `iat` ahead), `unnormalisable_phone`,
    `replay`, `not_a_customer`, `account_inactive`: **kept**.
    `FederationAssertionVerifier.AssertionInvalidException.signatureVerified()`
    tells them apart (true only for jjwt's `ClaimJwtException` and the checks
    after parsing).
  - `/auth/gate/sign-in`, wrong or never-sent code: **counted, no row** (the
    number's three tries bound the guesses). `account_inactive` after a right
    code: **kept**.
  - `/auth/logout`, the same token signed out again (`AUTH_LOGOUT` per
    request, the route has no limiter): **counted, no row**; the first sign-out
    of a token keeps its row (`TokenRevocationService.revoke` now says whether
    it revoked). A junk token never reached the audit (revoke throws first).
  - `/auth/refresh` and `/auth/organization-context`: reuse or device mismatch
    need a real stored refresh token, inactive and MFA refusals a real account:
    **kept**. An unknown refresh token was never audited.
  - Internal token failures (`AUTH_INTERNAL_TOKEN_FAILURE`): **kept**; the
    paths are edge-denied (`user-internal-deny`), so only an in-cluster caller
    reaches them, and `InternalTokenProbing` alerts on them.
  - DTX partner keys (`DEVICE_SECURITY_PARTNER_KEY_FAILURE`): **kept**, already
    throttled (one per address per window, 100 per window in all, FC-86).
  - Staff and sales-agent invite replays: **kept**; they need a real (spent)
    invite token.
  - Support portal: a wrong key or address was never audited; a bad note after
    the key passed is **kept** (the key is the proof). USSD refusals come after
    the USSD key: **kept**. `AUTHZ_DENIED` needs a signed-in caller: **kept**.
- **Metric** `security.audit.skipped{endpoint,reason}` (Prometheus
  `security_audit_skipped_total`): `exchange/bad_assertion`, `gate_sign_in/wrong_code`, `logout/already_revoked`,
  all registered at 0, plus at most one WARN line per pair a minute with the
  count since the last (never what was sent). `user.gate_sign_in.sign_in{outcome=rejected}`
  still counts as before.
- **A new unauthenticated refusal** decides the same way: before a proof,
  `UnauditedRefusals.count` with a new `Kind`; after, an audit row.
- **Client-visible:** nothing. Every answer is unchanged.

### 3. A token has one spelling, fleet-wide (`fleet-contracts/jwt-verification.json` v2)

- **Why:** jjwt 0.13.0 accepted a valid token with `~`, `=` or `+/` appended,
  or with the unused low bits of its last character set (measured: 6 of the new
  contract cases were accepted before the change), so one token had any number
  of spellings: a separate logout-denylist hash (`auth:revoked:*`, so a signed-out
  token came back under another spelling), a separate gateway limiter bucket,
  and a separate `AUTH_LOGOUT` row each.
- **The rule, before anything is parsed, in every `JwtUtil`** (booking, event,
  seat, user, payment, and InnRewards' loyalty): `hasOneSpelling` = at most
  `MAX_TOKEN_LENGTH` (8192) characters, `[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]*`,
  and each segment canonical (length mod 4 never 1; the last character's unused
  low bits zero). Refused as `MalformedJwtException`, the same clean "invalid
  token" (`isTokenValid` false, the filter's 401 `INVALID_TOKEN`) as any other
  malformed token. A null or empty token keeps its old path. Every token jjwt
  mints is canonical; the largest we mint (a SUPER_ADMIN's, every permission)
  is well under half the limit (`JwtUtilTest.theLargestTokenWeMint_*`).
- **The contract** gained 14 cases (suffixes, a prefix, a fourth segment, the
  last character spelled differently, a 6,900-character token accepted and a
  9,000-character one refused) and three token fields in the runner
  (`append` / `prepend`, `signatureTail`, `padClaimChars`), the runner copied
  identically into all six. InnRewards carries the identical file and hash.
- **Client-visible:** none for a client that sends the token it was given. A
  client that adds characters to its bearer now gets 401 everywhere.
- The gateway's `RateLimiterConfig.wellFormedBearer` (three segments, 4096) is
  unchanged: it only picks a limiter key.

### Deploy order and rollback

- **user-service** (the budget, the audit changes, its `JwtUtil`), then
  booking, event, seat and payment in any order, and InnRewards' loyalty-service
  (its own PR, same contract file and hash). No migration, no new cell key (the
  budget's defaults live in `application.yaml`). Then `git pull` and
  `./scripts/apply-monitoring.sh` with no `ALERT_*` variables for the alert.
- **Rollback:** the previous image of any service. The budget's Redis keys
  expire on their own (two hours, two days). A rolled-back `JwtUtil` accepts the
  other spellings again; a rolled-back user-service audits junk again.
- **Production:** watch mode only; set `POS_KEY_EXCHANGE_BUDGET_MODE=enforce` on
  a host only after a week of `would_refuse` reads zero for real partners, and
  after GAAP has been told.

### Tests

`PosKeyExchangeBudgetTest`, `PosKeyExchangeBudgetRedisIT` (the script on a real
Redis: each window, TTLs, a stray healed, watch counting on, one key's budget
apart from another's), `PosApiKeyExchangeBudgetWiringTest` (only a passing key
is counted; enforce = 429 with `Retry-After` and no token; watch issues),
`UnauditedRefusalsTest`, `AuthControllerLogoutAuditTest`, the changed cases in
`AuthServiceTest` (`login_unknownIdentifier_isCounted_andWritesNoAuditRow`),
`FederatedLoginServiceTest` (junk counted; signed but refused still audited),
`GateSignInServiceTest` and `TokenRevocationServiceTest`; the alert case in
`prometheus/alerts.test.yaml`; every `JwtFleetContractTest` (version 2) and
`JwtUtilTest` (user-service).

## The sign-in limiter's keys have a fixed size (user-service, TIC-183)

**`LoginRateLimiter` keys its per-identifier bucket on the SHA-256 of the
normalised identifier (`identifierRef`, 64 hex), checks the per-address bucket
FIRST, and `LoginRequestDTO` bounds `identifier` to 254 and `password` to 128
characters (400 "Validation failed" otherwise).** Found in the bot-attack
review, 2026-12-16: the identifier was the Redis key name itself, written
before the address check, and the body is bounded only by the gateway's 2 MiB.
About 100 requests of 2 MB in a minute, from one machine, filled the cell's
256 MB Redis (`noeviction`: every write in the cell then fails), and the
Redis-down fallback then held the same strings in user-service's heap.

- **A key name a caller can choose is hashed or bounded, everywhere.** Never
  put a request value into a Redis key name as sent.
- **The address bucket comes first**, so a caller over its cap writes nothing
  about the identifier.
- The refresh bucket's subject is hashed the same way. Old `auth:rl:*:id:*`
  keys expire within their 60 s window.
- Pinned by `LoginRateLimiterTest` (`aHugeIdentifier_*`,
  `aCallerOverItsAddressCap_*`) and `LoginRequestBoundsTest`.

## A merchant switches off a dismissed cashier (user-service, FC-86)

**`POST /admin/shop-staff/{userUuid}/deactivate` switches a shop-staff member
off and ends every session they hold at once; `.../reactivate` switches them
back on (2026-12-08).** Before, a merchant had no way to stop a dismissed
cashier: only SUPER_ADMIN could deactivate an account, and the shop-staff
"reset password" ended no session and sent the new password to the
ex-employee's own email and phone.

- **Who:** the password reset's scope (`callerMayResetTarget`): a SHOP_ADMIN for
  SHOP_USERs at its own shop, a MERCHANT_ADMIN running the session organization
  for the staff of its merchants, plus SUPER_ADMIN for any. Only a PLAIN
  shop-staff account (no other role, no organization membership). Anything
  else is the same 404 as an unknown id. Same permission as the reset
  (`shop-staff:password:reset`), so no migration and no token turns over; a
  code of its own is a one-migration follow-up if the owner wants the two
  powers split.
- **Deactivate** locks the account row (`lockById`), then
  `AccountSessionRevoker.revokeAll` (active off and a token-version bump in one
  statement, every refresh family revoked, device trust and reset codes
  cleared, the version published after commit, so loyalty refuses the till's
  token at once), then the REQUIRED audit `SHOP_STAFF_DEACTIVATED` as the last
  statement (503 `audit_unavailable` rolls it all back). **Reactivate** sweeps
  the same way (`sweepOnReactivation`), switches the account on and records
  `SHOP_STAFF_REACTIVATED`; it does not change the password (reset it after).
  Already in the asked state: 200, nothing written. No message is sent.
- **The shop-staff password reset now ends every session**
  (`signOutEverywhere`), and is **409 on a switched-off account**, so a new
  password never goes to the person the account was switched off to stop.
- No gateway change: `/admin/**` is `user-admin-route`. Lists already carry
  `active`, and SUPER_ADMIN already reads every merchant's staff.
- Pinned by the FC-86 cases in `ShopStaffServiceTest`.

## The gateway drops forwarded headers the edge never sets (FC-86)

**`EdgeForwardedHeadersConfig` replaces Boot's `ForwardedHeaderTransformer`
(`server.forward-headers-strategy: framework`) with one that first removes
`Forwarded`, `X-Forwarded-Prefix`, `-Host`, `-Port` and `-Ssl` (2026-12-08).**
The transformer runs before Spring Security and the routes, and applied a
caller's `X-Forwarded-Prefix`: Security matched the path within the
application, the routes the full path, so `GET /api-docs` with
`X-Forwarded-Prefix: /user-service/v3` passed the Swagger Basic gate (and its
production 404) and was proxied to user-service's OpenAPI document with no
login. nginx sets `Host`, `X-Forwarded-Proto`, `X-Real-IP` and
`X-Forwarded-For` (overwriting the caller's), so those stay; it sends none of
the dropped ones, and the public prefix is `PUBLIC_API_PREFIX`, plain config.
Never let a caller's forwarded header reach the transformer again. Pinned by
`EdgeForwardedHeadersTest` and `SwaggerSecurityConfigProdDisabledTest`.

## JSON bodies are bounded at the gateway (FC-86)

**`JsonBodySizeLimitWebFilter` refuses a JSON (`application/json`,
`application/*+json`) or URL-encoded body over `GATEWAY_JSON_BODY_MAX` (2 MiB)
with 413 `{"code":"413 PAYLOAD_TOO_LARGE","message":"The request body is too
large.","data":{"errorCode":"request_too_large","maxBytes":…}}`, before
anything is routed (2026-12-08).** Nothing between nginx (50 MB) and the
services' parsers bounded a body before. `/seating-layouts/**` and
`/seating-plans/**` get `GATEWAY_SEATING_BODY_MAX` (6 MiB; event-service caps a
layout at 5 MB itself, so its own 413 still answers between the two). A body
with no length is counted as it streams; behind nginx every body has one.
Counted on `gateway.request_too_large{kind=declared|streamed}`.

- **The two payment webhooks are held to 64 KB whatever their content type**
  (`WEBHOOK_PATHS`: `/payments/ecocash/notify`, `/payments/paynow/result`;
  2026-12-25), a body with no content type or no length included. Partners post
  there with no sign-in and payment-service reads the body whole as text; a real
  update is under 2 KB. The path is matched decoded, as the routes match it.
  payment-service bounds its own bodies too, before anything reads them
  (`RequestBodyLimitFilter`: the same 64 KB there, 1 MiB elsewhere, the same
  413), and `PaynowMessage` reads at most 100 fields. A new webhook that takes a
  body with no sign-in goes in both lists.
- **A `Content-Type` that can't be read is 415** (`content_type_invalid`,
  2026-12-25). It was an unhandled exception: a 500 and a stack trace, on any
  path.
- **Uploads are never checked here**, only the two content types above, so no
  upload meets this limit: event and series banners, layout images and section
  photos (event-service, multipart, 10 MB file / 15 MB request), the shop-staff
  CSV import (user-service, multipart), loyalty's shop bulk upload and voucher
  lists (multipart), marketplace listing images (multipart, 10 MB / 11 MB).
  Each service bounds its own.
- The largest ordinary JSON body is a booking: 20 tickets, each up to 20
  answers of 2000 characters. A new JSON endpoint that takes more than 2 MiB
  gets its own prefix here, never a raised default.
- **Not verified:** loans (`/lending/**`, another repo); its JSON bodies are
  assumed small.
- Pinned by `JsonBodySizeLimitTest` and payment-service's
  `RequestBodyLimitFilterTest`.

## POS API keys — a machine sign-in for a merchant's till system (user-service V51)

**A merchant's point-of-sale backend (e.g. GAAP's cloud) signs in with an API
key, not a cashier's password and 2FA.** GAAP's case: a quick-service till
cannot have a person enter a code. `POST /auth/pos/token` takes `X-Api-Key` (and
an optional `{shopId}`) and returns a 15-minute access token. Loyalty treats that
token as a cashier: earn, burn, voucher redeem, the till checkout, QR status.
Loyalty needed no change.

- **The token is an ordinary mint (`JwtUtil.generateToken`)**:
  - claims: `roles: [SHOP_USER]`, no `perms`, no phone, no organization, the
    key's `merchantId` and `shopId`, and `homeCountry` = this cell;
  - `userUuid` is the KEY id, so loyalty records the key as `postedBy`, and
    user-service's own JwtFilter refuses the token (no such account).
  - **Never put a `perms` entry, an org claim or an admin role on it.** A key has
    no person and no second factor behind it; anything above cashier stays on
    human accounts.
- **Store keys and merchant keys.**
  - A store key is pinned to one shop (`shop_id`), and its merchant is taken from
    that shop. This is the "store-level credential" GAAP asked for.
  - A merchant-wide key names a shop per token. Loyalty must confirm the shop is
    the merchant's, and an unanswerable lookup refuses (`403 pos_shop_not_allowed`).
- **Revocation is immediate.** Revoke bumps the key's `token_version` in ONE
  `UPDATE … WHERE revoked_at IS NULL` and publishes it to `auth:tokenver:<key id>`
  after commit, the key that loyalty's JwtFilter already checks. If Redis is
  down, the 15-minute TTL is the backstop.
  - The entity's `token_version` is not insertable or updatable, and nothing
    calls a setter on it (the `TokenVersionBumpSitesTest` rule, applied to keys).
- **Only the SHA-256 is stored.** The key is `ibpos_` + 32 random bytes, so a
  bare hash is right; don't "upgrade" it to an HMAC. The key is shown once, in
  the create response (`no-store`). Never log it, and never put it in audit
  metadata: the audit records only the `keyPrefix`.
- **The IP allow-list reads `X-Real-IP`.** nginx overwrites that header and the
  gateway passes it through, dropping `X-Forwarded-For`.
  - A missing or conflicting header is a null address, which an allow-listed key
    refuses.
  - Entries are address literals or CIDR ranges, parsed without DNS: a hostname
    is refused `pos_key_bad_ip`.
  - It is defence in depth, not the secret: it holds only while the NodePort is
    unreachable except through nginx.
  - **A cell can require it on NEW keys (2026-12-09, owner decision, no
    ticket):** `pos-keys.require-ip-allow-list` (`POS_KEYS_REQUIRE_IP_ALLOW_LIST`,
    default `false`). True = `POST /admin/pos-keys` with no entry (absent,
    `[]`, blanks only) or with a `/0` range (it allows every address, so it
    does not count) is 400 `pos_key_ip_allow_list_required`,
    `data.field: "allowedIps"`, checked first, before the loyalty lookup or any
    write (`PosIpAllowList.coversEveryAddress`). **Keys already issued are never
    refused or changed, and the exchange never reads the switch**: a key with
    no allow-list keeps working from any address until it is revoked and
    re-issued with one. Production sets it `true` in the host's local env file
    once the Foundry portal sends `allowedIps` when issuing a key; until then
    the portal's issue screen would get the 400. Pinned by
    `PosApiKeyRequireIpAllowListTest`.
- **Every refusal of a key is one opaque `401 pos_key_rejected`**: malformed,
  unknown, revoked, or a disallowed address. The reason is logged and counted on
  `user.pos_key.exchange{outcome=rejected,reason}`.
- **Issuing and revoking need `pos-keys:manage`, which is WILDCARD_RESERVED**
  (SUPER_ADMIN only), because a key is authority over a merchant's customers'
  points. `pos-keys:read` lists keys. Both writes are REQUIRED audits
  (`POS_API_KEY_CREATED` / `_REVOKED`), and the create's loyalty lookup runs
  before its transaction.
- **Gateway: `auth-pos-token-route`.** POST only, exact path, an IP-keyed
  fail-safe limiter (`AUTH_POS_TOKEN_RATE_LIMIT_*`, 5/20), and ordered before
  the `/auth/**` catch-all. Pinned in `GatewayRouteTableTest`. The admin
  endpoints ride `user-admin-route`.
- **Rotation:** issue the new key, let the partner switch, then revoke the old
  one. A merchant can hold several live keys.
- **Each key's exchanges are budgeted** (2026-12-17, `PosKeyExchangeBudget`):
  200 an hour and 2000 a day per key, WATCH by default. See "POS key exchanges
  are budgeted, junk sign-ins write no audit rows, and tokens have one spelling".

## The bank's support portal signs agents in (user-service V58, FC-61)

**Customer support runs on the bank's own support portal, not the Foundry
console (owner decision, 2026-12-08: "we only have one portal for support...
anyone with access to it will be doing support").** The portal holds ONE portal
key; for each agent it signs a short note, and trades key + note at
`POST /auth/support-portal/token` for a 15-minute token carrying the support
role's permissions. Every existing support endpoint (user-service
`/admin/support/**`, loyalty `/loyalty/support/**`, marketplace
`/marketplace/support/**`) then works unchanged.

- **Two credentials, checked in order:** `X-Api-Key` (compared constant-time
  against `SUPPORT_PORTAL_API_KEY_SHA256`; only the hash is configured) and the
  caller's `X-Real-IP` against `SUPPORT_PORTAL_ALLOWED_IPS` (literals/CIDR,
  `PosIpAllowList`). Both refusals are one opaque `401 support_portal_rejected`,
  counted and logged, **never audited**: a keyless caller must not be able to
  write to the audit chain. Only refusals after the key and address passed
  (a bad note, a replay, a deactivated agent) are audited
  `SUPPORT_PORTAL_TOKEN_REJECTED`.
- **The note** (`SupportPortalAssertionVerifier`): RS256/384/512 only, signed
  with the BANK's key (`SUPPORT_PORTAL_ASSERTION_PUBLIC_KEY`, `_PREVIOUS_` for
  rotation), `iss` = `SUPPORT_PORTAL_ASSERTION_ISSUER`, `aud` =
  `innbucks-support` (never the federation audience), `exp − iat ≤ 60s`, `jti`
  single-use (Redis SETNX, fail closed 503). Claims: `sub` (the bank's agent id,
  `[a-z0-9._-]{1,64}` after lower-casing), `name`, `role` (`AGENT` |
  `SUPERVISOR`), optional `fraudDesk` (boolean only), `email`, `phone`. A text
  claim with a control or format character is refused. A malformed key fails
  the boot.
- **Each agent is a real account** (`support_portal_agents` links it), created
  at its first token under `<id>@<portal>.support-portal.invalid` (never a staff
  domain, never deliverable) with an unusable password. That is what makes
  `JwtFilter`'s live `(token_version, active)` read, the support access log, the
  per-agent limit, the audit trail and loyalty's and marketplace's `perms`
  checks work with no change. Roles follow the note on every exchange:
  `CALL_CENTER_AGENT` or `CALL_CENTER_SUPERVISOR`, plus `FRAUD_DESK`; a change
  goes through `setRoles` + `TokenVersionBumper.bump`, so the old token dies.
  Nothing else can hold these accounts' roles: they are never staff-profiled
  and never promoted.
- **The kill switch is ours:** deactivating the account
  (`PUT /admin/users/{id}/active false`) refuses its next exchange
  (`agent_deactivated`) and ends its live token at once. Known residual:
  reactivating it through the same endpoint answers 409
  `use_staff_endpoints` (it holds a staff role) and `/admin/staff/{id}/reactivate`
  needs a staff profile it lacks; until that is decided, reactivate by SQL.
- **The staff rules see these accounts as ineligible holders and that is
  harmless today:** their tokens carry `perms`, so `JwtFilter` never runs the
  perms-less `StaffMintFilter` path, and they never pass `AuthService.buildResponse`
  (no refresh token is issued; since FC-85 the mint REFUSES them, below). Flipping `STAFF_ELIGIBILITY_ENFORCEMENT=enforce`
  does not touch them; a change that routes them through either path must.
- **The self-action rule uses the agent's REAL contacts** (the note's email
  and phone, kept on the link row): `SupportAgentResolver` reads them for a
  portal agent, so an agent cannot act on their own InnBucks account.
- **Agent accounts sign in ONLY through the portal's exchange** (FC-85, owner
  decision 2026-12-08). Before it, an attacker with nothing but an agent's
  address could take the account: forgot-password issued a code for it, a guessed
  code set a password, and the password login forced 2FA enrolment with the
  attacker's own authenticator and minted a full support session (no portal
  key, address or signature; nothing withheld in `watch`). Now:
  - **One helper says who an agent is:** `SupportPortalAgents` (an email on
    `support-portal.invalid` or any subdomain, OR a `support_portal_agents`
    link; either alone is enough). Never re-derive it inline.
  - **forgot-password** is the generic silent 200, nothing issued or sent;
    support's console reset issues nothing either.
  - **reset-password** answers "Invalid or expired code" BEFORE the code is
    looked at (OTP rows carry no purpose, so a code from any flow must not
    work).
  - **The password login** answers exactly like an unknown identifier: same
    `Invalid credentials`, no password check, no strike, no lockout, no mfaToken
    (audit `AUTH_LOGIN_FAILURE` reason `support_portal_agent`, metric
    `security.auth.login.failure{reason=support_portal_agent}`; a rise is an
    attack signal).
  - **The mint refuses them** (`AuthService`: `issueToken`,
    `issuePhoneProofToken`, `issueGateScannerToken` before a refresh family is
    written, and `buildResponse` as the backstop), so no refresh row ever exists
    for an agent. Their only token is the exchange's, minted by `JwtUtil`
    directly. Don't route the exchange through `buildResponse`.
  - **The unbound `/admin/device-security` writes** are `403
    use_support_endpoints` for an agent whatever `SUPPORT_LEGACY_DEVICE_WRITES_ENABLED`
    says; the reads stay (counted and logged).
  - **The domain is reserved** at every self-service email writer
    (`StaffEligibility.requireEmailNotReserved`: 400 `email_domain_reserved`,
    "This email address can't be used here.", before the duplicate check), and
    adding one as an organization member answers like an unknown email. Only
    `SupportPortalService` writes it.
- **A note's `phone` is optional, and is checked when present** (FC-85). The
  Swagger and this section document `email` and `phone` as optional. A phone
  that does not normalise for the cell refuses the note (`note_bad_phone`,
  audited, before the note is claimed): kept as null it silently switched the
  self-action rule off. A note with NO phone is accepted and the agent can search
  and read, but every support write the self-action rule guards (the console's
  three, the InnBucks app's eight, sign-out included) is `403
  agent_phone_required`, before the lookup is read (`SupportAgent.ownPhoneUnknown`,
  set by `SupportAgentResolver` for a portal agent with no phone on its link
  row). Foundry staff agents are unaffected. Making `phone` required at the
  exchange instead (a phone-less agent cannot sign in at all) is the owner's
  call, and needs the bank told first.
- **A post-dated note is refused** (`iat` more than the 30 s skew ahead,
  `note_iat_future`; jjwt never checks `iat`), and the **`name` is cleaned**
  like an admin note (`MfaService.cleanNote`: markup stripped, entities decoded,
  control and bidi characters removed; nothing left = `bad_name`): it becomes the
  account's display name in the console and the audit.
- **A portal-wide daily ceiling** (`SUPPORT_PORTAL_DAILY_TOKEN_LIMIT`, 5000;
  Lua INCR+PEXPIRE, 2-day TTL) answers `429 support_portal_daily_limit` past
  it; the per-agent support limiter still applies to every call. **Every
  exchange that passes the key and the address counts, a refused note
  included** (FC-85): the ceiling bounds what a stolen key can do, and a key
  spraying bad notes is the key being used. A wrong key or address never
  counts (the ceiling is the key's, not the internet's).
- **The bank must run 2FA on its own portal login**: a portal sign-in is the
  only authentication behind these tokens. Said in the integration guide.
- **Switch:** `SUPPORT_PORTAL_ENABLED` (false = 404). On with any of the name,
  key hash, addresses or public key missing = 503
  `support_portal_unconfigured` + a HALF-PROVISIONED boot ERROR. Metric
  `user.support_portal.exchange{outcome,reason}`.
- **Gateway:** `auth-support-portal-token-route` (POST, exact path, IP-keyed,
  fail-safe, `AUTH_SUPPORT_PORTAL_TOKEN_RATE_LIMIT_*` 10/60, before
  `user-auth-route`); `GatewayRouteTableTest`.
- **Deploy order:** user-service, then api-gateway. V58 is one new table.
  Rollback is clean: the old image ignores the table, the agents' accounts stay
  and hold no session it can renew. **Never roll user-service back past FC-85
  while the portal is on**: the previous image lets an agent account be taken
  over by forgot-password (above). FC-85 itself has no migration.
- **Residual, stated (FC-85):** loyalty-service and marketplace-service take
  the agent's token directly on `/loyalty/support/**` and
  `/marketplace/support/**`; whatever self-action rule they apply reads the
  token, which carries the synthetic address and no phone, so it cannot see a
  portal agent's real contacts. Check those repos before the portal is switched
  on anywhere.
- Pinned by `SupportPortalAssertionVerifierTest`, `SupportPortalServiceTest`,
  `SupportPortalAgentsTest`, `SupportPortalAgentSignInTest` (forgot, reset,
  login and every mint refused, by address and by link alone),
  `AdminDeviceSecurityLegacyWritesTest`, `SupportAgentResolverTest`,
  `ConsoleSupportActionsTest` / `InnbucksAppSupportActionsTest`
  (`agent_phone_required`), `RegisterRolesFieldTest` /
  `ReservedDomainAtEveryEmailWriterTest` (the reserved domain),
  `FederationAssertionVerifierTest` (future `iat`), `RoleWriterInventoryTest`
  and `GatewayRouteTableTest`.

## Bookings carry WHO is coming (booking-service V22)

`bookings.customer_name` is the purchaser's full name; `booking_items.attendee_*`
(name/email/phone) is an OPTIONAL per-ticket guest. Together they turn the
organizer's bookings view from a list of MSISDNs into a guest list.

- **`customerName` is required at `POST /bookings`**, resolved in the controller:
  body value wins, an authenticated customer falls back to the JWT's
  `firstName`/`lastName`, a guest with neither is a `400 "Please provide your
  full name."`. The resolved value is written BACK onto the request before the
  service reads it (same convention as `phoneNumber`); the service re-checks it
  as defence in depth. Nullable in the DB only for pre-V22 rows.
- **Tickets are issued in REQUEST order, not grouped by category.** `items[i]`
  is `seats[i]`. The old loop iterated `qtyByCategory` and would have shuffled a
  guest's name onto the wrong ticket whenever categories interleaved. Capacity
  is still claimed per category; only the item build order changed.
- **An attendee phone is validated + canonicalised exactly like the
  purchaser's** (`MsisdnValidator`, 400 naming the attendee on a bad number).
  Skipping that would store a malformed MSISDN and lose that guest's QR at
  Twilio (63024) with nothing in our logs.
- **Attendee contact is PII with the same posture as the purchaser's.** It
  travels on the AUTHENTICATED views (`BookingResponseDTO` via
  `toItemDTOs(booking, true)`, `CategoryBookingDTO`) and is NEVER set on the
  public magic-link / phone-wallet views (`toItemDTOs(booking, false)`,
  `toPublicDTO`), where the `@JsonInclude(NON_NULL)` on the two contact fields
  keeps the keys out of the payload entirely. The attendee NAME is on every
  view — it is printed on the ticket face and is what tells a buyer which QR to
  hand to whom. Don't add the contact to a public DTO.
- **Delivery routes each ticket's WhatsApp QR to its HOLDER's phone,
  exclusively** (`TicketDeliveryService.attendeeHasOwnPhone` decides): a ticket
  whose attendee has their own phone goes to that attendee ONLY — the purchaser
  does not get a copy ("A gets his ticket, B gets his"). Tickets with no
  attendee phone (none named, name-only, email-only, or the attendee IS the
  purchaser) stay on the purchaser's WhatsApp so the gate credential always
  reaches a real phone. **A synchronously-FAILED attendee QR send falls back to
  the buyer** — the QR must never be lost, and the fallback is what makes the
  resend endpoint recover a mistyped guest number (re-run → fails again → buyer
  gets it to forward). Attendee sends run BEFORE the purchaser's receipt email,
  which therefore reports actual outcomes (delivered directly / fell back), not
  intentions. A buyer with no email gets one SMS receipt carrying the booking
  reference when no QR caption on their WhatsApp carried it: every ticket went
  to its attendee, or every QR they got is a guest's (whose caption omits the
  reference, below). It says only what happened: how many guest QRs reached
  them to forward, and whether the others went to the guests' own WhatsApp. The purchaser's email stays
  the full-booking receipt; an attendee with an email also gets a one-ticket
  email. `Outcome.qrTicketsTotal` counts PURCHASER-routed QRs (own + fallbacks)
  and `attendeeDeliveriesSent/Total` the attendee-contactable tickets — the
  buckets overlap for an email-only attendee (QR to buyer, email to attendee).
- **`holderName`** (= attendee if named, else purchaser) is on `CategoryBookingDTO`
  and on the scan response (`ALLOWED` / `ALREADY_REDEEMED`) so the gate can greet
  or ID-check the holder; the ticket HTML/email print "Ticket for <holder>".
- **A guest gets ONLY their own ticket: nothing sent to a guest, or routed
  through the buyer for a guest, carries the booking's id, its confirmation
  number, or a URL keyed by either.** The booking's page
  (`GET /bookings/{id}/tickets`) shows every ticket's QR, and a ticket number is
  the QR payload, so whoever holds the booking id can enter on any guest's
  ticket: that id goes to the purchaser alone. The confirmation number is the
  gate lookup's key (`POST /tickets/lookup` lists every ticket of the booking by
  holder name), so it goes to the purchaser alone too: the guest's email subject
  names the event (`Your InnBucks ticket for <title>`, flattened by
  `singleLine`), its body has no `Booking reference` line, the guest's own
  WhatsApp caption omits it, and so does the buyer's caption for a guest's
  ticket (`TicketDeliveryService.isGuestTicket`, below). A named guest's email links
  `GET /bookings/ticket/{itemToken}` (`TicketRenderingService.holderTicketPath`,
  V31; before it, `/bookings/tickets/{itemId}`): one ticket, keyed by the
  ticket's own link token, with its QR at `.../qr.png` by the same token, so
  neither the link nor the page's image address carries anything of the booking.
  No reference, total or other tickets on it. **Never add a booking id, a
  booking token, a confirmation number or a URL keyed by any of them to
  anything sent to a guest or to a buyer's message for a guest's ticket.** One
  exception, not in a message we compose: the notification API's delivery
  reference for a guest's email (`ATT-<confirmation>-…`) still names the
  booking (it travels as the API's own `reference` field, never in the subject
  or body, and the SES path drops it). The WhatsApp QR's media path no longer
  names the booking or the ticket number (V31).
- **Every WhatsApp QR the purchaser receives names only its own ticket**
  (`<title> (booking INN-…, ticket 2 of 3, total … — <its number> (<holder>))`,
  the holder only when the ticket names one, `1 ticket` for a one-ticket
  booking). **A guest's ticket omits the booking segment**
  (`<title> (ticket 2 of 3, total … — <its number> (<holder>))`): a ticket is a
  guest's when it names an attendee whose phone is not the buyer's and whose
  email is not the buyer's (case-insensitive) — name-only, email-only and
  fallen-back guests alike (`isGuestTicket`, which unlike
  `deliverableToAttendee` counts a name-only guest: no contact, still a guest).
  The buyer's own tickets, unnamed spares and "I'm bringing myself" tickets keep
  it. The buyer forwards these (a guest's QR that fell back to them, an
  email-only guest's, the spares of a booking that named nobody), and when
  every caption listed every ticket number, one forward handed the recipient
  everyone's entry. The full list is the purchaser's receipt email and wallet. "i of n" holds within
  one send only: `findByIdWithItems` has no ORDER BY, so a resend can number a
  ticket differently. The title is flattened (`singleLine`) like the holder's
  name, because a line break or a run of spaces in it made Twilio refuse every
  QR of that event (63021). Still open, stated rather than hidden:
  - The buyer's own and unnamed tickets' captions carry the confirmation number,
    so a buyer who forwards a spare forwards it too: that is the buyer's choice.
    Guest messages sent before this change still carry it. Where it still
    reaches a guest, `POST /tickets/lookup` (the event's organizer and gate team
    only) lists every ticket of that booking by holder name, so the operator's
    name or ID check remains the guard.
  - **The gate fallback a guest is left with** is their ticket number, typed
    at `POST /tickets/scan`, or their own ticket link. The scan reads a typed
    number in any case, with or without dashes or spaces
    (`TicketScanController.issuedForm` → `TicketNumbers.canonical`; owner's go,
    2026-10-30), and swaps no letter for another, so it can only find the
    ticket typed. Every WhatsApp caption labels it `ticket number …` so the
    holder knows what to read out. A scanner-app or super-app screen to type it
    on is the clients' to build.
  - `GET /bookings/public/phone/{phone}`, which returned every ticket of the
    buyer's bookings to anyone who knew the number, is removed (TIC-188, see
    "Ticket lookups that replaced …" below).
  - Guest emails sent before this carry the booking link, valid for the life of
    the booking (the id cannot rotate). They are among the CONFIRMED bookings
    created before the deploy with an item whose `attendee_name IS NOT NULL`: a
    guest was emailed only when named, and no edit removes a name. Comparing
    `attendee_email` with `user_email` is not enough, because an attendee edit
    clears or replaces the email in place and keeps no copy: it misses exactly
    the guests later taken off a ticket.
  - The item link lives as long as its row. Changing a ticket's attendee rotates
    neither the ticket number nor the link, so a future "re-issue on
    reassignment" must rotate the link's key too.
- The organizer CSV export gained `customerName` + `attendees` (names, `; `-joined)
  and stays one row per BOOKING — it is the accountant's ledger; the per-ticket
  guest list with contacts has its own page and file ("An event's guest list is
  read in blocks, pages and totals").
- **Not done, deliberately:** attendees do NOT get the pre-event reminders or the
  event-change/cancel notifications — those still go to the purchaser only.
  Extending them is a separate decision (it multiplies SMS cost per booking).

## Ticket numbers: format, entropy, and the collision retry (booking-service)

**A ticket number is the QR payload the gate admits on — an entry credential —
and `booking_items.ticket_number` is UNIQUE.** New tickets are
`yyyyMMdd-XXXXX-XXXXX` (e.g. `20261013-7KQ4M-9XZ2B`): the UTC issue date, then ten
Crockford base32 symbols (`0-9A-Z` minus I, L, O, U) from `SecureRandom`.
`BookingReferences` is the ONLY place either booking reference is minted; the two
ticket shapes are defined once, in common's `TicketNumbers`.

- **Why 50 bits.** The legacy `yyyyMMdd-DDDDDL` held 2.6M values a day: about 179
  clashing pairs on a 30,505-seat on-sale day, each one a failed checkout (it
  flaked `CategoryInventoryConcurrencyIT`), and a guessed number admitted at
  stadium scale with p ≈ 1%. At 2^50 a day, 1M tickets expect 4.4e-4 clashing
  pairs, and a guess against 100k valid tickets admits with p ≈ 1e-10. Twenty
  upper-case characters is exactly a version-1 QR at level M, so the code is no
  denser than before (`QrCodeGeneratorTest`); lower case or a longer value jumps
  to version 2.
- **Why at least one letter.** Ten digits would make an 18-digit number once the
  dashes go: DLP scanners in mail and messaging flag that as a card, and the
  support search refuses card-shaped input. An all-digit draw (p ≈ 8.9e-6) is
  drawn again.
- **Legacy numbers stay valid forever** — they are rows and printed QRs. Nothing
  at the gate parses a ticket: `/tickets/scan` and the QR endpoints look the value
  up exactly as issued, so there is no shape check to update and none to add.
  Anything that must RECOGNISE a ticket number (today only the support search)
  uses `TicketNumbers`, which accepts both shapes. Never Crockford-alias
  (O→0, I/L→1) a legacy value: its final letter can be any letter. A TYPED
  number (`TicketNumbers.canonical`: dashes optional, any case) must also start
  with a plausible `20yyMMdd` date. Every issued number does and no card number
  does, so `4111 1111 1111 1111 AB` is never read as a ticket carrying a card's
  digits. The issued shapes (`isCurrent` / `isLegacy`) keep `\d{8}`.
- **A clash is retried, not a 500.** `BookingService.claimWithRetries`: a 23505 on
  `uk_booking_items_ticket_number` or `uk_bookings_confirmation_number` — read
  from the driver's own message first, Hibernate's parse second, because a batch
  message starts with bound values a caller chose — rolled the whole attempt back,
  stock claim included, so it runs again with fresh references, up to 3 times,
  then `503 TRY_AGAIN`. Any other 23505 behaves as before. The deadlock budget
  stays ONE retry and neither budget spends the other. Pinned against real
  Postgres by `BookingReferenceCollisionPostgresIT`.
- **Metric and alert.** `booking.claim.reference_collision{reference=ticket|confirmation}`
  (both registered at 0; every clash counted) is kept OUT of
  `booking.claim.retry`, which still reads as lock contention alone. Alert
  `TicketNumberCollision` (ticket) fires on any ticket clash in 1h: at 50 bits it
  means the generator regressed, and the same regression makes tickets guessable.
- **The clashing value is never logged.** The WARN names the kind and the
  attempt. booking-service's datasource sets pgjdbc `logServerErrorDetail=false`:
  with the default, the clashing ticket number and every bound value (buyer and
  attendee contacts) rode in the exception message Hibernate logs at WARN. Off,
  Postgres' primary text, and so the constraint name, stays. The IT asserts the
  value never reaches the log.
- **Confirmation numbers are unchanged** (`INN-yyyyMMdd-` + six hex): people read
  them out and type them at the gate (`GateLookupService`), so they stay short.
  At 24 bits a day, b bookings expect about b²/33.5M clashes (27 at 30,000):
  expected, retried, invisible to the buyer, and not alerted.

## Ticket numbers are whole only for the buyer, the holder and the gate (booking-service)

**A ticket number is the gate credential (the QR holds nothing else, and the
first scan wins), so every surface an organizer or staff member reads shows it
masked, `20261030-*****-**7CB` (`TicketNumbers.forDisplay`, the log mask), and
carries no QR** (owner's go, 2026-10-30). Shown whole, it reached everyone who
could see the console or a file made from it, and any of them could walk in on
it before the real holder.

- **Masked** (`TicketNumbers.forDisplay`, always: there is no switch): the guest list in every form
  (`/bookings/by-event`, `/by-category`, its page, its CSV, and the ticket types'
  tickets, which seat-service's analytics pass on), a booking read by anyone but
  its buyer (`/bookings/{id}` by staff,
  `/confirmation/{n}` by an organizer or staff, `/phone/{p}` for someone else's
  number: number masked, `qrCode` null), the scan reports (`/scans/**`, where a
  refused scan's number can still get in), and the attendee edit's answer.
- **Whole**: the buyer's own reads and wallet, the magic-link and holder pages,
  every message we send, the gate's scan and lookup (the lookup never to the
  sales agent who sold the booking: `SOLD_BY_YOU`, see "Sales agents"), and
  `GET /bookings/internal/{id}` (`getBookingForService`: a service is not a
  person, and siblings read the number they act on).
- **What replaced the full number in the console:** `bookingItemId` on every
  guest-list row and on each item of an authenticated booking read (never on a
  public view), the attendee edit by item
  (`PUT /bookings/{bookingId}/items/{bookingItemId}/attendee`; the by-number
  path `PUT /bookings/{bookingId}/tickets/{ticketNumber}/attendee` put the
  credential in every access log and is deleted, after 0 calls on both hosts
  in the retained nginx logs, 2026-11-06), and a search by the whole number:
  `search` on the guest list's page, or
  `GET /bookings/by-event/{id}?ticketNumber=` (any case, dashes optional; that
  ticket's row or `[]`, ownership checked first). **Never match a ticket number
  in part**: "whose number contains 7K" gives a masked number away a symbol at a
  time.
- **There is no switch any more.** `app.booking.mask-ticket-numbers`
  (`BOOKINGS_MASK_TICKET_NUMBERS`) was the rollout device while the console
  moved off edit-by-number and in-browser search; both cells ran it `true`
  (staging and production, 2026-11-06) and it was then deleted. A host's
  leftover `BOOKINGS_MASK_TICKET_NUMBERS` line is read by nothing. Never
  reintroduce a way to show a staff surface the whole number.
- **The ids on those same surfaces stop being credentials with V31** (next
  section): the public ticket pages are keyed by link tokens, and the id-keyed
  routes close behind `app.booking.id-links`. Until a cell is `legacy` or
  `closed`, a booking id or item id still opens its QR codes, and masking stops
  the casual copy, the export and the screenshot, not someone reading the raw
  JSON.

## Public ticket pages are keyed by link tokens (booking-service V31)

**Every public ticket page and QR image is reached by a random link token,
never by a record id.** The booking id and item id are on staff screens, scan
reports, support tools, logs and partner payloads, so while a page answered by
id, anyone who could read the id could open the QR codes. Each booking and each
ticket now carries `link_token` (128 random bits, `LinkTokens`, 32 lower-case
hex; V31 backfilled 122 from `gen_random_uuid()`).

- **The token routes** (`TicketController`, `BookingController`; GET, anonymous,
  exact paths in `SecurityConfig`, each `{token}` pinned to `[0-9a-f]{32}`):
  - `/bookings/view/{bookingToken}`: the PII-free JSON view, the checkout's
    status poll. Replaces `/bookings/public/{id}`.
  - `/bookings/view/{bookingToken}/tickets`: the buyer's page, every QR.
  - `/bookings/ticket/{itemToken}`: one ticket's page, for its holder.
  - `/bookings/ticket/{itemToken}/qr(.png)` and the `/brand/...` alias: one QR,
    the image in every email and page and the WhatsApp media path. It names
    neither the booking nor the ticket number.
- **Every link we send is built in `TicketRenderingService`** (`bookingPagePath`,
  `holderTicketPath`, `ticketQrPath`), from tokens. Never build one from an id.
- **The buyer's token goes to the buyer only**: `viewToken` on the
  `POST /bookings` response (what checkout polls with) and on
  `GET /bookings/my` (`BookingService.toBuyerDTO`). Never in `toDTO` itself,
  which also builds the confirm, cancel and reverse answers for payment-service
  and staff. Never on a staff view, a public view, the S2S read or a log line.
  `RequestPaths.forLog` replaces a token segment with `****`.
- **A page opened by ID never embeds a token.** It renders exactly as before
  V31 (images keyed by the booking id and ticket number, or the item id).
  Otherwise anyone holding an id could collect the tokens while the id routes
  are open and keep the tickets after they close. `idPage_rendersAsBefore_andNeverEmbedsAToken`.
- **The id routes close behind `app.booking.id-links`** (`IdLinkPolicy`,
  `BOOKINGS_ID_LINKS`): `open` (default, today's behaviour), then `legacy` (only
  bookings created before `BOOKINGS_ID_LINKS_LEGACY_BEFORE`, an instant AFTER
  the V31 image finished rolling out; `legacy` without it fails the boot), then
  `closed`. Refused = the same 404 as an unknown id. It governs
  `/bookings/public/{id}`, `/bookings/{bookingId}/tickets` and its QR images,
  and `/bookings/tickets/{itemId}` and its QR. A sales agent's sale shows no
  ticket by id in any mode ("Sales agents"). Move to `legacy` once every client
  polls `/bookings/view/{viewToken}`; to `closed` once the last legacy booking's
  event has ended and `booking_id_link_total{outcome="served"}` is flat. Then
  delete the id routes and the switch.
- **V31 keeps the column DEFAULT on purpose**: during the rolling update the
  previous image inserts rows without the column, and the volatile default
  gives each its own token. Adding the columns rewrites `bookings` and
  `booking_items` under an ACCESS EXCLUSIVE lock, bounded by
  `lock_timeout = 10s` (the migration fails and the old pod serves on, rather
  than every booking request queueing). `LinkTokenPostgresIT`.
- **A super-app scanner's `/scans/me` rows carry no `bookingId`**
  (`ScanReportController.forCaller`): such a scanner is anyone whose number an
  organizer added, and a booking id names every ticket of a booking, other
  events' included. The organizer's own team keeps it.

## A MERCHANT_ADMIN's token carries NO `merchantId` claim — the organization is the scope

**Step 2 of the organizations plan removed `AuthService.resolveMerchantIdClaim`
and its login-time loyalty lookup.** A merchant admin's scope is now the
ORGANIZATION their session acts for: `orgId` + `orgRole` + `products` (V39),
which loyalty (InnRewards V51) and marketplace-service each read directly.

- **Why the claim went.** It was minted from loyalty's `merchants.admin_email`
  — one email per merchant — and was withheld whenever that email matched more
  than one merchant, so an admin running two businesses had no scope at all,
  and a colleague could never be added. The organization carries both: several
  people per business, several businesses per person (picked through
  `POST /auth/organization-context`, never guessed).
- **The consumers decide authority from the ORG claims, not the role.** Both
  loyalty and marketplace grant their merchant-admin authority only to an
  OWNER/ADMIN of an organization holding THEIR product (`loyalty` /
  `marketplace`); a bare `MERCHANT_ADMIN` role grants nothing there. So a
  marketplace-only business cannot administer loyalty, and an ADMIN colleague
  with no staff role at all can sell.
- **Shop staff keep their row-stamped claims.** SHOP_ADMIN / SHOP_USER still get
  `merchantId` + `shopId` from their `User` row (no network call) — moving shop
  staff under organization membership is a separate design change.
  `MerchantIdClaimTest` pins both halves.
- **`ShopStaffService.resolveCallerMerchantIds`** asks loyalty
  `GET /loyalty/internal/merchants/ids-by-organization` for the session
  organization's merchants — only when the caller RUNS it (OWNER/ADMIN, read
  live from `organization_members`, so a demotion bites at once). Best-effort:
  any miss is an empty set, and an empty set fails every ownership check
  closed. Pinned by `LoyaltyMerchantIdsByOrganizationContractTest` and
  `ShopStaffServiceTest`.
- **In `ShopStaffService`, that organization is the ONLY source of a merchant
  admin's merchant scope — a row-stamped `loyaltyMerchantId` never adds to it.**
  The stamp says where a
  shop-staff account WORKS. It used to be folded in "defensively", which made a
  cashier who gained MERCHANT_ADMIN (a service-request approval to sell on the
  marketplace) an administrator of every shop of their EMPLOYER's merchant:
  `/mine`, `by-shop`, creating shop admins there with an email they chose,
  resetting its staff's passwords. The shop hat is untouched: the shop-scoped
  paths read `loyaltyShopId` directly, so such an account still sees and resets
  its own shop when it is that shop's SHOP_ADMIN. Merchant-admin password
  resets resolve the organization too — they compared the caller's stamp,
  which a real merchant admin never has, so every one was a 404. They reach
  only a PLAIN shop-staff account (no role beyond SHOP_ADMIN / SHOP_USER /
  CUSTOMER, no organization membership); one that runs or works in a business
  resets its own password. Pinned by the `twoHats_*` cases in
  `ShopStaffServiceTest`.
  **Loyalty's half is closed by InnRewards #193.** A two-hat account's token
  still carries the shop claims (`merchantId`/`shopId` are minted for any
  holder of a shop role). Loyalty's `JwtFilter` now grants the organization's
  merchant-admin hat to a token with ANY shop scope only when that organization
  owns the pinned merchant (the employer promoted its own staff). Otherwise the
  token is shop staff there and nothing more. Before #193, `MerchantAuthz`
  checked the pin first, so such a cashier was a merchant admin pinned to their
  EMPLOYER: free voucher issue there, and refused on their own organization's
  merchants. Running a second business needs a second account.
- **Retired with the email binding:** `/users/internal/merchants/{id}/admins`
  (marketplace now calls `/users/internal/organizations/{id}/admins`) and
  `/users/internal/merchants/assigned` (backed loyalty's removed
  `?unassigned`).
- **`GET /admin/organizations`** (`organizations:read`, SUPER_ADMIN via its
  wildcard; not granted to PRODUCT_OFFICER/MANAGER, whose remit V35 left
  deliberately undecided) is the directory an operator picks from when acting
  on a business's behalf — loyalty's merchant create and marketplace's
  on-behalf listing now take an ORGANIZATION id, and `/organizations/**` only
  lists the caller's own. Filters are appended Criteria predicates (never a
  null bind); the sort ends on `id` so paging is a total order. Pinned by
  `AdminOrganizationControllerTest`.
- `Listing.merchantId` in marketplace-service now holds the seller's
  ORGANIZATION id (the API name was kept). `GET /admin/organizations` is the
  registry for it — **not** `GET /admin/users/merchants` (account `userUuid`s)
  and no longer `GET /loyalty/merchants`.

## Service requests can be REJECTED (user-service V36)

`PUT /admin/service-requests/{id}/reject` with a required `{ "reason": "..." }`.

- **Why it had to exist.** `Status` was `PENDING, APPROVED` only and there was no
  reject endpoint, so an admin who decided against a request had **no action
  available** and it stayed PENDING forever — the queue could not drain. The
  console was already rendering, filtering and counting a `REJECTED` status the
  database could not store.
- **`reason` (requester's) and `decision_reason` (reviewer's) are different
  columns.** `service_requests.reason` is NOT NULL and holds the applicant's own
  justification; writing the admin's words there would overwrite it. V36 adds
  `decision_reason`, nullable — null on every pre-V36 row and on an approval
  with no note. Required on a reject: a refusal that does not say why is what
  makes people re-submit the identical request.
- **No CHECK change was needed** — V4 declared `status` as a bare `VARCHAR(32)`.
  And the pending-uniqueness index is scoped `WHERE status = 'PENDING'`, so a
  rejected row does **not** block re-requesting the same bundle. A rejection
  decides one request; it is not a standing ban.
- **Reject grants nothing** — the only mutation is on the request row. Pinned by
  `ServiceRequestRejectTest`.
- **Same permission as approve** (`service-requests:approve`), deliberately: both
  are the power to *decide*. A role that could approve but not reject could only
  ever say yes, recreating the undrainable queue.
- **Both outcomes now notify the requester** via `ServiceRequestDecided` +
  `@TransactionalEventListener(AFTER_COMMIT)` → `UserNotificationDispatcher`.
  Approval used to be silent — a merchant learned their request was granted by
  noticing a new menu item. AFTER_COMMIT so a rolled-back decision never
  announces itself; the approval copy tells them to sign in again, because the
  grant rides in the JWT and is invisible until a fresh token is minted.
- **Both decision paths throw TYPED exceptions** (`NotFoundException` → 404,
  `ResponseStatusException` → 400 naming the status already held). A bare
  `RuntimeException` is collapsed by `GlobalExceptionHandler` into a 400 reading
  *"We couldn't process your request. Please try again."*, which invited an admin
  to retry an operation that can never succeed and hid that a colleague had
  already decided the row. `approve` was fixed alongside `reject` — its Swagger
  had been documenting a 404 it did not actually return.

## Pending registrations can be REJECTED (user-service)

`PUT /admin/users/{id}/reject` with a required `{ "reason": "..." }` (≤ 1000,
sent to the applicant verbatim) — `RegistrationRejectionService`, behind
`AdminRegistrationController`.

- **Why it had to exist.** `POST /auth/register` leaves an account unapproved and
  inactive, and the console's only action on it was Approve (the first
  `PUT /admin/users/{id}/active` with `true`). A registration nobody wanted stayed
  pending forever, and its email, phone and BPO / tax number stayed taken, so the
  applicant could not even fix a typo and register again.
- **Rejecting FREES THE DETAILS (owner decision, 2026-10-08).** The never-approved
  account is DELETED with the business its registration created: the tenant
  profile, and every organization the applicant OWNS and CREATED
  (`created_by_user_id` = the account) with its members and products (V39
  cascade). The same email, phone and BPO register again. Not a status: there is
  no REJECTED account state, and the `id` is a 404 afterwards — approve included.
- **Every table that referenced the registration was decided** (the class javadoc
  is the table). Deleted explicitly, because they have no cascade:
  `tenant_profiles`, `refresh_tokens`, `devices`, the `otps` keyed by the
  account's email and phone (a reset code requested while pending must not set a
  re-registration's password), the created `organizations`. Cascaded:
  `user_roles`, `user_default_services`, `mfa_backup_codes`, `service_requests`,
  `organization_members`, `organization_products`, `team_member_event_assignment`
  (`created_by_user_id` / `reviewed_by` are SET NULL). Kept: `audit_events`,
  `notifications` (V37: history), the support logs, the DTX device-security
  tables (keyed by MSISDN, about the banking-core customer), `otp_retry_attempts`,
  `pending_registrations`, `revoked_tokens`.
- **Refused, with nothing changed:** approved — 409 `registration_already_decided`
  (deactivate it instead; a decided account is never deleted); a staff account —
  409 `use_staff_endpoints`; a SUPER_ADMIN — 403; and 409
  `registration_business_in_use` with `data.reason`: `other_members` (anyone else
  in the business it created), `loyalty_merchant`, `team_members` (accounts name it
  as organizer — `ON DELETE RESTRICT`; team members were retired by V55 but
  their accounts were never deleted, so old rows can still name an organizer),
  `customer_account` (a `customer_profiles` row: that is a super-app customer, not
  just an applicant) and `sole_owner_elsewhere` (it is the only OWNER of somebody
  else's business, which would be orphaned). A membership in somebody else's
  business is simply removed with the account (and named in the audit row).
- **Two phases, because InnRewards is asked in between.** A read-only
  `TransactionTemplate` phase assesses; with NO transaction open, InnRewards is
  asked whether it holds a loyalty merchant for each organization to delete; then
  ONE write transaction locks the account row (`UserRepository.lockById`) and
  assesses AGAIN. Anything different — gone, approved, refused now, another set of
  organizations — is 409 `registration_changed` ("Refresh and try again"):
  InnRewards vouched for the old set only.
- **The InnRewards check is STRICT.** `LoyaltyServiceClient.merchantIdsForOrganizationIfKnown`
  returns `Optional.empty()` for every unknown — no internal token, any non-2xx
  (a 401 is not an answer), connect/read failure, a body without the
  `merchantIds` array, a malformed id (never skipped: still a merchant), an
  `organizationId` echo naming another organization — and that is 503
  `registration_check_unavailable`. Only a well-formed 2xx with `[]` clears an
  organization. `merchantIdsForOrganization` stays FAIL-OPEN (empty list) for
  `ShopStaffService`, where an empty set fails its ownership check closed — the
  same "unknown" means opposite things to the two callers, hence two methods.
  `LoyaltyMerchantIdsIfKnownContractTest` pins every shape.
- **Approval takes the same row lock.** `UserAdminService.setActive` reads its
  target with `lockById`, so approve and reject on one registration serialise:
  whichever commits first wins; an approval after a rejection is 404, a rejection
  after an approval 409 `registration_already_decided` (or `registration_changed`
  when the approval lands between the reject's phases — pinned with real
  transactions by `RegistrationRejectionPostgresIT`).
- **REQUIRED audit, last statement** (`USER_REGISTRATION_REJECTED`, after a
  flush; 503 `audit_unavailable` rolls everything back). Actor = the admin's
  email; target = the account's `userUuid` (type USER); metadata: `reason`,
  `userId`, `organizationsDeleted`, `membershipsRemoved`, `businessName`, and the
  email and phone MASKED (`t****@domain`, `****4567`) — enough to recognise the
  applicant later without the chain holding the details of someone turned away.
- **The notice goes AFTER COMMIT** (`RegistrationRejected` →
  `RegistrationRejectionListener` → `UserNotificationDispatcher`, email then
  WhatsApp), carrying the contact details captured BEFORE the delete. No
  `fallbackExecution`, and no in-app notification (the account is gone). A
  rejection that rolls back tells nobody.
- **Same permission as approving** (`users:activation:write`), as with service
  requests: both are the power to decide a registration.
- **Not reached, known residuals:** marketplace-service has no internal lookup by
  organization, so a listing a SUPER_ADMIN created on behalf of a pending
  registrant's organization keeps the deleted id — don't add a lookup just for
  this without a decision. A loyalty merchant created in the moment between the
  InnRewards check and the commit is not seen either.
- **The System Users list order (owner decision, 2026-10-08):** `GET /admin/users`
  returns `SUPER_ADMIN` holders (the seeded owner and any deputies, V52) first,
  then everyone else; within each,
  by first name then last name, case-insensitive (`Locale.ROOT`), no name last,
  ties by id. One comparator, `AdminUserOrder.SYSTEM_USERS`, applied in Java after
  loading on every branch (the list is unpaged); `AdminUserOrderTest` and
  `AdminUserListOrderTest`.
- **The System Users list's phone and roles (owner decisions, 2026-11-04):**
  - `phoneNumber` is the SIGN-IN phone. A staff row has none and carries the
    staff profile's `contactPhone` instead, but only for a caller holding
    `staff:read` (wildcard-reserved). `users:read` can sit on a custom role,
    which must not get every staff member's number. `AdminUserListContactPhoneTest`.
  - The seeded owner has no phone: V54 cleared the `0000000000` placeholder and
    `DataInitializer` seeds none.
  - A SUPER_ADMIN row lists `SUPER_ADMIN` alone (plus any business built-in, which
    carries scope the wildcard does not). Display only
    (`UserResponseDTO.consoleRoles`): the account keeps every role, they apply
    again on demotion, and `GET /admin/super-admins` lists them all.

## Suspending one service of a business (user-service V53)

**`POST /admin/organizations/{id}/products/{product}/suspend` (reason
required) and `.../reinstate` (`organizations:manage`, SUPER_ADMIN only) switch
ONE of a business's services off and on.** Not a delete: the
`organization_products` row stays, with who suspended it, when and why
(`suspended_by` / `_at`, `suspension_reason`), cleared on reinstate. Owner
decisions (2026-11-03): ticketing suspension withholds the organizer role at
the mint; loyalty suspension also stops cashiers and till keys; a ticketing
suspension is refused while the business has events on sale.

- **Why the product list alone was not enough.** Only ACTIVE products reach
  the token's `products`, and loyalty and marketplace scope a business's admins
  on it, so those admins stopped at the next token already. But ticketing
  (event, booking, seat) authorises on the person's own `EVENT_ORGANIZER` role,
  and loyalty treats shop staff and till keys as cashiers from their own
  merchant and shop claims. Neither looks at the business's products.
- **The mint withholds the roles** (`ServiceSuspensionFilter`, called from
  `AuthService.buildResponse` before any claim that keys on a role):
  `EVENT_ORGANIZER` (and so `organizerUuid`) from the people a ticketing
  suspension was placed on (next bullet; fail closed: events belong to the
  person, so a second business of theirs loses ticketing too); `SHOP_ADMIN` /
  `SHOP_USER` (and so `merchantId` / `shopId`) from an account whose
  `loyalty_merchant_id` is in `suspended_loyalty_merchants`. The account itself
  is untouched; the roles return at the first token after a reinstate.
- **A ticketing suspension stays on the people it was placed on
  (`suspended_organizers`, V63, owner's go 2026-12-26, no ticket).** They are
  listed as it is written, and the mint reads the list
  (`SuspendedOrganizerRepository.isSuspended`), never who owns the business
  today.
  - **Who it is placed on** (`ServiceSuspensionService.reachOf`, the one rule):
    every OWNER, whether or not they hold the organizer role, and any other
    member who holds it and belongs to no other business with ticketing
    (`findInAnotherTicketingBusiness`: an ACTIVE organization with ACTIVE
    ticketing), because this business is the only one it can be for. The
    `events_on_sale` question is about the same people.
  - **Everyone else keeps the role.** A member whose role may be for another
    business is left alone and named to the operator: `otherOrganizers` on the
    suspend answer (absent when there are none), `userUuid`s on the audit row.
    One of them may still be who runs this business's events, and then the
    operator takes the role away with `PUT /admin/users/{id}/roles`. Someone who
    left the business before it was suspended is neither reached nor named.
  - Only reinstating gives the role back: a change of ownership or membership
    does not, and someone made an owner afterwards is not reached. **To let one
    listed person go**, reinstate and suspend again: every suspension lists its
    people afresh.
  - **A build that does not know the list** (a rollout's old pod, or a rollback)
    changes the product row alone. A suspended business that lists nobody
    reaches its current owners, as that build had it, and a list left behind
    withholds nothing once the service is ACTIVE.
- **Loyalty merchants are read from InnRewards AT SUSPEND TIME**
  (`merchantIdsForOrganizationIfKnown`, strict: unknown is 503
  `loyalty_check_unavailable`) and kept in `suspended_loyalty_merchants`, so no
  sign-in or till exchange ever asks InnRewards (the login-time loyalty lookup
  was removed on purpose). The suspension signs those cashiers out
  (`TokenVersionBumper.bumpAllAtMerchants`, one UPDATE ... RETURNING), moves
  every live till key of those merchants to a new epoch
  (`PosApiKeyService.stopKeysOfMerchants`, not revoked), and the exchange
  refuses a listed merchant's key (`401 pos_key_rejected`, reason
  `merchant_suspended`). `ShopStaffService` drops listed merchants from a
  merchant admin's scope.
- **Ticketing asks event-service first** (`GET /events/internal/live-event-count`,
  internal trio: controller token, `/events/internal/*` permitAll,
  `event-internal-deny`): published, not deleted, not rejected, not ended, for
  the people the suspension would be on who hold `EVENT_ORGANIZER`. Above zero
  is 409 `events_on_sale` (`data.liveEvents`); no answer is 503
  `ticketing_check_unavailable`. `EventServiceClient` is user-service's first
  call to event-service (pooled, in `OutboundClientsArePooledTest`).
- **Order:** read-only checks, then the remote questions with NO transaction
  open, then one write transaction that locks the product row
  (`lockByOrganizationIdAndProduct`), re-checks, writes, signs every member out,
  and seals a REQUIRED audit (`ORGANIZATION_PRODUCT_SUSPENDED` /
  `_REINSTATED`) last. The owners and admins get an in-app notice and an email
  after commit (`ServiceSuspensionListener`, types `SERVICE_SUSPENDED` /
  `SERVICE_REINSTATED`). Reinstate signs nobody out (an ADD never does).
- **Approval never brings a suspended service back:** `grantProduct` refuses
  it (409 `product_suspended`), rolling the whole approval back. Reinstate is
  the one way.
- `GET /admin/organizations` lists `suspendedProducts` beside `products`.
- **Residuals, stated:** an organizer can publish an event between the
  live-event check and the commit (it stays live, unmanaged, until
  reinstated); a loyalty merchant created for the business after the
  suspension is not listed, so its cashiers are not stopped; a cashier's or
  till key's token dies at once only through Redis (the 15-minute TTL is the
  backstop, as for every revocation).
- **Deploy of V63:** user-service alone. One new table, filled with the current
  owners of every business whose ticketing is suspended. Rollback is a clean
  `set image` (the owners are then read at each sign-in again).
- Pinned by `ServiceSuspensionServiceTest`, `ServiceSuspensionFilterTest`,
  `ServiceSuspensionIT` (who it is placed on, a change of membership through the
  real endpoints, a later owner, two businesses, what an older build leaves
  behind) and `SuspendedOrganizersMigrationPostgresIT` (the backfill).

## Organizations — the business is the tenant (user-service V39)

`organizations` + `organization_members` (`OWNER` / `ADMIN` / `STAFF`) +
`organization_products` (`ticketing` / `loyalty` / `marketplace`). Until V39 a
"tenant" was a PERSON: roles sat on one account, merchant scope was recovered
from loyalty's `merchants.admin_email`, nobody could add a colleague, and an
admin running two businesses got no `merchantId` claim at all. This was **step 1**
of the organizations plan: user-service only, additive, safe to ship to
production ahead of everything else. Step 2 (the section above) moved loyalty and
the marketplace onto it.

- **The token gains `orgId`, `orgRole`, `products` — additively.** An account
  with no organization mints a token byte-identical to pre-V39; one with an
  organization gains exactly those three claims and nothing else changes.
  Pinned by `OrganizationClaimsTest`. After the backfill every organizer and
  merchant admin is in the second group, so their tokens DO change shape —
  additively, which every consumer already tolerates.
- **Which organization a session acts for is never guessed.** Exactly one
  ACTIVE membership → chosen automatically. Several → none, the auth response
  carries `organizationSelectionRequired: true`, and the person picks through
  `POST /auth/organization-context` (the refresh token as Bearer +
  `X-Device-Id`, body `{ organizationId }`). Same reason the `merchantId`
  claim is withheld from a multi-merchant admin: a pick we made would
  attribute their actions to a business they did not choose.
- **The choice rides the REFRESH ROW (`refresh_tokens.organization_id`)**, same
  lifecycle as `phone_proof`, because `/auth/refresh` re-derives claims from the
  live user. Unlike `phone_proof` it can change — that is how switching works —
  and it is **re-validated on every rotation**: removed from the organization,
  or the organization suspended, and the next refresh falls back to the
  default. A role change or a removal also bumps the member's `tokenVersion`,
  so authority that was taken away dies with the access token at once rather
  than at expiry. An ADD does not: it only grants, and the new organization
  arrives at the member's next refresh — behind the MFA guard below.
- **Phone-proof sessions carry no organization claims and cannot switch**
  (403 `organization_context_not_allowed`), for the same reason they carry no
  `merchantId`: a phone proof is not a staff login.
- **Nor can they administer a business (FC-90, 2026-12-08).** The claims alone
  were not enough: `/organizations/**` and `/users/me/service-requests` identify
  the caller by `userUuid` and read authority from the live
  `organization_members` row, so a stolen Super app session could add an
  attacker's own account as ADMIN or OWNER. Every phone-only mint (the Super
  app's `/auth/exchange`, a gate sign-in) now carries `phoneProof: true`
  (`JwtUtil.PHONE_PROOF_CLAIM`, omitted on every other token), and `JwtFilter`
  answers it 403 `phone_session_not_allowed` on those paths
  (`PhoneProofSession.isBusinessPath`, decoded path) before the session read.
  Business administration is the Foundry portal's, behind password and 2FA.
  The Super app never called them (staging logs; its "team members" are gate
  scanners, in event-service, untouched). **A new business surface in
  user-service goes in `isBusinessPath`.** Residual: a token minted before the
  deploy carries no marker, for up to its 15 minutes. Pinned by
  `JwtFilterPhoneProofSessionTest` and `PhoneProofScopeTest`.
- **Belonging to an organization requires 2FA** (`MfaPolicy.isSystemUser`),
  whatever the roles say: a plain CUSTOMER added as STAFF now works for a
  business and is challenged like staff. Fails CLOSED. The **refresh MFA guard skips phone-proof
  families**: what they mint is CUSTOMER-only with no scope claims — the same
  authority the exchange login grants without a second factor — and without the
  skip a shopper added as STAFF lost their super-app session at the next
  refresh, with no enrolment flow in the app. Pinned by the two
  `refresh_*OrganizationMember*` cases in `AuthServiceTest`.
- **Authority inside an organization is ordered OWNER > ADMIN > STAFF.** Any
  member may read it; OWNER/ADMIN edit it and list members; an OWNER adds or
  removes anyone and is the only one who changes roles; an ADMIN adds or
  removes STAFF only. The last OWNER can be neither demoted nor removed (409
  `last_owner`), so an organization can never be orphaned. Non-members get a
  404 indistinguishable from a missing organization — no existence oracle.
- **Products are granted by service-request APPROVAL.** The request is stamped
  at submission with the organization it is FOR (the session's organization if
  the requester is OWNER/ADMIN there, else the one they own); approval grants
  the product to that organization, else to their sole owned one, else creates
  one for them (approving a business product is what makes them a business).
  An owner of several with nothing stamped is **skipped with a WARN, never
  guessed**. The user-level bundle and role are still granted exactly as
  before — roles remain how every service authorizes today.
- **Registration** creates the organization in the same transaction as the
  user (every self-registered account owns a business), named after the
  business when there is one and after the person otherwise.
- **The backfill** (V39 itself) gives every `EVENT_ORGANIZER` /
  `MERCHANT_ADMIN` account one organization it OWNS, named from its tenant
  profile or the person, with products from `user_default_services`
  (normalised, unknown values skipped). Customers and platform staff get none.
  Pinned against real Postgres by `OrganizationBackfillPostgresIT`.
- **S2S for step 2's consumers:** `GET /users/internal/organizations/names?ids=`
  (≤ 200 per call) and `/{organizationId}/admins` — both behind the existing
  `/users/internal/**` permitAll + `user-internal-deny`. Gateway route
  `user-organizations-route` (`/organizations/**`), pinned by
  `GatewayRouteTableTest`.
- **Every response that issues a session carries the scope, INCLUDING
  `POST /auth/mfa/enroll/complete`** — `organizationId`, `organizationRole`,
  `organizationProducts` (the token's `products`, so a client gates menus
  without decoding the JWT) and `organizationSelectionRequired`. Enrolment is
  where every staff account's FIRST sign-in ends (belonging to an organization
  forces 2FA), and it used to return only the tokens, so a colleague's first
  session never learned which business it acted for or that it had to pick.
  `MfaEnrollCompleteResponseDTO.from` copies them; pinned end to end by
  `OrganizationColleagueSignInIT` (an ADMIN colleague with NO platform role,
  and one who also owns a business of their own).
- **A colleague must already have an account with an email** —
  `POST /organizations/{id}/members` adds, it does not create. Today that is a
  super-app customer who reached tier 2, or a self-registered portal account
  (which always creates the registrant's OWN organization, so they then belong
  to two and pick at every sign-in). There is no invite-by-email flow yet.
- **Step 2 has landed**: the `merchantId` claim and its login-time loyalty
  lookup are gone for merchant admins, and loyalty + marketplace scope on
  `orgId` instead — see the section above. Those three changes deploy
  together.
- Every membership and product change is on the tamper-evident chain
  (`ORGANIZATION_*`), target = the organization id, the affected person named by
  `userUuid` — never by email.

## Super-app customers federate from the InnBucks middleware (`POST /auth/exchange`)

**Two audiences, two identity providers, one token shape.** Merchants and admins
log in HERE with a password through the admin portal — unchanged. The super app's
CUSTOMERS log in at the **InnBucks middleware** (`POST /auth/client-service/user/login`),
whose `accessToken` this fleet can neither verify (no key) nor introspect (no
endpoint — measured for InnRewards V42, do not re-try). So the middleware signs a
**short-lived RS256 assertion** (`iss`/`aud` as provisioned, `sub` = phone, `jti`,
`iat`, `exp − iat ≤ 300s`) after each login, and the app trades it at
`POST /auth/exchange` for a normal CUSTOMER access + refresh token. Everything
gated on `hasRole('CUSTOMER')` — marketplace orders above all — then works with
no further change and cannot tell how the customer proved themselves.

- **The assertion contract is loyalty's, verbatim.** `FederationAssertionVerifier`
  is `RegistrationAssertionVerifier` carried across so the middleware signs ONE
  shape for the whole fleet; keep them in lock-step. The **audience differs on
  purpose** (`innbucks-foundry` vs `innbucks-loyalty`): a registration proof must
  never double as a login, and the verifier requires both `iss` and `aud`.
- **A post-dated assertion is refused** (FC-85, 2026-12-08): an `iat` more than
  30 s ahead (`FederationAssertionVerifier.CLOCK_SKEW_SECONDS`, the same skew as
  `exp`) is `iat is in the future`. jjwt checks only `exp` and `nbf`, so an
  assertion dated a year ahead with a five-minute life was accepted and stayed
  usable (once) until then. **Still open in the twin:** loyalty-service's
  `RegistrationAssertionVerifier` (InnRewards repo) is kept in lock-step with
  this verifier and needs the same check; nothing in this repo flags it.
- **Only ever a CUSTOMER — enforced in TWO places, because the guard alone was a
  hole.** `FederatedLoginService` refuses a phone belonging to an account with NO
  customer role (`not_a_customer`), except a business owner, who gains CUSTOMER
  there (see "One account for the app and the business"). That check reads like it delivers the
  headline, and for a *pure staff* account it does. **It never did for a DUAL-role
  account**: a merchant admin who also shops holds both roles, passes the guard,
  and `buildResponse` used to hand back every role it found plus the `merchantId`
  scope claim — so phone possession alone reached every merchant surface in the
  fleet (marketplace's payout destination among them), having never passed the
  MFA challenge `MfaPolicy.required` mandates for a system user on the password
  path. `AuthService.refresh`'s MFA guard did not catch it either: it checks a
  secret is *enrolled*, not that it was *used*, and an active merchant admin is
  force-enrolled.
  So the session is now **SCOPED at the mint** (`issuePhoneProofToken`): roles
  narrowed to `CUSTOMER`, and the `merchantId` / `shopId` / `organizerUuid` scope
  claims withheld — a claim naming authority the roles no longer grant is worse
  than no claim, since it waits for the first consumer that trusts the claim
  alone. **A merchant admin CAN be a customer on the same number** (the operator's
  explicit requirement, 2026-09-22): they shop in the super app and sell in the
  admin portal behind password + MFA, and the account itself is untouched. The
  earlier note here — "a staff member who also shops must use a different number"
  — was the workaround for the hole, not a policy; it is gone.
  Pinned by `PhoneProofScopeTest` and the dual-role case in
  `FederatedLoginServiceTest`.
- **The scope rides the REFRESH ROW (`refresh_tokens.phone_proof`, V38), not the
  access token.** `/auth/refresh` re-reads the LIVE user and re-derives claims
  from their current roles, so a login-time narrowing kept anywhere else would
  evaporate on the first rotation — the same shape as the refresh MFA guard
  above. Stamped once when the family is minted and copied onto every successor,
  exactly like `device_id_hash`. Default FALSE, which is the truth for every
  pre-V38 row rather than a guess.
- **One use per assertion.** The `jti` is SETNX'd in Redis for the assertion's
  remaining lifetime + 60s grace BEFORE any account work. If Redis cannot answer
  the login is refused with a retryable **503** — a session that could not be
  replay-checked is not issued. Redis is boot-required on every cell, so this is
  an outage signal, not a routine path.
- **It mints a LOGIN token, not a new token shape.** `AuthService.issuePhoneProofToken`
  runs the same `buildResponse` every password login and refresh goes through:
  same claims, same refresh family, same tokenVersion revocation, so no consumer
  needs to learn a second format. What differs is the **content** of the roles
  claim (see the scoping above), never the shape. **Still do not add a
  roles-EMPTY variant here** — that token is loyalty's, deliberately inert
  fleet-wide, and a phone-proof session is the opposite: a fully ordinary
  CUSTOMER session that simply declines to also be a staff one.
- **First sign-in creates the customer, shaped exactly like
  `OtpService.materializeOrRefreshLocalAccount`** (CUSTOMER, active, approved,
  placeholder name, tier-1 profile with `phoneVerified` stamped) with one
  difference: **no chosen password**. `users.password` is NOT NULL, so an
  unusable random Argon2 hash is stored; nobody ever knows the plaintext. The
  OTP-gated forgot-password flow can set one later. A lost create race
  (`DataIntegrityViolationException` on the phone unique index) re-reads the
  winner's row rather than failing the customer.
- **The assertion is a phone proof** and is treated like an OTP verify: it stamps
  `phoneVerified`/`phoneVerifiedAt` and calls `loyaltyServiceClient.promoteUserByPhone`
  (best-effort), so loyalty projections activate on first sign-in without an SMS.
- **Every refusal is one opaque `401 "Assertion rejected"`**; which check failed
  goes to the audit log as `AUTH_FEDERATED_LOGIN_REJECTED` with a `failure_reason`,
  **once a configured key has verified the signature** (2026-12-17). Junk before
  that (malformed, or signed by no configured key) is counted on
  `security.audit.skipped{endpoint=exchange,reason=bad_assertion}` and writes no row.
  Off by default = **404**; enabled with a blank key = **503** plus a
  HALF-PROVISIONED boot ERROR (`FederationProvisioningCheck`). Env:
  `AUTH_FEDERATION_ENABLED` / `_PUBLIC_KEY` / `_PREVIOUS_PUBLIC_KEY` / `_ISSUER` /
  `_AUDIENCE` / `_MAX_TTL_SECONDS` in `deploy/cells/cell.<iso>.env` (committed OFF,
  enabled per host in the gitignored local file).
- **A malformed key FAILS THE BOOT, so the key's one-line form matters.** An
  env-file value is one line, so the PEM arrives with its breaks as literal
  two-character `\n` escapes (or none at all). Every PEM parser in the fleet
  (this verifier and the five `JwtUtil`s here) drops those escapes before
  Base64-decoding. Before that, the backslash was "Illegal base64 character 5c":
  the first production enablement (2026-10-02) crash-looped user-service on
  exactly that, and `JWT_PUBLIC_KEY` would have taken down every service at
  step 1 of the RS256 migration. Only `\n`/`\r` are dropped; any other stray
  character still fails the boot, on purpose. Pinned by
  `FederationAssertionVerifierTest.provisionedKeyShapes_areAccepted`,
  `JwtUtilRs256Test` and each service's `JwtUtilPublicKeyPemTest`. Before
  restarting, check the value with the decode-and-fingerprint command beside
  `AUTH_FEDERATION_PUBLIC_KEY` in `cell.zw.env`.
- **Gateway: `auth-exchange-route`** — POST-only, exact path, IP-keyed fail-safe
  limiter (`AUTH_EXCHANGE_RATE_LIMIT_*`, 5/20), ordered before the limiter-free
  `/auth/**` catch-all; pinned in `GatewayRouteTableTest`.
- **What still needs the middleware team:** sign the assertion at login and hand
  over the public key. Until then the endpoint stays off and the super app has no
  path to any `CUSTOMER`-gated endpoint — that is the documented state, not a bug.

## Our own customer sign-up is retired (user-service, FC-89)

**Super app customers register and sign in through the InnBucks IT
middleware, which reaches us only at `POST /auth/exchange` (owner decision,
2026-12-08: "anything to do with the customer is done by IT authentication,
not ours").** Our own customer sign-up, `/auth/customer/**` (tier 1 to 4 and
the tier lookup) and `/auth/otp/**` (the customer OTP request and verify), is
switched off: `auth.customer-registration.enabled` (`AUTH_CUSTOMER_REGISTRATION_ENABLED`,
default false) makes every request under those prefixes, any method, a 404
before anything is read (`CustomerSelfRegistrationSwitch`, a servlet filter
ahead of security; the path is matched decoded).

- **Why.** nginx logs showed 0 calls to them in about 10 days on staging and on
  production, against 26 and 351 calls to `/auth/exchange`. Live and unused,
  they carried three holes: tier 2 takes the phone from the body and only
  checks it was verified in the last 30 minutes (every Super app sign-in
  refreshes that), so anyone could set a customer's email and reset their
  password; tier 1 sent an SMS to any number behind a limiter keyed on a
  bearer the caller makes up; and both said whether a number was registered.
- **Never switch it back on as it is.** The code is still there, holes
  included. A host that needs it back needs tier 2 to take the phone from the
  caller's session first.
- Untouched: `/auth/exchange`, gate sign-in, business registration and its
  phone code, password reset, the device-security paths.
- Pinned by `CustomerSelfRegistrationSwitchTest`. `AuthControllerIT` and
  `UserAssociationFetchCountIT` switch it on for themselves, since they drive
  the old endpoints.

## One account for the app and the business (user-service, owner's go 2026-11-04)

**An InnBucks app customer can register a business on the number their app
account holds, and a business owner can sign in to the Super app on theirs. Both
end with ONE account holding CUSTOMER and the business role.** Before this,
neither order worked: registration only creates new accounts, so it refused
the app customer's number ("Phone number already registered"); and
registration gives the business role only, so `/auth/exchange` refused the
owner's number (`not_a_customer`). Found on staging when the owner tried it.

- **App customer, then business** (`BusinessRegistrationService`): the Foundry
  portal's `POST /auth/register` on a number whose account is exactly
  `[CUSTOMER]`, active, approved and not staff-profiled is 409
  `phone_code_required`. `POST /auth/register/phone-code` sends a code (and
  answers every other number the same way without sending one: "Forgot-password
  and the business code answer every identifier alike" below); the same
  registration with `phoneCode` then ADDS the business to that account: email,
  name (only while it is the `Customer Pending` placeholder), business flag,
  tenant profile, and one PENDING service request per service. **No role and no
  product until a SUPER_ADMIN approves** the requests in the service-request
  queue (the account is customer-only, so it is not on the System Users list
  yet; the request reason carries the business details). Not made inactive while
  it waits: that would sign the customer out of the app. Approval creates the
  organization, named from the tenant profile. The person sets a Foundry
  password with forgot-password on the new email; the approval message says so.
  REQUIRED audit `BUSINESS_ADDED_TO_EXISTING_ACCOUNT` (the email it sets is where
  resets go).
- **The code is its own**: `OtpService` keys it `business-registration:<phone>`,
  never the phone, so a customer OTP or a reset code can never add a business and
  this code signs nobody in. Its quota is its own. It is checked in a
  REQUIRES_NEW transaction, so a wrong guess stays counted when the registration
  then fails (three void it). Every refusal that does not need the code (pending
  request, BPO held elsewhere, changed account) comes BEFORE it, so they cost no
  code.
- **Gateway: `auth-register-phone-code-route`** (POST, exact path, IP-keyed,
  fail-safe, the OTP rates). The register route is an exact path with its own
  budget (IP-keyed since TIC-183), so the SMS endpoint needs its own.
- **A staff member's contact phone can never become a business**, with or
  without an account on it: "Phone number already registered", the same answer
  as any taken number, so it says nothing about who is staff.
- **Business owner, then app** (`FederatedLoginService.mayAlsoBeCustomer`): an
  approved, active account whose every role is EVENT_ORGANIZER or MERCHANT_ADMIN
  gains CUSTOMER (and a tier-1 profile) at its first Super app sign-in. The
  session is the scoped phone-proof mint as always. Shop staff and any staff
  role stay `not_a_customer`.
  A concurrent first sign-in's unique-index loss is retried like the create race.

## Forgot-password and the business code answer every identifier alike (user-service, 2026-12-17)

**`POST /auth/forgot-password` and `POST /auth/register/phone-code` answer an
identifier with no account (or one that gets no code) exactly as they answer
one that gets a code: the same 200 and body, the same 429 (message and wait)
on the same request, and no wait for, or failure of, the message.** Bot-abuse
review batch 5 ("data exposure"), no ticket (owner: these batches run without
tickets). Before: the phone-code endpoint answered four ways (409
`phone_code_not_needed` for no account, 200 and a text for an app customer, 400
"Phone number already registered" for any other account or a staff contact
phone, 409 `business_registration_pending`), and forgot-password counted only
an existing account's requests, so its 4th request in 10 minutes was a 429 only
when the account existed. Both told anyone which numbers and emails hold an
account. The gate code (`countGateSignInRequest`) is the model.

- **Every request spends the identifier's quota.** A request that sends nothing
  goes through `OtpService.countWithoutSending` (`countPasswordResetRequest`,
  `countBusinessRegistrationRequest`, and the gate's count): the same key, the
  key's lock, the same `enforceRetryQuota` (3 in 10 minutes, the stored
  30-minute lockout, the 20-a-day cap, refusals thrown after the commit), and
  for a phone the cell ceiling read with `OtpCellCeiling.peek` (the claim's
  rule, nothing counted; a refusal puts the count back, as a real send's claim
  refusal does). It never touches the key's code. **A new endpoint that answers
  "if it exists, we sent a code" counts this way; it never returns early.**
- **Who gets no code** (each the same answer, counted `not_sent`):
  forgot-password: unknown, deactivated, an INVITED staff account, a
  support-portal agent, a staff account asked for by phone; phone code: no
  account, an account that is not a plain customer, a staff contact phone, a
  business registration already waiting.
- **The message leaves after the answer** (`OtpService.issueAndDeliverInBackground`,
  on the `notificationExecutor`) for these two endpoints. The quota, the code
  and the ceiling claim are decided on the request thread; the SMS or email goes
  afterwards, and a failed delivery is put back exactly as before (code
  withdrawn, count and day restored), logged and counted
  (`user.otp.background_delivery{outcome=sent|failed}`), never answered. Before,
  an existing account's request took as long as the SMS or email gateway, and
  answered 502 when it failed. **Every other send keeps the synchronous
  `issueAndDeliver`** (the customer OTP, the gate and sales-agent codes). The
  executor runs a task on the caller's thread when its queue (100) is full: the
  answer is then the same, only slower.
- **Keys stay bounded.** The reset key is what a real send would use (the
  trimmed email, or the phone as normalised, an unparseable one as typed, which
  `/auth/otp/request` already allows). An identifier over 255 characters (the
  `users` and `otp_retry_attempts` columns) can name no account and is answered
  200 with nothing written. Quota rows of unknown identifiers go with the
  nightly purge like any other (`OtpRetryAttemptPurgeJob`, idle two days).
- **The answers.** Phone code: 200 "If this number has an InnBucks app account
  we can add a business to, we've sent it a code. It expires in 5 minutes." for
  every phone number (`phone_code_not_needed` is gone); 400 only for a value
  that is not a phone number. Forgot-password's 200 is unchanged. Both 429s are
  "Too many OTP requests. Try again in N minute(s)." for every identifier.
- **Not closed, stated:**
  - `POST /auth/register` still answers by kind (201 and a pending
    registration for no account, 409 `phone_code_required` for an app customer,
    409 `business_registration_pending`, 400 "Phone number already registered"
    for any other account or a staff contact phone), behind its IP-keyed
    limiter, at about the cost the phone-code endpoint had (a fresh email per
    probe; only a no-account probe writes anything). Closing it means one 409
    for every taken number until a code proves it, which changes sign-up for
    organizers and merchants: the owner's call.
  - `POST /auth/customer/register` (tier 1) answers "Phone number already
    registered" and rides the limiter-free `/auth/**` catch-all.
  - `POST /auth/login` answers a pending registration (`AccountPendingApproval`)
    and a per-address lock differently from an unknown identifier, and skips
    the password hash for an unknown one.
  - A few milliseconds of database work still differ between the two paths of
    these endpoints (a code row written, a few more lookups).
- **Metrics** (registered at 0): `user.password_reset.request{outcome=sent|not_sent}`,
  `user.business_registration.code{outcome=sent|not_sent}`,
  `user.otp.background_delivery{outcome=sent|failed}`.
- **Clients.** The Foundry portal's business sign-up shows the one message and
  the code field after any 200 (it can no longer say "this number has no
  account, register without a code"; it asks for a code only after
  `/auth/register` answered `phone_code_required` anyway). Forgot-password may
  now answer 429 for an identifier with no account. Partners (the POS token,
  the partner voucher API, the support portal) are untouched.
- **Deploy:** user-service alone, no migration. Rollback: the previous image
  (the four answers come back).
- Pinned by `SameAnswerForUnknownIdentifiersTest` (the real quota under the real
  services: the same five answers for an account and for none, the daily cap,
  the ceiling, the background send and its put-back), `BusinessRegistrationTest`,
  `BusinessRegistrationDispatchTest` (one body for every kind of number),
  `PasswordResetServiceTest`, `OtpServiceCellCeilingTest` and
  `OtpCellCeilingTest` (`peek`).

## DTX device security — the phone is checked before staging's PIN login (user-service V40)

`devicesecurity/` implements the InnBucks 2.0 app contract *"Device Registration,
Fraud Detection and Sign-In Through DTX"* (v2.1). **DTX is this fleet**
(`dtx.innbucks.co.zw/foundry`): the super app calls `POST /auth/client-service`
(through the broker) BEFORE staging's user login, DTX decides TOKEN /
OTP_REQUIRED / TEMP_BLOCKED / BANNED, and only a TOKEN carries staging's
client-service token plus a single-use RS256 `loginTicket`. DTX is the ONLY
holder of the staging client-service credential. The *569# USSD service unlocks
and blocks phones on `/device-security/ussd/**`; the call center works it from
`/admin/device-security/**`.

- **The PIN never reaches DTX.** It goes app → broker → staging only. A correct
  OTP moves a phone to PENDING_PIN; it becomes TRUSTED only when the broker
  reports a successful login for that ticket (`/device-security/broker/login-result`).
  A PENDING_PIN phone keeps a 10-minute grace (`trust.pending-pin-grace`) so a
  mistyped PIN costs a retry, not another SMS — staging's own lock-out stays the
  authority on wrong PINs; a correct OTP followed by LOCKED blocks the DEVICE.
- **The install id is never stored or returned raw.** It is the device identity
  until a hardware id ships, so leaking a trusted phone's install id would let
  anyone present it. Rows hold its SHA-256; every endpoint names a phone by the
  opaque `publicId` (`deviceId`). Don't add the install id to any response.
- **Keyed by MSISDN, not `users.id`**: most super-app customers have no users row
  when DTX first sees them. `/auth/devices` resolves the number from the caller's
  fleet session (the `/auth/exchange` token), never from the request.
- **`/auth/devices` and `/auth/device/**` are filtered by `JwtFilter`** despite
  living under `/auth` (the send-money precedent). The blanket `/auth` skip would
  leave them anonymous and every call would 401. `DeviceSecurityFlowTest` drives
  them with a REAL minted JWT for exactly this reason — injecting an
  Authentication would hide the bug. `JwtFilterTest` pins the paths.
- **Partner endpoints are edge-REACHABLE, key-authenticated.** `/device-security/**`
  is permitAll in `SecurityConfig` and checked in the controller by
  `PartnerKeyAuthorizer` (broker key ≠ USSD key); the gateway gives it an IP-keyed,
  fail-safe route. It is NOT `/users/internal/**` — both callers live outside
  the cluster. Keys are checked BEFORE bean validation (`RequestValidation`), so
  an unauthenticated caller never gets field-level detail, and a switched-off
  cell answers 404 before either.
- **A refused key reaches the audit chain at most once per address per window
  (FC-86, 2026-12-08).** Every keyless call used to write a permanent
  `DEVICE_SECURITY_PARTNER_KEY_FAILURE` row, so anyone could flood the chain at
  the gateway's rate and slow every audited write behind its head lock. Now
  `PartnerKeyAuditThrottle` (per replica, fixed windows) audits one refusal per
  `ClientAddress.rateLimitKey` (X-Real-IP, IPv6 by its /64) per
  `DEVICE_SECURITY_PARTNER_KEY_AUDIT_WINDOW` (PT10M), and at most
  `DEVICE_SECURITY_PARTNER_KEY_AUDIT_MAX` (100) per window in all. Every refusal
  is still counted on `device_security.partner_key_failures{partner,reason}`;
  `device_security.partner_key_audit{outcome=recorded|suppressed|failed}`
  (registered at 0) says what reached the chain. The audit write is wrapped:
  it can never change the 401. A new public endpoint that audits a refusal by an
  unauthenticated caller throttles it the same way, or is counted only (the
  support portal's and POS key's refusals are never audited at all).
  `PartnerKeyAuthorizerAuditTest`.
- **Transaction shape**: decide in one short transaction, then fetch staging's
  token OUTSIDE it; an OTP send commits the new code, delivers, and reverts on
  failure — a hung gateway must never hold a pooled connection. A refusal that
  must still commit (a wrong OTP spends an attempt) is returned from the
  transaction and thrown after. `DeviceOtpService.open` is
  `noRollbackFor = OtpCeilingException` — without it the caught ceiling marked
  the caller's transaction rollback-only and the VELOCITY block it placed died
  with an `UnexpectedRollbackException`.
- **Two logs, on purpose.** Every decision (incl. every ~15-min silent renewal)
  goes to `device_security_events` (12 months, not chained — the audit chain's
  head lock would serialise sign-ins). State changes a PERSON makes (support,
  USSD) also go on the tamper-evident `audit_events` chain (`DEVICE_SECURITY_*`).
- **Enforcement is the default** (`DEVICE_SECURITY_*`): off = 404; on = every
  family (OTP, BLOCKS, BANS) enforces, because the app and DTX launch together —
  there is no watch period (operator's decision, 2026-09-29). All `ENFORCE_*`
  false = watch mode (log `evaluated_decision`, answer TOKEN), an explicit
  opt-out for tuning only. A block/ban verdict whose family is off degrades to an
  OTP when OTP is on. Staff/USSD actions are always enforced.
- **Trust earned while watching is PROVISIONAL** (V41 `otp_verified_at`). In
  watch mode a PIN login binds the phone TRUSTED without it ever proving the SIM,
  so that trust is marked unproven: it sends no "new phone" notice and starts no
  cooling (else every existing customer is told a new phone signed in), and once
  OTP is enforced `DeviceSignInService.input` shows the engine the phone as NEW —
  one code, on a silent RENEW too — before it is trusted for real. Without this,
  every phone that signed in during watch mode (a stolen-PIN one included) stayed
  exempt for the full 90-day window after enforcement began. Revoke and
  trust-reset clear the proof. Pinned by
  `watchModeTrust_isProvisional_untilACodeIsVerified`.
- **The new-phone cooling period is RECORDED, not ENFORCED — so it is not announced.**
  A phone's first confirmed bind sets `cooling_until` (24h, §8.6), but no service
  that moves money reads it (the middleware applies its usual step-up thresholds),
  so the sign-in answer reports `limits.cooling: false` and the plain "Enter your
  PIN to continue." line. It used to say "Some limits are lower until 11.58" — a
  protection that did not exist. Support still sees the period, worded as "no
  lower limits apply". **Re-announce it only in the change that makes the money
  path lower limits for it** (DTX → broker → middleware claim), never on its own.
- **`DEVICE_SECURITY_WAIVED_THREATS` is a temporary escape hatch, not a setting.**
  A banning integrity finding listed there (e.g. `TAMPER`) is logged as
  `INTEGRITY_<name>_WAIVED` (weight 0) and does not ban; every other check still
  runs, and the findings NOT listed still ban. It exists because a production app
  build shipped with a wrong freeRASP signing hash (2026-10-02): `appIntegrity` on
  every launch banned every tester within seconds, and the only other lever was
  switching ALL enforcement off. user-service WARNs at every boot while it is set.
  Blank in the committed cell files; set per host and cleared when the fixed build
  ships — the `_WAIVED` signal disappearing from `device_security_events.features`
  is the proof. Pinned by the three `waived*` cases in `RiskEngineTest`.
  **Production runs `TAMPER` on purpose (owner decision, 2026-11-06), and must
  not be cleared until a fixed Android build signs in clean.** The Play Store
  build (2.4.1) still fails freeRASP's app-integrity check on every launch: every
  Play Store install seen trips `INTEGRITY_TAMPER_WAIVED`, which is the
  signature of a config hashing the upload key instead of Google's Play App
  Signing key. Clearing it bans every Android customer at their next sign-in.
  Before clearing it on any host, check that store installs of the newest
  version stop producing `TAMPER_WAIVED`; the waiver's age is no reason. Staging
  runs it blank. Keep the code: it is the lever for the next bad build.
- **The fixed test OTP reaches production only through an explicit opt-in.**
  `DEVICE_SECURITY_TEST_OTP_*` (allow-listed numbers get a fixed 6-digit code and
  no message; only that code verifies) is refused on a `DEVICE_SECURITY_PRODUCTION`
  cell unless `DEVICE_SECURITY_TEST_OTP_PRODUCTION_ALLOWED=true` is also set. Its one
  sanctioned production use is the Apple / Google app-review account, whose
  reviewers sit outside Zimbabwe and can never receive our SMS/WhatsApp (asked for
  2026-10-03). Listed numbers skip the OTP send ceilings (nothing is sent to them,
  and a ceiling would only lock a reviewer out); the PIN at the core is still the
  second factor, so a review number must be a dedicated account with no real money.
  user-service WARNs at every boot while it is on, naming the masked numbers; clear
  it when the review is done. Numbers are E.164 with the plus (`+263...`), the form
  DTX stores. Pinned by `testNumbers_onProduction_needTheExplicitOptIn`.
- **A trusted phone is never re-asked for a STANDING condition** (`RiskEngine.AMBIENT`:
  `APP_CHECK_ABSENT`, `INTEGRITY_UNAVAILABLE`, `OUTSIDE_KNOWN_PLACES`,
  `PIN_RECENTLY_ISSUED`, `TOO_MANY_DEVICES`, `LOCATION_REFUSED`). They are the same on
  every request from that phone, so as step-up reasons they asked for a code on EVERY
  sign-in — found on staging 2026-09-30, where the broker reports app check `absent`
  on every call and every login cost an SMS. Inside the trust window they are logged
  and scored but never a reason on their own, and never count toward the block score
  (a traveller must not be tipped into a block by the same missing app check).
  A phone not yet trusted still counts them (that is the one time they matter); a
  CHANGE still asks — different handset, impossible travel, mocked location,
  emulator/debugger, wrong-PIN burst, dormancy, PIN issue. Adding a signal: decide
  which kind it is, and put a standing one in `AMBIENT`. Pinned by
  `trustedPhone_standingConditions_neverAskAgain` and
  `trustedPhone_appCheckAbsent_signsInWithoutACode`.
- **One phone per number** (`DEVICE_SECURITY_SINGLE_DEVICE`, ON by default and in
  the committed cell files since 2026-12-23, owner decision; a host sets `false`
  in its local file to allow several phones per number). A phone that proves the SIM with a code IN THIS sign-in
  and then the PIN signs every other phone of the number out when it binds
  (`DeviceEnforcement.bind` → `replaceOthers`): REVOKED with reason `REPLACED`,
  trust, PIN grace, SIM proof, `bound_at` and cooling cleared, open codes and
  unspent tickets voided. To come back, a signed-out phone needs a code and the
  PIN, and that signs the other one out in turn: replace, never refuse, so a
  customer whose phone is lost can always move to a new one. The rules that
  make it safe:
  - **Only fresh proof replaces** (`CustomerDevice.possessionProvedThisSignIn`:
    PENDING_PIN with `otp_verified_at` no earlier than the move to PENDING_PIN —
    `verifyOtp` stamps both with one instant; keep it that way).
    `possessionVerified()` is sticky, so with codes off an old handset holding an
    old proof would otherwise push the current phone out on the PIN alone. Watch
    mode and `ENFORCE_OTP=false` therefore never sign anything out (boot WARNs).
  - **Never touched:** NEW (an attempt nobody finished), REVOKED, TEMP_BLOCKED and
    BANNED rows (revoking would launder a block or ban), and any row on a handset
    under a device-wide ban.
  - **Clearing `bound_at` is deliberate:** a comeback is a first bind again
    (cooling, the session step-up window, the shared-device count), and a
    signed-out phone stays out of Your devices.
  - **The customer is told on EVERY channel** (`PHONE_REPLACED`, SMS first): the
    phone that just signed in chose the preferred channel. It never says "your"
    about the new phone (after a SIM swap it is the swapper's), and the WhatsApp
    copy names support because *569# needs the SIM. It replaces
    `NEW_DEVICE_BOUND` only when a phone that had been bound was signed out.
  - **Nothing warns before the SIM is proved.** OTP_REQUIRED keeps the neutral
    line (anything else tells whoever knows the number whether it is signed in).
    The code itself says so (WhatsApp: "Using it signs InnBucks out on any other
    phone."; SMS, shorter for the 140-byte budget: "Using it signs out other
    phones.") — a customer reading it to a fake agent signs their own phone out —
    and the TOKEN
    after `/otp/verify`, or a PIN retry in the grace, says "Any other phone will be
    signed out of InnBucks."
  - **Only the signed-in phone manages phones.** The fleet session survives a
    phone being signed out (it is not DTX's), so with the rule on `GET`/`DELETE
    /auth/devices` need `x-device-id` naming the number's signed-in phone (400 /
    403 `device_not_trusted`); otherwise a signed-out phone could remove the new
    one, with no code, again and again. Listing accepts a phone in its PIN grace;
    removing needs the PIN too (a phone only in the grace has proved the SIM
    alone). "Signed in" is ONE test, `DeviceEnforcement.signedIn` — trusted (or in
    the grace), and NOT on a handset under a device-wide ban, which cuts the
    handset's other rows off but leaves their state — used by Your devices, the
    in-session step-up (`verifyStepUp` mints no proof for a phone that is no longer
    signed in, flag or no flag) and ticket redeem. Never re-derive it inline.
  - **Redeem refuses a ticket whose phone is no longer signed in** (`INVALID`,
    voided), flag or no flag: a ticket minted just after a sign-out escapes its
    void, because `issueToken` mints outside the decision's transaction. The STATE
    is read live; the trust window and PIN grace are judged as at the ticket's
    `issued_at` — judged at redeem time, a PIN typed in the last seconds of the
    grace cost the customer another code. A login result for a handset banned on
    every account binds nothing.
  - **The sign-out locks each phone it signs out** (`findReplaceableIds`, then
    per phone: void its codes and tickets, `lockById` FOR UPDATE, re-check its
    state) instead of saving a copy on its `@Version`: the signed-out phone writes
    its own row on every renewal, so an optimistic sign-out could be failed by a
    phone that keeps renewing. Children first, then the phone — the order every
    block and ban uses.
  - **The per-number lock** (`NumberLock`: the number's `customer_security_profiles`
    row, `FOR UPDATE` with a `SET LOCAL lock_timeout`) is taken FIRST by the
    broker's login result (2s, plus one retry on any `ConcurrencyFailureException`),
    `/otp/verify` (500ms, live challenges only; `DeviceOtpService.verify` flushes
    the challenge at once so it is locked before the phone), the channel
    bookkeeping after a send (logged, never thrown — the code is already out), and
    the call center's fraud flag and "cancel codes". Two phones finishing together queue; the second finds its ticket
    voided and binds nothing. Read the msisdn with a SCALAR query before it
    (`findRef`, `findMsisdnById`) — a managed entity is never refreshed by a lock —
    and never call `profile()` inside a locked transaction. Order: profile, then
    tickets/challenges, then phones; the outcome is a compare-and-set
    (`recordOutcome`), never a save of a ticket read earlier (it has no
    `@Version`, so a stale save would un-void it). **The sign-in decision takes
    no lock on purpose**: it is unauthenticated (a burst on one number must not
    queue the pool), and `touch()` plus the device's `@Version` already refuse a
    decision made on a row a bind just changed (503, the app retries).
  - **Phone labels are the app's text.** `DeviceIdentity.shortLabel`/`fullLabel`
    turn every control, invisible format (bidi override, zero-width) or
    line/paragraph separator character into a space: a line break in a crafted
    model would cut a one-line notice short (WhatsApp drops the rest — including
    "call InnBucks support") or forge a *569# menu line, and a U+202E would make
    WhatsApp draw the rest reversed. With the rule on, the *569# Block menu marks
    the signed-in phone "(signed in)" (by `signedIn`, so never a banned handset).
  - **No migration and no sweep for numbers that already have several phones:**
    they converge at their next fresh-proved bind, which trust expiry forces
    within `trust.days` (90). `max-trusted-devices`, `TOO_MANY_DEVICES` and
    `tidyUpSuggested` keep their meaning for those numbers and with the rule off.
  - **Residuals, stated truthfully:** a signed-out phone keeps its STAGING session
    until its next renewal (an app that never renews keeps it until staging ends
    it); its fleet refresh family stays alive (CUSTOMER scope, no phone
    management); a step-up proof minted before the sign-out lives its 5 minutes;
    a broker that verifies tickets against the JWKS instead of redeeming skips
    the redeem check; and switching phones back and forth spends codes, so a
    customer doing it often meets the number's OTP ceiling (VELOCITY pause —
    support's guidance says so).
- **Permissions**: `device-security:read` / `:manage` / `:fraud`. Lifting a
  SHARED_DEVICE / CONFIRMED_FRAUD / SIM_SWAP / device-wide ban needs `:fraud` —
  checked in the service too, so the call center cannot undo the fraud desk on a
  caller's say-so. **Assign the built-in roles (V43)** — `CALL_CENTER_AGENT` /
  `CALL_CENTER_SUPERVISOR` (read + manage) and the `FRAUD_DESK` add-on (read +
  fraud). Do NOT compose same-named roles at runtime (the old advice): V43 fails
  on a name collision rather than adopt one, and `ADMIN` / `CALL_CENTER` /
  `CALL_CENTRE…` are reserved names.
- **SMS copy**: the gateway rejects `*`, so SMS says "star 569 hash" and writes
  times as `14.30`; WhatsApp gets `*569#`. `DeviceSecurityMessagesTest` asserts
  every SMS template round-trips `SmsTextSanitizer` unchanged and every message
  is one line with no link — with ONE exception, below.
- **SMS codes can carry the Super app's SMS Retriever hash**
  (`DEVICE_SECURITY_SMS_APP_HASH`, blank in the committed cell files, set per
  host). Set, every SMS code ends with the 11-character hash alone on a second
  line and stays within 140 bytes, so Android hands the code to the app without
  the customer typing it. WhatsApp codes and every notice never carry it
  (Android reads only SMS). Rules:
  - **The hash belongs to a BUILD, not to the app**: it is derived from the
    package name and the certificate that signed the installed APK, so a test
    build (upload key) and the Play Store build (Google's Play App Signing key)
    have different hashes. A host set to the wrong one sends codes nothing reads,
    with no error anywhere. The same trap as the freeRASP `TAMPER` waiver: ask
    the app team which key they hashed, and set production only with the Play
    Store build's hash.
  - **All codes or none.** `DeviceSecurityMessages.appHashProblem` judges the
    LONGEST variant (the one-phone warning) at the configured code TTL; over 140
    bytes, or a hash that is not 11 of `[A-Za-z0-9+]`, and EVERY SMS code goes
    out one-line without it, and user-service logs an ERROR at boot naming why.
    A usable hash is named at INFO. `/` is refused although base64 allows it:
    the notification gateway rejects `/` in a message.
  - **The SMS wording is short on purpose** (98 bytes, 131 with the warning, at a
    5-minute TTL): "InnBucks code 482913, valid 5 minutes. Never share it,
    InnBucks will never ask for it." Don't lengthen it without re-running the
    budget test (TTL 1–99, both variants): past 140 the hash leaves every code
    (the boot ERROR says so) and auto-read stops.
  - **Line breaks already cross this gateway**: the account-security SMS
    (`AccountSecurityNotificationListener`: lockout, password and 2FA alerts)
    carry `\n\n` through the same client and path, and our client passes the
    code's newline through (`SmsNotificationClientContractTest`). One real code
    SMS per environment after the hash is set still proves the phone shows the
    hash alone on the last line, which is what Android reads.
  - **About one build in six cannot use this**: the hash is standard base64, so
    it can contain `/`, which the gateway refuses. Such a hash gets the boot
    ERROR and no code carries it; only a different signing key changes it.

## Customer support — one search, enforced in user-service (Ask C, V45/V46)

`POST /admin/support/customers/search` finds a customer by phone, email or a
`SEC-` reference and returns one section per product the agent may see; the
Foundry console account and the InnBucks 2.0 app (DTX) are built in-process,
and Ticketize / InnRewards / Marketplace arrive as further sections (PRs 3–5)
without a change to the response shape. Writes live under
`/admin/support/<section>/…`. **Everything is enforced HERE**, because
user-service is the only service that reads the `perms` claim: permissions,
lookup binding, the access log, the per-agent limit, masking and the
server-rendered text. Don't add a support read or write to a product that an
agent token can call directly — it would bypass all of it.

- **The query rides the BODY, never a URL** (nginx, the gateway, Cloudflare and
  browser history all log URLs). The classifier (`SupportQueryClassifier`) is
  anchored, row-ordered, and proves the `SEC-` prefix BEFORE
  `SupportRefs.normalise` (which prepends `SEC-` to anything). Card-shaped digits
  (13–19) and 12-character codes are refused `query_not_accepted`; reference
  kinds whose section isn't built are `query_not_supported`. **A refused query is
  logged by KIND only — never its text** (it may be a card number). That refusal
  comes BEFORE the kind's permission is read, so a misspelt code there stays
  hidden until the section ships: every reference kind must name a real
  catalog code (`marketplace-support:read`, `loyalty-support:read`) or, for
  ticketing, `TICKETING_SUPPORT_READ`, which joins `PermissionCatalog` with
  the Phase 2 `@PreAuthorize` that enforces it (`referencePermissionsAreRealCodes`).
- **A reference returns ONLY its owning section** (+ `focus`); the cross-product
  view is always a second, explicit phone/email search. A reference is printed on
  shared tickets and screenshots — it must not open a customer's whole record.
- **Every detail read and write is bound to a lookup** (`SupportLookupBinding`):
  the agent's OWN lookup, ≤ `SUPPORT_LOOKUP_BINDING_TTL` (30 min), that returned
  the section, with the target among that section's results. Unknown / foreign /
  stale are the same `409 lookup_expired` (no oracle); an id outside the lookup is
  `404 target_not_found`. That check — not the id format — stops enumeration.
- **Write order is part of the security** (`ConsoleSupportActions`): permission →
  binding → self-action (`403 support_self_action`) → staff targets (a FRESH read;
  `403 staff_target_requires_supervisor` without `support-staff-targets:manage`)
  → `Idempotency-Key` (UUID, `support_actions` UNIQUE per agent; a repeat returns
  the stored outcome, `replayed: true`) → act → seal (`SUPPORT_*`,
  `recordRequired`, LAST statement — an in-process write that can't be sealed is
  not made) → `whatHappensNext`. Staff and SUPER_ADMIN accounts are never console
  write targets (`403 console_staff_account`, on a FRESH read of the account under
  its row lock — so one that became staff after the search is refused too), even
  for a supervisor; a deactivated or pending account is `409 account_inactive` for
  every write. The note is sealed CLEANED (`MfaService.cleanNote`, ≤ 500 — the
  request bound matches); one that is empty once cleaned is `400 note_required`.
- **Nothing a write causes leaves before its seal commits.** The owners' notice
  and the account's alert are AFTER_COMMIT listeners, and `send-password-reset`
  issues the OTP inside the transaction but emails it after commit
  (`OtpService.sendPasswordResetOtpToEmailAfterCommit`, on the notification
  executor) — never while the account row lock is held, never for a write whose
  seal rolled back. So the agent is told the code is ON ITS WAY, not delivered:
  `reset_delivery_failed` (502) is gone, and delivery shows up only as
  `user.support.reset_delivery{outcome}`.
- **Support's reset codes have their own quota, never the customer's.**
  `send-password-reset` is limited to `SUPPORT_RESET_CODES_PER_ACCOUNT` (3) per
  account per `SUPPORT_RESET_CODE_WINDOW` (1 h), by any agent, counted from the
  `support_actions` SUCCESS rows under the account's row lock: `429
  reset_code_limited` with `Retry-After` and `data.retryAfterSeconds` (when the
  oldest falls out). The support send no longer touches `otp_retry_attempts`: it
  used to, so four support sends in ten minutes locked the customer out of their
  own forgot-password for half an hour, and the customer's own attempts refused
  support's. `SupportPasswordResetAfterCommitTest` pins that it stays apart.
- **A staff account (SUPER_ADMIN included) is a STUB in the console section** —
  `staffAccount: true`, the "ask a SUPER_ADMIN" guidance, no actions — never its
  id, roles, second factor, lockout, sign-in or contact details, and its id is
  kept out of the lookup's targets, so a detail read or write aimed at it is
  `404 target_not_found`. The lookup is still flagged and alerted
  (`staff_target_lookup`, the log row's `staff_account`). `identityWarnings` and
  the response's `staffAccount` flag are shown only to an agent who can see the
  console section: a `device-security:read`-only agent must not learn about
  console accounts through them.
- **A search whose records can't be read at all** (resolving the query, the staff
  check) is `503 support_search_unavailable` with a best-effort `SEARCH_FAILED`
  row; a section whose reads fail renders `UNAVAILABLE`; identity warnings that
  can't be read say so (`identity_check_unavailable`). `support_log_unavailable`
  stays the fail-closed answer for a row that can't be written — only the
  search's lookup-id draw gets a constraint violation back to retry. **The
  search's `message` reads the sections** (`AdminSupportController.searchMessage`):
  "Customer found" when any is OK, "No customer found" only when every section
  answered and found nothing, and a "couldn't be read … try again" message when
  any is UNAVAILABLE — it used to say "No customer found" while a section could
  not be read, which an agent takes as "this customer does not exist".
- **Section summaries name roles, never people.** The console summary is
  "1 Foundry console account: MERCHANT_ADMIN." — the account's name stays in
  the section's detail, which is what the console renders behind the
  permission. A summary is the line most likely to be copied into a ticket or
  a chat.
- **`support_access_log` is not on the audit chain** (D10 — the head lock would
  serialise every lookup). Customer data leaving the service is logged
  FAIL-CLOSED (`503 support_log_unavailable`); refusals are best-effort. It holds
  the resolved keys in full (binding needs them) and is swept after 12 months by
  an unlocked, idempotent `DELETE` (the written reason is on the job).
- **The per-agent limit** (60 / 10 min, 400 / day, sliding) counts searches,
  detail reads, writes AND the `GET /admin/device-security/**` reads. Redis ZSET +
  Lua with Redis `TIME`; Redis down → a per-replica window (never fail-open;
  effective limit × replicas; `user.support.limiter.degraded`). The device-security
  READS were brought under the limit and the access log without any other change
  — they still take no `lookupId` — and stay under both when `SUPPORT_ENABLED=false`
  (that switch removes the new screen, not the record of who looked).
- **The DTX WRITES are bound too, under `/admin/support/innbucks-app`**
  (`InnbucksAppSupportActions`, the console's order step for step): block, ban,
  unlock, revoke, reset-trust (`/devices/{deviceId}/…`), and fraud-flag,
  cancel-codes, sign-out (the number in the BODY). The target NUMBER must be one
  the agent's own fresh lookup returned in `innbucksApp`; a device is resolved to
  its number first, and an unknown device and one on another number are the same
  `404 target_not_found`. Self (the agent's own phone or contact phone), staff
  targets, `Idempotency-Key`, the per-agent limit, and a REQUIRED seal as the last
  statement (`SUPPORT_INNBUCKS_APP_ACTION`) all apply. The act is
  `DeviceSupportService` unchanged (its guards and notices), and its
  `DeviceSecurityException`s keep their codes and words in the support envelope
  (`asSupportRefusal`; that exception's advice is scoped to `devicesecurity.web`).
  The answer carries the number as it now is (`InnbucksAppPhoneView`, masked).
- **The old unbound writes under `/admin/device-security/**` retire behind
  `SUPPORT_LEGACY_DEVICE_WRITES_ENABLED`** (true until the console has moved;
  false = `410 use_support_endpoints` before anything is read, Swagger
  `deprecated`). Their reads are untouched. Flip it per cell once the console
  calls the bound routes. **A bank support-portal agent gets `403
  use_support_endpoints` from all seven, whatever the switch says** (FC-85), so
  the portal acts only through the lookup-bound routes.
- **"Sign out of the Super app"** (`POST /admin/support/innbucks-app/sign-out`,
  `device-security:manage`) is for a lost or stolen phone, in one transaction:
  `DeviceSupportService.blockForSignOut` bans every phone of the number not
  already BANNED or REVOKED as `CUSTOMER_REPORTED` (until unlocked: *569# or
  support; one SMS per phone) and voids its open codes, under the number lock
  taken first; then the account on that number (by `users.phone_number`) is
  locked and `AccountSessionRevoker.signOutEverywhere` ends every session (token
  version bumped and published after commit, every refresh family revoked,
  device trust and reset codes cleared; never deactivated); sealed
  `SUPPORT_SUPER_APP_SIGNED_OUT`. A staff or SUPER_ADMIN account is `403
  console_staff_account` (a backstop: staff have no sign-in phone). It ends a
  dual-role customer's portal sessions too, which is the safe side for a stolen
  phone. Not reached, and said in the answer: Rewards' own sessions (loyalty has
  its own sign-out), and the platform's session on the handset, which dies at its
  next renewal (≤ 15 minutes) because the phone is blocked.
- **Never shown**: passwords, OTPs, TOTP secrets, install ids, voucher/collection
  codes, full ticket numbers. Masked: DTX `lastIp`/event addresses, third-party
  contacts. The customer's own phone/email are shown whole (the agent verifies the
  caller with them). Every response DTO is an allow-list — `SupportResponseAllowListTest`.
- **`support-console:mfa:reset` is SUPERVISOR-only** (the classic help-desk
  takeover: stolen password + one phone call). It bumps `tokenVersion` through
  `MfaService.resetForSupport` and alerts the account AND emails every OTHER OWNER
  of its organizations — each owner about the businesses THEY own, never the
  account's other ones. There is no caller-covers-target comparison: a non-staff
  account holds no PLATFORM code (a role granting one is a staff role), and staff
  are refused first. `send-password-reset` passes ONLY the account's email to
  `PasswordResetService`.
- **The support assertion** (`X-Support-Assertion`, RS256, ≤ 60s) is signed here
  by `SupportAssertionSigner` for every S2S support call (PRs 3–5). Its PRIVATE key
  lives ONLY in the `user-service-support-signing` Secret (`secretKeyRef`,
  `optional: true`) — never in `cell-zw-secrets`, which every pod receives. If it
  ever lands there, api-gateway (`SupportKeyCustodyGuard`) and booking / event /
  seat / payment (`ProductionSecretsGuard`) refuse to boot under a deployment
  profile: remove it and rotate. loyalty and marketplace (other repos) don't check
  yet. The
  public half is `SUPPORT_ASSERTION_PUBLIC_KEY` in the cell ConfigMap, patched per
  key. Verifiers pin `user-service/src/test/resources/support-assertion/test-vector.json`
  (its private half was discarded; `SupportAssertionSignerTest` fails if the
  signer's claim shape drifts from it). `aud` is emitted as a one-element array.
- **Grants (V46)**: `CALL_CENTER_AGENT` += `support-console:read`/`:manage`;
  `CALL_CENTER_SUPERVISOR` += those + `support-console:mfa:reset` +
  `support-staff-targets:manage`. Every later support grant migration inserts the
  `permissions` rows first, asserts its targets are `builtin = TRUE` in a `DO`
  block, and never names SUPER_ADMIN (`SupportGrantMigrationContentTest`).

## SUPER_ADMIN is never scoped out of a read (owner decision, 2026-09-30)

**Every GET — reports, lists, detail views — answers SUPER_ADMIN for every
merchant, shop, organization and organizer.** A SUPER_ADMIN — the seeded owner
or a deputy (V52) — oversees the whole platform; a read that 403s it is a bug, not
a safeguard.

The trap is ownership checks that resolve the caller's scope from their
ORGANIZATION (`resolveCallerMerchantIds`, "does this shop belong to a merchant
your organization owns"): SUPER_ADMIN belongs to none, so the check is
vacuously false and the platform owner is refused everywhere — found on the
console's Shop Users screen ("Shop does not belong to your merchant").
`ShopStaffService.isPlatformOwner` bypasses them for reads and for
`createShopAdmin` (the merchant is still taken from the SHOP, never from the
caller); `/admin/shop-staff/mine` gives it every shop's staff, and
`OrganizationService.get` / `listMembers` read any organization for it
(`yourRole: null`) — its writes still go through membership. A new ownership-scoped read must do the same, keyed on the built-in
role — a custom role holding the same permission stays scoped. This is about
reads: writes keep their own rules, and SUPER_ADMIN's write powers are decided
per endpoint.

## Platform staff means one role set — use it

`AuthenticatedCaller.PLATFORM_STAFF_ROLES` (`SUPER_ADMIN`, `PRODUCT_OFFICER`,
`PRODUCT_MANAGER`) is event-service's definition of *"sees every organizer's
events, not just their own"*, and booking-service's report controller carries the
same four-role list. A cross-organizer **read** should be gated on that set, not
on `hasRole('SUPER_ADMIN')` — `/events/by-organizer` was the odd one out, which
403'd the console's organiser filter for exactly the staff whose remit is
reviewing events.

**EVENT_ORGANIZER is never a cross-organizer reader.** `GET /bookings/phone/{phone}`
and `GET /bookings/confirmation/{number}` used to put the organizer role into
their `isAdmin` flag, so any organizer token read every phone's bookings and
scannable QR codes, across every organizer. Now only `isPlatformStaff` reads
everything. An organizer gets the bookings whose `tenantUserUuid` (stamped from
the event at booking time) is theirs, plus their own number's bookings as a
customer. Any other booking is the same 404 a non-owner gets, and an unstamped
row matches no organizer. Ownership is read from the row, so no event-service
call is made. `OrganizerBookingScopePostgresIT`. A new organizer read scopes
the same way; never OR the organizer role into an admin flag.

**Ticket lookups that replaced `GET /bookings/public/phone/{phone}` (removed,
TIC-188, owner decision 2026-12-20).** That route returned any number's tickets
with their QR codes to anyone. The Super app moved to `/bookings/me/tickets` on
2026-10-22; builds older than that show an empty "My tickets" until updated.
The handler is gone from booking-service and the gateway refuses the path at
the edge (`booking-public-phone-deny`, 404, before `booking-service-route`).
**Never bring back a ticket read keyed by a phone number, or anything else
guessable, without a session.** Its two replacements:

- **`GET /bookings/me/tickets`**: the same ticket-wallet shape, sort and
  `?filter=`, for the phone on the caller's own token (400 without one).
  `SecurityConfig` lists `/bookings/me/**` as authenticated BEFORE the public
  ticket-artifact permit, because `/bookings/*/tickets/**` matches this path
  too; moved below it, the wallet would be served with no session.
  `TicketCheckAndMyTicketsPostgresIT` pins the 401.
- **`POST /bookings/ticket-check`**: a yes/no for a partner server (the super
  app's group-chat function). `X-Api-Key` = `app.booking.ticket-check-api-key`
  (`BOOKINGS_TICKET_CHECK_API_KEY`, a per-host secret; blank = 404). The key is
  checked before the body is read, so a caller without it never learns which
  field was wrong. The phone rides the body, never the URL. It counts a
  CONFIRMED booking of the event whose purchaser or named guest has the phone.
  The answer is `hasTicket` and nothing more: no ticket number, no QR, no count.
  The gateway's `booking-ticket-check-route` is POST-only, exact path, IP-keyed
  and fail-safe. `booking.ticket_check{outcome}` counts `rejected` keys.

**Writes are narrower and stay that way.** `callerMayPublishAnyEvent` is
deliberately SUPER_ADMIN + PRODUCT_MANAGER only, because `PRODUCT_OFFICER` is
read-only. Don't collapse the two sets: "may look at anyone's event" and "may
act on anyone's event" are different questions.

## Report responses carry their own provenance (`ApiResult.meta`)

Every organizer report defaults its window when `from`/`to` are omitted, so the
body describes a period the caller never named — and once exported to a
spreadsheet it becomes a column of figures about nothing in particular. The five
`/event-organizer/reports/**` endpoints therefore stamp a `ReportMetaDTO`
(resolved `from`/`to`, `eventId`, `organizerUuid`, `platformWide`).

- **The dates are the RESOLVED window**, taken from the same
  `OrganizerReportService.resolveRange` the queries use (`resolvedMeta`
  delegates to it). Re-deriving the defaults at the edge is how the printed
  period and the rows drift apart; it also means an inverted range fails
  identically whether or not the meta is read.
- **`meta` lives on the shared `ApiResult` with field-level
  `@JsonInclude(NON_NULL)`, overriding the class-level `ALWAYS`.** Without that
  override every other endpoint in booking-service would start emitting
  `"meta": null` — a response-shape change for clients with no reason to expect
  one. Only endpoints that set it show the key.
- **`platformWide` is explicit, not inferred from a null `organizerUuid`**,
  because a null reads equally like "unknown".
- **The CSV export puts the period in the FILENAME**, not a preamble row: a
  leading comment line breaks every parser that treats line 1 as the header, and
  the filename is what survives into someone's Downloads folder.
- **`meta` says nothing about currency, on purpose (TIC-180).** A report can
  hold USD and ZWG at once, so the currency is on each row (and the summary's
  and cash-up's top level is the cell currency's, with `currencies` beside it);
  a single meta currency would describe only part of the body. See "Reports,
  cash-up, agents and invoices split by currency".

## Organizer reports add up in the database (booking-service, 2026-12-26)

**Every organizer and sales-agent report is added up by Postgres
(`OrganizerReportRows`) and only folded into its shape in Java, so a report's
memory never grows with an event's sales.** No ticket (review batch 3, finding
12). Each report used to load every booking of its window with all its tickets:
the reports page asks for five at once, so a stadium's on-sale was held in the
heap five times over while tickets were selling on the same pod.

- **Who does what.** `OrganizerReportRows` answers groups split by the raw
  stored values (a rail, an event, a day, a ticket type, a person, a null
  currency). The services (`OrganizerReportService`, `SalesAgentReportService`,
  `BookingQuestionReportService`) decide what a group is called, which groups are
  one row and how rows are ordered. **A new report adds a grouped query there;
  it never loads the bookings it is about.**
- **Money is summed per booking, never over the join to its tickets**, which
  would count a booking's total once per ticket. The inner query is one row per
  booking with its ticket count, the outer one adds up.
- **Every figure is what it was.** The queries' meaning is written a second
  time in Java (`testsupport/ReportRowsInMemory`): the report tests work their
  figures out with it, and `OrganizerReportRowsPostgresIT` compares both, report
  by report, on random bookings. Change a query and that class together.
- **There is no longest period.** A report over years costs a longer query and
  the same few rows. Measured at 100,000 bookings and 200,000 tickets: the
  revenue summary takes about 0.25 s and tens of KB (it was 4 s and 1 GB), the
  whole CSV about 10 s (the gateway waits at most 60).
- **Lists are bounded, totals are not.** The cash-up and an agent's own sales
  list the newest 5,000 entries and say so with `entriesTruncated: true` (absent
  otherwise); sellers, totals and cash owed count every one.
- **The bookings CSV is whole or refused, never cut** (it is an accountant's
  ledger): past 100,000 bookings it is 400 `EXPORT_TOO_LARGE`
  (`data.bookings`, `data.maxBookings`). It is read 500 bookings at a time by
  keyset (`created_at`, `id`), each page in its own short transaction, so no
  connection is held between pages.
- **`CsvExports` sends every download whose size follows the sales.** The rows go
  to a temporary file first (gone once closed) and the answer starts when the
  file is complete, so a failure half way is the usual JSON error, not a short
  file that looks whole. One export per account at a time and
  `app.booking.csv-export.max-concurrent` (`BOOKING_CSV_EXPORT_MAX_CONCURRENT`,
  2) per pod; past that 429 `EXPORT_BUSY` with `data.retryAfterSeconds`, never a
  wait. A refusal is JSON even for a client that accepts `text/csv` alone.
  Counted on `booking.csv_export{export=bookings|guest_list,outcome}`,
  registered at 0.
- **A CSV column that joins a booking's tickets lists them in ticket order**
  (`attendees` too, which took whatever order the rows came back in).
- **Deploy:** booking-service alone, no migration. Rollback is a clean
  `set image`.
- Pinned by `OrganizerReportRowsPostgresIT`, `CsvExportsTest`,
  `OrganizerReportServiceTest`, `OrganizerReportCurrencyTest`,
  `SalesAgentReportServiceTest`, `BookingQuestionReportServiceTest` and
  `LazyAssociationsPostgresIT` (no report loads a booking).

## An event's guest list is read in blocks, pages and totals (booking-service, seat-service, 2026-12-26)

**Nothing holds an event's whole guest list in memory: the whole list is read
500 tickets at a time while it is written out, a screen asks for a page, a file
is made by the backend, and seat-service's analytics ask for totals.** No ticket
(review batch 3, finding 22). An event keeps every ticket ever booked on it,
lapsed holds included, so its list is longer than its sales.

- **Endpoints** (`GuestListController`, `GuestListService`; the event's
  organizer and platform staff, everyone else 403):
  - `POST /bookings/by-event/{eventId}/guest-list`: a page, newest booking first
    (`page`, `size` 1 to 200, default 50), narrowed by `status`, `categoryId` and
    `search`, all optional. A POST because what is searched for is a person's
    details and a URL is logged; it changes nothing, and the search is never in
    a log line of ours.
  - `GET /bookings/by-event/{eventId}/guest-list/export?status=&categoryId=`: the
    CSV, one row per ticket, oldest booking first, with a column per booking
    question that was answered. `CsvExports` sends it: whole or refused, past
    100,000 tickets 400 `EXPORT_TOO_LARGE`, one at a time per account.
  - `GET /bookings/by-event/{eventId}/ticket-types?page=&size=`: per ticket type
    its tickets pending, paid and cancelled, its places pending and paid, its
    revenue per currency, and one page of its tickets.
  - `GET /bookings/by-event/{eventId}` and `GET /bookings/by-category/{categoryId}`
    still answer the whole list, for clients that have not moved yet.
- **A new read of an event's tickets is a page, a total or a `ReadInBlocks`**,
  never a finder that returns them all. `GuestListRows` takes the tickets' ids in
  the list's order and loads them block by block, each in a short transaction
  of its own, so a client that reads slowly holds no connection.
- **A list that fails half way is unreadable, never short.** Its status is
  already 200 by then. Jackson would close the open array, and half a guest list
  would read as a whole one, so `UnfinishedJsonConfig` switches that off for
  every answer of the service. A list that can't be read at all is the usual JSON
  error, because its first block is read before the answer starts.
- **What a search matches** (`GuestListRows.Search`): part of the buyer's or the
  guest's name or email, or of the confirmation number; four or more digits of
  either's phone, typed any way; a whole assigned number; a whole ticket number.
  `%`, `_` and `\` are only themselves.
- **seat-service adds nothing up ticket by ticket.** `GET /seat-categories/analytics`
  asks for the ticket types with the caller's own session and passes their page
  of tickets on; its answer has the shape it had. When booking-service can't
  answer it counts its seats per status in one query. An infant on a lap is a
  booking there and no seat (it used to count as a booked one).
- **Measured** at 50,000 bookings and 100,000 tickets: a page 35 to 85 ms, a
  search 0.3 s, the ticket types 0.15 s, the CSV about 6 s (the gateway waits at
  most 60), the whole list 6 to 8 s with its first ticket after 0.1 s.
- **Deploy order:** booking-service, then seat-service. The other way round the
  analytics show no bookings and say so (`bookingServiceReachable: false`) until
  booking-service follows. No migration. Rollback: seat-service first.
- Pinned by `GuestListPostgresIT` (over HTTP: every ticket once and in order,
  broken lists, pages, searches, the file, the totals, who may read),
  `ReadInBlocksTest`, `UnfinishedJsonConfigTest`, `GuestListSearchTest`,
  `GuestListServiceTest`, and in seat-service `BookingServiceTicketTypesContractTest`,
  `SeatCategoryAnalyticsServiceTest` and `RemoteCallsOutsideTransactionsPostgresIT`.

## Notifications are a RESOURCE, not three list fetches (user-service V37)

`notifications` + `GET /notifications`, `/unread-count`, `POST /{id}/read`,
`/read-all`. Replaces a console badge fabricated by polling `/admin/users`,
`/admin/service-requests` and `/events/inactive` every 60s per signed-in admin
and counting rows — which knew only about the three collections someone thought
to poll, had no read state, and **reached no non-admin at all**.

- **Every endpoint is scoped to the CALLER by SHAPE, not by a check.** The
  recipient is the JWT's `userUuid`; there is no path or query parameter naming
  a user, so there is nothing to point at someone else. `markRead` scopes by
  recipient **in the query**, so another user's notification is a 404
  indistinguishable from a missing one — no existence oracle. A token with no
  `userUuid` claim is a **400**, never an empty list, which would read as "you
  have nothing" and hide a broken session.
- **The type column is a VARCHAR and `NotificationType` is a constants holder,
  deliberately NOT an enum.** Producers live in other services and repos: an
  enum here means a marketplace deploy could emit a type user-service refuses to
  store, losing the notification exactly when it mattered. Unknown types are
  stored and served; an unrecognised severity falls back to INFO. **Never
  tighten this into an enum.**
- **The S2S ingress is the existing `POST /users/internal/{uuid}/notify`,
  extended additively.** Everything past `message` is optional, so producers
  already calling it — marketplace restock alerts, event-service approvals —
  keep working untouched and start populating the bell immediately as
  `GENERAL`/`INFO`. Filling `type`/`severity`/`subject`/`deepLink` makes a
  notification actionable rather than merely visible.
- **The in-app copy is recorded BEFORE the outbound dispatch**, synchronously.
  The dispatch is `@Async` and best-effort by design, so ordering it second
  means a dead SMS gateway costs the email, not the bell — and the bell is the
  one channel that exists for an account with no email or phone on file.
- **`deepLink` is server-supplied** so the console keeps no client-side
  type→route map that would go stale silently. `subject` is what lets it
  de-duplicate and refresh one screen instead of reloading everything.
- **`unread-count` is ETagged, and the validator is `count-latestCreatedAt`.**
  Neither half alone works: the count is unchanged when one arrives and another
  is read; the timestamp is unchanged when the user reads something. Together
  they move whenever the badge's meaning does. A matching `If-None-Match` is a
  **304 with no body but WITH the ETag**, so a long run of 304s keeps the
  client's validator fresh.
- **`read-all` is one statement** (`@Modifying` + `read_at IS NULL`), not a
  page-and-save loop — an admin back from leave can have thousands unread, and
  the loop is unbounded work inside their request. The predicate also makes it
  idempotent and preserves the original read time.
- **Marking read is idempotent and keeps the FIRST read time.** "When did they
  first see this" is the answer with any value.
- **Producers wired today:** service request submitted (fan-out to active
  `SUPER_ADMIN`s) and approved/rejected (**to the requester** — the §1.5 gap
  that made people re-visit pages). The submission fan-out is best-effort in a
  try/catch: the request is already saved, so a notification failure must never
  surface as a failed submission. `REVIEWER_ROLES` names built-ins only — a
  custom role holding `service-requests:approve` is not included, because a role
  created at runtime cannot be named in a constant.
- Everything else in the console's taxonomy has a name in `NotificationType`
  and **no producer yet**; adding one is a single call to the ingress, not new
  plumbing. The gateway route is `user-notifications-route`, pinned by
  `GatewayRouteTableTest`.
- **Not built: SSE.** `GET /notifications/stream` needs an emitter registry and
  Redis pub/sub fan-out (the cell runs multiple replicas, so a write on replica
  A must reach a connection held by replica B). The ETag makes polling cheap
  enough that this is a clean follow-up rather than a prerequisite.

## No remote call while a transaction is open (booking, seat, user)

**A Feign / RestClient call to another service, or a send to a notification
gateway, never runs while a transaction holds a pooled connection.** A
method-level `@Transactional` holds its connection from the first read to the
commit, so a slow sibling (or its read timeout) holds it too — a gate queue
or a slow event-service is then pool exhaustion. Use the shapes already in
the code: remote reads BEFORE the transaction; a short read-only
`TransactionTemplate` phase, the call, then a write phase
(`TicketScanService`, `GateLookupService`, `BookingService.reverseConfirmedBooking`,
`SeatCategoryAnalyticsService`, `SeatCategoryService.updateCategory`); or an
`@Async` `AFTER_COMMIT` listener (a synchronous one still holds the
connection). Services built with `new` in unit tests take their templates
through a setter and run phases inline without one (`TransactionPhases`).

- **A write decided on a read made before the call re-checks it in the write
  phase.** The reversal compares the booking's `@Version` with the first read
  and throws the same `ObjectOptimisticLockingFailureException` the old
  commit-time check did; the category update re-reads (404 if deleted). The
  scan needs nothing extra: single-shot is the claim's own `WHERE redeemed_at
  IS NULL`, and the claim and its audit row still share one transaction.
- **Left inside their transaction, on purpose:** seat-service's
  `createCategory` (the oversell guard sums the live categories in the same
  transaction that inserts the new one) and `deleteCategory` (the delete
  guard). Both are fail-closed guards whose answer decides the write, and
  moving the remote 503 ahead of the local refusals would change which error a
  caller sees. Neither holds a row lock during the call.
- Pinned by `RemoteCallsOutsideTransactionTest` (booking, seat — the client
  stubs assert `isActualTransactionActive()` is false), the
  `RemoteCallsOutsideTransactionsPostgresIT`s (no resource bound, the row
  lockable `FOR UPDATE NOWAIT` from another connection during the call),
  `SendsOutsideTransactionsPostgresIT` and user-service's
  `OtpDeliveryOutsideTransactionIT`.

## JPA associations are LAZY — fetch explicitly (booking-service, seat-service)

**Every association is `FetchType.LAZY`; a read path that needs the other side
says so in its query.** `spring.jpa.open-in-view` is false in every service, so
a lazy association touched outside a transaction throws
`LazyInitializationException` — a 500 on an endpoint, a silently dropped send on
an `@Async` listener. `Booking.items`, `BookingItem.booking` and `Seat.category`
were EAGER (the last two by `@ManyToOne`'s default), which made every query on
those entities pay for the other side whether it read it or not: one items
query per booking on `/bookings/my`, the phone lists, the guest list, the
reminders, the event-change broadcast and the expiry sweep, and one category
query per category under every seat query.

- **Fetch explicitly.** A single row that renders the other side: a fetch-join
  finder (`findByIdWithItems`, `findByConfirmationNumberWithItems`,
  `findByTicketNumberWithBooking`, `findWithCategoryById` / `@EntityGraph`).
  A list: load it in a short read-only transaction and initialise the
  collection there — `hibernate.default_batch_fetch_size` (100) loads every
  row's collection in ONE `IN` query (`BookingService.loadWithItems`); the
  mapping (QR rendering) and any remote call run after it closes, never with a
  connection held. Only DTOs reach Jackson — no endpoint returns an entity.
- **Never `JOIN FETCH` a collection in a paged query.** Hibernate fetches every
  row and pages in memory (HHH90003004). Page the parents, then batch-load the
  children. A to-one fetch join is fine with a limit (the seat pivot queries).
- **Lombok `@Data` on an entity must exclude its associations**
  (`@ToString.Exclude @EqualsAndHashCode.Exclude`): otherwise `toString` /
  `hashCode` initialise the lazy side, or throw outside a session, and the two
  sides recurse into each other.
- **Count, don't load.** seat-service's category listing (every public
  `GET /events/{id}` reaches it) loaded every seat of the event to count
  sections; `SeatRepository.countSections` groups in Postgres. Sections come
  back in CREATION order (`MIN(created_at)`) — the old order was whatever plan
  Postgres picked, and differed between the listing and the update response.
- **Pinned by** `LazyAssociationsPostgresIT` in both modules: every read path
  driven through MockMvc with a real JWT against real Postgres (a lazy-load
  regression fails it), with statement counts from Hibernate `Statistics`
  (`hibernate.generate_statistics` is on in the `it` profile only). The list
  paths are measured at two sizes and must cost the same. Before → after:
  `/bookings/my`, `/bookings/phone/{p}`, the wallet (now `/bookings/me/tickets`) 13 → 2
  for 12 bookings; guest list `/bookings/by-event/{id}` and `/by-category`
  13 → 1 (since 2026-12-26 1 per 500 tickets, after the list of their ids); gate
  lookup 2 → 1; scan 4 → 3; reminders (4 bookings) 14 → 6;
  event-change broadcast (4 bookings) 5 → 1; expiry sweep (5 holds, with their
  notices) 17 → 13; seat category listing 2 + one per category → 2 (3 since
  price tiers: one more query for every category's tiers; 4 since add-ons, one
  more for every category's add-ons; 5 since fares, one more for every
  category's fares). A new read
  path that renders an association belongs in that IT. (Since H1 the sweep
  cancels each hold in a transaction of its own, so it is 1 + 5 per hold — 26
  for five — and confirm / cancel / reverse lock the booking row before
  reading its items, one statement more each: 4 / 5 / 6. See "Booking stock:
  one lock order".)

- **No interval job ticks during a booking-service IT (TIC-170).** Every IT
  context has a scheduler of its own. A `fixedDelay` job with no
  initial delay ticks as the context starts, inside the first test. That added
  the expiry sweep's candidate query to `LazyAssociationsPostgresIT`'s
  extend-hold count (5, not 4). A tick that calls a mocked client while a test
  stubs it takes the stub (Mockito is not thread-safe for that): the
  event-cancellation sweep left `BookingPromoCodePostgresIT`'s ownership lookup
  unstubbed, so the create got a 403. `application-it.yaml` puts the first tick
  and every later one of the queue, expiry and event-cancellation jobs a day
  away (`app.booking.queue.initial-delay-ms` and
  `app.booking.expiration-initial-delay-ms`, both 0 by default in
  production). A new interval job needs an `initialDelayString` property set
  there too, or `IntegrationProfileQuietSchedulerTest` fails. Tests call a job
  directly when they want it.

## user-service fetch plan: what is lazy, what stays eager, and why

Open-in-view is off, so a lazy relation touched outside a transaction throws
`LazyInitializationException`. The account entities were decided with measured
query counts, pinned by `UserAssociationFetchCountIT` (real Postgres, real
sessions, statements recorded per thread by the `it`-profile `SqlRecorder`).

- **`CustomerProfile.user` and `TenantProfile.user` are LAZY** (`optional =
  false`). The FK is on the profile, so the proxy needs no bytecode enhancement.
  The listings that batch-load profiles read only `getUser().getId()`, which a
  proxy answers from the FK; every caller that reads more (`CustomerService`'s
  tier 2–4) is `@Transactional`. EAGER reloaded each business account and both
  its collections a second time: the internal tenant lookup was 20 statements
  for six businesses and is now 4, and a customer `/auth/refresh` or support
  search no longer reloads the account after reading its profile. Both relations are `@ToString.Exclude` /
  `@EqualsAndHashCode.Exclude` so a log line or a map key can never initialise
  the proxy.
- **`User.roles` and `User.defaultServices` stay EAGER, with `@BatchSize(100)`.**
  Almost every path that loads an account reads its roles, and many with no
  transaction open: the admin listings map them in the controller,
  `OrganizationController` hands the caller to `isPlatformOwner`, and
  `JwtFilter`'s perms-less path passes the account to `StaffMintFilter.apply`,
  where a `LazyInitializationException` would be swallowed by the filter's
  catch-all and answered `401 INVALID_TOKEN`. LAZY would save nothing on those
  paths and turn every missed one into an authorization failure. What EAGER
  actually cost was one query per account per collection on every LIST; the
  batch size makes that one `IN` query per 100 accounts (`GET /admin/users`:
  2 + 2n + b → 4). **Don't make them LAZY without first moving every reader
  inside a transaction or onto an entity graph** — and never `JOIN FETCH` a
  collection in a paged query.
- **`Role.permissions` stays EAGER** (its javadoc: every read of a role is a read
  of what it grants). Nothing measured argued otherwise.
- **`hibernate.default_batch_fetch_size` is NOT set in user-service** — the batch
  sizes are explicit on the two collections, so they hold whatever the global
  setting becomes.

## seat-service's per-seat hold is closed (TIC-186)

**`POST /seats/{id}/lock`, `/confirm` and `/release` are SUPER_ADMIN only
(403 for every other session).** The per-seat hold predates seating plans; no
client and no sibling service calls it (booking-service sells seats from its
own plan stock, TIC-40). Open to any session, it let anyone mark legacy seats
BOOKED. Pinned by `LazyAssociationsPostgresIT` (a CUSTOMER is refused).

## Event search and banners are bounded (event-service, TIC-186)

**`GET /events/search` refuses a keyword over 100 characters (400 "Search
keyword 'q' must be at most 100 characters") and a `page` over 50 (400, the
`@Max` answer); `GET /events/{id}/banner` serves its bytes from memory and
answers `If-None-Match` with 304.** Bot-attack review, 2026-12-16: a search is
a substring scan over three text columns and every distinct keyword is a
public-page cache entry, and a banner (up to 10 MB) was read from Postgres on
every request.

- **The banner's ETag is its event and version** (`"b-<eventId>-<millis>"`,
  the same version the `bannerUrl`'s `?v=` carries), so a 304 reads no bytes.
  Visibility (published, or the owner and staff) is read live on every request
  before the cache is asked; only the bytes are cached (`cache/BannerCache`,
  in the table below).
- Pinned by `EventBannerCacheTest`.

## Caching: what is cached, what never is, and why

**Local (per-pod) Caffeine caches sit on the hottest public reads; nothing
that decides authorization, availability or money is cached.** Before them,
every storefront list, event page and ticket list hit Postgres and two or three
sibling services per request.

| Cache (service) | Key | TTL / size | Evicted by | What a client can see stale |
|---|---|---|---|---|
| `public-event-pages` (event) | query kind + from/to + venue + country + category + search text + page + size + sort | 30s / 5000 **events** | ANY event write on this pod: update, activate, deactivate, reject, approve, banner replace/delete, delete | another replica can list an event as it was (incl. just unpublished/rejected/deleted, or just past its end) for ≤30s |
| `organizers` (event) | organizer `userUuid` | 5m / 5000 | nothing (user-service owns it) | organizer business name/address/email ≤5m old |
| `seat-categories` (event) | eventId | 30s / 5000 | nothing (seat-service owns it) | **public** event detail's category layout ≤30s behind seat-service's answer, which can itself be ≤60s old (next row): ≤90s worst case. The owner and staff read it live. Also filled by the list pages' `priceFrom` lookup, and holds each category's seats left for it (display only) |
| `published-seating-maps` (event) | eventId | 30s / 5000 | nothing (booking-service owns plans) | `seatingMap` on lists and the event page ≤30s behind a plan's publish or unpublish. Display only: "no plan" is cached, a failure never |
| `category-layout` (seat) | eventId | 60s / 5000 | create / update / delete of a category in that event, on this pod | another replica serves the old name/price/sections ≤60s. `GET /seat-categories/by-events` reads and fills the same entries |
| public counts (seat, its own Caffeine in `SeatCategoryService`) | eventId + its category ids | 5s / 5000 (`seats.cache.public-counts.ttl`, 0 = off; off with `SEATS_CACHE_ENABLED=false`) | nothing | the ANONYMOUS `GET /seat-categories?eventId=` (no session) shows seats left and tier counts ≤5s old; a failed answer is never kept (TIC-186) |
| `event-lookups` (booking) | eventId | 60s / 5000 | nothing (event-service owns it) | ticket list title/venue/dates, and its UPCOMING/LIVE/PAST label, ≤60s old |
| `seating-maps` (booking) | layout version id | 24h / 50 | nothing (an approved version never changes) | nothing: the TTL only bounds memory (TIC-6) |
| `BannerCache` (event, its own Caffeine, not in the read-cache manager) | eventId + banner version (the `?v=` of `bannerUrl`) | 1h idle / 64 MiB of bytes (`events.banner-cache.max-bytes`, 0 = off; a banner over a quarter of it is not kept) | nothing: a replaced banner moves the version | nothing: who may see the banner is read live first (TIC-186) |

- **What is cached is immutable snapshots, never entities or JSON.** Records
  rebuilt into a fresh DTO on every read, so one caller decorating or mutating
  its response never reaches the next. Never JSON: the market-offset rendering
  happens per request in Jackson (`WireAudience`), and one DTO renders
  differently for S2S and human audiences.
- **Only the anonymous list branch is cached.** `GET /events` and
  `/events/active` send organizers to different, uncached methods; the four cached methods answer every caller identically (published
  only, organizer id stripped). So the key carries every query input but no
  caller identity. A new cached read whose answer depends on the caller must
  either cache only the caller-independent branch or put the caller's scope in
  the key.
- **Eviction is local; the TTL is the cross-pod bound.** A write evicts on the
  pod that made it, now and again after commit (`ReadThroughCache`, closing the
  window where a concurrent reader re-caches the pre-commit row). Other replicas
  keep their copy until the TTL. No Redis pub/sub invalidation, deliberately:
  the TTLs are short enough that it is not worth a second failure mode.
- **A failure is never cached.** A breaker fallback, a malformed answer, or a
  lookup with no organizer uuid is returned and forgotten, so one blip does not
  blank a page for the whole TTL. An answer of "this organizer has no profile"
  IS cached; it is an answer.
- **Kill switches:** `EVENTS_CACHE_ENABLED`, `SEATS_CACHE_ENABLED`,
  `BOOKINGS_CACHE_ENABLED` (`false` = pass-through), and per cache
  `<prefix>.cache.<name>.ttl` / `.max-size` (`0` = that cache off), e.g.
  `EVENTS_CACHE_PUBLICEVENTPAGES_TTL=10s`. Defaults live in each service's
  `application.yaml`; no cell key is needed. The `test` and `it` profiles switch
  caching off, because ITs write rows straight through the repository and read
  them back in one shared context; the caches have their own unit tests.
- **Hit ratio is in Prometheus.** Boot binds every cache of every `CacheManager`
  bean at startup: `cache_gets_total{cache_manager="read",cache=…,result="hit"|"miss"}`,
  `cache_puts_total`, `cache_evictions_total`, `cache_size`. Caches must
  therefore be registered by name in `ReadCacheConfig`; one created lazily later
  is never bound. Don't call `CaffeineCacheMetrics.monitor` yourself, because the
  meters would then be bound twice. The LoadBalancer's own cache manager is
  `autowireCandidate=false`, so it neither collides with `readCacheManager` nor
  gets bound.

**Never cache these.** Each one is load-bearing for a guarantee elsewhere in
this file:

- **Anything that decides authorization or session validity:** `JwtFilter`'s
  per-request `(token_version, active)` read, roles/permissions resolution at
  mint, refresh tokens, MFA, staff eligibility, and every event-ownership check
  (booking's `requireEventOwnership`, seat's `requireEventOwnership`). The
  revocation guarantees depend on these being live. That is also why
  `GET /events/{id}` reads its row live on every call: that row decides whether
  a draft or rejected event is a 404. The owner and platform staff also get the
  seat-category layout live (`fetchForEventUncached`), so an organizer building
  a seat map sees each edit at once.
- **Availability or remaining stock a write path relies on:** booking's
  category inventory claims, the active-booking counts (attached live on every
  list and detail read, cached page or not), `availableSeats`/`availableTickets`.
  seat-service's stored-mirror fallback is read from Postgres in the degraded
  path, not from the layout cache. One documented exception is display-only:
  a cached event page carries the event row's own `availableTickets` mirror,
  which a response shows only where booking-service reports no live count for
  that event, and which can therefore lag ≤30s. Availability writes
  (`consume`/`release`) deliberately do not clear the page cache, because a
  sale burst would otherwise empty it on every confirmed booking.
  **The second exception (owner decision, 2026-12-16, TIC-186):** the
  anonymous `GET /seat-categories?eventId=` (a caller with no session: the
  public event page) reuses booking-service's counts for that event for up to
  5 s. Display only: every booking claims its own stock, and the organizer,
  staff and every write path read live. Each public listing cost three
  booking-service calls, which a flood of page views multiplied.
- **The fail-closed guards' reads:** seat-category delete's active-booking
  count, `requireCapacityHeadroom`'s allocation sum, event-service's
  `fetchAllocatedSeats` on a capacity edit. Each reads live and still answers
  503 when it cannot ask. `GatewayCachingTest` and `SeatCategoryServiceCachingTest`
  pin that they bypass the caches.
- **Money, payments, bookings and tickets:** a category's price for a booking
  (`GET /seat-categories/{id}`, read live on every `POST /bookings`), anything in
  payment-service, booking and ticket rows, the scan path. TicketScanService's
  own event-window cache predates this one and is not part of it.
- **Anything that could show one tenant's or organizer's data to another.** Key
  on every input that scopes the result, or cache only a branch whose answer
  does not depend on the caller.

Pinned by `EventServiceCachingTest`, `GatewayCachingTest`, `ReadCacheConfigTest`
and `ReadThroughCacheTest` (event), `SeatCategoryServiceCachingTest` and
`ReadCacheConfigTest` (seat), and `EventLookupCacheTest` and
`BookingServiceEventLookupCachingTest` (booking). Services share no code, so
each module keeps its own `cache/` package; change them together.

## The public seat lists answer one page at a time (seat-service, TIC-183)

**`GET /seats?categoryId=` and `GET /seats/available?categoryId=` (without
`limit`) return at most `size` seats (1 to 1000, default 1000) of page `page`
(0 to 499, default 0), ordered by section, seat number, then id.** Both are
anonymous, and they used to load and return EVERY seat of a category: a
category may hold 500,000, so a few dozen parallel calls on a big one could run
seat-service out of memory, after which nobody could book (booking-service reads
a category's price there). Found in the bot-attack review, 2026-12-16.

- A page shorter than `size` is the last one. A category of up to 1000 seats
  answers exactly as before, apart from the order (it had none).
- `GET /seats/available?limit=` (booking-service's random sample) is unchanged.
- Never add a read that loads a whole category for a caller, anonymous or not:
  push the limit into the query (a `Pageable`), as these two do.
- Pinned by `SeatListBoundsTest`.

## What a caller gets wrong is a 400 in seat-service, numbers included (2026-12-25)

**Every decimal in a seat-service request body is held to 12 digits before the
point and 18 after AS IT IS READ (`RequestNumberBounds`, through a Jackson 3
module), before any arithmetic; a longer one is 400 "Validation failed" naming
the field (`addOns[1].price`).** The bound is InnRewards' own (its FC-81 class of
the same name; change them together). Every real price reads exactly as before,
one with more than 2 decimals included.

- **A new decimal request field in booking, event or payment-service carries
  `@Digits`** (promo code values, cash handovers, commission rates, series prices
  do), which is as cheap to check. Never round, add or format a request decimal
  that has met neither. payment-service's shop checkout reads only the sign and
  passes the number to loyalty, which bounds it.
- **Three more answers that were 500s with a stack trace**
  (`GlobalExceptionHandler`): a body that can't be read (`data` names the field,
  or `body`), a malformed id in a path or a query
  (`GET /seat-categories/not-an-id`), and a value its column can't hold (SQLSTATE
  class 22: a price of 100,000,000 or more, a description over 255 characters).
  What was sent is never logged or returned. Any other integrity failure is still
  a 500.
- Pinned by `RequestNumberBoundsTest` and `RequestBoundsPostgresIT` (the real
  HTTP layer: every price, every public read).

## Timestamps — store everything in UTC

The user/booking/seat/event services map timestamps as `LocalDateTime`
(loyalty/payment use `Instant`, which is always UTC). `LocalDateTime`
carries no zone, so "what instant is this" depends on the JVM default
timezone. To keep every service's timestamps comparable (and comparable
with the `Instant`/`timestamptz` services), we pin UTC two ways:

1. **Containers** — every Dockerfile's ENTRYPOINT passes
   `-Duser.timezone=UTC`, so `LocalDateTime.now()` is UTC in
   staging/prod regardless of host TZ.
2. **Code** — call `LocalDateTime.now(ZoneOffset.UTC)`, never bare
   `LocalDateTime.now()`. This keeps data correct even outside a
   container (local dev on a non-UTC laptop, a stray `java -jar`).

**Never write `LocalDateTime.now()` without the `ZoneOffset.UTC` arg.**
A bare call on a non-UTC JVM silently stores local time into a
zone-less column — the bug surfaces hours-off, days later.

This applies to **test code too**. CI runners are UTC, so a bare `now()`
in a test agrees with the UTC-stamping code under test and stays green
there — it only breaks locally, and every market we serve is UTC+1 to
UTC+3, so "only locally" means every developer. Qualify a test's `now()`
wherever the code under test reads a UTC clock or the fixture fills a UTC
column; a test that passes its own `now` into the method under test (e.g.
`TicketWindow.classify(start, end, now)`) is self-consistent and needs no
change. Check a timestamp fix under both `TZ=UTC` and `TZ=Africa/Harare`.

3. **Wire format — the BE renders, the FE parses nothing.** The client
   prints the string we send, verbatim. No client-side timezone arithmetic,
   no re-interpreting our value through `new Date(...)`, no appending a `Z`
   to patch one up. If a timestamp reads wrong on a screen, the fix belongs
   at our DTO edge — never in the client.

   - **User-facing surfaces serve the MARKET OFFSET**, e.g.
     `2026-09-09T08:10:22+02:00`, rendered from the stored UTC instant by the
     service's own `MarketTimeZone.atMarket`. Same instant as `...T06:10:22Z`
     and equally unambiguous ISO-8601, but the leading characters are the wall
     clock the reader is actually standing in, so a screen that prints them
     verbatim is correct with no conversion. A ZW cell shows Harare time
     because the BE resolved Harare — not because the reader's device
     happened to be in Harare.
   - **S2S payloads stay `Z`.** The consumer is another service that parses
     properly, and a per-cell offset there just invites double-conversion.
     Market offset is for human-facing surfaces only.
   - **Inbound stays permissive** — `Z`-suffixed, `±HH:mm` offsets
     (normalized to UTC) and legacy zoneless strings all parse — so S2S calls
     and in-flight clients survive rolling deploys. Clients send the wall clock
     the user typed and do no zone arithmetic of their own; event-service's
     `MarketTimeZone.toUtc` converts it. Contract pinned per service by
     `UtcJsonTimeConfigTest`.
   - **At rest is untouched.** Only the DTO edge renders at an offset. Columns,
     queries and every comparison stay UTC — see the storage rule above.

   **How the split is decided — per request, not per type.** The two surfaces
   share DTO classes: `BookingResponseDTO` is returned by `GET /bookings/{id}`
   *and* `GET /bookings/internal/{id}`, so the audience cannot live on the
   type. `WireAudience.isServiceToService()` reads it off the request and the
   Jackson 3 serializer in `UtcJsonTimeConfig` branches on it. Two markers,
   because neither alone is enough:

   - the `/internal/` path segment, covering endpoints built for S2S; and
   - the `X-Innbucks-S2S` header, stamped on every outbound Feign call by
     `S2sMarkerFeignInterceptor`. This is what closes the hole the path
     convention leaves — booking-service fetches `GET /events/{id}`, a public
     path, and that response carries `startDateTime`.

   With no request in scope at all — a domain event, a scheduled job — the
   answer is S2S, so nothing off the response path ever shifts. **Only the
   Jackson 3 module renders at an offset.** The Jackson 2 module (Feign request
   bodies, jjwt) stays on `Z`, so an outbound S2S call can't carry a per-cell
   offset. All four pinned by `UtcJsonTimeConfigTest`.

   Scan reports reach the same result by a different route: their DTOs are
   typed `OffsetDateTime` and converted explicitly in `ScanReportService`,
   because they start as `Instant` rather than a UTC `LocalDateTime`.

   **payment-service is covered too** (#581): it has its own `UtcJsonTimeConfig`
   + `MarketTimeZone` + `WireAudience`, so `promptExpiresAt`,
   `paymentCodeExpiresAt` and `checkoutExpiresAt` reach the customer at the
   market offset like every other human-facing timestamp.

The remaining long-term step (LocalDateTime → Instant + `timestamptz`
columns) is now invisible on the wire — the `Z` already ships — so it can
be done per-service without FE coordination whenever convenient.

**Where the rule came from.** The gate dashboard displayed raw UTC and every
scan read two hours early. The instruction was explicit — *"everything done on
the BE… no FE parsing"* — so `/scans/**` moved to the market offset and
`scan_attempts.attempted_at` stayed exactly as it was: a `timestamptz` mapped as
`Instant`, every query still in UTC, only the DTO edge changed. Read that as the
worked example of the rule in §3 above, not as a one-off carve-out for one
endpoint: rendering belongs on the BE everywhere a human reads the value.

## A booked seat category can't be deleted — but CAN be repriced

`SeatCategoryService.deleteCategory` refuses (409) while the category still has
**active** bookings; `updateCategory` is deliberately left unguarded. The two
halves look like one rule and are not.

- **Delete had no check at all.** It verified event ownership and nothing else,
  so an organizer could soft-delete a category holding paid tickets. The
  `booking_items` rows survive — nothing cascades — but the category they name is
  gone, stranding every holder on a category the event no longer lists.
- **"Active" is PENDING or CONFIRMED**, per booking-service's
  `/bookings/internal/categories/active-counts`. CANCELLED is excluded, so a
  category whose sales were all refunded IS deletable — the case an organizer
  actually needs.
- **Reprice is NOT blocked, and this is the deliberate half.** A booking freezes
  `BookingItem.priceAtBooking` at purchase (`BookingService:311`), and every later
  read — the ticket, the receipt, `OrganizerReportRepository`'s revenue sums —
  uses that stored value, never the category's current price. So a reprice cannot
  restate or invalidate a sold ticket; it only sets what the NEXT buyer pays,
  which is ordinary early-bird/late-release pricing. Blocking it would mean one
  sale locks a category's price for the life of the event. The console's own rule
  list asked for both to be refused on the grounds that repricing "silently
  invalidates paid tickets" — that premise is wrong, and
  `updateCategory_repriceStaysAllowedWithActiveBookings` exists to stop someone
  "completing" the guard by extending it to updates.
- **The guard FAILS CLOSED, and that is its whole point.**
  `BookingServiceClient.fetchActiveCountsByCategories` returns an empty `Optional`
  on any failure because its *other* caller renders public availability and must
  degrade rather than 500. A guard reusing that convention would read
  "booking-service is down" as "no bookings" and wave the delete through at
  exactly the moment it cannot be checked. An unanswerable question is refused
  with **503** (`ServiceUnavailableException`, new — 503 says *the server could
  not check*, where 409 says *the server checked and the state says no*), never
  assumed safe. Pinned by
  `deleteCategory_refusedWhenBookingServiceCannotBeReached`.
## Price tiers: early bird, phases, "the first 100" (seat-service V9, booking-service V26)

**A seat category can sell below its `price` in ordered tiers, e.g. "Early
bird" 100.00 for the first 100 tickets or until 8 September, then "Phase 1"
120.00 until 20 September, then `price` (150.00).** Tiers live in
`seat_category_price_tiers` (seat-service V9). They apply in `tier_order`: the
first tier still open is the price, and once every tier has closed, `price`
applies. A tier closes at `ends_at` (UTC, exclusive) or once `quantity` tickets
are held or sold at it, whichever comes first, and must have at least one of
the two (`chk_price_tier_closes`). It opens at `starts_at` if it has one. Nothing
runs when a tier closes: every read works out the price in force at that moment.

- **`price` keeps meaning the full price everywhere** (what an organizer edits).
  Responses add `currentPrice` (what a booking made now pays), `currentTierName`,
  and `priceTiers` (each with `sold`, `remaining`, `status` ACTIVE / UPCOMING /
  ENDED / SOLD_OUT on the listing and write responses).
- **The rule exists three times, deliberately** (the services share no code):
  seat-service `CategoryPricing` (display), booking-service `PriceTierAllocator`
  (what is charged), event-service `SeatCategoryGateway.CategoryView` (event
  page). The first open tier wins; a tier at or above `price` never applies (a
  backstop: the service refuses one). Change all three together.
- **"The first 100" is exact because booking-service counts AFTER the stock
  lock.** `persistBooking` claims each category's `category_inventory` row
  (`tryClaim`), and only then counts the tickets sold at that category's open,
  quantity-limited tiers (`countActiveByCategoryAndPriceTiers`, non-CANCELLED,
  index `idx_booking_items_category_price_tier`). Every booking, cancellation and
  expiry of the category takes that row lock first, so nothing can change the
  count before this booking's items insert. **Never move the count before the
  claim**, and never cache it. `BookingPriceTierPostgresIT` pins it: 60
  concurrent bookings, exactly 10 at a 10-ticket tier.
- **Each ticket records its tier** (`booking_items.price_tier_id` /
  `price_tier_name`, V26; NULL = full price) and its price (`priceAtBooking`), so
  a booking can straddle a boundary (three tickets with two left at "Early bird":
  two at 100.00, one at the next tier), and a later tier change never restates a
  sold ticket. The total is summed from the tickets inside the claim, not before.
  A cancelled or expired ticket frees its place in the tier (it stops counting).
  A resurrected booking (H2) keeps its tickets' tiers and prices, so the tier can
  end up above its quantity by those tickets: the customer already paid.
- **Display counts are separate and best-effort.** seat-service asks
  `GET /bookings/internal/categories/tier-counts` (the internal trio: controller
  token, GET permitAll, gateway `booking-internal-deny`) only for categories that
  have tiers; unreachable means tiers show without counts and never close on
  quantity on screen. event-service's page shows seat-service's counts up to its
  30s TTL old. Neither affects what a booking pays.
- **Never cache `currentPrice` or a status.** Both layout caches hold the terms
  (and event-service the count) and work the price out per request, so a tier
  closes on time on every replica. The booking read
  (`GET /seat-categories/{id}`) carries the terms only, read live.
- **Editing:** `priceTiers` on `POST /seat-categories`;
  `PUT /seat-categories/{id}/price-tiers` replaces the whole list (`[]` removes
  all). **A kept tier must be sent with its `id`**: it is updated in place, so its
  sold tickets still count toward its quantity; a tier without an id is new, a
  stored one left out is deleted (its tickets keep their tier name). The order
  constraint is DEFERRABLE, so a reorder never trips it mid-flush. Not on
  `PUT /seat-categories/{id}`, so an older console cannot wipe tiers on a rename.
- **`endsAt` in is a string, read by `MarketTimeZone.parseToUtc`**: no zone = the
  market's local time as typed (the event-time rule); `Z` or an offset = that
  instant, never shifted twice. booking and event-service read seat-service's
  value leniently; an unreadable end closes the tier in booking and hides it on
  the event page.
- **Refusals (400, before any write):** a tier not below `price`, an end not in
  the future (an ENDED kept tier sent back unchanged is fine), an unreadable end,
  neither end nor quantity, quantity < 1, more than 2 decimals, a duplicate name
  (case-insensitive), an id that is not this category's, more than 10 tiers. A
  `price` edit at or below any tier that has not passed its end is refused too
  ("Lower or remove that tier first."); a SOLD_OUT tier still counts, because an
  expired hold can reopen it.
- **The report:** `GET /event-organizer/reports/by-category` splits each class by
  `priceTiers` (tickets and revenue per tier, in the order each first sold, the
  "Full price" row last). `priceTierName` is on every booking item view
  (absent at full price).
- **Deploy booking-service before an organizer sets a tier.** An older booking
  image ignores `priceTiers` and charges `price`: no harm, but the tier is not
  honoured until it runs the new build.
- **A tier can start, cap one buyer, and keep refunds counted (seat-service V10;
  V9 is never edited).** `starts_at`
  (inclusive; before it the tier is UPCOMING and the next open tier is the price).
  `max_per_customer`: one buyer's tickets at the tier, counted by the
  purchaser's phone, else email (`countActiveFor{Phone,Email}ByCategoryAndPriceTiers`),
  under the same stock lock; their further tickets cost the next open tier's
  price, never refused. A cap never closes the tier for anyone else, so the
  listing ignores it. `refunds_reopen` (default true): false keeps a ticket
  refunded after payment (CANCELLED + `ADMIN_REVERSED`) counted against the
  quantity; an expired, unpaid hold always frees its place. The tier-counts
  endpoint returns `count` (held or sold) and `refunded` per tier, so seat-service
  shows the same `sold` booking-service charges by. The PUT replaces the whole
  list, so a field left out is reset (`refundsReopen` to true, the cap to none).
- **The ticket says what it was sold as.** `BookingItem.ticketTypeLabel()` is
  "VIP (Early bird)", or the category alone at the full price; the ticket page,
  both confirmation emails and the receipt's `Prices:` line ("2 x VIP (Early bird)
  at $100.00, 1 x VIP at $150.00", only when a tier was used) print it. Plain ASCII
  on purpose: the notification API has refused typographic characters. Every
  amount we send (caption, receipt, ticket page) goes through `Money.display`:
  `$` in a USD cell, the ISO code (`ZWG 12.50`) elsewhere; API fields stay bare. The
  WhatsApp QR caption is unchanged (template-variable length).
- **Analytics projects revenue at the tiers.** `GET /seat-categories/analytics`
  adds `projectedRevenue` per category and in the totals: what is held or sold at
  its booked price, plus the unsold tickets at the price each would cost now (the
  open tiers in order up to what each has left, then the full price;
  `CategoryPricing.valueIfSoldNow`). `potentialRevenue` keeps meaning every seat
  at the full price. Null when booking-service could not be asked; the tier counts
  are fetched after the read transaction closes.
- **Every event list carries a "from" price** (`EventResponseDTO.priceFrom`: the
  cheapest ticket booked now, its full price, tier and category, `soldOut` when
  every category is). event-service makes ONE call per list page for the events
  not in its `seat-categories` cache, `GET /seat-categories/by-events?eventIds=`
  (≤ 100; seat-service answers from its own layout cache plus three batched
  queries, and asks booking-service once for availability and once for tier
  counts), caches each event's layout as `fetchForEvent` would, and works the
  price out on every request (`CategoryLayout.priceFrom`), never caching it.
  An event that also sells in ZiG adds `priceFrom.zwg` (TIC-181, section "ZiG
  wording, promo and from-price"). A
  category with no seats left is skipped; its seats-left count is cached with
  the layout (≤ 30s, display only, no sale reads it). `GET /events/{id}` carries
  the same field; the lists' `seatCategories` stays null. seat-service
  unreachable = `priceFrom: null`, the list still serves.
- **Every price change is on the record (seat-service V11).**
  `seat_category_price_changes`, written in the same transaction as the change:
  CREATED (price and tiers), PRICE_CHANGED (old/new full price; a rename records
  nothing), TIERS_CHANGED (both sides' terms as JSON, as they were; an unchanged
  list records nothing), with `changed_by` (JPA auditor) and `changed_at`.
  Append-only three ways: a repository that can only save and read, `@Immutable`,
  and a trigger refusing UPDATE and DELETE. **`category_id` has no foreign key on
  purpose**: the record outlives the category, and the ITs hard-delete categories.
  `GET /seat-categories/{id}/price-history` (owner or SUPER_ADMIN, newest first,
  at most 200; a deleted category's history stays readable). **The organizer
  never learns which staff account changed their price**: `changed_by` holds an
  admin's JWT email, so for the owner a change they did not make reads
  `changedBy: "InnBucks"` (`PriceHistory.toDto`); SUPER_ADMIN reads it whole.
  event-service's sales-window history follows the same rule. Both carry
  `changedByOrganizer`, compared with the EVENT'S OWNER, never inferred from
  the value's shape: the auditor stamps any caller's `organizerUuid` claim, so
  a uuid alone does not mean the owner. For SUPER_ADMIN, seat-service asks
  event-service for the owner (no transaction open, best-effort); when it
  cannot answer, the flag is null and the history is still served.

## Bookings record how they were paid (booking-service V29)

**`bookings.payment_rail` is the rail that paid: `INNBUCKS_CODE`, `ECOCASH` or
`ZIMSWITCH_CARD`, as payment-service names them.** payment-service sends it in
the confirm body (`{"paymentRail": ...}`, through `OrderGateway.confirm(…, rail)`,
the same hook loyalty's voucher report uses) and booking-service records it once.

- **Shown as a payment method**: `paymentMethod` (`INNBUCKS` / `ECOCASH` /
  `CARD`) and `paymentMethodLabel` on the guest list and on
  `BookingResponseDTO`; the organizer CSV appends
  `paymentMethod` in words at the END. `PaymentMethods` is the one mapping.
  **The card label is "Bank card (ZimSwitch)", never "Visa/Mastercard"**:
  ZimSwitch takes ZimSwitch-enabled cards only on our channel
  (`docs/api/zimswitch-copyandpay.md`).
- **It can never fail a paid confirm.** No CHECK on the column, a malformed
  value is ignored (`PaymentMethods.cleanRail`), and an unknown rail is shown by
  its own name. A replay fills a missing rail but never changes a recorded one.
- **Deploy booking-service before payment-service.** A booking-service without
  V29 may refuse the new body field, and a refused confirm parks a paid
  payment `COMPLETED_UNCONFIRMED` (retried every minute) until it ships.
- **The revenue summary splits net by method** (`GET /event-organizer/reports/revenue`,
  `byPaymentMethod`: `method`, `label`, `bookings`, `ticketsSold`, `amount`,
  largest amount first). It is summed from the same CONFIRMED rows as
  `netRevenue`, so the rows always add up to it, to `confirmedBookings` and to
  `ticketsSold`; a booking with no rail is `NOT_RECORDED` / "Not recorded",
  never dropped. Refunds are in no row. The CSV export stays one row per
  booking (the method was its last column until TIC-75's fares and TIC-180's
  `currency` were appended after it): a totals block under it would break
  every parser that reads the file as a table. **Since TIC-180 the split is
  per currency**: the top-level `byPaymentMethod` is the cell currency's (each
  row carries `currency`) and each block in `currencies` has its own.
- **History is filled once by `scripts/backfill-booking-payment-rail.sh`**
  (dry run by default, `APPLY=1` to write; reads payment-service's paid
  booking payments, writes only NULL rails on CONFIRMED bookings). A booking
  with no paid payment on record (made by hand) stays blank.

## Promo codes (booking-service V27)

**An organizer creates a code for one of their events; a buyer types it at
`POST /bookings` (`promoCode`) and each eligible ticket costs less, after its
price tier.** `promo_codes` + `promo_code_categories` (none = every category).
PERCENT is 1–99 % (CHECK `chk_promo_codes_value`), FIXED an amount off each
ticket; either can have a total use limit, a per-buyer limit (phone, else email)
and a window (`starts_at` / `ends_at`, organizer's local time in, UTC stored).

- **A code never makes a ticket free.** A discount that would take a ticket to
  0.00 or below refuses the booking (`PROMO_CODE_TOO_LARGE`): the rails cannot
  collect nothing. A ticket's discount is rounded half-up to the cent.
- **Uses are counted under the code's row lock**, taken in `persistBooking` AFTER
  the category stock locks (`PromoCodeRepository.lockByEventIdAndCode`, FOR UPDATE).
  Nothing that holds the code row takes a stock lock, so the order cannot
  deadlock, and "100 uses" is exact (`BookingPromoCodePostgresIT`: 20 concurrent
  bookings, a 5-use code, exactly 5). A use is a booking not CANCELLED, so an
  expired or cancelled booking frees its use. A resurrected booking (H2) keeps its
  discount and can push the code past its limit by that booking: it was paid.
- **`priceAtBooking` is what was paid for the ticket, after the discount**; the
  item and the booking carry `discountAmount`, the booking `promoCode` /
  `promoCodeId`. So every revenue sum (reports, the tier report, seat analytics)
  is net with no change to any query. The bookings CSV appends `promoCode`,
  `discountAmount` at the END. **Don't move the discount out of priceAtBooking**
  without changing every revenue sum in the same PR.
- **Refusals carry `data.errorCode`**: `PROMO_CODE_INVALID` (unknown, switched
  off, or another event's: one answer, so codes cannot be probed),
  `_NOT_STARTED`, `_EXPIRED`, `_NOT_APPLICABLE` (no ticket in its categories),
  `_TOO_LARGE` (400s); `_USED_UP`, `_LIMIT_REACHED` (409s). The booking rolls back:
  nothing is held.
- **Endpoints**, all on the existing `/bookings/**` route:
  `POST /bookings/promo-codes`, `PUT /bookings/promo-codes/{id}` (terms only; the
  event and the code text never change; `active: false` switches it off; no
  delete, since bookings name it), `GET /bookings/promo-codes?eventId=` (with
  `uses` and `discountGiven`; platform staff read any event; since TIC-180
  `discountGiven` is the cell currency's and `discountGivenByCurrency` lists
  each currency, while `uses` counts every booking), and the public
  `POST /bookings/promo-codes/check` (permitAll for that exact path; not a
  reservation, and it cannot check the buyer's own limit). The organizer's
  ownership is asked of event-service with no transaction open
  (`PromoCodeService.requireEventOwnership`, fail-closed: anything but a
  confirmed owner is a 403, an unknown event included, because the Feign
  fallback makes event-service's 404 and an outage the same empty answer).
- **Category ids are not checked against the event** at create: the console
  picks them from the event's own list, and one that is not the event's simply
  never matches (the booking is then `PROMO_CODE_NOT_APPLICABLE`).

## Price-tier reminders, opt-in (booking-service V28)

**A signed-in customer follows an event (`POST /bookings/event-reminders`,
CUSTOMER only, the phone always the session's); about a day before the price tier
on sale in one of its categories ends, they get one message per tier: WhatsApp,
SMS if WhatsApp fails.** `GET` lists what the phone follows, `DELETE
/{eventId}` stops one; at most 50 at a time (`REMINDER_LIMIT_REACHED`).

- **Only the tier on sale now.** seat-service lists the categories with a tier
  ending in the window (`GET /seat-categories/internal/price-tiers/ending`,
  X-Internal-Token, gateway `seat-internal-deny`, GET permitAll); booking-service
  works out which tier is on sale with `PriceTierAllocator` over its own counts
  and reminds only when that one is ending. A sold-out or not-yet-open tier is
  never announced, and neither is "Phase 1 ends" while Early bird is on sale.
  **Nor is a sold-out category**: one whose `category_inventory.remaining` is 0
  (no row = nothing booked yet = on sale). A lapsed hold frees a ticket, and a
  later run reminds then.
- **The event is read BEFORE anything is claimed** (the public `GET /events/{id}`):
  a claim is final, so a reminder claimed while event-service was unreachable
  would go out nameless and never be corrected. An event that cannot be read
  (unreachable, unpublished, rejected, deleted) is skipped this run and tried
  again next run; one already over is skipped.
- **Claim, commit, then send**: each (subscription, tier) is an `INSERT ... ON
  CONFLICT DO NOTHING` into `price_tier_reminders_sent`, committed before the
  send, so nobody hears twice on any number of replicas and a crash loses a
  message rather than repeating one. No send runs with a transaction open.
- **The SMS fallback has its own text** (`smsText`): the gateway refuses `:` and
  `;`, so it writes the time as `23.59` and separates with ` - ` and `, `, and
  `PriceTierReminderServiceTest` asserts it round-trips `SmsTextSanitizer`.
- **Ops:** hourly at :25 under ShedLock (`PriceTierReminderService.remind`);
  `BOOKING_TIER_REMINDER_CRON=-` switches it off, `BOOKING_TIER_REMINDER_WINDOW_HOURS`
  (24) sizes the window. seat-service unreachable skips the run (logged).
- **Not done:** attendees and Ticketize web guests (no session) cannot follow; the
  message carries no link; there is no email channel.

## The oversell guard is on ALLOCATION, not on approval

**The sellable ceiling is `SUM(seat_categories.total_seats)`, not
`events.total_capacity`.** booking-service claims capacity per category
(`categoryInventoryRepository.tryClaim`, seeded from `category.totalSeats`) and
its own comment says so: *"the per-category counter — not a seat row — is the
oversell guard now."* `consumeEventAvailability` runs AFTERWARDS, swallows every
failure and blocks nothing — `availableTickets` is a display mirror. So
categories summing above `totalCapacity` genuinely sell more tickets than the
venue holds, and the guard is enforced at both writes that can create that state:

1. **seat-service `createCategory`** — 409 when
   `sum(live categories) + new > event.totalCapacity`.
2. **event-service `updateEvent`** — 409 when a new `totalCapacity` is below the
   already-allocated sum. Without this the same bad state is reachable from the
   other side: allocate 100 of 100, then edit the event down to 80.

- **Do NOT "fix" this by guarding `approveEvent` instead** — that was the
  console's literal request and it would be theatre. `Event.rejected` defaults to
  **false** and `active` to **true**, so a new event is sellable from creation and
  never passes through approval at all; booking-service's `EventLookupDTO` carries
  no state field and never checks one. The dangerous event is the one nobody ever
  rejected. Allocation is when the over-sale becomes possible, so allocation is
  where it is refused.
- **Under-allocation is allowed, deliberately.** Only exceeding capacity can
  oversell; falling short just means not all capacity is on sale, which is every
  intermediate state of building a seat map one category at a time. Requiring
  equality would refuse each step.
- **Both halves fail CLOSED, and both had to opt out of a fail-open convention.**
  seat-service's `EventServiceClient.fetchEvent` and event-service's
  `SeatCategoryGateway.fetchForEvent` both degrade on failure (empty Optional /
  empty list) because their other callers render pages that must survive an
  outage. A guard reusing either would read "the other service is down" as "no
  capacity limit" / "nothing allocated". Hence `fetchAllocatedSeats` returns
  `Optional<Long>` — **empty means "could not ask", `Optional.of(0L)` means
  "asked, nothing allocated"** — and both guards raise `ServiceUnavailableException`
  (**503**, new in each service) rather than assuming. 503 says the server could
  not check and the client should retry unchanged; 409 says it checked and the
  state says no.
- **seat-service needed no new endpoint and event-service no new field.**
  `totalCapacity` was already on the public `GET /events/{id}` — seat-service's
  `EventLookupDTO` simply stopped discarding it (it is `Integer`, and a null reads
  as *unknown* → refuse, never as zero). The allocation is summed from the section
  seat counts the existing `GET /seat-categories` listing already returns; that
  IS `totalSeats`. Deliberately **not** `availableSeats`, which is live remaining
  stock rather than the allocation.
- **Legacy events already over-allocated** can only have capacity edited UP to at
  least the allocation — a partial correction still below it stays refused,
  because it is still an oversold event. The other way out is deleting categories.

## Booking stock: one lock order, a per-booking expiry sweep (booking-service, H1)

**Every path that changes booking stock takes the booking row first, then the
`category_inventory` rows in ascending `category_id`.** Transactions that each
take a subsequence of one global order cannot deadlock; before this, claims
locked categories in request order and releases in `HashMap` order, so `[A,B]`
racing `[B,A]` deadlocked and the abort reached the buyer as a 500.

- **`StockLedger` is the order.** `StockLedger.byCategory()` keys a claim's
  quantities; `StockLedger.release(booking)` is the ONE release (cancel,
  reverse, sweep). "Ascending" is **Postgres' `uuid` order — unsigned bytes —
  not `UUID.compareTo`**, which compares signed longs and disagrees for half of
  all ids. Anything that later locks these rows from SQL (`ORDER BY
  category_id … FOR UPDATE`) must agree with the Java side, so sort with
  `StockLedger.CATEGORY_ORDER`, never a plain `TreeMap`.
- **The booking row is locked before its items are read.**
  `BookingRepository.lockById` (`PESSIMISTIC_WRITE`, no fetch join, no
  `DISTINCT` — Postgres refuses `FOR UPDATE` on either) for confirm, customer
  cancel, extend-hold (since H2) and reverse's write phase (which re-compares
  `@Version` under the lock); the items load in the same transaction, one
  statement more. `findByIdWithItems` stays for unlocked reads.
- **Confirm honours a lapsed hold that is still PENDING.** Its tickets stay
  claimed until the sweep commits, and the sweep takes the same row lock, so it
  cannot oversell. A hold the sweep already cancelled is resurrected since H2
  (below) while its stock remains; only a cancellation with a NULL reason or
  `ADMIN_REVERSED` is refused `409` outright.
- **The expiry sweep runs ONE short transaction per booking**: candidates read
  with no lock (`(expires_at, id)` keyset, 200 a page), then each one `FOR UPDATE
  SKIP LOCKED`, re-checked, released through `StockLedger`, and moved to
  CANCELLED by one native `UPDATE` that stamps `updated_at` (UTC, from Java) and
  bumps `version`. A row another request holds is skipped, not waited for. A
  booking whose transaction FAILS rolls back alone, is counted on
  `booking.expiry.skipped` (alert `ExpirySkipping`) and stepped over, so it can
  never block the holds behind it. The run stops after a short page or 25 s;
  `lockAtLeastFor` is PT5S (PT15S stretched a 10 s poll to 20 s). **Never put a
  transaction back around the whole run.** `BookingCancelled` is published inside
  each booking's transaction; the listeners are `AFTER_COMMIT`, so a notice goes
  out only for a committed cancellation (published outside a transaction it
  would be dropped).
- **The claim retries once on 40P01 / 40001**, from the resolved inputs with a
  freshly built booking (a rolled-back entity cannot be saved again); a second
  such failure is `503` `data.errorCode: TRY_AGAIN`. `booking.claim.retry
  {outcome}` should stay at 0 — a non-zero means something takes these locks out
  of order.
- **`ApiProblemException(status, errorCode, message, extra)`** renders
  `{code, message, data:{errorCode, …extra}}`; booking error codes go in
  `data.errorCode`. An unreadable body or a malformed id is now `400 "Validation
  failed"` keyed by the Jackson path (`seats[0].categoryId`) or the parameter, and
  an optimistic-lock loss is `409 CONCURRENT_UPDATE` everywhere — all three were
  500s through the `RuntimeException` catch-all. Confirm's own optimistic-lock
  catch and its "Booking already confirmed by a concurrent request" 409 are gone:
  under the row lock a second confirm waits and gets the 200 replay.
- **What the 400 says comes from the Jackson exception's TYPE**, so a custom
  deserializer must fail through Jackson (`ctxt.handleWeirdStringValue` /
  `handleUnexpectedToken`), never by letting a parse exception escape. The
  `LocalDateTime` module (`UtcJsonTimeConfig`) let `DateTimeParseException` out,
  Jackson wrapped it in a type-less `DatabindException`, and a bad `holdUntil`
  read `"Invalid value."` where Swagger promised `"Must be an ISO-8601
  date-time."`. A body that is JSON but not one object (`[]`, a bare string, a
  second value after the object) is `body: "The request body must be a single
  JSON object."`; only a syntax error is `"The request body is not valid JSON."`.
- Pinned by `CategoryInventoryConcurrencyIT` (`[A,B]`/`[B,A]` × 200: all 201, no
  retry), `BookingRowLockPostgresIT` (each stock path leaves the counter row free
  while it waits for the booking; confirm against a row held elsewhere),
  `BookingExpirySweepPostgresIT`, `BookingClaimRetryPostgresIT` (a real 40P01 from
  a trigger), `StockLedgerTest`, `StockPathsLockTheBookingFirstTest`,
  `GlobalExceptionHandlerDispatchTest` and `BookingErrorExamplesPostgresIT`. The
  last compares the cancel / confirm / reverse / extend-hold Swagger example
  constants STRICTLY against real responses through the app's own JSON mapper
  (the standalone dispatch test has a default one), and drives extend-hold
  against the sweep's real statements: extend-hold waits for the sweep's row
  lock and refuses the cancelled booking (409 not PENDING); without the lock
  that race is a 200 that writes the booking back to PENDING over the
  cancellation.

## Booking payment window, hold caps and resurrect (booking-service, H2, V25)

**A payment can land after its booking was cancelled, and a cancel can land
while a payment is open; V25 makes both visible.** `bookings.payment_open_until`
is "a payment may still land until T"; `bookings.cancel_reason` is why a
CANCELLED booking was cancelled (CHECK: `EXPIRED`, `CUSTOMER_CANCELLED`,
`BUYER_RELEASED`, `ADMIN_REVERSED`; NULL on every pre-V25 row).

- **Who writes the reason:** the sweep's `markExpired` (`EXPIRED`, in the SQL —
  the event is told explicitly, the detached entity never sees it),
  `cancelBooking` (`CUSTOMER_CANCELLED`, a SUPER_ADMIN's cancel of a PENDING
  booking included: nobody has paid), `reverseConfirmedBooking`
  (`ADMIN_REVERSED`), and P2-4's public release (`BUYER_RELEASED`, no writer
  yet). A new reason needs a migration that widens the CHECK. Resurrectable or
  not is decided in ONE place, `Booking.CancelReason.resurrectable()`.
- **extend-hold locks the row first and stamps the window.** payment-service
  calls it before minting EVERY instrument, so `payment_open_until =
  max(existing, holdUntil)` reliably bounds a live payment; `expiresAt =
  max(expiresAt, holdUntil)` as before. A lapsed hold the sweep has not cancelled
  is now extendable (confirm honours it too).
- **Two hold caps, REFUSED with the existing 409, never clamped**: `holdUntil`
  more than `app.booking.max-hold-extension` (`BOOKING_MAX_HOLD_EXTENSION`, PT45M)
  from now, then `holdUntil` past `created_at + app.booking.max-total-hold`
  (`BOOKING_MAX_TOTAL_HOLD`, PT60M, D26; a row with no `created_at` fails
  closed). payment-service maps the 409 to "Your booking has expired" and mints
  nothing. **Never clamp-then-200**: a hold clamped short under a live
  instrument is the paid-but-no-ticket hole. Per-call is checked first so a
  misconfigured rail shows up as one even on an old booking.
  `booking.hold.extension_refused{reason=max_per_call|max_total}`; alert
  `HoldExtensionRefused` on `max_per_call` only (a rail TTL raised above the
  bound — every payment on it is refused). Raise the bound with any rail TTL.
- **The customer cancel is refused while `payment_open_until > now`**: 409
  `data.errorCode: PAYMENT_IN_PROGRESS`, `data.retryAfterSeconds` (ceil). Checked
  under the row lock, after the owner / CONFIRMED / CANCELLED checks. **Known
  limitation (D24, documented, not fixed):** payment-service extends BEFORE it
  mints, so a card prepare that then fails still stamps 33 minutes with no live
  instrument, and the cancel is refused for up to 33 minutes. The fix is
  payment-service telling booking when an attempt is final (v1.1).
- **Resurrect on confirm.** A CANCELLED booking whose reason is `EXPIRED`,
  `CUSTOMER_CANCELLED` or `BUYER_RELEASED` is CONFIRMED by a late payment when
  stock remains; never `ADMIN_REVERSED`, never NULL. So confirm is **no longer
  `@Transactional`**: phase 1 (row lock) confirms a PENDING booking exactly as
  before or hands on a `Resurrection`; phase 2 asks seat-service whether each
  category still exists **with no transaction open**
  (`RemoteCallsOutsideTransactionTest`); phase 3 re-locks the row, re-checks it,
  `tryClaim`s each category in `StockLedger` order (confirm's guard: capacity
  only), clears the reason and confirms. Any failed claim rolls every claim back.
  **The phase-3 re-check is the double-claim guard**: two confirms of one
  payment (first confirm vs the one-minute retry, EcoCash notify vs poller) both
  pass phase 1 while the row is CANCELLED, so phase 3 replays a row another
  confirm resurrected (no claim, no second `BookingConfirmed`) and refuses one
  that changed otherwise (resurrected, then reversed) — pinned by
  `BookingResurrectRecheckTest` and two races in `BookingPaymentWindowPostgresIT`.
  Sold out → 409 (the body confirm always answered for a cancelled booking);
  seat-service unreachable → 503. payment-service keeps `COMPLETED_UNCONFIRMED`
  and retries every minute either way. **A deleted category is a 503 too, not
  the 409 the plan wanted**: the Feign fallback turns seat-service's 404 into
  the same 503 as an outage (the 409 branch runs only for a 200 with no data),
  so it retries for ever; Swagger and the runbook say how to tell. Telling them
  apart needs a status-keeping fallback factory for every seat-service call.
  **Raising a category's capacity in seat-service does NOT free a sold-out
  resurrect**: `category_inventory.remaining` is seeded once and only claims and
  releases move it. The V5 trigger re-activates the items
  on CANCELLED → CONFIRMED (pinned against Postgres). `BookingConfirmed` fires as
  for any confirm, so tickets go out and event-service's availability is
  decremented once (a PENDING cancellation never released it).
  `booking.confirm.resurrected{reason,outcome}` (6 series at 0); alert
  `ResurrectFailed` on any `outcome="failed"`: a customer paid and has no ticket.
- **The cancellation notice reads the reason** (`BookingCancelled.reason`, D16):
  no notice for `BUYER_RELEASED`, none for `EXPIRED` when `payment_open_until`
  is NULL (an on-sale abandons thousands of unpaid holds; each SMS costs money),
  and none when the booking is CONFIRMED by the time the async listener reads it
  (resurrected). Everything else is announced exactly as before.
- **The rollout leaves two kinds of row H2 cannot help, both fail-closed.**
  Payments started on the old image have `payment_open_until` NULL (no cancel
  guard, no expiry notice). And for as long as an old pod runs beside a new one
  (the rolling update's surge), its sweep and customer cancel write CANCELLED
  with `cancel_reason` NULL, which is never resurrected. Right after the rollout,
  check the bookings of `COMPLETED_UNCONFIRMED` booking payments for CANCELLED +
  NULL reason + `updated_at` at or after V25's `installed_on`; the runbook
  (`ResurrectFailed`) has the query and the hand fix.
- Pinned by `BookingServiceExtendHoldTest`, `BookingPaymentWindowPostgresIT`
  (every reason writer, the CHECK, guarded cancel, resurrect per reason and each
  refusal, items re-activated, the expiry notice), `BookingCancelledNotificationListenerTest`,
  `StockPathsLockTheBookingFirstTest`, `BookingMetricsTest` and the H2 examples
  in `BookingErrorExamplesPostgresIT`. `LazyAssociationsPostgresIT`: extend-hold
  is 4 statements (the unlocked read for the sales window, then lock, items,
  update; see "Ticket sales close at a scheduled time").

## New bookings and EcoCash prompts are capped, per caller and per number

**`POST /bookings` takes any phone the caller types, and a booking is what
`POST /payments` sends an EcoCash PIN prompt for.** Under the `/bookings/**`
catch-all, booking creation got 50/s per caller, so one caller could aim a stream
of bookings, and so of PIN prompts, at someone else's number. Several limits,
each answering a different way round it:

- **Gateway `booking-create-route`**: POST, exact path `/bookings`, IP-keyed
  (`preAuthIpKeyResolver`), fail-safe, 1/s burst 10
  (`BOOKINGS_CREATE_RATE_LIMIT_*`). The same rate as `payment-service-write-route`:
  a booking nobody can pay for is only a hold. IP, not the catch-all's raw
  `Authorization` key, which the caller picks. Tills and the super app book with
  no session, so they were IP-keyed already. Pinned in `GatewayRouteTableTest`.
- **Gateway `booking-box-office-route`** (2026-12-26): POST, exact path
  `/bookings/box-office`, per session (`gatewayKeyResolver`), fail-safe, 2/s
  burst 20 (`BOOKINGS_BOX_OFFICE_RATE_LIMIT_*`). A person sells one booking at a
  time; two tills behind one shop's address must not share a bucket, and a
  made-up token is a 401 before any work. Voids and an agent's own list stay on
  the catch-all.
- **Gateway `payment-create-route`** (TIC-171): POST, exact path `/payments`,
  IP-keyed (`preAuthIpKeyResolver`), fail-safe, 2/s burst 20
  (`PAYMENTS_CREATE_RATE_LIMIT_*`), ahead of `payment-service-write-route`. Under
  the write catch-all `POST /payments` was keyed on the raw `Authorization`
  header, so a made-up value per request had no limit, and each request is a
  partner call (an InnBucks code, a Paynow payment, an EcoCash prompt). Roomier
  than booking creation because Ticketize web re-sends `POST /payments` while a
  buyer waits. Pinned in `GatewayRouteTableTest`.
- **booking-service, per purchaser phone**: at most 5 unpaid (PENDING or
  CANCELLED) bookings made in 15 minutes (`app.booking.unpaid-per-number.*`,
  `BOOKING_UNPAID_PER_NUMBER_MAX` / `_WINDOW`; 0 = off). The next is `429
  TOO_MANY_UNPAID_BOOKINGS` with `data.retryAfterSeconds`, before anything is
  looked up or held. A paid booking never counts, so a buyer is never stopped by
  their own purchases; a cancelled one does, so cancel-and-rebook does not reset
  it. Soft by design: two requests at the same instant can both pass the count,
  and the gateway limit bounds that. **The `it` and `test` profiles switch it
  off** (the stock and concurrency ITs book hundreds of times on one phone);
  `UnpaidBookingsPerNumberPostgresIT` switches it back on.
- **payment-service, per payer number, every order type**: at most 5 EcoCash
  charges to one number in 15 minutes (`ecocash.max-prompts-per-number` /
  `prompts-per-number-window`, `ECOCASH_MAX_PROMPTS_PER_NUMBER` / `_WINDOW`;
  0 = off), counted over every spelling (`+263…`, `263…`, `0…`, the bare nine
  digits; EcoCash is ZW only), because marketplace and voucher orders store the
  payer phone as typed. The next is `429` "Try again in N minutes, or pay with an
  InnBucks code.", refused before the hold is extended or a ledger row opened.
  Counted on `idx_payment_msisdn_created` (V17), a plain index: the rail is a bind
  parameter, which a generic plan cannot match to a partial index.
- Metrics: `booking.create.unpaid_per_number_refused` (registered at 0),
  `payment.payments.ecocash_charge{outcome=number_limited}`.
- **Not the loyalty POS guide's concern**: nothing here touches `/loyalty/**` or
  `/auth/pos/token`. It does change the ticket-selling POS guide's rate-limit
  table, if one has been sent to a partner.

## Payments under flood: fair pollers, a race-safe prompt cap, audit off the held connection (TIC-184)

**Three fixes from the bot-attack review (2026-12-16), batch 2.** None changes
what a client sends or reads.

- **The InnBucks-code and EcoCash pollers take the payment checked longest ago
  first** (`PaymentRepository.findPollDue`, ordered by
  `coalesce(poll_checked_at, created_at)`), and stamp `payment.poll_checked_at`
  (V20) BEFORE resolving it (`PaymentRecordService.stampPolled`, its own
  transaction). They read the first 100 `TOKEN_ISSUED` rows in no order, so a
  flood of open codes or prompts pushed real payments out of every pass and
  they were never confirmed. Same model as Paynow's `findPaynowDue`. Index
  `idx_payment_poll_due` (partial: the two rails, `TOKEN_ISSUED`) serves it.
- **The per-number prompt cap is re-counted in the insert's transaction, under
  a per-number advisory lock** (`PaymentRecordService.openPendingUnderCap`,
  `pg_advisory_xact_lock(PROMPT_CAP_LOCK_NAMESPACE, promptCapKey(msisdn))`).
  EcoCash, OneMoney and O'mari counted once, then extended the order's hold (a
  remote call), then inserted in a separate transaction, so a burst for one
  phone all passed the count and each prompted it. The early count stays as the
  fast refusal; the lock makes the second request see the first's row. The key
  is the number's last nine digits, so every spelling of it shares one lock. A
  refusal at the insert (`PromptCapReachedException`) is the same `429` and
  words as the early one; the hold it already extended is harmless and lapses.
  The card rail and the InnBucks code prompt no phone and pass a null cap.
- **A best-effort audit row written inside a caller's transaction is written
  after that transaction ends** (`DeferredAuditWrites`, one copy each in
  user-service and payment-service). `AuditService.record` opens a
  `REQUIRES_NEW` transaction and locks the chain head, so from inside a request
  transaction (a failed sign-in, a payment transition) each request held TWO
  pooled connections; a flood of failed sign-ins or payment state changes
  emptied a 15-connection pool and every request then waited 30 s for one.
  - The write runs on ONE daemon thread ("audit-writer") from the
    synchronization's `afterCompletion`, which Spring calls before the request's
    connection is released, so the request never waits on it. Committed or
    rolled back, the row is written (a refused sign-in rolls back and still
    leaves its row). Outside a transaction it is written at once, as before.
  - The queue holds 5000 rows; when full a row is dropped and logged
    `AUDIT_WRITE_FAILED` (user-service also counts
    `security.audit.write_failed{mode=best_effort}`), never blocking the
    request. On shutdown the queue is drained for up to 15 s, and rows left are
    logged as lost.
  - **`recordRequired` (user-service) writes its row in the CALLER's
    transaction, on the connection the caller already holds** (2026-12-25; it
    used to open a second one). The row and the change commit together, and a row
    that cannot be written still refuses the change (`503 audit_unavailable`).
    - It flushes the caller's own changes first, so a constraint they break is
      the caller's error, never `audit_unavailable`.
    - **Keep it the LAST statement, and lock no other row after it.** It locks
      the chain head until the caller commits, every other audit row waits for
      that lock, and every transaction takes the head last: that order is what
      keeps two of them from waiting for each other.
    - A best-effort `record()` later in the same transaction is always written
      after it, whatever `audit.defer-in-transaction` says: a transaction of its
      own would wait for the head the caller holds, for ever.
    - Pinned by `AuditRecordRequiredTest`, `AuditDeferredWriteTest` and
      `RequiredAuditOnOneConnectionPostgresIT` (works with one connection in the
      pool; eight changes at once over four).
  - `audit.defer-in-transaction` (default true) switches it off. The `test` and
    `it` profiles set it false, so ITs that read audit rows right after a call
    keep reading them synchronously.
- **Residuals, stated:** anonymous failed sign-ins still write permanent audit
  rows (retention needs a chain-anchor design); prompts spread across many
  numbers are bounded only by the gateway's per-address limits until the bot
  check (Turnstile) and its alerts land.
- **Deploy:** payment-service and user-service, either order. V20 adds one
  nullable column and a partial index on `payment` (`lock_timeout` 10s; a quiet
  time). Rollback is a clean `set image`: the old image ignores the column.
- Pinned by `PaymentLedgerIntegrityPostgresIT` (`pollQuery_*`,
  `promptCap_holdsUnderABurstForOnePhone`: 12 threads, cap 5, exactly 5 opened;
  `promptCapKey_*`), `PaymentResolutionJobTest`,
  `EcocashPaymentServiceTest.startCharge_capFullAtTheInsert_is429_andPromptsNothing`
  and each module's `AuditDeferredWriteTest`.

## The payer number is checked, and an unqueryable EcoCash charge goes to an operator (payment-service, 2026-12-17)

**Every wallet charge (ECOCASH, ONEMONEY, OMARI) prompts a canonical Zimbabwean
mobile (`+2637…`), checked BEFORE the hold, the ledger row and the wire, whether
it came as `payerPhone` or from the order.** Bot-abuse review batch 4, no ticket
(owner: these batches run without tickets). Marketplace and voucher orders keep
the payer phone as it was typed, and EcoCash sent it on unchecked: the charge
went out with whatever was stored, and the status Query refuses to splice an
out-of-shape number into its path, so such a row came back UNKNOWN on every
pass, never closed, and held the order's ONE payment slot for ever.

- **The order's phone** goes through `PayerPhones.canonical` (TIC-151's rule)
  when no `payerPhone` was sent (`EcocashPaymentService.payerMsisdn`;
  `PaynowPaymentService.start` on its two phone rails). Not a Zimbabwean mobile:
  `400` "The phone number on this booking|order is not a Zimbabwean mobile
  number. Enter the number to pay from as a Zimbabwean mobile number, like
  0771234567." (`PayerPhones.orderPhoneInvalidMessage`), so the app asks for
  `payerPhone`. Counted on `payment.payments.ecocash_charge{outcome=bad_payer_phone}`
  / `payment.payments.paynow_start{rail,outcome=bad_payer_phone}`.
- **The canonical form is what is sent, stored (`customer_msisdn`), counted by
  the per-number cap and later queried**, so a new charge can never be one the
  poller refuses to ask about. The Paynow card keeps the booking's phone as it
  is (it prompts no phone).
- **What a client sees:** only orders whose phone could never be prompted
  change: EcoCash used to send the charge and answer EcoCash's refusal (or
  leave the row stuck); Paynow's phone rails answered "<method> needs a
  Zimbabwean phone number on the booking" and accepted any nine digits. A
  booking's phone is already canonical (booking-service validates it), so
  Ticketize web and the Super app see nothing new. Partners never call
  `POST /payments`.
- **The pollers' order was already fair** (TIC-184, `findPollDue`, least
  recently checked first, `poll_checked_at` stamped before the rail is asked),
  so a stuck row no longer starved newer ones; this change takes it out of the
  poll.
- **A row the client refuses to query** (`EcocashChargeStatus.unqueryable()`:
  the client's own UNKNOWN, `rawStatus` `unqueryable`) waits while its prompt can
  be live, then, past the deadline + grace, is **parked IN_DOUBT for an
  operator, never closed** (`EcocashPaymentService.onUnqueryable`). It cannot be
  closed: the charge was sent with that same value and no shape check, so
  EcoCash may have prompted the phone and taken the money. IN_DOUBT still holds
  the order's slot (by design: money may have moved), but leaves the poll, names
  itself in an ERROR log with its correlator, and is counted
  `payment.payments.ecocash_resolution{outcome=unqueryable|unqueryable_parked}`
  (registered at 0). Alert `EcocashChargeUnqueryable` (ticket);
  `PaymentStaleInDoubt` pages on the same row later. Only rows written before
  this change can get there. **An UNKNOWN that EcoCash itself answered is never
  parked or closed** (the never-guess rule is unchanged).
- **Deploy:** payment-service alone, no migration; then `apply-monitoring.sh`
  for the alert. Rollback is a clean `set image` (an order phone is then sent
  as typed again; a row already parked stays IN_DOUBT for its operator).
- Pinned by the batch-4 cases in `EcocashPaymentServiceTest` and
  `PaynowPaymentServiceTest`, `EcocashPayerPhoneWireTest` (real client against
  WireMock: a bad order phone sends nothing, a spaced one is sent canonical),
  the unqueryable case in `EcocashEipClientContractTest`, the Swagger check in
  `PaymentControllerTest`, and the `EcocashChargeUnqueryable` case in
  `prometheus/alerts.test.yaml`.

## A per-buyer ticket limit for high-demand events (event-service V34, TIC-53)

**InnBucks staff can cap how many tickets one buyer may hold or buy for an
event (`PUT /events/{id}/ticket-limit`, `maxTicketsPerPhone` 1 to 100, null
removes it). A buyer is a PHONE NUMBER: everyone buys as a guest, with no
account (owner decision, 2026-12-03).** booking-service enforces it on
`POST /bookings`, the Super app and Ticketize web. It is the first half of the
on-sale protections; the queue (TIC-52) is the second.

- **Who sets it:** SUPER_ADMIN and PRODUCT_MANAGER only (`@PreAuthorize`), never
  the organizer: it decides how every buyer reaches a big on-sale.
- **When:** it is SET or LOWERED only before ticket sales open (status
  NOT_YET_ON_SALE or NOT_PUBLISHED), else 409 `SALES_ALREADY_OPEN`, so early
  buyers are never held to a looser rule than later ones. It may be RAISED or
  REMOVED at any time (`EventLifecycleService.tightens`). Cancelled or ended:
  409. Unchanged: no write. A series template's limit is copied to dates made
  afterwards (`SeriesDateGenerator`). Shown on the event as
  `maxTicketsPerPhone` (NON_NULL, cached with the page) and carried in the
  sales window booking-service reads live.
- **What it counts:** the phone's tickets for the event that take a place (an
  infant on a lap does not) on bookings that are not CANCELLED, paid and unpaid
  together, plus the new ones. A cancelled or expired booking frees its
  tickets. Email is NOT counted: a guest types any email, so counting it adds
  nothing against a scalper and lets anyone block a stranger by typing their
  address.
- **One unpaid booking per phone per event:** a PENDING booking whose hold (or
  payment window) is still open refuses another (409 `OPEN_BOOKING_EXISTS`,
  `data.holdExpiresAt`, the time in words in the market's zone). It names no
  booking id or reference: anyone can type the phone. A lapsed hold about to
  be swept does not count as open.
- **Exact under concurrency.** `BookingService.requireBuyerRoom` runs first in
  the claim, right after the seating lock, under a transaction-scoped advisory
  lock per (phone, event) (`BookingRepository.lockBuyer`, namespace "BUYR").
  Every limited booking of that phone takes it, so the open-booking check and
  the count cannot move under it. A request asking for more than the limit on
  its own is refused before any lock. Refusals: 409 `TICKET_LIMIT_REACHED`
  (`data.limit`, `data.remaining`) or `OPEN_BOOKING_EXISTS`; nothing is held.
  Counted on `booking.create.ticket_limit_refused{reason=limit|open_booking}`.
- **Not limited:** the box office and sales agents (`seller != null`): they sell
  in person and are bounded by stock and the agent's cap. Nothing takes the
  buyer lock and the agent lock together, so the lock order has no cycle.
- **Residual, stated:** a guest can type another phone number. The limit is per
  NUMBER; paying proves the number (EcoCash and InnBucks codes complete only
  from a real wallet), so held tickets on made-up numbers expire unpaid. The
  queue's bot check (TIC-52) and a shorter payment window (TIC-54) are the next
  layers. A CANCELLED booking a late payment resurrects (H2) can take a phone
  over the limit: they paid.
- **Deploy order:** event-service, then booking-service. An older
  booking-service ignores the field (no limit); an older event-service sends
  none. V34 is one nullable column and a CHECK. Rollback is clean.
- Pinned by `EventLifecycleServiceTest` (ticketLimit cases),
  `EventCancelPostponePostgresIT.ticketLimit_throughTheRealChain`,
  `PerPhoneTicketLimitPostgresIT` (open booking, limit, cancel frees, no limit
  unchanged, ten at once) and `TicketLimitMessageTest`.

## The on-sale queue: a fair line for big on-sales (event-service V35, booking-service, TIC-52)

**InnBucks staff can put an event behind a queue (`PUT /events/{id}/queue`,
`admitPerMinute` 1 to 100000, null removes it). Buyers join with their phone
number (`POST /bookings/queue/{eventId}`), poll their place
(`GET /bookings/queue/{eventId}`, `X-Queue-Token`), and when their turn comes
get an admission pass that `POST /bookings` requires (`X-Admission-Pass`).**
Everyone buys as a guest (owner decision, 2026-12-03), so a place in the line
belongs to a PHONE NUMBER. Second half of the on-sale protections, after the
per-buyer limit (TIC-53). The bot check (Turnstile) is PR 2.

- **Who sets it:** SUPER_ADMIN and PRODUCT_MANAGER only
  (`EventLifecycleService.setQueue`). Switching it ON needs a sales start in the
  future (409 `QUEUE_NEEDS_SALES_START`): **the queue opens when sales open**,
  so there is no second time to drift from the first. The rate can change or
  the queue be removed at any time; a cancelled or ended event is 409. The event
  shows `queue: {opensAt, admitPerMinute}` (NON_NULL, cached with the page); a
  series template's queue is copied to dates made afterwards.
- **Joining before the open is random, after it is first come first served.**
  Everyone who joins before `opensAt` gets a random place among the early
  joiners (`QueueStore` JOIN script: a random score below 1), so arriving at
  09:00:00.001 is no better than 08:55. After the open, places are in order
  (`1 + INCR seq`). One place per phone per event: a second join from the same
  phone is 409 `ALREADY_IN_QUEUE` unless it presents its own token (that answers
  its current place); a phone whose pass ran out may join again at the back.
- **Admission is a watermark** (`QueueAdmissionJob`, every 5 s, ShedLock
  `QueueAdmissionJob.advance`): `admitted += rate × elapsed / 60 s`, the elapsed
  time capped at 60 s (a job that missed ticks never lets a flood through),
  never counted from before `opensAt` (the first tick after the open admits
  nobody early), and never past the line's length. Nothing moves before the open or while sales are
  paused. The job asks event-service for each queued event's live window; no
  answer holds the line. **A status read
  is Redis only**: it never calls event-service, so polling buyers cannot load
  it. Position, estimated wait and the next poll (5 to 30 s, 60 s before the
  open) are worked out per read.
- **The pass** is 128 random bits, given once, when the buyer polls after their
  turn came; it lasts `app.booking.queue.pass-ttl` (10 min). It is bound to the
  event and the phone: another event, another phone or an expired pass is 403
  `ADMISSION_PASS_INVALID`; none is 403 `ADMISSION_PASS_REQUIRED`. Checked in
  `BookingService.createBooking` before anything is read or held. It may book
  more than once while it lasts; the per-buyer limit and one-open-booking rule
  (TIC-53) bound that. **A Redis that cannot answer is 503 `QUEUE_UNAVAILABLE`,
  never a booking without a pass.** The box office and sales agents skip it.
- **A join that gets no answer in time gives its place back**
  (`QueueStore.leave`; the buyer is told 503 `QUEUE_UNAVAILABLE`). Without it
  the number would hold a place whose token nobody was given, and joining again
  would be `ALREADY_IN_QUEUE`. Taking a place out never moves anyone back.
- **The queue token is stored only as its SHA-256** (the line and the entry
  are keyed on it). The pass is kept in the buyer's entry, so a repeat poll
  answers the same pass, and is looked up at booking by its SHA-256; reading it
  back needs the token. Neither is ever logged. Keys are `bq:{eventId}:…` and
  `bq:pass:…`, every one written with its TTL in the same Lua script
  (`app.booking.queue.key-ttl`, 7 days; the pass key, its own lifetime), so the
  noeviction rule holds. `QueueRedisIT` asserts no key is left without one.
- **Gateway:** `booking-queue-join-route` (POST, IP-keyed, fail-safe,
  `BOOKINGS_QUEUE_JOIN_RATE_LIMIT_*` 5/s burst 60) and
  `booking-queue-check-route` (GET, keyed on the `X-Queue-Token`,
  `queueTokenKeyResolver`, IP when the token is missing or malformed, 1/s burst
  10), both ahead of `booking-service-route`. Keyed by token, buyers behind one
  carrier address (CGNAT) are not throttled as one when polling. **Known,
  stated:** `booking-create-route` is still IP-keyed (1/s burst 10), so many
  admitted buyers behind one carrier address can meet it; raise it per host for
  a big on-sale, or key it on the pass in a follow-up.
- **Metrics:** `booking.queue.join{outcome=joined|rejoined|already_in_queue|full}`,
  `booking.queue.admitted`, `booking.create.admission_refused{reason}`.
- **Deploy order:** event-service (V35, one nullable column), booking-service,
  api-gateway. An older booking-service ignores the queue (anyone books); turn
  a queue on only once all three run the new build. Rollback is clean.
- Its size, and how places are given up: the next section.
- Pinned by `EventLifecycleServiceTest` (queue cases), `QueueRedisIT` (scripts
  against Redis: random before the open, order and rate after it, one place per
  phone, the pass rules, 50 joins at once, TTLs), `QueuedEventBookingPostgresIT`
  and `GatewayRouteTableTest` / `ClientIpResolverTest`.

## The on-sale queue has a size, and places whose turn is over make room (booking-service)

**At most `max-waiting` (100,000) buyers wait for one event and at most
`max-places` (150,000) places exist for every event together; the next buyer to
join is 409 `QUEUE_FULL` with `data.retryAfterSeconds` (60). A place goes 30 to
60 minutes after its turn came, and an event's whole line an hour after the event
stops being on sale.** Platform review, 2026-12-26 (batch 3, no ticket). Every
place used to stay in Redis for 7 days after its last use, whatever happened to
the event, and nothing bounded how many there were; the cell's Redis is shared
and never drops a key, so the queue has to bound itself.

- **What a place costs:** 677 bytes, measured on Redis 7.4 (two keys and its
  entry in the line), about 750 once its pass was given. 150,000 places are about
  110 MB of the 256 MB. `QueueRedisIT` fails if as many places as `max-places`
  allows would take more than half of Redis. Raise the settings only together
  with `maxmemory`.
- **Refused only at the door.** `QUEUE_FULL` is decided in the JOIN script,
  before anything is written, so 50 joins at once never pass the size. A buyer
  who is in the line is never refused, moved or put back because it is full.
  Waiting = places whose turn has not come; those let through do not count
  towards `max-waiting`, only towards `max-places`.
- **Turns that are over** (`QueueStore.giveUpPastTurns`, by the admission job,
  only while the event is ON SALE): places are looked at in rounds of
  `turn-ttl` (30 min), so one goes between one and two of them after its turn
  came. Kept: a place whose pass is still good. `admitted` goes down by as many
  as went, in the same script, so **nobody else's place or turn changes**
  (`whoeverMakesRoom_nobodyElseIsMoved` runs a random five-hour sale against a
  model). A pause, or a sales start moved later, starts every turn afresh:
  nobody could book meanwhile.
- **A buyer who polls notices nothing:** their pass is given at the first poll
  after their turn, within 30 s. One who comes back after their place went gets
  the existing 404 `NOT_IN_QUEUE` ("Join it again."), where `PASS_EXPIRED` was
  the answer before.
- **An event that is not on sale any more, or has no queue** (`QueueStore.close`):
  its line stays `keep-after-close` (1 h), in case it is put right, then its
  places go batch by batch and with the last one every key it had. Back on sale
  within the hour, everybody has the place they had.
- **Joined long before the open:** the place lives until `key-ttl` (7 days) after
  the open, not after the join. The keys every buyer shares (line, conf, seq)
  only ever get a longer life, never a shorter one.
- **The rank and `admitted` are read in one script** (`PLACE`): read apart, a
  place given up in between showed the buyer further back than they are. A new
  reader of the line uses it.
- **Settings** (`QueueProperties`, `app.booking.queue.*`, env
  `BOOKING_QUEUE_PASS_TTL`, `_TURN_TTL`, `_KEEP_AFTER_CLOSE`, `_KEY_TTL`,
  `_MAX_WAITING`, `_MAX_PLACES`): the service refuses to start on ones that
  cannot work (a turn under 5 minutes, more waiting than places).
- **Metric** `booking.queue.join{outcome="full"}`, registered at 0. Alert
  `OnSaleQueueFull` (email) on the first refusal in 10 minutes; runbook
  `prometheus/slo.md#onsalequeuefull`.
- **Residual, stated:** the size bounds what a queue costs, not who is in it: a
  place still belongs to a number nobody has proved. That is what the bot check
  (PR 2) is for; until then the per-address join limit and the alert.
- **Deploy:** booking-service alone, no migration; then `apply-monitoring.sh` for
  the alert. A queue that is open during the deploy carries on: the new image
  reads the old one's keys, and gives its first places up 30 minutes later.
  **Rollback** is clean the same way: the line and `admitted` always agree, and
  the old image ignores the fields it does not know.
- Pinned by `QueueRedisIT` (the size, one event's and all events', 50 joins at
  once, what a place costs, turns, passes, pauses, the model, closing and
  reopening, early joiners, a TTL on every key), `QueuePropertiesTest`,
  `QueuedEventBookingPostgresIT.aFullQueue_saysSo_andWhenToAskAgain` and the
  `OnSaleQueueFull` case in `prometheus/alerts.test.yaml`.

## Super-app gate scanners at the scan (booking-service V30)

**`POST /tickets/scan`, `POST /tickets/lookup`, `GET /scans/me` and
`/scans/me/stats` also admit a CUSTOMER session: a gate scanner on the InnBucks
super app, whose authority is event-service's scanner membership (event-service
V14), asked on every call** (`GET /events/internal/scanner-access`, through
`TicketScanService.superAppAccess`). The token carries no organizer scope at
all, so nothing about the caller's reach is ever read from it.

- **Routing** is `TicketScanService.isSuperAppScanner`: CUSTOMER and not
  EVENT_ORGANIZER. An organizer who also shops stays on the organizer path; a token with no roles is never routed here.
- **Order on the super-app path:** `eventId` required (400) → access (503 when
  it cannot be asked: never an allow, never a refusal) → ticket → another
  event's ticket OR a booking stamped for another organizer is the same
  `WRONG_EVENT` → not confirmed → event day → claim. Access is asked BEFORE the
  ticket or booking is read, so a phone not on the team learns nothing.
- **A caller not on the team writes no `scan_attempts` row** (logged, counted on
  `tickets.scan.super_app_refused`): any customer can send that request, and an
  event's scan report is its organizer's gate traffic.
- **Rows are the scanned-for event's** (`recordAttempt`'s `scanEventId`), with
  the name the organizer typed for the scanner and no email.
- **The scanner app may send `eventId` too**: another event's ticket is
  `WRONG_EVENT`, checked after its own team checks, and every row goes to the
  named event. Without `eventId` nothing about that path changed.
- **`/scans/me` and `/me/stats` take `eventId`**; with it, `from` may be omitted
  for the whole event (and the stats' `from`/`to` are null). They only ever
  return the caller's own rows, so they need no team check. A super-app
  caller's stats name comes from their latest row (the session has none).
- **Rollback caveat:** once a `WRONG_EVENT` row exists, an image without the
  enum value cannot read it, and any scan report covering it is a 500.

## Scan reports: `to` is widened server-side, and why

`GET /scans/**` takes `from` + an **optional** `to`. A supplied `to` is rounded
up to the end of its **market-local** day (`MarketTimeZone.endOfLocalDay`);
omitting it means "up to this instant", evaluated per request.

- **The bug it fixes.** The bound is applied as a closed
  `BETWEEN :from AND :to`, and a dashboard naturally computes "now" once when
  its screen mounts, then re-sends that frozen value on every refresh. Every
  scan performed after page-load is then `> to` and invisible no matter how
  often the operator refreshes — which reads as "the report is stale" when the
  row committed correctly all along. The write is synchronous and in the same
  transaction as the redemption, and nothing caches the read; the window was
  always the whole problem.
- **Why widening is safe rather than a guess.** A scan attempt is stamped
  `Instant.now()` as it happens and can never be recorded in the future, so
  extending the bound can only admit rows that have genuinely already occurred.
  And it is NOT "always clamp to now": a bound on a past day still ends on that
  past day, so "what happened on the 3rd" keeps its exact meaning. Pinned by
  `ScanReportWindowTest`.
- **Known edge:** a screen open since before midnight sends a `to` on
  yesterday's local day, so post-midnight scans fall outside it until the range
  is re-picked. Omitting `to` avoids this entirely — prefer that for live views.
- Responses are `Cache-Control: no-store`. They previously carried **no** cache
  header at all, which leaves Cloudflare / a corporate proxy / the browser's
  heuristic freshness free to invent one and produce the same complaint for a
  completely different reason.

## Event times are MARKET-LOCAL on the wire in, UTC out

`POST/PUT /events` interpret `startDateTime` / `endDateTime` as **the local
wall-clock of the market the cell serves**, not UTC. `EventService` converts to
UTC via `MarketTimeZone` before anything reads them; responses stay UTC with the
`Z` suffix per the rule above.

- **Why.** An organizer types the time on the poster — "07:00" for a 7am Harare
  fun run. Storing that verbatim in a zone-less column that is then serialized as
  `07:00Z` asserts 07:00 UTC, i.e. 09:00 in Harare: the event was a genuinely
  wrong instant, two hours late in the detail page, reminders and scan windows.
  The conversion is deliberately server-side — clients send what the organizer
  typed and do no timezone arithmetic.
- **Clients must NOT pre-convert** or send an offset. A client that sends
  `+02:00` would be double-converted. The FE keeps rendering the `Z` response in
  the viewer's locale, which is display, not conversion.
- **`MarketTimeZone` must stay in lock-step with `CountryMdcConfig.KNOWN_COUNTRIES`.**
  An unmapped country throws at construction (taking the cell down) rather than
  defaulting to UTC — a UTC fallback would store every event at the wrong instant
  for that market while looking perfectly healthy. Not all markets share an
  offset: KE is UTC+3 and NG UTC+1, so never hardcode +2.
- **No supported market observes DST**, which is why `toUtc` needs no gap/overlap
  policy; `MarketTimeZoneTest` fails if a DST market is ever added.
- **Convert BEFORE the duplicate probe and the merged start/end order check** —
  both compare against stored UTC values, so an unconverted probe compares two
  different clocks and is wrong by the market offset.
- **Pre-fix rows are stored `+offset` wrong** (a 07:00 Harare event sits at
  07:00Z instead of 05:00Z). Fixing the write path does not correct them; they
  need a one-off shift per cell, which is a deliberate data decision — see the
  PR for the query.

## An event's country is the cell's, never the organizer's (TIC-153)

**Every new event is stamped with the cell's own country name
(`MarketTimeZone.countryName()`: "Zimbabwe" on the ZW cell), never the
organizer's token `country` claim.** Found on staging 2026-12-04: an account
created as shop staff (`ShopStaffService`) holds no `users.country`, and once it
was given EVENT_ORGANIZER every event create was refused "Your session is
missing country information. Please sign in again.", which signing in again
could not fix. Super app customers, sales agents and gate scanners are created
the same way. The claim is also free text ("ZW", "zimbabwe "), and the public
country filter is an exact match.

- `MarketTimeZone.NAMES` has the same keys as `ZONES` and fails the boot on a
  market without a name. Never change ZW's spelling: every stored event and the
  public `?country=` filter use "Zimbabwe".
- Event and series create no longer read the claim at all (the `jwtCountry`
  request attribute is gone). Existing events keep the country they were
  stored with.
- Pinned by `EventServiceTest.createEvent_stampsTheCellsCountry_whateverTheOrganizersAccountHolds`,
  `EventControllerTest.createEvent_withNoCountryOnTheSession_isCreated_inTheCellsCountry`
  and `MarketTimeZoneTest.theCellsCountryName_isTheSpellingEventsCarry`.

## Events go through review behind a switch (event-service V17)

**`EVENTS_REVIEW_REQUIRED` (default `true` since 2026-11-30) decides whether
an organizer's publish (`PUT /events/{id}/activate`) puts the event live or
submits it for staff review.** Owner decisions (2026-11-03): build the review
step behind a switch, flip it once the Foundry portal shows "Awaiting
approval" (it did; on in both ZW cells, then made the code default so no cell
file carries the key, 2026-11-30); staff are told about every new event either
way; an event approved once is never reviewed again. A host sets it `false`
only to switch review off. The test profiles pin it `false`;
`EventReviewPostgresIT` switches it on.

- **The status is derived, never stored** (`ReviewStatus.of`): `rejected` →
  REJECTED, `approved_at` → APPROVED, `submitted_at` → SUBMITTED, else DRAFT.
  Visibility is still `active` / `rejected`, so `SalesStatus` and
  booking-service's sales window needed no change: an event awaiting review is
  unpublished, and booking already refuses that.
- **Switch off:** publishing is as before. The first time an ORGANIZER puts an
  event live (`approved_at` was null) it is stamped approved with
  `approved_by` null and the review staff get `EVENT_PUBLISHED`. Republishing
  after an unpublish tells nobody. Reject takes an optional reason; approve
  still only clears a rejection (and stamps `approved_by`, so the organizer's
  republish is not reported back to the staff who just approved it).
- **Switch on:** the owner's publish of an event never approved sets
  `submitted_at` and stays inactive (200, message "Event submitted for review",
  `reviewStatus: SUBMITTED`); a repeat is a no-op; a REJECTED event the owner
  publishes again is resubmitted. Staff (SUPER_ADMIN, PRODUCT_MANAGER) approve
  through `/approve` or `/activate`, which publishes it; a DRAFT is 409
  `NOT_SUBMITTED_YET`; approving an APPROVED event its organizer unpublished is a
  no-op. Reject REQUIRES a reason (400). Every rejection clears `approved_at`.
- **No re-review after approval:** an approved event's organizer edits,
  unpublishes and republishes freely. Staff can reject at any time.
- **V17's backfill** stamps every event live at migration time APPROVED, so
  flipping the switch never takes one down. An inactive, never-approved event
  (including one published and unpublished before V17) is DRAFT and goes
  through review when next published with the switch on.
- **Staff notices go through `POST /users/internal/staff-notifications`**
  (user-service, internal trio covered by `/users/internal/**`). **The audience
  is fixed per TYPE in `StaffNotificationService.AUDIENCES`, never sent by the
  caller** (the internal token is shared by every service): `EVENT_SUBMITTED` /
  `EVENT_PUBLISHED` → active SUPER_ADMIN, PRODUCT_MANAGER, PRODUCT_OFFICER.
  Never `CALL_CENTER_*`. An unknown type is 400. Each holder gets a bell and an
  email; the email carries `STAFF_CONSOLE_BASE_URL` + the deep link, and a link
  that is not a plain console path is dropped.
- **Notices go after the commit.** `activateEvent`, `approveEvent` and
  `rejectEvent` write in a `TransactionTemplate` phase and only then call
  user-service and booking-service (`finish`), so a refused or rolled-back
  change tells nobody. `deactivateEvent` is unchanged.
- **Review fields** (`reviewStatus`, `submittedAt`, `approvedAt`,
  `rejectionReason`) are on the owner's and staff's views and stripped from
  every public one (`stripInternalIds`); `approved_by` is never in a response.
  Staff queue: `GET /events/review-queue` (platform staff, oldest submission
  first, `authenticated()` before the GET permitAll).
- **Deploy:** user-service before event-service, or the first staff notices
  are 404s (logged and dropped). V17 is four nullable columns, a small backfill
  and a partial index on `events`.

## Cancelling and postponing an event (event-service V26, booking-service V37, TIC-58)

**An organizer (or SUPER_ADMIN / PRODUCT_MANAGER, never PRODUCT_OFFICER)
cancels an event with `POST /events/{id}/cancel` (reason required) or moves it
with `POST /events/{id}/postpone`.** Owner decisions (2026-11-30): no InnBucks
approval; a cancellation refunds every buyer in full; a postponement moves the
SAME event in place and keeps selling; the organizer sets the postponement
refund window (`refundWindowDays`, 0 = none, at most 365, never past the new
start), because the terms are between them and their buyers; no commission on
refunded bookings.

- **What is fixed, not an organizer setting:** the full refund on a cancel
  (what the buyer paid: `cash_amount`, else `total_amount`; points given back
  beside it); who pays it back (InnBucks holds every online payment; the
  organizer holds box office cash, `refundedBy`); the in-place move; who may
  act. Per-organizer customer cancellation policies are TIC-91.
- **A cancelled event** (`events.cancelled_at`, reason, by) is never active
  again (`chk_events_cancelled_inactive`). `SalesStatus.CANCELLED` comes first
  in `SalesStatus.of` and in the organizer list's SQL filter (change them
  together). It stays readable by id for anyone once it had been approved
  (`publiclyVisible`), drops out of every public list, and every other write
  to it is 409 `EVENT_CANCELLED` (`requireNotCancelled`; banners included).
  `cancelledBy` is stripped on public views. Cancel again = no change, and the
  hand-over to booking-service is sent again (safe there).
- **`DELETE /events/{id}` is refused while anyone holds a ticket** (409
  `HAS_BOOKINGS`, `data.activeBookings`; 503 when booking-service cannot say)
  and always for a cancelled event. It used to soft-delete and send a "refund
  will be processed" message that nothing recorded. Delete no longer messages
  anyone: nobody holds a ticket by then.
- **A series date is cancelled or postponed on its own like any event**
  (TIC-125, section below); the template and a date still GENERATING are 409
  `SERIES_EVENT`. The rest of a series is `POST /events/series/{id}/cancel`.
- **Booking-service cancels the bookings** (`refund/EventCancellationService`).
  event-service hands each cancellation over after its commit
  (`POST /bookings/internal/events/{id}/cancellation`, internal trio covered by
  `/bookings/internal/**` and `booking-internal-deny`; 5 s inline budget,
  under event-service's read timeout) AND booking-service reads
  `GET /events/internal/cancellations?since=` every minute (ShedLock
  `EventCancellationService.sweep`), so a lost hand-over is caught up. Both
  record the event once in `event_cancellations`. The catch-up pages by
  `(cancelledAt, eventId)` (`afterEventId`, 500 a page, at most 10 pages a
  run), so a whole series cancelled at one instant is read to the end. Each booking is one short
  transaction: row lock, re-check, `StockLedger.release`, CANCELLED with
  `ORGANIZER_CANCELLED` (never resurrected). A CONFIRMED one also gets
  `availabilityReleased` (the reports' refund marker) and a `booking_refunds`
  row; an unpaid hold gets neither and no message. The job looks at an event
  again for two days (a booking created in the instant before the cancel).
  New sales and new payments are refused live: the sales window answers
  CANCELLED (create 409 `EVENT_CANCELLED`; extend-hold 409 `EVENT_CANCELLED`,
  which payment-service shows in words).
- **A payment that lands on a cancelled event's hold is a refund owed, never a
  ticket**: confirm answers 200 with the CANCELLED booking (so payment-service
  stops retrying), records `PAID_AFTER_CANCEL` once, and the buyer is told.
- **`booking_refunds`** (one row per booking, unique) is what is OWED:
  amount, currency, points, rail, reason (`EVENT_CANCELLED`,
  `EVENT_POSTPONED`, `PAID_AFTER_CANCEL`), `refundedBy`, status `OWED` (the
  CHECK allows only OWED: TIC-59 pays and widens it). Written only through
  `RefundRecorder`, under the booking's row lock. Listed at
  `GET /bookings/refunds` (+ `/export` CSV, ≤ 20,000 rows): platform staff see
  all, an organizer their own events (400 without an organizer claim).
- **Postponement:** the start, end and (when set) sales end move by the same
  distance, the sales end never past the new end; `original_*` keep the first
  times; buyers get a POSTPONED broadcast with the new time and the refund
  deadline. A buyer who bought BEFORE `postponed_at` may take the refund until
  `refund_window_until`: `POST /bookings/{id}/postponement-refund` (signed in:
  the booking must be on the phone they proved; anyone else 404) or
  `POST /bookings/view/{viewToken}/postponement-refund` (permitAll, the link
  token is the credential). Read, ask the sales window live (503 when it can't
  be asked), then one transaction locking the booking and its tickets
  (`TICKET_SCANNED` after a scan), `POSTPONEMENT_REFUND`, seats back on sale,
  refund row. Asking twice answers the first refund. A plain `PUT` that moves
  the start still exists and offers no refund: steer organizers to postpone.
- **The refund is on the buyer's own ticket page (TIC-128).** The postponement
  message says "open the ticket link we sent you and choose Refund", and that
  link is `/bookings/view/{token}/tickets`, which booking-service draws, never
  Ticketize web. While the refund can be taken (`PostponementRefundService.offerIfAvailable`:
  the refund's own rules, event-service asked live with no transaction open,
  never throws: no answer = no section) the page shows a "Can't make the new
  date?" section linking `GET /bookings/view/{token}/refund` (what comes back,
  "Yes, refund my booking"; changes nothing, so a link preview can't refund),
  whose plain HTML form POSTs to the same path (`TicketRefundPageController`,
  both permitAll, `no-store`). Every refusal is a page in the refusal's own
  words with its status. The page's and the SMS's money words are one method,
  `RefundWording.moneyBack`. **Never point ticket links at a frontend** to put
  the button there: the view token opens every QR, so it stays off pages that
  carry analytics. Ticketize web's button is for a buyer already on its site.
- **Messages** are SMS-safe (no `! : / ? " * ;`, amounts as `USD 25.00`,
  times `19.00`). The change notice's new time is now in words at the market's
  time (it was raw UTC: `2026-12-04T17:30`), on single-event and series edits.
- **Staff are told** of each cancellation (`EVENT_CANCELLED` staff notice,
  user-service's audience map, same reviewers as publish).
- **Reports / invoicing need no change:** cancelled bookings leave CONFIRMED,
  so commission is never charged on them; the revenue report counts them as
  refunds through `availabilityReleased`.
- **Not built here (TIC-59):** paying refunds out (wallet, rail refund APIs,
  finance file, settlement deduction). **Known limit:** a big event's messages
  still go through the best-effort notifier (queued sending is TIC-60).
- **Deploy order:** user-service, booking-service, event-service,
  payment-service. booking-service first, so a hand-over has an endpoint (else
  its catch-up read meets a 404 until event-service ships, harmlessly).
  Migrations are additive.

## Cancelling and postponing series dates (event-service V27, TIC-125)

**One series date is cancelled or postponed with the ordinary
`POST /events/{id}/cancel` / `/postpone`; the rest of a series with
`POST /events/series/{seriesId}/cancel` (`reason` required, optional `from`, a
market-local date).** Owner decisions (2026-11-30): unbooked dates are
cancelled too, never quietly removed; `from` is optional; "postpone the rest
of a series" is not built (the schedule and future-dates edits move dates).

- **A date keeps the schedule start it was made for**
  (`events.series_slot_start`, V27): set the first time a series date is
  postponed, and when one is cancelled (`EventLifecycleService.markCancelled`,
  the one writer of a cancellation). The generator counts it as made
  (`findSeriesSlotStartsFrom` in its plan, `existsBySeriesIdAndSeriesSlotStart`
  in step 1), so the time a date left is never filled by a new date. A
  `moveStartTime` that matches the slot moves the SLOT, never the date
  (`KEPT_OWN`, `keptOwn: ["startDateTime"]` for a postponed date).
- **A postponed date keeps its own time**: the schedule edit never counts it a
  misfit, and a start-time move never moves it. It can't move onto a time
  another date of the series has (`seriesStartTakenByAnother`, 409
  `SERIES_SLOT_TAKEN`; `uq_events_series_start` is the backstop). A paused
  date's kept sales end moves with it.
- **A cancelled date is never changed by the series again**: the
  series-edit queries (`findFutureSeriesDates`, `findUnendedSeriesDates`,
  `findSeriesDatesToPause`, `findFutureSeriesDatesWithBanner`) skip
  `cancelled_at`, so schedule, future-dates, price, banner, team, pause and
  end leave it alone; skip is 409. `findFutureSeriesDatesWithDeleted` (the
  move) still reads it, only to move its slot. Cancelling takes a date out of
  a series pause.
- **The rest of a series**: one write transaction ends the series (template
  deleted, a pause lifted so dates before `from` sell again) and cancels every
  date that starts at or after `from` (or now), GENERATING ones included; an
  ENDED series can still have the dates it kept cancelled (none left: 409).
  After the commit, `EventLifecycleService.afterSeriesCancelled` hands each date
  to booking-service for up to 20 s (booking-service's catch-up finds the rest
  within a minute) and sends ONE staff notice for the series. Each date is
  then an ordinary cancelled event: refunds owed, buyers told, reports count it
  in the series.
- **Residual, stated:** a generator run that read the series ACTIVE just
  before the cancel committed can still make one date; it is finished
  unpublished (the series is ENDED), as with `end`.
- **Deploy order:** event-service, then booking-service. Either order is
  safe: an older event-service ignores `afterEventId`, so the catch-up rereads
  its first page (registering is idempotent). V27 is one nullable column and a
  partial index.

## Recurring event series (event-service V24, TIC-70)

**An organizer sets a series up once (`POST /events/series`): a schedule and a
TEMPLATE event. The generator makes an ordinary event for every start the
schedule has inside the booking window, each a copy of the template.** On by
default since 2026-11-30 (both ZW cells ran it on first, so no cell file
carries the key): `EVENTS_SERIES_ENABLED=false` on a host makes every
`/events/series` endpoint a 404 and the generator do nothing. The test
profiles pin it `false`; the series ITs switch it on.

- **The template is an event row** (`events.series_state = TEMPLATE`), set up
  with the ordinary endpoints: seat categories, price tiers and add-ons
  (seat-service), booking questions, terms, banner, gate scanners, sales
  agents. It is never published (`chk_events_series_unpublished`) and is in no
  list but the review queue: a series is reviewed through its template. Its
  times are its next date's, moved by the generator so that assigning its team
  is never refused as "ended"; an edit that names times is 400
  (`EventService.SERIES_TEMPLATE_TIMES`).
- **Its lifecycle is the template's** (`SeriesTemplates`, called where
  `EventService` would set `active`): publish or approve makes the series
  ACTIVE, deactivate or reject makes it DRAFT, delete ENDS it. **Only NEW
  dates follow.** A date already made is an ordinary event and keeps its
  state, so staff rejecting a series leave its dates on sale (reject them one
  by one); pausing and ending a series' dates is S2.
- **The schedule** (`SeriesSchedule`, market-local, STRICT parsing): days of the
  week, 1 to 10 start times, a duration of at most 24 hours, a first day, an
  optional last day, skipped days and extra starts; a booking window of 1 to
  180 days (default 60); sales opening and closing N minutes before each
  start. At most 400 dates in the window, refused at create.
- **A date is made in three steps** (`SeriesDateGenerator`, every 5 minutes,
  `events.series.*`), never with a remote call inside a transaction:
  1. A transaction inserts it GENERATING (hidden, inactive) with the
     template's fields, banner, current terms (as version 1), its sales window
     and the template's team. A scanner whose number would then be at two
     overlapping events is left off that date (the overlap rule, after
     `lockAllByPhoneNumber` in phone order). Nobody is messaged.
  2. With no transaction open, seat-service copies the layout
     (`POST /seat-categories/internal/copy`: the internal trio, covered by
     `seat-internal-deny`). Idempotent there: an advisory lock on the target,
     nothing copied when it already has a category, the answer mapped by name.
     Tiers that have ended are not copied; tier times are instants, so an
     early bird ending 8 September ends then for every date.
  3. A transaction locks the date, copies the booking questions with their
     category ids mapped (a question none of whose categories reached the date
     is left off: an empty list would ask it on every ticket) and marks it
     READY, live when the series is ACTIVE.

  A date that fails at step 2 or 3 stays hidden and a later run finishes it.
  **No ShedLock, deliberately:** two runs making one start meet at
  `uq_events_series_start`; two copies onto one date queue on seat-service's
  lock; step 3 holds the row lock and stops once the date is READY; the
  template's times move under its `@Version`.
- **Never made twice:** `uq_events_series_start (series_id, start_date_time)`
  covers every date, deleted ones included, so a date the organizer deleted is
  never made again.
- **Not copied (S1):** promo codes and number series (booking-service's, keyed
  by the old ids). Changes to the template reach only dates made afterwards.
- **Lists:** every list that shows unpublished events filters
  `(e.seriesState IS NULL OR e.seriesState = 'READY')`; the active-only lists
  need nothing (neither state is ever active). The scanner clash queries skip
  TEMPLATE rows, and `ScannerService.upcomingFor` skips anything not READY.
- Event responses carry `seriesId` and `seriesState`, NON_NULL, so a one-off
  event's JSON is unchanged (cached pages too: `EventSnapshot`).
- **Deploy order:** seat-service, then event-service (V24 is additive). Series
  are on by default, so a new cell needs seat-service's layout copy before its
  first series date is made.

## Editing a series (event-service V25, seat-service, TIC-71)

**An organizer (or SUPER_ADMIN or PRODUCT_MANAGER; never PRODUCT_OFFICER)
changes a series after it has made dates:
its schedule, every future date's details, one ticket type's price, one date,
or its whole run (pause, resume, end).** `SeriesEditService`, endpoints under
`/events/series/{seriesId}`, all behind `EVENTS_SERIES_ENABLED`. Each answers a
`SeriesChange`: the series as it now is, and one row per date the change
touched with its `outcome`. Owner's go (2026-11-26).

- **One rule for every removal: a date nobody holds a ticket for is removed;
  a date someone does is KEPT and goes ahead as before.** Cancelling a booked
  date with refunds is BE-L4, not built. `removeUnbooked` runs it in three
  steps, never with a remote call inside a transaction: (1) a transaction takes
  each candidate off sale (booking-service asks event-service live before every
  booking, so none can start while it is counted); (2) booking-service counts
  active bookings, FAIL CLOSED (`BookingGateway.activeCountsIfKnown`: a batch
  it cannot answer is 503 "We couldn't check the bookings just now, so nothing
  was changed."); (3) a transaction makes the change it belongs to, removes the
  unbooked dates and puts the booked ones back as they were. Any failure puts
  every date back.
- **Every change re-checks the series' `@Version` in its write transaction**
  (`lockedSeries`): a concurrent change is 409 "This series was changed by
  someone else just now.", with the dates put back.
- **`PUT .../schedule`**: the full schedule, with a new series' rules. Dates
  not made yet follow it at the generator's next run; a made date the new
  schedule no longer has is removed (unbooked) or kept (booked). Kept dates
  keep their own length and sales window. **A schedule's removal DETACHES the
  date** (`series_id` / `series_state` cleared, soft-deleted), so its start is
  free and a later schedule can make it again; an extra start is how a single
  date is added.
- **`POST .../dates/{eventId}/skip`**: removes one unbooked date that has not
  started; a booked one is 409 naming its active bookings. **A skipped date
  stays in the series** (deleted), so `uq_events_series_start` keeps the
  generator from making it again. Skip and detach are opposites on purpose.
- **`PUT .../future-dates`**: title, description, venue, category, location
  on the template and every date not started, and `moveStartTime` (one start
  time to another, the same day). The schedule's start times move too, so new
  dates follow. A move takes a date the organizer deleted along with it (its
  start stays blocked); an extra start never moves; a date whose new time is
  taken or passed is `NOT_MOVED_TAKEN` / `NOT_MOVED_PASSED`. Everyone booked
  on a date that moved or changed venue gets the ordinary event-change
  message (`notifyEventChange`), after the commit.
- **`PUT .../future-prices`** (`categoryName`, `price`): seat-service's
  `POST /seat-categories/internal/price-by-name` (internal trio: controller
  token, the exact POST permitAll, gateway `seat-internal-deny`) sets the full
  price of that ticket type on the template and every date not started, by
  NAME (dates copied the template's types by name), at most 500 events per
  call. Each event changes in its own transaction: one with a price tier still
  open at or above the new price is `PRICE_REFUSED` (the same rule as
  `PUT /seat-categories/{id}`, `openTierAtOrAbove`), the rest change; sold
  tickets keep their price. The price history records the organizer (or the
  staff email) explicitly, because no one is signed in on the internal call.
  Public event pages show the new price within the 30s `seat-categories`
  cache.
- **`POST .../pause` / `resume`** (V25). A pause makes no new dates and
  CLOSES SALES on every date that has not ended (each date reads
  `SALES_PAUSED` since TIC-37, so a hold made before can still be paid); it
  never unpublishes, so
  dates stay listed, tickets stay valid and scans work. Each date's sales end
  moves to now, its own end is kept in `events.series_paused_sales_end_at`,
  and `series_paused_at` marks that the series did it (`SeriesPauses`).
  Resume puts each end back; so do ending the series and deleting the
  template. Both moves go in the date's sales-window history. An organizer
  who sets a paused date's sales window on `PUT /events/{id}` takes that date
  out of the pause (from its own end); any other edit leaves it closed. The
  series' own moves of a paused date shift its kept end. A paused series cannot
  be published (`EventSeriesService`); a rejected one must be published for
  review before it is resumed.
- **`POST .../end`**: no new dates, every unbooked future date removed, booked
  ones kept (a paused one sells again), the template deleted. Final.
- **Residuals, stated:** a date the generator makes in the seconds between
  computing a removal's candidates and the write can survive it (it is still
  GENERATING, hidden); a booking that a client started just before step 1 and
  that lands PENDING after the count is not seen (step 1 makes this a window
  of milliseconds).
- **Deploy order:** seat-service, then event-service (V25 is two nullable
  columns). Rollback is clean: the previous image ignores the columns, and a
  paused date reads as sales closed until its end is put back by hand.

## A series' banner, and dates that keep their own (event-service, TIC-121)

**`POST /events/series/{seriesId}/banner` (multipart, part `eventBanner`) and
`DELETE` set or remove the series' banner on the template and on every date
that has not started and still shows the series' banner. A date given its own
banner, or its own description, keeps it.** Asked for by the Foundry portal
team (2026-11-27); owner's go: "keep their own". `SeriesEditService.replaceSeriesBanner`
/ `clearSeriesBanner`, same writers as every series edit (organizer,
SUPER_ADMIN, PRODUCT_MANAGER), behind `EVENTS_SERIES_ENABLED`. POST, never PUT,
for the Cloudflare reason ("Cloudflare blocks `PUT` + multipart"). It waits its
turn with every other banner ("Uploads to event-service wait in a line").

- **"Still shows the series' banner" = the date's banner is exactly the
  template's before this change**, compared by SHA-256 inside Postgres
  (`findBannerHash`, `findFutureSeriesDatesWithBanner`), plus the same content
  type. A series with no banner reaches every date with none. Anything else is
  the date's own (set with `POST /events/{id}/banner`) and is reported
  `KEPT_OWN`, `keptOwn: ["banner"]`.
- **Nothing is copied**: `copyBannerImage` makes the date name the template's
  stored banner ("A banner is stored once, however many events show it"). Each
  changed date's `bannerContentType` and `updatedAt` are set through the entity
  (versions `bannerUrl`, bumps `@Version`).
- **One change at a time**: the series' `@Version` is checked, then the template
  row is locked (`lockById`) before its old hash is read, so two banner changes
  queue and the second compares against the first's banner.
- **`PUT .../future-dates` keeps a date's own title, description, venue,
  location and category the same way (TIC-124, owner's go 2026-11-30: one rule
  for every field, so an organizer never has to re-fix a date after a
  series-wide edit).** A sent field reaches a date only while the date still
  holds the template's value from BEFORE the edit (`SeriesValues.keptBy`);
  otherwise the date keeps its own and `keptOwn` names it, in the order title,
  description, venue, location, category. Its other fields still change; a
  date with nothing else to change is `KEPT_OWN`.
  - **Venue and location are one pair**: a date whose venue OR pin differs
    keeps BOTH whenever either is sent (`keptOwn` names both), so a date is
    never left with a new venue name on its old pin, or the reverse. Pins
    compare by latitude and longitude, null and all-null coordinates alike
    (`sameLocation`).
  - **A start-time move is unchanged**: it is not a field, and moves every
    date it reaches.
  - **A date that kept its venue is not messaged** about a venue change: the
    event-change notice goes only for what actually changed on the date.
  - Category is compared as the enum. Before TIC-124 those four fields reached
    every date whatever the date held.
- **Known edges, stated:** a date being generated at the very moment of a
  banner change can keep the old banner (it read the template before the
  commit). A change made to the TEMPLATE directly (`POST
  /events/{templateId}/banner`, `PUT /events/{templateId}`) moves the
  reference, so dates made before it count as "their own" afterwards; the
  Foundry guide steers organizers to the series endpoints.
- Pinned by `SeriesEditServiceTest` (the rules), `EventSeriesSecurityTest`
  (who may call it, POST and DELETE) and `SeriesEditPostgresIT` (the
  comparison in Postgres, one stored picture for the whole series).

## Reports per series (booking-service, event-service, TIC-72)

**Every organizer report that takes `eventId` also takes `seriesId`: the report
then covers every date of that recurring series.** Revenue, by-event (one row
per date), by-category, time-series, add-ons, cash-up and the CSV export.

- **booking-service asks event-service live**, with no transaction open
  (`SeriesReportScope`, called by the controller before the report):
  `GET /events/internal/series-dates?seriesId=`, the internal trio (controller
  token in `SeriesInternalController`, the `GET /events/internal/*` permitAll,
  gateway `event-internal-deny`). It answers 200 always: the series' owner and
  every date it has made, deleted ones included, never the template; an
  unknown series is `found: false`.
- **Fails closed.** No answer is a 503, never a report over nothing. An
  organizer reads only their own series: anyone else's and an unknown one are
  the same 404 "Series not found". Platform staff read any series, scoped to
  its owner. `eventId` and `seriesId` together are a 400.
- **A series is a list of events to the queries** (`ReportEvents.eventIds`, bound
  as one array): the owner's bookings of its dates in the window. A series with
  no dates reads nothing.
- **By-category groups a series by NAME**: each date has its own category and
  tier ids (copied from the template by name), so "VIP" on every date is one
  row, with `categoryId` and `priceTierId` null.
- `meta.seriesId` (NON_NULL) says the report was filtered to a series; every
  other report's meta is unchanged.
- **Not covered, stated:** the booking-questions report stays per date (each
  date has its own question ids) and the sales-agents reports take no
  `seriesId`. A date a schedule change DETACHED (an unbooked date the new
  schedule dropped) has left the series, so a refund on it is not in the
  series' figures.
- **Deploy order:** event-service, then booking-service. An older
  event-service answers the new call with an error, so a series report is a 503
  until it is updated; every other report is unaffected.

## A team for a whole series (event-service, TIC-72)

**An organizer puts a gate scanner or a sales agent on a whole series in one
call:** `PUT`/`DELETE /event-organizer/scanners/{scannerId}/series/{seriesId}`
(scan; organizer, or SUPER_ADMIN / PRODUCT_MANAGER like every gate-scanner
write) and `.../sales-series/{seriesId}` (sell; the organizer alone, body = the
one-event terms). Before this, assigning someone to the template reached only
the dates made AFTER it.

- **Reach:** the template (so the generator copies the person onto every date
  it makes later, checking each for a clash as it always did) and every date
  that has not ended, made or still being made
  (`EventRepository.findUnendedSeriesDates`). Removal takes the same set; dates
  that have ended keep the person, so their scan reports still name them.
- **A clash leaves that date off, never fails the call** (owner's go,
  2026-11-27): the number is locked first (`lockAllByPhoneNumber`), then each
  date runs the one-event `countClashes`; a date that overlaps another event of
  the number, any organizer's or another date of THIS series, is
  `NOT_ASSIGNED_CLASH`, the rest `ASSIGNED`. Each new assignment is
  `saveAndFlush`ed so the next date's native clash query sees it.
- **Sales terms are one set for the series**, the cap applying to EACH date on
  its own; a date already assigned takes them (`TERMS_CHANGED`, or
  `ALREADY_ASSIGNED` when equal). No overlap rule, as for one event.
- **One invite message at most**, naming the first date assigned (else the
  series, when only the template was new), claimed like any assignment's.
- **The answer** is `SeriesTeamChangeDTO`: the member as they now are, and one
  row per unended date with its outcome. 404 `series_not_found` for someone
  else's series, an unknown one, or series switched off; 409 `series_ended`.
- No gateway change: `/event-organizer/scanners/**` is already
  `event-organizer-scanners-route`. Pinned by `EventSeriesPostgresIT`,
  `ScannerEndpointsSecurityTest` and `ScannerServiceTest`.

## A series' dates for buyers (event-service, TIC-73)

**`GET /events/series/{seriesId}/dates?month=2026-12` lists one month of a
series' dates for a buyer's date picker, with no sign-in.** Each date carries
its sale status, its "from" price and a seats-left level. Every event carries
its `seriesId`, so a client goes from any date's page to the others.
`SeriesDatesService`, `SeriesDatesController`, behind `EVENTS_SERIES_ENABLED`
like every series endpoint.

- **Which series answer:** one whose template is approved and not rejected
  (published at least once, not taken down by staff). Anything else, an
  unknown id included, is the same 404 "Series not found" as a draft's
  `GET /events/{id}`. A paused or ended series still answers: its dates are
  public events.
- **Which dates:** made (`READY`), published, not rejected, not deleted, not
  ended. Two queries, `findPublicSeriesDates` and `findPublicSeriesStarts`,
  share the same WHERE; change them together.
- **The month is the market's calendar** (`uuuu-MM`, strict; anything else is
  400 `data.month`). Left out, the picker opens on the month of the next date,
  else this month. `months` lists every month with a date from now on. A
  month before last month or more than 36 months ahead answers no dates and
  is never queried, so a caller cannot fill the cache with months of its
  choosing.
- **What is cached:** the series and its template are read live on every call
  (they decide the 404). A month's dates and the month list are cached in the
  public-pages cache (`public-event-pages`, 30s, cleared by any event write on
  the pod; a date the generator just made can take up to the TTL to appear).
  The sale status is worked out per call, and a date that has ended since the
  entry was cached is dropped. The price and the level come from the
  `seat-categories` layout cache through
  `SeatCategoryGateway.fetchSaleSummaries` (one `by-events` call per 100
  dates not cached), worked out per call like a list page's `priceFrom`.
- **The level is never a count** (`AvailabilityLevel`): SOLD_OUT when every
  category reports no seats left; FEW_LEFT at 10 seats or fewer left, or 10%
  of the allocation or less; AVAILABLE otherwise; UNKNOWN when seat-service
  could not be asked or the date has no categories. A category with an unknown
  count counts as having seats, as for `priceFrom`, so an unanswered count
  never shows a date sold out. Display only: a booking claims its own stock.
- **Security:** `SecurityConfig` permits exactly `GET /events/series/*/dates`,
  ahead of the authenticated `/events/series/**`. A gate session stays refused
  (`GateSessionScope` closes all of `/events/series/`). No gateway change:
  `/events/**` already routes to event-service.

## One card per series in the public lists (event-service, TIC-72)

**The public event lists show a series once, as its first date that matches
the list's own filters, with `seriesDateCount`.** A twice-daily tour would
otherwise fill a list with hundreds of cards. The card is an ordinary,
bookable event, so a client that knows nothing about series still works; the
date picker (`GET /events/series/{seriesId}/dates`) shows the rest.

- **Which lists:** `GET /events` and `GET /events/active` for anyone but an
  organizer-only caller (staff included: they get the anonymous listing),
  `GET /events/search` and `GET /events/by-country`, with or without a
  category. The organizer's own lists (`/events/my`, the organizer branch of
  `/events` and `/events/active`), `/events/inactive`, `/events/by-organizer`
  and the review queue keep one row per date: that is how dates are managed.
- **The rule is in SQL**, in those four queries (`findAllActiveOnly`,
  `findAllActiveOnlyByCategory`, `searchByKeyword`, `findPublicByCountry`):
  `NOT EXISTS (an earlier date of the same series that also matches)`, its
  filters repeated from the outer query. **Change the outer filters and the
  subquery together.** Paging and totals therefore count each series once. A
  one-off event never matches `d.seriesId = e.seriesId`, so it is always kept.
  `uq_events_series_start` means one survivor per series and serves the
  subquery. `RepositoryQueryParseCostTest` measures the four.
- **`seriesDateCount`** = the series' dates that are made, published, not
  rejected, not deleted, not ended (the date picker's set), whatever the list's
  filters. One grouped query per page (`countUpcomingPublicSeriesDates`), only
  when the page holds a series, cached WITH the page (≤ 30 s, like the page).
  At least 1, the card itself. `NON_NULL`: absent on one-off events and on
  every other response.
- Pinned by `EventServiceCachingTest` (asked once per page, cached, never for a
  page with no series) and `EventSeriesPostgresIT` (every list, a filter moves
  the card, a date taken down moves it and the count).

## Seating layouts: venues, layouts and frozen versions (event-service V28, TIC-1, TIC-34)

**A venue (a stadium, a theatre) has layouts ("Football", "Concert, north
stage"), and a layout has numbered versions. A seating plan (TIC-6) is pinned
to an APPROVED version, and the database never lets an approved version change
or be deleted.** Owner's go (2026-11-30). This is the seating foundation's
first slice: model and validation only. No endpoint, no client change, nothing
visible in production.

- **Decisions this slice rests on (owner, 2026-11-30, compared with seats.io,
  Ticketmaster and Eventbrite reserved seating):**
  - **A plan is pinned to the EVENT**, or to a series' template, whose dates
    copy it as they copy seat categories. A one-off event never becomes a
    series of one (TIC-6's wording). An event keeps the exact map it sells on
    because approved versions are frozen.
  - **booking-service is the one owner of plan and stock** (TIC-6). Layouts
    live here, in event-service: they change rarely and cache well.
    seat-service keeps only a display copy for plan events (TIC-38), never a
    second count. Retiring seat-service is a separate decision.
  - **Venues first.** `kind` (VENUE / VEHICLE) is in the schema from day one,
    so the vehicle grid (TIC-74) adds no constraint change. Units sold whole
    (tables, boxes) are part of the venue model now.
  - **A layout is owned by an organizer** (`owner_organizer_uuid`, the key
    every event is owned by), or shared by InnBucks when it is null. TIC-1
    said "organization", but ticketing owns everything by the organizer's
    account. If layouts were owned by the organization while events stay owned
    by the person, the two could disagree about who may use a map. Layouts and
    events move to organizations together, if that ever happens.
- **Tables (V28):**
  - `venues`, with an optional pin. The coordinates come in pairs or not at
    all.
  - `seating_layouts`, CHECK `(kind = 'VENUE') = (venue_id IS NOT NULL)`.
  - `seating_layout_versions`:
    - the document is `content` (TEXT JSON, like the rest of this service);
    - its counts are stored beside it (`section_count`, `seat_count`,
      `unit_count`, `standing_capacity`, `total_capacity`);
    - the image columns (TIC-2) are all three or none;
    - the review columns (TIC-12) are there now, so TIC-12 needs no
      migration, and a REJECTED version always has a reason;
    - `revision` is the optimistic lock a save will carry (TIC-33).
- **The freeze is a trigger, not a convention**
  (`seating_layout_versions_guard`):
  - An APPROVED row refuses every UPDATE and DELETE.
  - A SUBMITTED or REJECTED row keeps its content, schema version and image;
    only its review columns move.
  - No row ever moves to another layout or number.
  - **Changing an approved layout means a new DRAFT version.**
    `uq_seating_layout_versions_open` allows at most one DRAFT or SUBMITTED
    version per layout, and `nextNumber` numbers it.
- **The document (`seating/LayoutContent`, schema version 1):**
  - Gates have a code, a name and an optional position.
  - Sections have a code, name, type, shape, approved `capacity`, gates and
    flags (ACCESSIBLE, FAMILY, AWAY_END, RESTRICTED_VIEW).
  - STANDING sections are a capacity only. SEATED sections have rows. UNITS
    sections have units sold whole, each with its own capacity.
  - **Rows are compact**: a label, `seatFrom`..`seatTo`, numbering
    CONSECUTIVE / ODD / EVEN (theatre sides), `removedSeats`, per-seat
    `seatFlags` (ACCESSIBLE, PRIORITY, RESTRICTED_VIEW, CREW), and an optional
    start and end point. The seats between are drawn evenly. A 60,000-seat
    stadium is a few thousand rows, not 60,000 objects.
  - Coordinates are fractions of the map image, 0 to 1 from the top left.
- **Seat keys are stable** (`SeatKeys`): `N1:A:12` for a seat, `VIP:T4` for a
  unit. They are built from the codes the organizer chose, never from list
  positions. Codes are unique case-insensitively, so two keys never differ only
  in case. Codes can't contain `:`. Plans and tickets will name seats by these
  keys.
- **Writing a document goes through `SeatingLayoutVersion.setContent`**. It
  validates the layout, stamps the schema version and takes the counts in one
  step, so the counts always describe the document. The builder's `content(..)`
  bypasses all that: it is for tests only. `LayoutContentCodec` refuses unknown
  properties and trailing tokens, so a misspelt field is an error and is never
  silently dropped.
- **Validation (`LayoutValidator`, TIC-34)**
  - **Shape of the answer:** every problem comes back at once, keyed by its
    place (`sections[2].rows[0].seatTo`), as one 400 "Validation failed"
    (`FieldErrorsException`, the bean-validation shape). The list is capped at
    100, plus a `content` line saying there are more.
  - **Shapes:** 3 to 200 points, each between 0 and 1.
  - **Codes:** unique codes, valid row labels, and every gate a section names
    must exist.
  - **Numbering:** an ODD or EVEN row starts and ends on its parity. A removed
    seat or a flagged seat must be in the row, written one way (`"12"`, never
    `"012"`), and a row keeps at least one seat.
  - **Capacity:** seats, or units' capacities, never exceed the section's
    approved capacity.
  - **Bounds:** at most 500 sections, 300 rows a section, 1,000 seats a row,
    150,000 seats and 500,000 capacity per layout.
  - **Vehicles** are a grid, not sections (TIC-74, "Vehicle layouts" below).
    The licensed-seat rule (seat count = the vehicle's licensed seats) moved to
    BE-U2 Fleet (TIC-77): there is no vehicle record to compare with yet.
- Pinned by `LayoutValidatorTest`, and by `SeatingLayoutPostgresIT`: the
  trigger whoever asks, one open version, the CHECKs, and the venue list being
  "mine plus InnBucks'".
- **Deploy:** event-service alone. V28 adds three tables and touches nothing
  else; the previous image ignores them.

## Aisles in a row and a stand name on a section (event-service, booking-service, TIC-132)

**A layout row may carry `aisleAfter`, the seat numbers after which an aisle
falls, and a section may carry `group`, e.g. "East Stand".** Asked for by the
Foundry portal for the National Sports Stadium (2026-12-01): in 27 of its 31
bays each row is two runs of seats either side of an aisle. Neither field
changes a seat's key.

- **Validation (`LayoutValidator`).** An aisle value is a seat number of the
  row (a removed seat counts), never the row's last seat, each listed once,
  keyed `sections[i].rows[j].aisleAfter[k]`. A `group` is checked like a name
  (not blank, at most 100 characters). Both optional; old documents are valid
  as they are.
- **Selling (booking-service).** `SeatingMap.Row.aisleBetween(a, b)`: an aisle
  after seat x separates every pair with one seat at or before x and the other
  after it. `SeatingSale.rows` splits each row into runs at every aisle, so
  best-available's "side by side" (`SeatAllocator.together`) never seats a
  group across an aisle, and `nearby` offers the same side of the aisle before
  the other side of the same row. booking-service ignores `group`.
- **Deploy booking-service FIRST.** It reads maps with
  `@JsonIgnoreProperties(ignoreUnknown = true)`, so an older booking-service
  reading a map with aisles would silently ignore them and keep seating groups
  across the aisle. An older event-service refuses both fields (unknown
  property), so nothing can be saved with them before it is deployed.
- **Rollback is clean only until a layout is saved with either field.**
  `LayoutContentCodec.read` refuses unknown properties, so after that an older
  event-service cannot read those versions (the layout, its approved read and
  every plan on it fail). An older booking-service only ignores the aisles.

## Inside the venue: features, levels and curved rows (event-service, booking-service V47, TIC-138, TIC-139, TIC-140)

**A venue layout may draw what is inside the venue but never sold
(`features`: the pitch, the stage, the toilets), name each section's tier
(`level`: "Lower", "Upper", "Balcony"), and curve a row through a third point
(`via`).** Asked for by the Foundry portal ("Inside the venue", 2026-12-02).
None of them changes what is sold, a seat's key or a plan.

- **A feature** is `{type, name, shape, at, above}`. `type` is a fixed list
  (`LayoutContent.FeatureType`: PITCH, TRACK, COURT, RING, STAGE, SCREEN,
  SOUND_DESK, DANCE_FLOOR, EXIT, WALKWAY, STAIRS, BARRIER, BAR, FOOD, TOILETS,
  FIRST_AID, MERCHANDISE, PARKING, LABEL, OTHER), so each app draws a type in
  its own style. A new type is a backend change deployed BEFORE the portal
  offers it: the codec refuses an unknown value at save, naming the ones it
  knows ("Unknown value \"HELIPAD\". Use one of: …"). An app draws a type it
  does not know as OTHER. **Entrances are not a feature: they are the gates.**
- **Rules (`LayoutValidator.features`):** at most 200. A LABEL needs `name` and
  `at` and has no `shape`; every other type has a `shape` (3 to 200 points,
  0 to 1), an optional `name`, and no `at`. Features may overlap each other and
  the sections. `above: true` asks clients to draw the feature over the
  sections (a screen); the order is features, sections, then `above` features.
  A vehicle layout has no features. `featureProblems(list, base)` is public so
  an event's own features on its plan (TIC-141) reuse the same rules.
- **`level`** on a section: optional, checked like `group` (1 to 100 characters).
- **`via`** on a row: optional; needs `start` and `end` too. The seats are drawn
  along the curve through the three points, spaced evenly. Display only:
  "side by side" is still by seat number and aisles.
- **The stand and the tier go on the ticket (booking-service).** A venue
  section that names a `group` or a `level` prints them in front of the place:
  "East Stand, Upper, Section N1, Row A, Seat 12", "East Stand, Section VIP,
  T4", "Upper, Section GA" (`SeatingMap.placeLabel` → `booking_items.seat_label`,
  written once at the sale, so every ticket surface reads it). A section with
  neither prints as before (the label is null and the place comes from the
  key). V47 widens `seat_label` to 400 (a catalogue change, no rewrite); a
  label past it falls back to the key. The QR caption already shortens a long
  place (`PLACE_CAPTION_MAX`). **This also changes tickets on layouts that
  already name a `group` (TIC-132)**: they now print the stand.
- **Deploy order:** booking-service, then event-service. Either order is safe
  (booking-service ignores fields it does not know, and an older one prints no
  stand), but this way the first ticket sold on a section with a level prints
  it. **Rollback of event-service is clean only until a layout is saved with a
  feature, a level or a curve**: the older image cannot read that version
  (strict codec), as for TIC-132.
- Pinned by `LayoutValidatorTest`, `LayoutContentCodecParseTest` (event-service)
  and `SeatingMapTest` (booking-service).

## Real size and heights for a 3D map (event-service, booking-service, TIC-144)

**A venue layout may say how many metres its width covers (`content.scale.widthMetres`),
a section how high it starts and how much each row rises (`rake`), and a feature
how tall it is and how high it starts (`heightMetres`, `baseMetres`), so the
Foundry portal, the Super app and Ticketize web draw the same 3D venue.** Asked
for by the Foundry portal ("See your seat before the day", 2026-12-03); owner's
go the same day. Drawn only: nothing that sells, counts or prices reads them,
and a seat's key never changes.

- **Rules (`LayoutValidator`):** every field is optional. `scale` needs
  `widthMetres`, 5 to 2000. `rake` needs at least one of `frontHeightMetres`
  (0 to 100) and `rowRiseMetres` (0 to 2), and **a STANDING section's
  `rowRiseMetres` is refused** ("A standing section has no rows to rise."),
  never ignored: the map is read strictly so a client never thinks a value took
  effect. A feature's `heightMetres` / `baseMetres` are 0 to 100 and **refused on
  a LABEL** (text at a point). A vehicle layout refuses `scale` (it has no
  sections or features either). Whole numbers are read as metres (`230`).
- **`LayoutContentCodec.write` rebuilds the document**, so a new top-level field
  must be passed through there too, or a save drops it silently.
  `codec_keepsScaleRakeAndHeights_andTheKeysDoNotChange` pins it.
- **An event's own plan features take the same heights** (`PlanFeature`,
  `SeatingPlanValidator.metres`; the rules exist twice on purpose, change both).
- **Where clients read it:** the approved map at `mapPath`
  (`GET /seating-layouts/approved/{versionId}`) carries scale, rake and the
  layout's feature heights; `/seating-plans/events/{id}/public` carries only the
  plan's own features (with their heights). Nothing is copied from the map into
  booking-service.
- **The 3D view is an illustration**, from figures the organiser types: buyer
  apps label it "approximate", and RESTRICTED_VIEW (section or seat flag) stays
  the authoritative signal even when the 3D looks clear.
- **Deploy order:** booking-service, then event-service. Either order is safe
  (booking-service reads maps leniently; an older event-service refuses the new
  fields at save). **Rollback of event-service is clean only until a layout is
  saved with one of the fields** (the older codec refuses to read it). An older
  booking-service drops plan feature heights on the next save of the plan.
- Pinned by `LayoutValidatorTest`, `LayoutContentCodecParseTest` and
  `SeatingPlanZonesAndFeaturesTest`.

## The venue and layout API (event-service, TIC-33, TIC-35)

**Organizers and InnBucks staff create and edit venues and seating layouts
through `/venues/**` and `/seating-layouts/**` (`VenueController`,
`SeatingLayoutController`, gateway routes `event-venues-route` and
`event-seating-layouts-route`).** Owner's go (2026-11-30). No migration: it
uses V28 as built. No switch: the endpoints are additive and nothing sells on a
layout until TIC-6. That switch belongs on TIC-6.

- **Who (`SeatingCaller`).** The rules are role names, not a new permission:
  - An organizer (the token's `organizerUuid`) sees its own venues and layouts
    plus InnBucks' shared ones, and changes only its own.
  - SUPER_ADMIN and PRODUCT_MANAGER keep the shared catalogue (what they create
    is shared) and may change anyone's.
  - PRODUCT_OFFICER reads everything and changes nothing.
  - Anything a caller may not see is the same 404 as a missing one. A visible
    one it may not change is 403.
- **Drafts are seen by their owner and staff only.** An organizer sees a shared
  layout's APPROVED versions and nothing else of it (list, detail, version
  read and copy all filter the same way).
- **Only a DRAFT changes**, and the database refuses anything else anyway (the
  V28 trigger).
  - A save carries the `revision` it loaded. The version row is locked first
    (`lockByLayoutIdAndNumber`), so a stale save is `409 LAYOUT_CHANGED` with
    `data.revision`, never a lost update.
  - A new draft is `POST /seating-layouts/{id}/versions`. It is taken under the
    layout row's lock (`lockById`) and is `409 OPEN_VERSION_EXISTS` while a
    DRAFT or SUBMITTED version is open. It starts from `content`, else from the
    newest version.
- **The map is read strictly** (`LayoutContentCodec.parse`):
  - An unknown field, or a fraction for a whole number, is a 400 naming its
    place (`content.sections[0].rows[0].seatsTo`), never dropped or truncated.
  - The validator's problems are re-keyed under `content.`
    (`SeatingLayoutService.checked`), so a client maps every problem one way.
  - `POST /seating-layouts/validate` runs the same checks without saving.
- **A layout write is capped at 5 MB** (`LayoutBodySizeFilter`). A declared
  length over it is a 413 before the body is read; a body with no length is
  cut off at the cap.
- **Venues and layouts:**
  - A shared layout goes on a shared venue (`400 venueId`).
  - Copying makes a new layout the caller owns, with version 1 a DRAFT and
    `copiedFromVersionId` set. Copying a venue is not needed: an organizer adds
    its own layouts to a shared venue.
  - Deleting is soft. A venue with layouts left is `409 VENUE_IN_USE`.
- **Vehicle layouts** (`kind: VEHICLE`, TIC-74) have no venue and hold a seat
  grid; see "Vehicle layouts" below. `GET /seating-layouts?kind=` filters by kind.
- **The public read** is `GET /seating-layouts/approved/{versionId}`, the one
  anonymous path (`SecurityConfig`). It answers APPROVED versions only, with
  `Cache-Control: public, max-age=31536000, immutable` and an ETag (the
  version id; `If-None-Match` gives a 304). It carries nothing that can change,
  so never add a layout or venue name to it. A deleted layout's approved
  versions stay readable there.
- **Lists never load a map:** `findRowsByLayoutIds` projects every version
  column except `content` into `SeatingLayoutVersionRow`.
- **Not built yet:** map images (TIC-2), refusing to delete a layout an
  event's plan uses (TIC-6). Review is the next section.
- Pinned by `SeatingLayoutServiceTest`, `SeatingCallerTest`,
  `LayoutContentCodecParseTest`, `LayoutBodySizeFilterTest` and
  `SeatingLayoutApiPostgresIT` (real security chain and Postgres).

## Seating layout review: submit, approve, reject (event-service V29, TIC-12)

**A layout version reaches APPROVED only through review: its owner submits a
DRAFT, and SUPER_ADMIN or PRODUCT_MANAGER approve it or reject it with a
reason.** `SeatingLayoutReviewService`, endpoints under
`/seating-layouts/{layoutId}/versions/{n}/` plus `GET /seating-layouts/review-queue`.
Owner's go (2026-11-30). No switch: nothing sells on a layout until TIC-6.

- **Submit** (`.../submit`, `{revision}`): the owner, or a staff writer for a
  shared layout or anyone's (`SeatingCaller.mayChange`). The revision must be
  the one the caller last saw (409 `LAYOUT_CHANGED`), so what is reviewed is
  what they looked at; the map is checked again. SUBMITTED means no edit and
  no new draft (the V28 one-open-version index).
- **Withdraw** (`.../withdraw`): the owner takes a SUBMITTED version back to a
  DRAFT. Nobody is told.
- **Approve / reject** (`.../approve`, `.../reject {reason}`): SUPER_ADMIN and
  PRODUCT_MANAGER only (`REVIEWERS`; never PRODUCT_OFFICER, never an
  organizer). Only a SUBMITTED version (409 `VERSION_NOT_SUBMITTED`). The
  reason is required, stripped of markup, at most 1000. A rejected version
  stays as history; the owner starts a new draft (it copies the newest
  version) and submits again. Submitter and approver may be the same staff
  member (owner decision: no two-person rule; both names are recorded).
- **Every change locks the version row first** (`lockByLayoutIdAndNumber`),
  so two reviewers, or a decision and a withdraw, queue and the second sees
  the first. Each runs in a `TransactionTemplate` phase; the notices go after
  the commit, best-effort.
- **The record is the row, and the database keeps it** (event-service has no
  audit log). `submitted_by` / `decided_by` hold the token's name (an email for
  staff); V29's trigger refuses any change or delete of an APPROVED or
  REJECTED row, any delete but a DRAFT's, and any status move but
  DRAFT->SUBMITTED, SUBMITTED->DRAFT and SUBMITTED->APPROVED/REJECTED.
  Inserts are unchecked (the service always inserts a DRAFT).
- **Who decided is staff-only.** Staff get `submittedBy` and `decidedBy`; an
  organizer gets `decidedBy: "InnBucks"` and no `submittedBy`; the public
  approved read gets neither (`SeatingLayoutService.decidedBy` / `toDto`).
- **Notices:** a submission goes to the event-review staff as
  `SEATING_LAYOUT_SUBMITTED` (user-service's `StaffNotificationService.AUDIENCES`,
  same roles as event review), bell and email, linking
  `/ticketing/seating-layouts/{layoutId}/versions/{n}`. A decision goes to the
  layout's organizer (`SEATING_LAYOUT_APPROVED` / `_REJECTED`, with the
  reason) through the ordinary internal notify. A shared layout tells nobody.
- **The queue** lists SUBMITTED versions of layouts not deleted, oldest first,
  without the map (`findReviewQueue`, index `idx_seating_layout_versions_submitted`),
  with venue and organizer names (best-effort).
- **Deploy order:** user-service, then event-service. The other way round,
  staff notices about submissions are refused (400), logged and dropped until
  user-service knows the type; nothing else breaks. Rollback is clean.
- Pinned by `SeatingLayoutReviewServiceTest`, the layout cases in
  `StaffNotificationGatewayContractTest` and
  `OrganizerNotificationGatewayContractTest`, `SeatingLayoutPostgresIT`
  (the trigger) and `SeatingLayoutApiPostgresIT` (the whole flow).

## A layout's backdrop image, stored in Postgres (event-service V32, TIC-2)

**A DRAFT version of a venue layout takes one image
(`POST /seating-layouts/{layoutId}/versions/{n}/image`, multipart part `image`;
`DELETE` removes it): the backdrop the sections are drawn over, in 0 to 1 space
from its top left.** Owner decision (2026-12-03): stored in Postgres, not S3,
because nobody on the team has AWS access and event banners already live there.
The `url` a client gets is opaque, so moving to S3 later needs no app change.

- **What is accepted is decided by the bytes** (`LayoutImageProcessor.format`):
  PNG, JPEG or WebP (TwelveMonkeys' pure-Java reader, no native library).
  **Never SVG** (decided 2026-12-01: it can carry scripts and outside links, and
  we serve it from our own domain). At most 10 MB, 25 megapixels and 16384 a
  side, at least 512 wide: `400` with `data.errorCode` `IMAGE_REQUIRED`,
  `IMAGE_TYPE`, `IMAGE_TOO_LARGE`, `IMAGE_TOO_MANY_PIXELS` (with `width`,
  `height`), `IMAGE_TOO_SMALL`, `IMAGE_UNREADABLE`; `VEHICLE_HAS_NO_IMAGE` on a
  bus layout.
- **The size is read from the header before decoding**, so a small file that
  claims to be enormous never allocates its pixels. Large images are decoded at
  every n-th pixel (still at least 2048 wide, at most 8 megapixels decoded), in
  at most 32 passes (a progressive JPEG is drawn once per pass; encoders write
  about ten), and **one image is processed at a time**, each upload in its turn
  ("Uploads to event-service wait in a line", below).
- **Every image is re-encoded from its pixels alone**, which drops EXIF/GPS,
  comments, profiles and anything after the image: JPEG at 0.85, or PNG when it
  has transparency (Java writes no WebP without a native library). Served at
  1024 and 2048 wide, never upscaled (`LayoutImages.widths`).
- **Stored once per content.** The key is the SHA-256 of the UPLOADED bytes plus
  the extension served (`<64 hex>.jpg|png`): `seating_layout_images` (key, the
  largest size) and `seating_layout_image_files` (one row per width, `BYTEA`,
  `ON DELETE CASCADE`). The same upload on two layouts is one row; an upload whose
  hash is stored skips processing. Inserts are `ON CONFLICT DO NOTHING`.
  `seating_layout_versions.image_key` (V28) has a foreign key to it.
- **The file address is `/seating-layouts/images/<hash>/<width>.<ext>`**
  (`LayoutImages.url`): anonymous GET (`SecurityConfig`, exactly
  `/seating-layouts/images/*/*`), `Cache-Control: public, max-age=31536000,
  immutable`, an `ETag`, `nosniff` and `Content-Security-Policy: default-src
  'none'; sandbox`. It ends in `.jpg`/`.png` so Cloudflare caches it with no
  cache rule of ours (TIC-64 is not done). Gateway
  `event-seating-layout-images-route`: GET, IP-keyed
  (`SEATING_IMAGES_RATE_LIMIT_*`, 10/s burst 50), ahead of
  `event-seating-layouts-route`.
- **Every version read carries `image: {url, width, height, sizes}`** (the
  version, the approved read, the layout's version summaries), worked out from
  the version's three columns with no extra query (`LayoutImages.view`; the
  processor and the reads share `heightAt`, so the sizes they state agree).
  Buyer apps get it through the approved map at `mapPath`; booking-service's
  `/public` needed no change.
- **Setting or removing an image does not move the version's `revision`**
  (`SeatingLayoutVersionRepository.setImage` / `clearImage`, native): the image
  is not part of the map, and a client saving the map with the revision it loaded
  must not get `LAYOUT_CHANGED` because an image landed. The row is locked first
  (`lockByLayoutIdAndNumber`); the read phase uses an unlocked read (a read-only
  transaction may not take `FOR UPDATE`).
- **Processing holds no connection**: a short read (caller may change the layout,
  DRAFT, VENUE), then processing with no transaction open, then a short insert,
  then a short locked write (`SeatingLayoutImageService`).
- **A new draft and a copy keep the image** of the version they start from
  (`SeatingLayoutService.newVersion`). An APPROVED, SUBMITTED or REJECTED
  version's image never changes (V29's trigger, whoever asks).
- **Unused images are removed best-effort**: after a replace, a remove or a
  draft delete commits, `deleteIfUnused` (its own transaction, `NOT EXISTS`) drops
  an image no version names. A failure leaves an unused image, never a broken
  version.
- **Size, stated:** a few hundred KB per image, in Postgres and in every nightly
  `pg_dumpall`. Fine for a few venues; revisit with thousands.
- **Deploy:** api-gateway and event-service, either order (an older gateway
  sends image reads through the bearer-keyed layouts route, which works). V32 is
  two new tables, a foreign key and a partial index; rollback is clean (the old
  image ignores the tables, and a version's `image_key` is simply not shown).
- Pinned by `LayoutImageProcessorTest`, `SeatingLayoutImagePostgresIT` and
  `GatewayRouteTableTest`.

## A photo of the view from a section (event-service V33, TIC-145)

**A DRAFT venue layout version takes one photo per section
(`POST /seating-layouts/{layoutId}/versions/{n}/sections/{code}/view-photo`,
multipart part `image`; `DELETE` removes it), so buyer apps can show "your
view".** Asked for by the Foundry portal ("See your seat before the day",
2026-12-03); owner's go the same day.

- **Beside the map, never inside it.** The portal asked for a `viewPhotoPath`
  in `content`. Refused: an upload writing into `content` would force every map
  save to send it back untouched (the strict codec refuses unknown fields, so
  echoing a read-only field breaks the save), and one stale save would wipe it.
  Photos live in `seating_layout_section_photos` (version, section code as the
  map spells it); every version read carries `viewPhotos: {"<code>": {url,
  width, height, sizes}}` (`SeatingLayoutService.versionDto`, the one builder:
  use it, never the static `toDto`, for a version answer). A photo does not move
  the draft's `revision`.
- **Same storage and checks as the backdrop** (TIC-2): `LayoutImageProcessor`,
  one image row per content hash, served at `/seating-layouts/images/...`.
  `deleteIfUnused` counts photos as users of an image; replacing, removing, a
  map save that drops the section, and a draft delete each try to remove the
  images nothing names any more, after the commit, best-effort.
- **Section codes:** any letter case in the path, kept as the map spells it;
  an unknown one is 404 `SECTION_NOT_FOUND`. A map save that removes a section
  removes its photo (`dropPhotosOfRemovedSections`), so a section re-added later
  does not get an old photo back. Reads leave out a photo whose section is gone.
- **Frozen once submitted, by trigger** (`seating_layout_section_photos_guard`):
  a row changes only while its version is a DRAFT, whoever asks; a row whose
  version is gone is being deleted with a draft. A new draft and a copy keep the
  photos (`copySectionPhotos` in `newVersion`). InnBucks sees them in review.
- **Not copied into booking-service:** buyer apps read them on the approved map
  at `mapPath`. `LayoutBodySizeFilter` skips `/view-photo` (the multipart limit
  and the processor bound it).
- **Deploy:** event-service alone; V33 is a new table, an index and a trigger.
  Rollback is clean: the previous image ignores the table (and its
  `deleteIfUnused` may then try to remove an image a photo names, which the
  foreign key refuses and the catch logs).
- Pinned by `SeatingLayoutImagePostgresIT` (the photo cases) and
  `LayoutBodySizeFilterTest`.

## Uploads to event-service wait in a line (event-service, api-gateway)

**An uploaded image (a map image, a view photo, an event's or a series' banner)
waits for its turn in a line of at most 32, at most 16 of them from one account,
for at most 20 seconds; its file is read into memory only when its turn comes.**
Review batch 3, no ticket (owner: these batches run without tickets). An upload
holds a request thread and up to 10 MB of memory, and event-service needs both
for everything else it answers: event pages, and the question every booking asks
before it sells.

- **Two lines per replica** (`upload/UploadLine`):
  - map images and view photos, **one at a time** (`SeatingLayoutImageService`):
    decoding and encoding one takes tens of megabytes and a second or two;
  - banners, **three at a time** (`UploadLine.BANNERS`, asked by the
    controllers of event create, banner replace and series banner). They are
    stored as sent, and each write holds one of the service's 10 database
    connections. An event created without a banner never waits.
- **Told at once, or after 20 seconds:** an account's 17th upload at the same
  time is **429**, "You're already uploading 16 images. Wait for one to finish,
  then send the next."; a full line, or a turn that does not come in 20 seconds,
  is **503**, "Another image is being processed. Try again in a moment.". Both
  carry `data.errorCode: IMAGE_BUSY`, and nothing was stored. An account's own
  excess is a 429 because a 5xx for it would page `HighHttp5xxRate`.
- **Refused before the line, without reading the file:** what its size and first
  12 bytes say (empty, over 10 MB, not a PNG, JPEG or WebP) and everything about
  the layout (not found, not yours, not a draft, no such section).
- **Rules not to break:** no transaction is open while an upload waits (it would
  hold a connection); never read the file (`getBytes`) before its turn; a new
  upload path in this service goes through a line, and matches the gateway's
  upload route.
- **The gateway: `event-uploads-route`** (POST and PUT with a `multipart/*`
  Content-Type on `/events/**` and `/seating-layouts/**`), per session, 2 a
  second with a burst of 30 (`EVENT_UPLOADS_RATE_LIMIT_*`), still limited per
  replica when Redis is down, after the two event deny routes and ahead of
  `event-service-route` and `event-seating-layouts-route`. JSON on the same
  paths keeps those routes' 50 a second.
- **What clients notice:** `IMAGE_BUSY` can come at once, as a 429 or a 503, and
  now also on a banner and on creating an event with one: wait a few seconds and
  send the same upload again. Above 2 uploads a second (after 30) the gateway's
  own 429. One upload at a time meets none of these.
- **Deploy:** event-service and api-gateway, either order, no migration.
  Rollback is a clean `set image` of either.
- Pinned by `UploadLineTest` (length, one account's share, order, waiting,
  giving a place back), `BannerUploadsTest`, `LayoutImageProcessorTest` (the
  passes), `SeatingLayoutImagePostgresIT` (what is refused before the file is
  read; twenty uploads at once, one file in memory) and `GatewayRouteTableTest`
  (which requests take the route).

## A banner is stored once, however many events show it (event-service V37)

**A banner's bytes are one row of `event_banners`, keyed by the SHA-256 of the
bytes, and an event names them in `events.banner_key`. A series' dates name the
template's banner; none holds a copy.** Review batch 3, no ticket (owner: these
batches run without tickets). Before V37 every date a series made held a copy of
its own, in Postgres and in every nightly backup.

- **Nothing was moved.** An event whose banner has not been set or copied since
  V37 still holds its bytes in `events.banner_image`, and **a non-null
  `banner_image` is always what the event shows**. They move to `event_banners`
  when its banner is next set, or first copied onto a date.
- **`EventRepository`'s banner queries are the only reader and writer**
  (`findBannerImage`, `writeBannerImage`, `clearBannerImage`,
  `copyBannerImage`, `findBannerHash`, `findFutureSeriesDatesWithBanner`).
  Neither column is mapped on `Event` (`EventBannerNotMappedTest`): mapped bytes
  are read by every list page, and a mapped key is written back by whoever saves
  an event read earlier.
- **`UnusedBannerCleanup`** (every 10 minutes, `EVENTS_BANNERS_CLEANUP_CRON`,
  `-` = off) removes what no event names any more, at most 100 a run; a deleted
  event names none. No lock: a banner being set is row-locked by its upsert, so
  the job passes it over, and the foreign key refuses to remove one in use.
- **What clients see is unchanged:** the same `bannerUrl`, ETag, answers and
  errors.
- **Deploy:** event-service alone. V37 adds a table and an empty column
  (`lock_timeout` 10s). **Rollback:** `set image`, then run
  `scripts/restore-event-banners.sql`, which gives each event its own copy
  again; without it, banners set since V37, and the dates series made since,
  have no picture on the older image.
- Pinned by `EventBannerStoragePostgresIT` (stored once, the older copies, the
  clean-up, the races, the restore script) and `SeriesEditPostgresIT`.

## Seating plans: blocks on an approved map, and their stock (booking-service V38, TIC-6)

**A seating plan puts an event's tickets on an APPROVED layout version: a list
of blocks, each selling one ticket type (a seat-service category) on part of
one section.** booking-service owns the plan and the stock (owner decision,
2026-11-30); event-service owns the map. Model and checks only: no endpoint,
no switch, nothing sells on a plan yet (TIC-36 adds the endpoints, TIC-40 the
sale). Owner's go 2026-12-01.

- **Pinned to the event** (`seating_plans.event_id` unique): a one-off event or
  a series date. A series template's plan is copied onto each date
  (`SeatingPlanService.copyFromTemplate`, ticket types mapped by NAME through
  `CategoryNameMapping.byName`, as seat-service copies them). A copy is safe to
  repeat (a date with a plan keeps it), and a date missing one of the plan's
  ticket types gets none (409 `TICKET_TYPES_DIFFER`). The generator calls it in
  TIC-36.
- **Blocks** (`seating_plan_blocks`): `SECTION` (the whole section), `ROWS`,
  `SEATS` (seat keys `N1:A:12`), `UNITS` (unit codes, each sold whole). How a
  block sells follows from its section's type: STANDING by count (`SECTION`
  only, optional `capacity`, left out = the section's), SEATED by seat,
  UNITS by unit. Blocks are written once and replaced whole.
- **`SeatingPlanValidator`** checks a plan against the map. Everything named
  exists (ticket type, section, row, seat, unit); a block fits its section's
  type; no seat or unit is in two blocks; the count blocks on one standing
  section add up to no more than its capacity. A CREW seat or unit is never
  sold: naming one is refused, and a whole section or row leaves it out. A
  seat in no block is never on sale. Codes match in any letter case and are
  stored as the map spells them. Every problem comes back at once as one 400
  `SEATING_PLAN_INVALID`, keyed by place in `data.blocks`
  (`blocks[2].seats[0]`), at most 100.
- **Stock, per event:** a count block gets a `seating_count_stock` row
  (capacity, sold, held; the database refuses `sold + held > capacity`). Seats
  and units get NO row per seat: a `seating_claims` row exists only once a
  place is HELD, SOLD or kept off sale (BLOCKED), and
  `uq_seating_claims_place (event_id, place_key)` refuses a second claim, so a
  seat can never be sold twice whoever asks. A SOLD or HELD claim names its
  booking, a BLOCKED one never does (`chk_seating_claims_booking`).
- **The map is read from event-service's public
  `GET /seating-layouts/approved/{versionId}`** (`SeatingMapReader`), and kept
  in the `seating-maps` read cache (24h TTL, 50 maps; an approved version never
  changes, so the TTL only bounds memory). It has its own Feign client
  (`SeatingMapClient`, no fallback) so a 404 (400 `LAYOUT_NOT_APPROVED`) is
  told apart from an outage (503); a refusal is never cached. A section type
  this build doesn't know is 409 `LAYOUT_NOT_SUPPORTED`. **Read the map and
  the event's ticket types BEFORE the transaction**, then hand them to
  `SeatingPlanService`; the reader throws if a transaction is open.
- **booking-service keeps its own copy of the map model**
  (`SeatingMapContent`, `SeatingMap`): services share no code. Enum values are
  read as text, so an event-service addition never makes a map unreadable here.
  A change to the map document is made in both services.
- **Saving, editing, the switch and the endpoints are TIC-36's** (next
  section). TIC-6's "any change refused once a place is taken" (409
  `PLAN_IN_USE`) is gone, replaced by per-block rules, and the residual it
  left (a booking racing a first save) is closed by the seating lock.
- **Deploy:** booking-service alone. V38 adds four tables and touches nothing
  else; the previous image ignores them. Pinned by `SeatingPlanValidatorTest`,
  `SeatingPlanServiceTest`, `SeatingMapReaderTest`, `SeatingMapTest`,
  `CategoryNameMappingTest` and `SeatingPlanPostgresIT`.

## Seating plans: the API, editing in place, and the seating lock (booking-service V39, TIC-36)

**`/seating-plans/**` (booking-service, gateway `booking-seating-plans-route`)
reads, checks and saves an event's plan, and puts a series template's plan on
its dates.** On by default (owner decision, 2026-12-01: no event is running
until next year); `BOOKINGS_SEATING_ENABLED=false` makes every one a 404.

- **Endpoints** (`SeatingPlanController`, the work in `SeatingPlanEndpoints`):
  - `GET /seating-plans/events/{eventId}`: the plan with its `revision` and,
    per block, `placesTaken`.
  - `POST /seating-plans/events/{eventId}/check`: the map, ticket-type and
    capacity checks, nothing saved. The rules about taken places run only on
    save.
  - `PUT /seating-plans/events/{eventId}`: save.
  - `POST /seating-plans/events/{templateEventId}/apply-to-dates`: per date
    `COPIED`, `UPDATED`, `KEPT_OWN`, `KEPT_SOLD` or `TICKET_TYPES_DIFFER`.

  **Who:** the event's organizer and SUPER_ADMIN / PRODUCT_MANAGER change;
  PRODUCT_OFFICER also reads. Another organizer's event is the same 404 as an
  unknown one. `updatedBy` is staff-only.
- **Remote reads first, then one transaction.** `SeatingPlanEndpoints` reads
  the event (owner, `totalCapacity`, series) from event-service's internal
  lookup, the approved map (`SeatingMapReader`) and the ticket types
  (seat-service `GET /seat-categories?eventId=`, or `/by-events` for apply),
  with no transaction open. Every read FAILS CLOSED: no answer is a 503, never
  a pass. event-service's Feign fallback makes an unknown event a 503 too.
- **Sell mode** (`seating_plan_blocks.sell_mode`, V39): `BY_SEAT` names a place
  on every ticket (a seat, or a unit sold whole); `BY_COUNT` sells places, none
  named. A standing section is BY_COUNT only, a units section BY_SEAT only, a
  seated section either (BY_COUNT = unreserved seating; its capacity is its
  seats). CHECK `(sell_mode = 'BY_COUNT') = (capacity IS NOT NULL)`.
- **The plan sells no more places than the event's capacity** (400
  `SEATING_PLAN_INVALID`, `data.blocks.capacity`), and **event-service refuses
  lowering the capacity below the plan** (409; `SeatingPlanGateway.placesIfKnown`
  →
  `GET /bookings/internal/seating-plans/{eventId}/places`, asked only when the
  capacity goes down; no answer is 503).
- **A change keeps blocks in place.** A block sent with its `id` is updated
  where it is, so its stock and claims stay with it; a block left out is
  removed; a block with no `id` is new. The position key is DEFERRABLE (V39),
  so blocks can swap places in one save. **A block with places held, sold or
  kept off sale** can't change ticket type, sell mode or section, drop a
  taken place (`SeatingPlanValidator.covers`), sell fewer than are taken, or
  be removed (400 `SEATING_PLAN_INVALID`, keys `blocks[i].…` and
  `removed[<blockId>]`). Count stock follows a kept block: resized
  (`resize`, never below sold + held), opened, or deleted when its mode changes.
- **The seating lock** (`SeatingPlanRepository.LOCK_KEY`, a per-event advisory
  lock): every booking takes it SHARED first in `persistBooking`
  (`SeatingPlanService.requireNoPlanForBooking`, two statements per booking),
  and every plan save, copy and apply takes it EXCLUSIVE before reading the
  plan. So a first plan waits for bookings in flight and then sees them (409
  `EVENT_HAS_BOOKINGS`), and a booking made after a plan sees it (since TIC-40
  it sells on the plan, or is 409 `SEATING_PLAN_CHANGED` when the plan
  appeared mid-request; see "Booking on a seating plan"). Lock
  order: seating lock, then everything a booking took before. The bookings
  that block a plan include a CANCELLED one whose payment may still land
  (`payment_open_until` in the future), since H2 could resurrect it.
- **Series.**
  - The generator copies the template's plan onto each new date right after the
    seat layout (`SeatingPlanGateway.copy` →
    `POST /bookings/internal/seating-plans/copy`, with seat-service's template →
    date category map). Anything but DONE leaves the date GENERATING (hidden)
    for the next run.
  - A date's plan changed through the API is `own_edits` (V39).
  - Apply-to-dates replaces only a date whose plan is the template's untouched
    copy with nothing taken, each date in its own transaction.
  - Dates come from `GET /events/internal/series-dates`, deleted ones included.
- **Internal endpoints** (`SeatingPlanInternalController`) are not behind the
  switch: an existing plan must keep answering capacity checks and the
  generator. They ride `/bookings/internal/**` (permitAll + token +
  `booking-internal-deny`).
- **Not built here:** holding single seats (TIC-7, the `BLOCKED` claim is
  ready); seat-service's category seat counts following the plan (TIC-38);
  selling seats (TIC-40). Publishing is the next section.
- **Deploy:** booking-service, then event-service. An event-service ahead of
  booking-service refuses every capacity cut (503) and leaves new series dates
  hidden until booking-service answers. V39: two columns with constant
  defaults and a re-made unique key, on new tables. Pinned by
  `SeatingPlanServiceTest`, `SeatingPlanValidatorTest`, `SeatingPlanPostgresIT`
  (incl. the lock race), `SeatingPlanGatewayContractTest`, and cases in
  `SeriesDateGeneratorTest`, `EventServiceTest` and `GatewayRouteTableTest`.

## Publishing a seating plan, and pausing an event's sales (booking-service V40, event-service V30, TIC-37)

**A seating plan is a DRAFT until its organizer (or SUPER_ADMIN /
PRODUCT_MANAGER) publishes it; buyers see (TIC-41) and book on (TIC-40) only a
PUBLISHED plan. Pausing is not a plan state: any event's ticket sales are
paused and resumed on the EVENT, so the event page and booking always agree.**
Owner's go (2026-12-01): "your recommended approach".

- **Plan status** (`seating_plans.status` DRAFT | PUBLISHED, `published_at`,
  `published_by`; CHECK: published ⇔ a time). `POST /seating-plans/events/{id}/publish`
  re-checks the plan against the event as it is now (`readinessProblems`):
  every block's ticket type still exists, EVERY ticket type has places (a
  type with none would be on the event page and unbuyable), and the total
  fits the event's capacity; 400 `SEATING_PLAN_INVALID`, keys `blocks[i].categoryId`,
  `categories[<id>]`, `capacity`. Already published = no change; publishing
  never bumps the revision. A save on a PUBLISHED plan must keep every ticket
  type placed. `POST .../unpublish` only while nothing is held, sold or kept
  off sale (409 `PLAN_IN_USE`, `data.placesTaken`). Both take the event's
  seating lock exclusive. Since TIC-40 a booking on a PUBLISHED plan sells
  on it; on a DRAFT one it is 409 `SEATING_PLAN_NOT_PUBLISHED`.
- **Series:** `{"dates":true}` on a template's publish also publishes each
  date's plan, one transaction each, answering `PUBLISHED` / `ALREADY_PUBLISHED` /
  `NOT_READY` / `NO_PLAN` (no capacity check per date: it was checked at save
  or copy). The generator's copy of a PUBLISHED template comes out published;
  apply-to-dates publishes a date it updates from a published template.
- **Sales pause** (`events.sales_paused_at` / `_reason` / `_by`, V30):
  `POST /events/{id}/pause-sales` (optional `reason` ≤ 500, shown to buyers)
  and `/resume-sales`, the organizer, SUPER_ADMIN or PRODUCT_MANAGER
  (`EventLifecycleService`, never PRODUCT_OFFICER). Refused on a cancelled or
  ended event and on a series template or GENERATING date. Pausing twice or
  resuming an unpaused event changes nothing. Resuming a date paused by its
  SERIES is 409 `SERIES_PAUSED` (resume the series). `sales_paused_by` is
  never in a response.
- **`SALES_PAUSED` is a sale status**: `SalesStatus.of` gained `paused`
  (`Event.isSalesPaused()`: its own pause OR `series_paused_at`), checked
  after ENDED and before SALES_CLOSED (a series pause also moves the sales
  end). The organizer list's JPQL has the same branch, flat, and the other
  live branches say "not paused"; `EventSalesWindowPostgresIT` compares them.
  The DTO adds `salesPausedAt` (its own pause, else the series'),
  `salesPauseReason` and `salesPausedWithSeries`, all NON_NULL, carried by
  the page cache (`EventSnapshot`). **A series-paused date reads SALES_PAUSED
  now, not SALES_CLOSED.**
- **booking-service:** `POST /bookings` (every channel) is 409 `SALES_PAUSED`
  ("Ticket sales for this event are paused. Please check back soon."),
  counted `booking.create.event_refused{reason=sales_paused}`. **Extend-hold
  allows it**: a pause stops NEW bookings, and a buyer already holding tickets
  may pay (this also changes a series pause, whose dates used to refuse it
  as SALES_CLOSED). Price-tier reminders skip a paused event and claim
  nothing, so they go out after resume. An older booking-service refuses a
  paused event as `EVENT_NOT_ON_SALE`.
- **Deploy order:** event-service, then booking-service. Both migrations are
  additive (V40 adds a column with a constant default and two CHECKs on the
  small `seating_plans` table). Pinned by `EventLifecycleServiceTest`,
  `EventSalesEndTest`, `EventSalesWindowPostgresIT`, `EventCancelPostponePostgresIT`,
  `SeatingPlanServiceTest`, `SeatingPlanPostgresIT`, `BookingServiceTest`,
  `BookingServiceExtendHoldTest`, `PriceTierReminderServiceTest` and
  `BookingErrorExamplesPostgresIT`.

## A colour per ticket type on the seating plan (booking-service V44, TIC-133)

**`categoryColours` on a seating plan maps each ticket type (seat-service
category id) to `#rrggbb`, so the Foundry portal, the Super app and Ticketize
web draw a ticket type in the same colour.** It lived in the organizer's
browser before (Foundry portal request, 2026-12-01). Display only: nothing
that sells, counts or prices reads it.

- **Written on `PUT /seating-plans/events/{id}`** (and checked by `/check`):
  left out keeps the plan's colours; `{}` removes them all. Each key must be a
  ticket type the plan sells and each value `#` + six hex digits, else 400
  `SEATING_PLAN_INVALID` with `data.blocks['categoryColours.<id>']`. Stored
  lower case (`seating_plans.category_colours`, a JSON object in TEXT,
  `CategoryColoursConverter`).
- **A change that drops a ticket type drops its colour** (`keepSold`), so the
  map never names a type the plan no longer sells. A colour change on a series
  date is an own edit, like any other save.
- **Series:** the copy and apply-to-dates map the template's colours to each
  date's ticket types through the same name mapping as the blocks
  (`mapColours`); a type the date lacks loses its colour.
- **Read** on the plan view (`categoryColours`, `{}` when none) and on the
  public `/seating-plans/events/{id}/public`.
- **Deploy:** booking-service alone; V44 is one nullable column. Rollback is
  clean (the previous image ignores the column).

## An event's own features and standing zones on its plan (booking-service V48, TIC-141)

**An event's seating plan may draw its own `features` (this show's stage, its
screens, a bar in the field) and name and outline ZONES inside an approved
standing section ("Golden Circle" in front of the stage, "General Floor"
behind it).** Asked for by the Foundry portal ("Inside the venue", 2026-12-02):
a concert's stage moves between shows at one venue, decided the week of the
show, and a new layout plus review for every stage position doesn't work.
Display only: nothing that sells, counts or prices reads either.

- **No new sellable sections per event (owner decision, 2026-12-02).** The
  portal asked for `extraSections`; they would sell standing capacity nobody
  approved for the venue. A zone SUBDIVIDES a reviewed standing section
  instead: it is a count block (`zoneName`, `zoneShape`), and the count blocks
  on one standing section still add up to no more than its approved capacity
  (the existing rule). So every place sold is inside approved capacity. Don't
  add a sellable shape that is not on the approved map.
- **Features** (`seating_plans.features`, a JSON array in TEXT,
  `PlanFeaturesConverter`) follow event-service's layout feature rules
  (`LayoutValidator.features`, TIC-138), copied into `SeatingPlanValidator`
  because the services share no code: the same 20 types (`PlanFeature.TYPES`,
  **change both lists together**), LABEL = name + `at`, every other type a
  `shape` (3 to 200 points) with an optional name, at most 200. Types are
  stored upper case and `above: false` as absent. **Left out on a save, the plan
  keeps its features; `[]` removes them** (as `categoryColours`). They are the
  EVENT's, kept apart from the layout's own (which stay on the approved map at
  `mapPath`): clients draw the layout's, then the plan's, then sections and
  zones, then anything `above`.
- **Zones** (`seating_plan_blocks.zone_name` VARCHAR(100), `zone_shape` TEXT):
  only on a block of a STANDING section (any other is 400 "Only a block on a
  standing section has a zone."). `zoneName` 1 to 100 characters; `zoneShape`
  3 to 200 points that lie INSIDE the section's outline (`PlanGeometry.inside`:
  every corner inside or on the edge, and no edge properly crossing the
  outline, so a zone can't cut across the notch of an L-shaped section). A
  section the map gives no outline can't take a zone shape. booking-service
  reads each section's `shape` from the approved map for this
  (`SeatingMap.outlineOf`); nothing else uses it.
- **Blocks are sent whole on every save**, so a block sent without its zone
  loses it. A zone may change on a block with places taken (display only).
- **Where they show:** the plan read (`features`, and `zoneName` / `zoneShape`
  on each block, NON_NULL) and the public `/seating-plans/events/{id}/public`
  (same). Series: the copy and apply-to-dates carry both (zones need no
  mapping; features are the template's).
- **No review:** the zones sit inside a reviewed section and sell nothing the
  plan did not already sell; the features are drawn only.
- **Deploy:** booking-service alone, after TIC-138 (so the portal offers the
  same types on the layout and the plan). V48 is three nullable columns.
  Rollback is clean: the previous image ignores them.
- Pinned by `SeatingPlanZonesAndFeaturesTest`, `PlanGeometryTest` and
  `SeatingPlanPostgresIT.featuresAndZones_areSavedReadBackKeptAndCopiedToADate`.

## Vehicle layouts: a bus's seat grid (event-service, booking-service V45, TIC-74)

**A layout of `kind: VEHICLE` is a bus (or minibus, or coach) drawn as a seat
grid, with no venue. It is reviewed and approved like a venue layout, and a
seating plan sells it with the same plans, booking, public map and
availability.** Asked for by the Foundry portal (A1 to A4, 2026-12-01). Owner
decisions (2026-12-02): the kind stays `VEHICLE` ("Transport" is a screen
label only); decks are `L` (lower, and the only deck of a one-deck bus) and
`U` (upper).

- **The document** (`LayoutContent.vehicle`, event-service): `type` (BUS,
  MINIBUS, COACH, a label) and 1 or 2 `decks`. A deck is `code`, an optional
  `name`, `rows` (1 to 30, row 1 the front), `columns` (1 to 7, column 1 the
  driver's side) and `cells`. A cell is `row`, `col`, `type` (SEAT, DRIVER,
  DOOR, STAIRS, TOILET, LUGGAGE), and for a SEAT a `number` and optional
  `flags`. A cell not listed is the aisle.
- **Validation** (`LayoutValidator.vehicle`): one deck `L`, or `L` and `U`;
  every cell inside its grid, one per place; every seat numbered with 1 to 4
  letters or digits, unique in the vehicle ignoring case, across decks; only a
  seat has a number or flags; at least 1 and at most 120 seats. A vehicle
  document has no `gates` or `sections`, a venue document no `vehicle`, and a
  layout's map always matches its kind (`requireContentFits`, on create, draft,
  save and submit: 400 `content.vehicle`). Every problem is keyed like the
  venue ones (`content.vehicle.decks[0].cells[3].number`).
- **No venue:** `venueId` is refused on a VEHICLE create and on its copy (400
  `venueId`); a VENUE layout must still name one (now checked in the service,
  not by `@NotNull`). The database CHECK from V28 holds the same rule.
- **Seat keys** are `<deck>:<number>`, the number as typed (`L:12`, `U:3A`).
  The counts: decks as `sectionCount`, every seat in `seatCount`, and the seats
  that can be sold (not CREW) in `totalCapacity`.
- **booking-service** reads the vehicle into one `SectionType.DECK` section per
  deck (`SeatingMap.Section.ofDeck`): its seats by number, each with its grid
  row and column, capacity = seats less crew. A plan sells a deck with a
  `SECTION` block (BY_SEAT, or BY_COUNT for free seating) or a `SEATS` block
  (`L:1`, any letter case); ROWS and UNITS are refused, a crew seat is never
  sold.
- **Together means neighbouring columns in one grid row.** `SeatingSale.rows`
  splits a deck into runs at every gap: the aisle, a door, a crew seat. Best
  available then seats a group in one run, as for venues. `nearby` sorts by the
  grid (row, then the same run, then the column; `SeatAllocator.Stock.grid`).
- **The ticket prints the label kept at the sale** (`booking_items.seat_label`,
  V45): "Seat 12", "Upper deck, Seat 12" on a two-deck vehicle, "Any seat" when
  sold by count (`SeatingMap.placeLabel`). A vehicle key has a unit key's shape
  (`VIP:T4`), and whether the bus has two decks is known only from the map, so
  the label is stored rather than worked out again. `BookingItem.placeText`
  prints it, so every surface (ticket page, emails, WhatsApp captions, scan and
  guest list `seatLabel`) reads "Seat 12". Vehicles have no gates, so the gate
  check (TIC-44) never applies.
- **Not built:** the licensed-seat rule (TIC-77), several fares for one seat
  (portal ask A5), trips and stops (epic U). A bus is sold as an event or a
  series date until then.
- **Deploy order:** booking-service, then event-service. An older
  booking-service reads a vehicle map as having no sections, so a plan on it is
  refused, never sold wrong; an older event-service refuses VEHICLE. V45 is one
  nullable column. Rollback is clean while no vehicle ticket is sold; after one
  is, the old image prints it "Section L, 12".
- Pinned by `VehicleLayoutTest`, `SeatingLayoutServiceTest`,
  `SeatingLayoutApiPostgresIT` (event-service), `VehicleSeatingTest` and
  `VehicleBookingPostgresIT` (booking-service).

## Ticket types on a seating plan count the plan (seat-service, booking-service, TIC-38)

**A ticket type (seat category) that a seating plan sells shows the plan's
places, not the number typed when it was created.** That holds everywhere
seat-service counts seats: the listing, `GET /seat-categories/by-events` (so
event-service's `priceFrom` and `soldOut` follow), the edit answers and
analytics. Existing apps keep working with no change. Owner's go (2026-12-01).

- **booking-service answers** `GET /bookings/internal/categories/seating?categoryIds=`
  (`SeatingCategoryInternalController`, internal trio: token in the controller,
  the `/bookings/internal/**` GET permitAll, gateway `booking-internal-deny`;
  not behind the seating switch). It returns `{categoryId, places, taken}` for
  each ticket type a plan sells, and a type no plan sells is absent.
  - `places` is the sum of its blocks' `place_count`.
  - `taken` is its `seating_claims` rows (HELD, SOLD, BLOCKED) plus its count
    stock `sold + held`, capped at `places`.
  - Three grouped queries (`SeatingPlanBlockRepository`), never one per
    category. At most 1000 ids (400).
- **seat-service:** `availableSeats` = places − taken for a type on a plan;
  every other type is unchanged (`liveAvailableSeats`). Analytics also sets
  `totalSeats`, the seat counts, and potential and projected revenue from the
  plan (`SeatCategoryAnalyticsService.followPlan`). The plan question is asked
  after the read transaction, beside the active counts.
- **No answer = as before.** If booking-service can't answer the plan question,
  every type counts as it always did (active counts, else the stored mirror).
  Display only: a booking claims its own stock.
- **Deleting a type a plan sells is refused**: 409, `data.errorCode`
  `CATEGORY_ON_SEATING_PLAN`, "'VIP' is sold on the event's seating plan.
  Remove it from the seating plan first." (`requireNotOnSeatingPlan`, after the
  active-bookings check). It fails closed: no answer is a 503. It is a second
  remote call inside `deleteCategory`'s transaction, which already held one on
  purpose (see "No remote call while a transaction is open").
  `ConflictException` now takes an optional error code, rendered as
  `data.errorCode`; without one, `data` stays null as before.
- **Not done, deliberately:**
  - hiding exact counts on `/seat-categories` for plan events (a platform-wide
    decision);
  - reworking `totalSeats` entry for plan events;
  - selling a plan type from `category_inventory`: a plan event sells from the
    plan (TIC-40, "Booking on a seating plan").
  - The internal `GET /seat-categories/{id}` that booking-service reads still
    carries the typed `totalSeats`: booking never sells a plan type by
    category.
- **Deploy order:** booking-service, then seat-service. No migration. A
  seat-service ahead of booking-service gets a 404 on the plan question:
  listings count as before, and a category delete is a 503 until
  booking-service is updated.
- Pinned by `SeatingPlanPostgresIT` (the endpoint and the counts),
  `SeatingPlanServiceTest`, `SeatCategoryServiceTest`,
  `SeatCategoryAnalyticsServiceTest` and `GlobalExceptionHandlerTest`.

## Booking on a seating plan (booking-service V41, TIC-40, TIC-39)

**`POST /bookings` on an event whose seating plan is PUBLISHED sells from the
plan: each ticket gets a place on it, best available, optionally in a named
section (`seats[i].sectionCode`), or on the exact seat or unit it names
(`seats[i].seatKey`).** Owner's go 2026-12-01. No switch of
its own: `bookings.seating.enabled=false` makes a plan event 409
`SEATED_EVENT` as before. No production event has a plan.

- **Two phases.** `SeatingSale.forSale`, with no transaction open, reads the
  plan and its approved map (cached) and refuses what the plan can't sell:
  400 `NOT_ON_SEATING_PLAN` (a ticket type with no block), 400
  `SECTION_NOT_ON_SALE` (a section not on the map, or not selling that type,
  or any section on an event with no plan), 409 `SEATING_PLAN_NOT_PUBLISHED`
  (a draft). In `persistBooking`, `lockForBooking` takes the event's seating
  lock shared (as every booking always did) and compares the plan with what
  was read: changed (edited, published, unpublished, appeared, gone) is 409
  `SEATING_PLAN_CHANGED`; the client sends the request again.
- **Lock order** (on top of `StockLedger`'s): the event's seating lock, then
  one advisory lock per ticket type (`SeatingPlanRepository.lockTicketType`,
  namespace "SEAT", keys ascending), then count stock rows (ascending block
  id) and claims. A sale takes the seating lock before a sales agent's lock; a
  confirm, release or resurrect takes it after the booking row. Nothing waits
  for a booking row while holding one of them.
- **The ticket-type lock replaces `category_inventory` for a plan event,**
  which never gets a counter row. Two bookings of one type pick seats one
  after the other (the unique claim is the backstop, never the mechanism), and
  price tiers, add-on limits and promo uses are counted exactly as under the
  category row (TIC-39; each pinned by `SeatedBookingPostgresIT`). A sales
  agent's cap and assigned numbers work unchanged.
- **Named seats** (`seatKey`, `N1:A:12` or `VIP:T4`, any letter case):
  checked in `forSale` against the map and the type's seat blocks
  (`canonicalKey`: a crew seat, another type's seat, a seat sold by count,
  outside the named section, or the same seat twice is 400
  `SEAT_NOT_ON_SALE`; on an event with no plan too), then taken first under
  the type lock. One already held, sold or kept off sale refuses the whole
  booking: 409 `SEAT_TAKEN`, `data.seatKey`, `data.seatKeys` (every one
  taken), `data.nearby` (up to five free seats of the type in that section:
  same row nearest first, then nearest rows; the request's own seats left
  out). A booking can mix named and best-available tickets.
- **Best available (`SeatAllocator`, pure):** tickets grouped by type and
  section, section groups first. Per group, in plan order: one block that
  seats the group together (a count block with room, or one row with that many
  free places side by side; a units section is one row); else one block with
  room, its first free places; else spread across blocks; else 409
  `SECTION_SOLD_OUT` / `TICKET_TYPE_SOLD_OUT` (`data.categoryId`,
  `data.sectionCode`). "Side by side" is among the row's sellable seats, so a
  removed or crew seat between two free ones doesn't separate them. First fit
  from the front, not centre-out.
- **Stock.** A seat or unit is a `seating_claims` row: HELD at the sale
  (`recordClaims`, after the tickets exist), SOLD at payment
  (`confirmHeld`, from `markConfirmed` when the booking was PENDING: confirm
  and box office alike), deleted on release. A count block's `held` / `sold`
  move the same way. `held_until` is left null: the booking's hold is the one
  clock.
- **The ticket** (V41): `booking_items.seating_block_id`, `seating_section`,
  `seat_key` (null when sold by count); `row_label` is the seat's row, the
  unit, or `GA`; `seat_number` stays the ticket's place in the request
  (numbering sorts by it). `BookingItem.placeText()` prints "Section N1, Row A,
  Seat 12" on the ticket page and email. Every booking item view (buyer's,
  organizer's, guest list, public) adds `seatKey`, `seatSection`, `seatLabel`,
  `NON_NULL`: absent on every category ticket, so their JSON is unchanged.
- **Every release puts the places back**: `StockLedger.release(booking,
  wasConfirmed)` sends seated tickets to `SeatingSale.release`; `wasConfirmed`
  is the status BEFORE the cancellation (expiry and customer cancel false;
  admin reverse, cash void and postponement refund true; event cancellation
  `paid`). A count block needs it to know `held` from `sold`. A seated booking
  released with no `SeatingSale` throws rather than leave its seats taken.
- **Resurrect (H2)** takes the same seats back as SOLD (`reclaimSold`) only
  when every one is still free and still in its block, and every count block
  has room; else 409, nothing taken. A seat removed from the map by a later
  layout version is not caught (residual).
- **Known, stated:** price-tier reminders treat a plan type as on sale (they
  read `category_inventory`, which a plan type never has); a sale reads every
  claim of the candidate blocks and builds their seat keys from the map, which
  is fine for a theatre and worth measuring before a 60,000-seat stadium.
- **Deploy:** booking-service alone. V41 is three nullable columns and a CHECK
  on `booking_items`. Rollback is clean while no seated booking exists (the
  old image ignores the columns and refuses a plan event `SEATED_EVENT`
  again). After one exists, the old image's releases skip its seats (they
  stay claimed) until the new image is back.
- Pinned by `SeatAllocatorTest`, `StockLedgerTest` and
  `SeatedBookingPostgresIT` (best available, by section, refusals, every
  release, resurrect, races that never sell a place twice, tiers, add-ons,
  promo codes, numbers).

## Keeping single seats off sale (booking-service V49, TIC-7)

**The event's organizer, SUPER_ADMIN or PRODUCT_MANAGER keeps seats or units
off sale with `POST /seating-plans/events/{eventId}/holds` (`seatKeys`, a
required `reason`) and puts them back with `POST .../holds/release`; `GET
.../holds` lists them, `GET .../holds/history` the record.** Owner's go
2026-12-03, brought forward from the bus launch for the Foundry portal's 3D
map. A kept-off-sale seat is a BLOCKED `seating_claims` row (V38), which a
sale already treats as taken and the public availability shows as
`unavailable`.

- **Never through the plan.** Works on a draft or published plan, with sales
  or without; the plan and its `revision` never change. A plan save already
  refuses to drop a place that is kept off sale.
- **Seats: only places sold by seat**: a key the plan sells in a BY_SEAT block
  (any letter case, stored as the map spells it). A count block, a crew seat, a
  seat in no block or an unknown section is 400 `SEAT_NOT_ON_PLAN`
  (`data.seatKeys` = key to reason).
- **Count blocks (step 2, same PR): a number, not seats.**
  `PUT /seating-plans/events/{eventId}/holds/blocks/{blockId}` with `places`
  (the new total, 0 or more; 0 puts them all back) and a `reason` (required
  above 0) sets `seating_count_stock.blocked`. **Every reading of a count
  block's free places subtracts it** (`SeatingCountStock.free()`: the sale,
  the public availability, TIC-38's per-type counts, the plan's places taken),
  and every guarded count statement checks `sold + held + blocked + n <=
  capacity`; the CHECK `chk_seating_count_stock_fits` says the same. A new
  count statement must include `blocked` too. Too many for what is sold and
  held is 409 `NOT_ENOUGH_PLACES` (`data.mostYouCanKeep`); a block that isn't
  the plan's or isn't sold by count is 404 `BLOCK_NOT_FOUND`. A plan save
  can't shrink the block below sold + held + kept off sale. Recorded as `SET`
  (with `places`) in `seating_hold_events`, `placeKey` = the section code.
- **All or nothing**: a seat held for a buyer or sold is 409 `SEAT_TAKEN`
  (`data.seatKeys`) and nothing changes. A seat already kept off sale is left
  as it was, reason unchanged (`alreadyHeld`). Release touches only BLOCKED
  claims; anything else is listed in `notHeld` and left alone, so a sold seat
  is never released.
- **Locks, the sale's order** (`SeatHoldService`): the map read first, with no
  transaction; then the event's seating lock (shared), the plan re-read (a
  changed plan is 409 `SEATING_PLAN_CHANGED`), then the ticket types' locks,
  ascending. A hold and a booking of one seat queue; `uq_seating_claims_place`
  is the backstop.
- **The record**: `seating_claims.hold_reason` / `held_by` on the claim, and
  every hold and release in `seating_hold_events` (append-only: immutable
  entity, save-and-read repository, trigger). An organizer sees `heldBy`
  "You" for their own and "InnBucks" for staff's; staff see the account.
- **Release is a POST**, not DELETE with a body, which some proxies drop.
- **A reason is read up to 1,000 characters, then cleaned and cut to 200**
  (2026-12-25), so cleaning one costs the same whatever was sent. A new cleaner of
  typed text cuts first, then strips.
- **Holds are the event's own**: a series' copy and apply-to-dates never copy
  them (a date's count stock opens with nothing kept off sale).
- No gateway change (`booking-seating-plans-route` covers it). Off with the
  seating switch like every plan endpoint.
- **Deploy:** booking-service alone. V49 adds two nullable columns to claims,
  `blocked` (default 0) and three nullable columns to count stock, rewrites
  the count CHECK, and adds a table. **Rollback caveat:** the previous image
  ignores `blocked`, so a count block's kept-off-sale places would sell again
  (BLOCKED seat claims keep blocking); set them to 0 before rolling back.
- Pinned by `SeatHoldPostgresIT` (holds on a plan with sales, refusals, release,
  the record, who, a hold racing a booking) and `SeatHoldServiceTest`.

## The public seat map and availability (booking-service, TIC-41)

**Two public, unauthenticated reads let a buyer app draw the seating plan and
show what is left:** `GET /seating-plans/events/{eventId}/public` and
`GET /seating-plans/events/{eventId}/availability` (`SeatingPublicView`).
Owner's go 2026-12-01.

- **`/public`**: the published plan as buyers see it. Each block gives its
  section, ticket type (name best-effort from seat-service), `kind`,
  `sellMode` and `places`. The response also carries `layoutVersionId` and
  `mapPath`. The map itself is event-service's public, immutable
  `GET /seating-layouts/approved/{versionId}`; it is never copied here.
  `Cache-Control: public, max-age=60`.
- **`/availability`**: per block a `level` (`AVAILABLE`, `FEW_LEFT`,
  `SOLD_OUT`, `NOT_ON_SALE`), the type's `currentPrice` and `priceTierName`
  (seat-service's listing; absent when it can't be asked), and for BY_SEAT
  blocks the taken places only (`held`, `sold`, `unavailable` = BLOCKED);
  every other seat is free. A count block gets a level and no count: exact
  counts stay on the organizer's `GET /seating-plans/events/{id}`.
  `pollSeconds` (10) and `Cache-Control: public, max-age=5`, so Cloudflare
  absorbs the polling.
- **FEW_LEFT** = at most 10 places left, or a tenth of the block or less
  (`SeatingPublicView.level`). **NOT_ON_SALE** = the event's sales status is
  anything but `ON_SALE`, or seat-service no longer lists the block's type.
- **Nothing leaks a draft.** event-service's sales window is asked first:
  `NOT_PUBLISHED`/`NOT_FOUND`, a plan that isn't PUBLISHED, and
  `bookings.seating.enabled=false` are all the same 404 "Seating plan not
  found"; no answer from event-service is a 503, never the plan. Remote calls
  first, then short reads; no transaction.
- **Security and edge:** `SecurityConfig` permits exactly those two GET shapes;
  every other `/seating-plans/**` path stays authenticated. Gateway
  `booking-seating-public-route` (GET, the two paths, IP-keyed
  `SEATING_PUBLIC_RATE_LIMIT_*` 10/s burst 50) sits ahead of the bearer-keyed
  `booking-seating-plans-route` (`GatewayRouteTableTest`).
- **Not built:** image sizes (TIC-2), per-stretch state and exact seats left
  on trips (epic U). seat-service's public `availableSeats` keeps its
  exact count (an existing field, unchanged).
- Pinned by `SeatingPublicViewTest` and `SeatedBookingPostgresIT`.

## `seatingMap` on event lists and the event page (event-service, booking-service, TIC-45)

**Every event list and `GET /events/{id}` carry `seatingMap`: the approved
map version an event sells on, when its seating plan is PUBLISHED.** It is
absent otherwise (NON_NULL), so a buyer app can show "Pick your seat" without
calling the public seat map for every card. Owner's go, 2026-12-01, trimmed
from TIC-45:
- `seriesId` and the next dates had already shipped (TIC-72, TIC-73).
- `queue` waits for TIC-52 and `kind` waits for trips. Neither is added as an
  always-null field.

- **Read, not stamped.** event-service asks booking-service
  `GET /bookings/internal/seating-plans/published?eventIds=` (at most 100).
  - It is an internal endpoint, covered by the trio: the token check in
    `SeatingPlanInternalController`, the `/bookings/internal/**` GET
    permitAll, and `booking-internal-deny`.
  - The answer is empty while `bookings.seating.enabled=false`, because the
    public seat map is then a 404.
  - It is asked on every list page and event page, in
    `SeatingPlanGateway.publishedMaps`, like the live ticket counts.
  - Why a read and not a stamp pushed on publish: every path that publishes a
    plan (publish, a series' dates, the generator's copy, apply-to-dates)
    would have to send the stamp, and one forgotten path leaves the flag wrong
    for good. A read cannot drift.
- **Best-effort and cached** (`published-seating-maps`, 30s, per event). "No plan" is
  cached too; a failure never is. An event booking-service could not be asked
  about has no `seatingMap`, and the page still serves.
  - **Display only:** never decide anything on it. A booking asks
    booking-service itself.
- **Deploy:** either order. An event-service ahead of booking-service gets a
  404 and simply shows no `seatingMap`.

## Seat and gate on every ticket (booking-service V42, TIC-43)

**A ticket sold on a seating plan says where it sits and which gates serve
its section, on every surface that shows the ticket.** Owner's go, 2026-12-01.
Trip details (departure, boarding and drop-off points) wait for the bus epic
(U).

- **The gates are copied onto the ticket at the sale**
  (`booking_items.seating_gates`, V42), like `seating_section`: a JSON array of
  `{code, name}` from the approved map (each section's `gates`, named from the
  map's gate list).
  - Written once, never changed, so a ticket keeps saying what it said when it
    was sold.
  - TIC-44's gate check reads it without a map read.
  - NULL when the map gives the section no gate, and on every category ticket
    (CHECK `chk_booking_items_seating_gates`).
- **In words**, `BookingItem.gateText()`: the gates' names joined by " or ", a
  gate with no name as "gate G3".
- **Where it shows:**
  - the ticket page and the HTML email: an "Enter by …" line under the place;
  - the purchaser's receipt: a `Seats:` line, each place with its gates in
    brackets;
  - the guest's email: "Your seat:" and "Enter by:";
  - both WhatsApp QR captions (`placeCaption`);
  - the bookings CSV: `seats`, appended LAST, so positional parsers keep
    working;
  - the API views: `seatGates` and `gateLabel` on every booking item view and
    the guest list, and `seatLabel`, `seatKey`, `seatSection`, `seatGates`,
    `gateLabel` on the scan answer (ALLOWED and ALREADY_REDEEMED) and the gate
    lookup's tickets.
- **The caption is kept short**, because a template variable WhatsApp refuses
  loses the QR itself. Past `PLACE_CAPTION_MAX` (90) the gates go; past it
  again only the seat key stays. Every part goes through `singleLine`.
- **Nothing changes for an event without a plan**: every new field is absent
  (`NON_NULL` / `NON_EMPTY`), the CSV's new column is empty, and captions and
  emails read as before.
- **Deploy:** booking-service alone. V42 adds one nullable column and a CHECK.
  Rollback is clean: the previous image ignores the column.

## Gate check at scan (booking-service V43, TIC-44)

**A scanner may send the gate it stands at (`gateCode` on `POST
/tickets/scan`). A seated ticket whose section that gate doesn't serve is
`WRONG_GATE`, NOT redeemed, and the answer names the seat and the right gates
(`seatLabel`, `seatGates`, `gateLabel`).** Owner's go, 2026-12-01.

- **Checked against the gates copied onto the ticket at the sale** (V42,
  TIC-43), never the live map, so no map is read at the gate.
- **`TicketScanService.wrongGate` is the one rule**, used by both scan paths
  (organizer, and Super app scanner). It runs after every authorization and
  event-day check, so it reveals nothing to a scanner who may not act on the
  ticket. It runs before the claim, which is irreversible.
- **It stays out**, so the scan goes on exactly as before, when:
  - no gate is sent, or the gate is blank;
  - the ticket has no seating plan;
  - the map gave its section no gate;
  - the ticket was already scanned. That holder hears `ALREADY_REDEEMED`
    from the claim, rather than being sent to another gate to hear it there.
- Codes compare in any letter case.
- **Audited** as `scan_attempts.outcome = WRONG_GATE`. V43 rewrites
  `chk_outcome`, as V23 and V30 did. `TicketScanServiceAuditIT` now writes
  every `Outcome` value, so a new one without a migration fails the build.
- **Not built, deliberately:** "a ticket in a closed section is let in and
  flagged". Nothing can close a section that has sold places: TIC-36's plan
  rules refuse it. The gate code is also not stored on each attempt; per-gate
  entry counts belong to live entry (TIC-57).
- **Rollback caveat:** once a `WRONG_GATE` row exists, an image without the
  enum value cannot read it, and any scan report covering it is a 500 (as for
  `WRONG_EVENT`).
- **Deploy:** booking-service alone. V43 is a CHECK rewrite on
  `scan_attempts` (`lock_timeout` 10s).

## Ticket sales open at a scheduled time, and every booking asks first (event-service V15)

**An organizer can set `salesStartDateTime` on an event: the event is listed
from publication but sells nothing before then. `POST /bookings` asks
event-service, live, whether the event is on sale before it reads a category
or holds a ticket** (`GET /events/internal/sales-window`, X-Internal-Token,
covered by the `/events/internal/*` permitAll and `event-internal-deny`).

- **One rule, one place:** `SalesStatus.of` (event-service). Draft, rejected
  or deleted = `NOT_PUBLISHED`; at or after the event's END = `ENDED`; before
  the sales start = `NOT_YET_ON_SALE`; else `ON_SALE`. Door sales keep working
  until the end. Every event response carries `salesStartDateTime` (market
  offset) and `salesStatus`, worked out per request, never cached (the page
  cache holds the time, `EventSnapshot.toDto` recomputes the status).
- **Input is market-local** like the event's own times (`MarketTimeZone.toUtc`).
  It must be before the end (400 "Ticket sales must open before the event
  ends."); it may be in the past or after the start. On `PUT /events/{id}` an
  ABSENT key leaves it and an explicit `null` clears it
  (`UpdateEventRequestDTO.isSalesStartDateTimeSent`, set only by Jackson).
- **The internal endpoint always answers 200 with a status**, `NOT_FOUND` for
  an unknown event, so booking's Feign fallback (null data) only ever means
  "could not ask".
- **booking-service refuses, and fails CLOSED** (`BookingService.requireOnSale`):
  `NOT_PUBLISHED`/`NOT_FOUND` = the same 404 `EVENT_NOT_FOUND` (a draft's
  existence never leaks), `NOT_YET_ON_SALE` = 409 `SALES_NOT_STARTED` (the time
  in words and as `data.salesStartDateTime`), `ENDED` = 409 `EVENT_ENDED`, a
  status this build does not know = 409 `EVENT_NOT_ON_SALE`, and no answer =
  503 `TRY_AGAIN`. Before this, a booking proceeded when event-service was down
  with no organizer stamped (unscannable, missing from reports), and a draft's
  or a past event's tickets could be bought. Counted on
  `booking.create.event_refused{reason}` (all at 0).
- **The organizer stamped on a new booking comes from the same answer**; the
  old best-effort `getEventInternal` lookup at create is gone. Never cache the
  sales window: it decides a sale.
- **Deploy event-service BEFORE booking-service.** A booking-service that asks an
  event-service without the endpoint gets the fallback, and every booking is a
  503 until event-service is updated. Rollback order is the reverse.
- **Tests:** a hand-built `BookingService` that creates bookings needs an event
  client that answers (`testsupport/OnSaleEvents`); `BookingStockPostgresTestBase`
  says every event is on sale unless a test stubs otherwise. Gate scanning does
  not read the sales window.
- event-service's unreadable request body (a malformed date) is now 400 "A date
  or time in the request is not valid. Send it like 2026-11-14T10:00:00."
  (`GlobalExceptionHandler.handleUnreadable`); it was a 500 through the
  `RuntimeException` catch-all.

## Ticket sales close at a scheduled time (event-service V22, booking-service, payment-service)

**An organizer can set `salesEndDateTime`: from then the event is still listed
but sells nothing (`salesStatus: SALES_CLOSED`), on every channel (app, website,
box office, sales agents).** Owner's go and the FE sign-off (2026-11-10):
enforced in the backend; the customer apps need no change beyond showing the
new status and the 409.

- **The rule is `SalesStatus.of`**, one step added: NOT_PUBLISHED, then ENDED
  (the event's end still wins), then SALES_PAUSED (TIC-37, section above),
  then SALES_CLOSED (now ≥ the sales end), then
  NOT_YET_ON_SALE, else ON_SALE. Market-local in (`MarketTimeZone.toUtc`), UTC
  stored (`events.sales_end_at`), null = sell until the event ends.
  `EventService.requireSalesWindow` refuses (400) a sales start at or after the
  end, a sales end at or before the sales start, and a sales end after the
  event's end, all against the MERGED values on update (so moving the event's
  end before a stored sales end is refused). The sales end may be in the past
  (close sales now). On `PUT`, absent = unchanged, explicit `null` = cleared
  (`salesEndDateTimeSent`).
- **The organizer list filters on it in SQL** (`GET /events/my?salesStatus=`,
  `EventRepository.findByTenantUserUuidAndSalesStatus`): the same rule written
  in JPQL, so every page is filtered. **Change `SalesStatus.of` and that query
  together**; `EventSalesWindowPostgresIT` compares them for every status.
  **Keep it flat: one branch per status, never nested brackets.** Spring Data
  parses every `@Query` with its own ANTLR grammar at startup, and the nested
  form allocated about 900 MiB doing so. That grew the heap to its maximum and
  production's event-service was OOMKilled at 640Mi and at 768Mi
  (2026-11-12). Every event read failed for about 80 minutes, until the old
  build was put back. `RepositoryQueryParseCostTest` fails the build on any
  `@Query` there that costs more than 400 MiB to parse.
- **Who moved the window is on record** (`event_sales_window_changes`, V22):
  one CREATED row when an event is created with a sales start or end, one
  CHANGED row per update that moves either, old and new of both, in the same
  transaction. Append-only like seat-service's price history (no FK on
  `event_id`, `@Immutable`, a trigger refusing UPDATE/DELETE). Read at
  `GET /events/{id}/sales-window/history` (owner or platform staff, else the
  same 404; `authenticated()` before the `GET /events/**` permitAll). **An
  organizer never learns which staff account changed their event**: a staff
  change reads `changedBy: "InnBucks"` for them.
- **booking-service refuses a booking with 409 `SALES_CLOSED`** ("Ticket sales
  for this event have closed.", `data.salesEndDateTime`), box office and agents
  included (same create path). An older booking-service already refuses it as
  the unknown status (409 `EVENT_NOT_ON_SALE`), so event-service can deploy first.
- **Extend-hold asks too**: payment-service calls it before minting every
  instrument, so a payment cannot START after the cut-off (409 `SALES_CLOSED`,
  or `EVENT_ENDED`, which payment-service shows in words instead of "Your
  booking has expired"). The question runs with no transaction open, then the
  locked phase. **It fails OPEN** when event-service cannot answer (WARN,
  counted): the booking was admitted while on sale, the most that slips is a
  payment started within one hold of the cut-off during an outage, and failing
  closed would stop every payment whenever event-service blips. **A payment
  started before the cut-off is honoured**: confirm never reads the window.
- **No scheduled job, nothing cached**: every read works the status out.
  Price-tier reminders skip an event whose sales have closed.
- **Deploy order:** event-service, booking-service, payment-service. V22 is a
  nullable column plus a new table.

## Event terms and booking questions (event-service V16, booking-service V32)

**An organizer can give an event terms and conditions (versioned) and up to 20
questions answered per ticket at checkout. `POST /bookings` checks both against
the event LIVE, through the same sales-window answer, before anything is held;
the answers are stored encrypted and deleted 90 days after the event ends.**

- **Terms are versioned and append-only** (`event_terms_versions`,
  `EventTermsAndQuestions`). Different text = the next version, the same text =
  nothing, blank or `null` = `events.terms_version` cleared and no version
  deleted. A number is never reused (`maxVersion + 1`), so "version 2" always
  means one text. `GET /events/{id}/terms/{version}` reads any version with the
  event's own visibility. Plain text, HTML stripped LINE BY LINE so line breaks
  survive (`cleanTerms`).
- **The buyer must accept the CURRENT version** (`BookingAnswers`): missing =
  400 `TERMS_NOT_ACCEPTED`, stale = 409 `TERMS_CHANGED`, both with
  `data.termsVersion`. The booking stores `terms_version` + `terms_accepted_at`
  (insert-only): the consent record, never deleted.
- **Up to 20 questions** (owner, 2026-12-11; was 10). booking-service already
  accepted 20 answers per ticket, and the gateway's 2 MiB JSON limit is sized
  for 20 tickets of 20 answers, so only event-service's `MAX_QUESTIONS` moved.
- **Questions are replaced as a whole** (`PUT /events/{id}/booking-questions`,
  owner or SUPER_ADMIN): a kept question keeps its `id`, one left out is
  deleted, every problem is named by its place (400 `Validation failed`,
  `FieldErrorsException`). Types TEXT/NUMBER/DATE/CHOICE/CHECKBOX; a required
  CHECKBOX means ticked. `categoryIds` limits a question to some ticket
  categories. `options` and `category_ids` are JSON arrays in TEXT columns
  (`JsonStringListConverter`). The question rules exist twice, on purpose:
  `EventTermsAndQuestions` (what may be asked) and `BookingAnswers` (what an
  answer may be); change them together.
- **Each answer is stored with the question's label and type as they were**,
  so renaming or removing a question never rewrites a booking. Unknown question,
  wrong category, twice, missing, malformed: one 400 `ANSWERS_INVALID` with
  `data.answers` = `seats[i].<questionId>` → message.
- **Answers are AES-GCM-256 at rest** (`booking_items.answers`,
  `BookingAnswersCipher`, `v1:` prefix). The key `BOOKING_ANSWERS_KEY` (Base64 of
  32 bytes) is boot-required under a deployment profile (`ProductionSecretsGuard`);
  dev/test get a throwaway key per process. **Add it to the cell Secret BEFORE
  deploying** (without it the new pod never starts and the rollout stalls on
  the old one). **Never rotate it without re-encrypting the rows.** An answer
  that cannot be opened reads as none (logged without content): a booking read
  never fails over its answers.
- **Who sees answers:** the buyer's own reads (create answer, `/bookings/my`,
  `GET /bookings/{id}`, `/confirmation/{n}`), the organizer's and staff's reads
  of those, and the guest list. **Never** a public view, the S2S read
  (`getBookingForService`), a confirm/cancel/reverse answer, a scan, a message
  or a log line. `BookingItemDTO.answers` is `NON_NULL` so those views carry no
  key; `toDTO(booking, staffView, withAnswers)` is the switch.
- **Deleted 90 days after the event's LIVE end** (`BookingAnswersRetentionJob`,
  daily under ShedLock, `BOOKING_ANSWERS_RETENTION` / `_CRON`). The booking stores
  `answers_purge_after` (end + 90 d as known at booking); before deleting, the job
  re-reads the sales window: moved later = rescheduled, NOT_FOUND = deleted by
  the stored date, unreachable = skipped (a day late beats deleting a postponed
  event's answers). The read runs with no transaction open; the deletes are one
  short transaction per event, stamping `answers_purged_at`. The columns are
  insert-only for JPA, so a stale entity save cannot write deleted answers back.
- **Report:** `GET /event-organizer/reports/booking-questions?eventId=` (CONFIRMED
  tickets): CHOICE counts per option, CHECKBOX yes/no, TEXT/NUMBER/DATE answered
  only, plus bookings per accepted terms version and `answersDeleted`.
- **Deploy:** event-service before booking-service, as for V15; and the
  `BOOKING_ANSWERS_KEY` Secret entry before booking-service.

## Add-ons per ticket category (seat-service V12, booking-service V33)

**An organizer gives a seat category up to 10 add-ons (`PUT /seat-categories/{id}/add-ons`,
e.g. "Parking pass" 5.00); a buyer picks them per ticket (`seats[i].addOnIds`).
One of each per ticket, and an optional limit that can never exceed the
category's tickets: 100 VIP tickets may carry 50 parking passes, never 200.**

- **Terms live in seat-service** (`seat_category_add_ons`, FK ON DELETE CASCADE,
  CHECKs price ≥ 0 and limit > 0). The PUT replaces the whole list: a kept
  add-on is sent with its `id` (its sales stay counted against its limit), one
  left out is deleted, and its sold tickets keep the name and price they were
  bought at. `CategoryAddOns` holds the rules and messages.
- **The limit ≤ the category's tickets is checked at the PUT only**, because a
  category's `totalSeats` cannot be edited after creation today. **A change that
  makes capacity editable must refuse lowering it below the largest add-on
  limit**, or the rule silently stops holding.
- **What was bought is stored on the ticket**: `booking_items.add_ons` is a JSON
  array of `{addOnId, name, price}` (`BookingAddOnsConverter`, insert-only),
  never a join table — every booking read path renders it with no extra query,
  so the `LazyAssociationsPostgresIT` statement counts are unchanged.
  `bookings.add_ons_amount` is their total (NULL when none).
- **The limit is exact because it is counted after the stock lock**, like price
  tiers: `persistBooking` claims the categories' `category_inventory` rows, then
  counts the limited add-ons on tickets of non-CANCELLED bookings
  (`countActiveAddOnsByCategories`, a native `jsonb_array_elements` over
  `add_ons::jsonb`), and refuses past the limit (409 `ADD_ON_SOLD_OUT`,
  `data.addOnId`, `data.remaining`). Every booking, cancellation and expiry of
  the category takes that row lock first. **Never move the count before the
  claim, and never cache it.** A cancelled or expired booking frees its add-ons;
  a resurrected one (H2) keeps them, so a limit can end up exceeded by that
  booking: the buyer paid. Add-ons with no limit are never counted.
- **A choice that is not the ticket's own category's add-on, or the same add-on
  twice on one ticket**, is 400 `ADD_ONS_INVALID` with `data.addOns` keyed
  `seats[i].<addOnId>`, before anything is held (`BookingAddOns.resolve`).
- **Money:** add-ons are charged at their listed price — no price tier, no
  promo code (a promo code discounts tickets only). `priceAtBooking` stays the
  ticket alone; `totalAmount` includes add-ons. So the revenue summary,
  per-event report, CSV and invoicing (all on `totalAmount`) include add-on
  revenue, and the per-category report and seat analytics (on
  `priceAtBooking`) do not. `GET /event-organizer/reports/add-ons` is the rest:
  summary net = per-category ticket revenue + add-on revenue.
- **Display counts** reach seat-service through
  `GET /bookings/internal/categories/add-on-counts` (the internal trio: token in
  the controller, the `/bookings/internal/**` permitAll, gateway
  `booking-internal-deny`). Unreachable = `sold`/`remaining` null and never
  sold out on screen; the booking still enforces the limit.
- **Where add-ons show:** the buyer's and organizer's booking reads, the guest
  list, the ticket page ("With Parking pass"), the receipt email's "Add-ons:"
  line, the scan answer (`addOns`, names only, on ALLOWED and
  ALREADY_REDEEMED), and each ticket's WhatsApp QR caption, buyer's and guest's
  (`, with Parking pass, Meal voucher`, that ticket's own). The caption counts
  them instead (`, with 4 add-ons`) past 100 characters
  (`TicketDeliveryService.ADD_ONS_CAPTION_MAX`), and each name goes through
  `singleLine`: the caption is a template variable, and a line break, a run of
  spaces or a length WhatsApp refuses loses the QR itself. They are not
  redeemed separately at the gate.
- **Deploy seat-service and booking-service together, either order, and set no
  add-ons until both run the new build.** A new booking-service beside an old
  seat-service sees no add-ons on any category, so an `addOnIds` choice is 400;
  clients only offer what the category list shows, so before anyone sets an
  add-on nothing sends one.

## Fare types: child, concession, disability, infant on a lap (seat-service V13, event-service V31, booking-service V46, TIC-75)

**A seat category can offer up to four fares besides its standard price
(`PUT /seat-categories/{id}/fares`, organizer or SUPER_ADMIN): CHILD,
CONCESSION, DISABILITY (each FIXED amount or PERCENT of the price) and INFANT
(an infant on a lap). A buyer picks one per ticket (`seats[i].fareType`).**
Owner decisions (2026-12-02): an infant on a lap is never charged; the child
and infant age limits are set per organizer; discounts apply tier, then fare,
then promo code.

- **Terms live in seat-service** (`seat_category_fares`, one row per type per
  category, `chk_fare_price`). The PUT replaces the list; a kept type is updated
  in place. FIXED must be above 0 and below the category's price; PERCENT is 1
  to 99; INFANT has no price fields. Every change is on the price record
  (`FARES_CHANGED`, `faresBefore`/`faresAfter`). The listing, the capacity read
  booking-service uses and the series copy all carry `fares` (each with
  its `currentPrice`, worked out from the category's current price).
- **The pricing rule exists twice, on purpose**: seat-service
  `CategoryFares.priceOf` (display) and booking-service `TicketFares.priceOf`
  (what is charged). FIXED = min(amount, price after tier); PERCENT = share of
  the price after tier, HALF_UP to the cent, never below 0.01; INFANT 0.00.
  Change them together.
- **A child's ticket takes its place in the price tier** like any ticket (the
  tier's quantity and per-buyer cap count it), then the fare is applied to the
  tier's price, then a promo code. `priceAtBooking` is what was paid.
- **An infant on a lap takes no place** (`booking_items.takes_place` false,
  V46, CHECK `chk_booking_items_fare`): no category stock claim, no seat on a
  plan (no `sectionCode`/`seatKey`), no add-ons, no tier, no promo, no bib
  number, and it is left out of every count of places: `StockLedger.release`,
  the resurrect claim, the agent cap, event-service's availability
  (`Booking.placeCount()`), the active counts seat-service and event-service
  read, and number assignment. It IS a ticket with its own QR and is scanned
  like any other. **A new count of places must filter `takesPlace`.** Reports
  (`ticketsSold`, the CSV's ticket count) count every ticket, infants included.
- **At most one infant per other ticket in the booking** (400
  `INFANT_NEEDS_ADULT`, `data.infants`, `data.otherTickets`). A fare the
  category doesn't offer, or an unknown one, is 400 `FARES_INVALID` with
  `data.fares` keyed `seats[i].fareType`. Both before anything is held.
- **Recorded on the ticket** (`fare_type`, `fare_name` as the organizer wrote
  it, written once) and shown: `fareType`/`fareName` on every booking item view
  and the guest list, `fareName` on the scan answer and the gate lookup,
  `ticketTypeLabel()` "VIP, Child (Early bird)", an infant's place "On a lap",
  the WhatsApp caption (", Child"), and the bookings CSV's last column `fares`
  ("2 x Child; 1 x Infant on a lap").
- **Ages are per organizer, in event-service** (`organizer_fare_age_limits`,
  V31; `GET/PUT/DELETE /event-organizer/fare-age-limits`, gateway
  `event-organizer-fare-age-limits-route` before user-service's
  `/event-organizer/**`). Defaults infant 0 to 1, child 2 to 11; infant 0 to 4,
  child 2 to 17 and above the infant limit. Staff (SUPER_ADMIN,
  PRODUCT_MANAGER) name the organizer, who must own an event; PRODUCT_OFFICER
  reads. `GET /events/{id}` carries `fareAgeLimits`. **Shown, never checked**:
  nothing knows a passenger's age until passenger details exist (TIC-82).
- **Deploy order:** seat-service and event-service (either order), api-gateway,
  then booking-service. An older booking-service ignores `fareType` and charges
  the full price, so no organizer should set fares until booking-service runs
  the new build. All migrations are additive; rollback is clean until a fare
  ticket is sold (the old image then counts an infant as a place).
- Pinned by `CategoryFaresTest`, `FaresPostgresIT` (seat-service),
  `FareAgeLimitsServiceTest`, `FareAgeLimitsPostgresIT` (event-service),
  `GatewayRouteTableTest`, `TicketFaresTest`, `BookingFaresPostgresIT` and the
  fares CSV case in `OrganizerReportServiceTest` (booking-service).

## Selling tickets in ZWG (seat-service V14, event-service V36, TIC-180)

**An event sells in USD only, or also in ZWG: at InnBucks' official rate, or
at the organizer's own ZWG price per ticket type.** Owner decisions
(2026-12-16): Zimbabwean organizers price ZWG apart from the official rate
("USD 10 or ZiG 300"); no ZWG-only events in v1; own prices are one ZWG price
per ticket type, and everything else follows that ticket type's ratio, rounded
to whole ZiG; commission on ZWG sales is billed in ZWG; one official rate,
InnRewards' platform rate (InnRewards PR #305,
`GET /loyalty/internal/exchange-rates/{currency}`), never a tenant override.

- **The event's setting** (`events.zwg_pricing`, V36): null = USD only (every
  existing event), `OFFICIAL_RATE` or `OWN_PRICES`.
  `PUT /events/{id}/zwg-pricing` (`EventLifecycleService.setZwgPricing`), the
  organizer, SUPER_ADMIN or PRODUCT_MANAGER, any time before the event ends
  (409 cancelled or ended). A booking already made keeps its currency and
  price. Shown as `zwgPricing` (NON_NULL, so a USD-only event's JSON is
  unchanged), carried by the page cache (`EventSnapshot`) and the sales window
  booking-service reads live; a series template's setting is copied to dates
  made afterwards.
- **A ticket type's own ZWG price** (`seat_categories.zwg_price`, V14, > 0, at
  most 2 decimals): optional on create, else
  `PUT /seat-categories/{id}/zwg-price` (`null` removes it). Not on
  `PUT /seat-categories/{id}`, so an older console never removes it on a
  rename. Every change is on the price record as `ZWG_PRICE_CHANGED`
  (`old_price` / `new_price` hold ZWG amounts for that type). Shown as
  `zwgPrice` on the listing and booking-service's capacity read; copied onto
  series dates. The USD `price` never moves with it.
- **Charging in ZWG** is booking-service's (next section); the reports,
  cash-up, agents' totals, invoices and seat-service's analytics are split by
  currency (the section after it).
- **Deploy:** seat-service and event-service, either order. Both migrations
  are one nullable column and a CHECK; rollback is clean.
- Pinned by `ZwgPricePostgresIT`, `ZwgPriceRulesTest` (seat-service) and the
  `zwgPricing_*` cases in `EventLifecycleServiceTest`.

## Selling tickets in ZWG: booking-service (booking-service V50, TIC-180)

**A buyer pays for an event that sells in ZWG in ZWG (`currency` on
`POST /bookings` and `POST /bookings/box-office`), at the price the event's
setting gives: USD x InnBucks' official rate, or the organizer's own ZWG price
per ticket type. The currency, the rate and every amount are fixed on the
booking when the tickets are held.** Part 2 of TIC-180, on top of part 1
(event-service V36 `zwgPricing`, seat-service V14 `zwgPrice`, InnRewards #305's
rate). Owner decisions (2026-12-16): USD only, or USD and ZWG (official rate or
own prices), never ZWG only; own prices are one ZWG price per ticket type and
everything else follows that type's ratio, rounded to whole ZiG; official rate
= InnRewards' platform rate; refund in the currency paid; commission on ZWG
billed in ZWG (part 3, the next section).

- **The switch** `app.booking.zwg.enabled` (`BOOKINGS_ZWG_ENABLED`, default
  **true** since part 3 split every report by currency, committed true in
  `cell.zw.env`, so ON in production once part 3 ships; an event still sells
  in ZWG only when its organizer sets `zwgPricing`). Off, or no ZWG wiring (a
  hand-built `BookingService`): a ZWG request is 409 `CURRENCY_NOT_OFFERED`
  "This event sells in USD only." before anything is read or held. A USD
  booking behaves exactly as before either way.
- **The request field** `currency`: `USD` (the default, the cell's
  `innbucks.currency`) or `ZWG`, any case; anything else is 400 "Validation
  failed", `data.currency` "Must be USD or ZWG." (`@Pattern`).
- **Refusals, all before anything is held** (`ZwgCheckout`, no transaction open):
  - the event sells in USD only (`zwgPricing` null in the live sales window, or
    a value this build does not know): 409 `CURRENCY_NOT_OFFERED` "This event
    sells in USD only.", checked right after the sales window, before the
    queue pass or the ticket types are read;
  - own prices, a ticket type with no `zwgPrice` (or a USD price of 0, which
    has no ratio): 409 `CURRENCY_NOT_OFFERED` "\"<name>\" isn't sold in ZiG.
    Pay in USD or choose another ticket type.", `data.categoryId` (buyers
    read "ZiG" since TIC-181);
  - official rate, InnRewards has none in force (its 404 `NO_FX_RATE`): 409
    `CURRENCY_NOT_OFFERED` "ZiG isn't available for this event right now.
    Please pay in USD.";
  - official rate, InnRewards could not be asked (401, 5xx, a 2xx that is not
    a JSON object with a positive rate, no connection): 503 `TRY_AGAIN` "We
    couldn't check the ZiG rate just now. Please try again." Never read as "no
    rate".
- **The conversion** (`zwg/ZwgPrices`, pure, one converter for the booking and
  the quote). Every USD rule runs first, unchanged, inside the claim (tiers
  under the stock lock, fares, the promo code, add-on limits, caps, seating);
  then each ticket is carried into ZWG:
  - ratio: own prices = `zwgPrice / USD full price` of the ticket's type
    (multiplied before dividing, never rounded first); official = the rate;
  - `conv(x)`: 0 stays 0.00 (an infant on a lap); at own prices the USD full
    price is exactly `zwgPrice`; anything else is `x x ratio` HALF_UP to a
    whole ZiG, at least 1 when x > 0; scale 2;
  - `priceAtBooking` = conv(USD price after the discount); `discountAmount` =
    conv(USD price before it) - that (null when there was none); each add-on's
    stored price = conv(its USD price) at its own ticket's type ratio; the
    booking's `totalAmount` / `discountAmount` / `addOnsAmount` are sums of the
    converted amounts.
- **What is stored** (V50, all nullable, insert-only from JPA):
  `bookings.currency` (written on EVERY new booking, USD included; NULL on
  rows made before V50, read as the cell's through `Booking.currencyOr`),
  `zwg_pricing`, `fx_rate` (ZWG per 1 USD) and `fx_rate_id` (InnRewards' id;
  both only for OFFICIAL_RATE). CHECKs `chk_bookings_zwg_pricing` (a ZWG row
  names how it was priced, a USD row does not) and `chk_bookings_fx_rate` (a
  rate only, and always, at the official rate). Every amount on a ZWG booking
  is in ZWG; nothing USD is kept beside it.
- **The rate read** (`zwg/LoyaltyExchangeRateClient`,
  `GET /loyalty/internal/exchange-rates/ZWG`, `X-Internal-Token`), on the
  module's pool at 2 s / 3 s, `http://loyalty-service` through the discovery
  map (`LoadBalancerInterceptor`). A good answer is kept 30 s
  (`BOOKINGS_ZWG_RATE_CACHE_TTL`, capped at 60 s); "no rate" and failures are
  never kept. Pinned by `LoyaltyExchangeRateClientContractTest` and
  `OutboundClientsArePooledTest`.
- **`currency` on every booking view**: the buyer's, staff's, the public view,
  the wallet (`/bookings/me/tickets`), the guest
  list rows, box office and agent answers, `my-sales` rows, and the S2S read
  (`GET /bookings/internal/{id}`), which payment-service's `BookingOrderGateway`
  already reads. Additive JSON. **payment-service needed no change**: a ZWG
  booking pays on Paynow's ZWG integration (`PAYNOW_ZWG_INTEGRATION_*`, blank =
  Paynow's 422), on EcoCash in ZWG, and the InnBucks code and the ZimSwitch
  card keep refusing it with their 422 (`SettlementCurrency`), which
  `POST /payments` answers 400 with `data.errorCode` `CURRENCY_NOT_ACCEPTED`
  since TIC-181 (section "ZiG wording, promo and from-price").
- **Every money text about ONE booking is in its currency**: the WhatsApp
  caption, the receipt email (total, prices, add-ons), the ticket page and HTML
  email, refunds owed (`booking_refunds.currency` = the booking's) and the
  postponement offer and its wording. A ZWG amount reads "ZiG 268.00" there
  (`Money.label`, TIC-181); the stored and API currency stays `ZWG`. The
  price-tier reminder (about an
  event's tier, not a booking) prints the tier's price with the cell's
  currency since part 3: "$100.00" on WhatsApp, "USD 100.00" in the SMS (the
  gateway has never been proven to take "$").
- **The public quote** `GET /bookings/currencies/{eventId}` (permitAll for
  exactly that GET, `Cache-Control: public, max-age=60`, on the existing
  `/bookings/**` route): `{eventId, currencies, zwgPricing, rate:
  {ratePerUsd, effectiveFrom} | null, categories: [{categoryId, name, usd:
  {price, currentPrice}, zwg | null, addOns: [{addOnId, name, usd, zwg}], fares:
  [{fareType, name, usd, zwg}]}]}`, from seat-service's listing (its
  `currentPrice` is the tier on sale now) through the same converter. Display
  only. An unpublished or unknown event is the booking's 404 `EVENT_NOT_FOUND`;
  event-service not answering is 503 `TRY_AGAIN`. ZWG not offered (switch off,
  USD only, no rate, InnRewards down) leaves ZWG out, never an error.
- **Every cross-booking money sum is split by currency** since part 3 (next
  section): ZWG is never added to USD anywhere.
- **Deploy order:** InnRewards #305 (the rate endpoint) and part 1's services
  (event-service V36, seat-service V14) first, then booking-service. payment-
  service unchanged. V50 is four nullable columns and two CHECKs (NOT VALID,
  then validated; `lock_timeout` 10s).
- **Rollback:** the previous image ignores the columns, but it would show a ZWG
  booking's ZWG amounts as USD (and payment-service would then charge them in
  USD). Roll back only with the switch off and no ZWG booking made. Since
  part 3 the switch defaults on, so rolling back past part 2 needs
  `BOOKINGS_ZWG_ENABLED=false` first.
- Pinned by `ZwgPricesTest`, `BookingZwgPricingTest`, `CurrencyQuoteTest`,
  `LoyaltyExchangeRateClientContractTest`, `ZwgBookingPostgresIT`, the ZWG cases
  in `TicketDeliveryServiceTest`, `TicketRenderingServiceTest`,
  `PostponementRefundOfferTest` and `RefundRecorderCurrencyTest`, and in
  payment-service the ZWG cases in `PaynowPaymentServiceTest`,
  `EcocashPaymentServiceTest`, `InnbucksPaymentServiceTest` and
  `ZimswitchCardPaymentServiceTest`.

## Reports, cash-up, agents and invoices split by currency (booking-service V51, seat-service, TIC-180 part 3)

**Since a booking can be paid in ZWG (V50), every money figure that adds up
more than one booking is grouped by the currency it was paid in, and USD and
ZWG are never added together anywhere.** Owner decisions (2026-12-16): never a
total across currencies; commission on ZWG sales is billed in ZWG; ZWG is on
by default once this ships. A booking with no currency (made before V50) is
the cell's (`innbucks.currency`, USD).

- **One rule, one helper** (`service/ReportCurrencies`): `of(booking, cell)`,
  `normalize(stored, cell)` (NULL or blank = the cell's), and `order(cell)`:
  the cell currency first, then the others by code. Every split below uses it;
  a new money sum over bookings must too.
- **The shapes** (all additive; a USD-only organizer reads exactly as before,
  with `"currency": "USD"` added):
  - **Per-thing rows gain `currency` and come once per (thing, currency)**, the
    cell's rows first: by-event (`EventRevenueDTO`), by-category and each of its
    tiers (`CategoryRevenueDTO`, `PriceTierRevenueDTO`), the time series (one
    bucket per day or week and currency), add-on sales, the summary's
    `byPaymentMethod` rows, cash-up sellers and entries.
  - **The revenue summary** keeps every top-level field (counts included) for
    the cell currency ONLY and adds `currencies: [{currency, confirmedBookings,
    ticketsSold, grossRevenue, cashCollected, pointsRedeemed, refundedBookings,
    refundedAmount, netRevenue, averageOrderValue, byPaymentMethod}]`, one per
    currency with activity, USD first (`CurrencyRevenueDTO`). A summary with
    only ZWG activity has a zero USD top level.
  - **Cash-up**: a till is one row per (seller, currency); `totals` is the cell
    currency's (zeros when none), and `currencies: [Totals]` lists each
    currency's totals (`Totals.currency`).
  - **Bookings CSV**: `currency` appended as the LAST column (positional
    parsers keep working). Never sum an amount column without grouping by it.
  - **Sales agents** (`/event-organizer/reports/sales-agents`, `my-sales`): an
    agent row's and the totals' own figures are the cell currency's, plus
    `currency` and `currencies` (each currency's ticketsSold, cash taken and
    voided, online sales, commission, handed over, cash owed). Cash owed is
    owed in its own currency: a ZWG handover never reduces USD owed.
  - **Cash handovers** take an optional `currency` (USD, the default, or ZWG,
    any case; else 400 "Validation failed", `data.currency` "Must be USD or
    ZWG."). `agent_cash_handovers.currency` existed since V36 (NOT NULL, the
    cell's), so no migration.
  - **Promo codes**: `uses` still counts every currency (it is what `max_uses`
    counts); `discountGiven` is the cell currency's alone and
    `discountGivenByCurrency: [{currency, uses, discountGiven}]` lists each
    (`summarizePromoCodeUses` groups by `b.currency`).
  - **Invoice dashboard** (`GET /invoices/summary`): top level = the cell
    currency's invoices; `currencies` lists each.
  - **seat-service analytics** (`GET /seat-categories/analytics`): pending,
    paid, potential and projected revenue count only bookings in the cell
    currency (`currency`); the ZWG revenue is in `otherCurrencies:
    [{currency, pendingRecords, paidRecords, pendingRevenue, paidRevenue}]` per
    category and in the totals. Record counts still count every booking, so
    `projectedRevenue` leaves ZWG sales out (stated, not fixed: a projection in
    one currency cannot include them). booking-service adds the revenue up per
    currency (`revenue` on `GET /bookings/by-event/{id}/ticket-types`) and
    seat-service compares each with its own `innbucks.currency`
    (`INNBUCKS_CURRENCY`).
- **Invoices: one per (organizer, period, currency)** (V51). Design chosen
  over a multi-currency invoice with currency on the line items because an
  invoice carries one total, one tax amount and one "amount due", and an
  organizer pays a USD bill and a ZWG bill separately; per-line currencies
  would make every total on the invoice ambiguous.
  - The aggregation queries group by `b.currency` as STORED (NULL for pre-V50
    rows); `InvoiceService.toLines` folds NULL into the cell currency and merges
    it with that event's USD row. `EventRevenueLine` carries `currency`.
  - `InvoiceService.generateOne` / `generateScheduled` split an organizer's
    lines by currency (cell first) and generate each currency on its own
    (one failing never stops the other); both now return the list generated.
    `InvoiceGenerator.generate(org, start, end, currency, lines)` refuses a
    line in another currency (`IllegalArgumentException`) rather than add it.
  - **The invoice's `currency` is the sales currency.** The organizer's
    billing-config `currency` no longer labels invoices (it only ever
    labelled USD amounts; its Swagger says so). USD invoices compute exactly
    as before.
  - **"Never a day twice" applies per currency**:
    `findLatestOverlappingPeriodEnd(org, start, end, currency)`, so a USD
    invoice never covers ZWG days; the partial-period re-aggregation keeps only
    that currency's lines. The idempotency check is
    `existsBy…AndCurrency`.
  - **V51** upper-cases/trims stored invoice currencies, drops
    `uq_event_invoice_org_period` and adds `uq_event_invoice_org_period_currency
    (organizer_uuid, period_start, period_end, currency)` (`lock_timeout` 10s;
    a small table). **Before deploying, check every invoice reads the cell
    currency:** `SELECT currency, COUNT(*) FROM event_invoices GROUP BY 1;` A
    row labelled otherwise (a billing config set to another code) would no
    longer cover its USD days.
  - `booking.invoicing.billed_amount` now carries a `currency` tag (the cell's
    registered at startup, others on first use): never sum across tags.
- **The switch flips on**: `app.booking.zwg.enabled` defaults true
  (`ZwgProperties`, `application.yaml`) and `cell.zw.env` commits
  `BOOKINGS_ZWG_ENABLED=true`. **A live cell whose `cell-zw` ConfigMap still
  holds `false` keeps ZWG off** (the env var beats the default): patch that one
  key to `true` (`kubectl patch`, one key at a time) when production should sell
  in ZWG, then restart booking-service.
- **Deploy order:** booking-service (V51) and seat-service, either order
  (seat-service reads `currency` when booking-service sends it; an older
  booking-service sends none and every row is the cell's). No other service
  changes. Patch the ConfigMap key last.
- **Rollback:** booking-service: V51 is a constraint swap; the previous image's
  existence check ignores currency, so with any ZWG invoice present it would
  treat the period as invoiced (it never double-bills; it under-bills). Before
  rolling back, switch ZWG off. seat-service rolls back cleanly (it ignores
  the field).
- Pinned by `OrganizerReportCurrencyTest` (every split, USD-only unchanged,
  mixed never added), `SalesAgentReportServiceTest` (the `*Zwg*` / currency
  cases), `PromoCodeServiceTest.list_neverAddsAZwgDiscountToTheUsdOne`,
  `InvoiceServiceTest` (TIC-180 cases), `InvoiceGeneratorTest`
  (`generate_aZwgInvoice_*`, `generate_refusesALineInAnotherCurrency_*`,
  `generate_isInTheSalesCurrency_*`), `InvoiceAggregationIT` (grouping by
  stored currency, one invoice per currency, overlap per currency),
  `AgentHandoverRequestCurrencyTest`, `PriceTierReminderServiceTest` and
  seat-service's `SeatCategoryAnalyticsCurrencyTest`.

## ZiG wording, promo and from-price (TIC-181)

**Four follow-ups to TIC-180 the frontend lead asked for; owner's go
(2026-12-16): buyers read "ZiG", a currency refusal at payment carries a code,
the promo check gives a FIXED code's ZiG discount, and event cards show a ZiG
"from" price.**

- **Buyers read "ZiG", never "ZWG".** Every API `currency` field, request
  value (`currency: "ZWG"` on `POST /bookings`), enum, report, CSV, invoice and
  Swagger field enum keeps the ISO code `ZWG`. Only text a BUYER reads says
  ZiG:
  - booking-service `Money.label` / `Money.display` ("ZiG 12.50"; USD stays
    "$12.50"), and so every caption, receipt, ticket page and email amount;
    `RefundWording` ("You will get ZiG 670.00 back"); the price-tier reminder
    SMS goes through `Money.label` too (the cell's currency, USD in ZW);
  - `ZwgCheckout`'s refusals: "\"VIP\" isn't sold in ZiG. Pay in USD or
    choose another ticket type.", "ZiG isn't available for this event right
    now. Please pay in USD.", "We couldn't check the ZiG rate just now. Please
    try again." (codes unchanged: `CURRENCY_NOT_OFFERED`, `TRY_AGAIN`);
  - payment-service `CurrencyLabels.forBuyer`, used by every "cannot take
    payment in" refusal (below).
  - Organizer-facing text (reports, CSV, invoice emails, the ZWG price on a
    ticket type, `EventLifecycleService`'s messages) keeps the code.
  - **The label exists twice** (`Money.label`, `CurrencyLabels.forBuyer`):
    change them together. "ZiG" is letters only, so every SMS still round-trips
    `SmsTextSanitizer` unchanged (`MoneyTest`).
- **A currency refusal at payment carries a code.** Every rail's "this method
  can't take this currency" (`SettlementCurrency` for the InnBucks code and
  the ZimSwitch card, EcoCash's allow-list, a Paynow rail with no integration
  for the currency) throws `CurrencyNotAcceptedException` (a 422
  `InvalidPaymentRequestException`, so every other caller is unchanged), and
  `POST /payments` answers **400** "InnBucks cannot take payment in ZiG —
  please use another payment method" with `data: {"errorCode":
  "CURRENCY_NOT_ACCEPTED", "currency": "ZWG"}` (`currency` is the order's ISO
  code). "Not available on this deployment" stays a 503 with `data: null`, and
  every other refusal keeps its shape. `POST /payments/innbucks` (the
  authenticated InnBucks endpoint) still answers it 422 with `data: null`.
  Pinned by `CurrencyNotAcceptedResponseTest` (every rail, JSON body) and the
  Swagger-vs-sent check in `PaymentControllerTest`.
- **The promo check gives a FIXED code's ZiG discount**
  (`POST /bookings/promo-codes/check`, `PromoCodeZwgDiscounts`): `zwgDiscounts:
  [{categoryId, discountValue}]` (NON_NULL), one per ticket type the code
  applies to and that is sold in ZiG, only while the event sells in ZiG now.
  - **The figure IS the booking's**: `PromoCodes.discountOn` in USD on the
    ticket type's price on sale now (seat-service's `currentPrice`) at the
    standard fare, then `ZwgPrices.Rule.discountOf` (ZiG before minus ZiG
    after), the one function `ZwgPrices.convert` now uses for a booking. A
    child or concession fare can differ by a ZiG (each amount is rounded on
    its own); a type the code would make free is left out (the booking
    refuses it, `PROMO_CODE_TOO_LARGE`).
  - PERCENT codes get none: the same percentage comes off the ZiG price.
  - Read after the check's own read transaction closes, with none open (the
    live sales window, seat-service's listing, the rate through `ZwgCheckout`),
    best-effort: anything unreadable leaves the field out; the check never
    fails over it.
  - Pinned by `PromoCheckZwgDiscountTest` (check value == the discount a real
    ZWG booking stores, at own prices and the official rate).
- **Event cards show a ZiG "from" price** (`priceFrom.zwg`: `{currentPrice,
  fullPrice, tierName, categoryName, soldOut}`, NON_NULL) on every list,
  `GET /events/{id}` and the series date picker, for an event whose
  `zwgPricing` is set.
  - Own prices: from each ticket type's own `zwgPrice` (seat-service already
    sends it on `/seat-categories` and `/by-events`; event-service now reads it
    into the cached layout as a term); a type with none is not sold in ZiG and
    is skipped, so the ZiG "from" may be another ticket type than the USD one.
    Official rate: the USD prices x InnBucks' official rate.
  - **The rounding rule now exists in two services**: event-service
    `ZwgFromPrice.convert` (display) and booking-service
    `ZwgPrices.Rule.convert` (what is charged): whole ZiG HALF_UP, at least 1,
    exactly `zwgPrice` at the USD full price, ratio never rounded first.
    **Change them together**; `ZwgFromPriceTest` uses `ZwgPricesTest`'s cases
    and figures so the two copies stay comparable.
  - The figure is worked out on every request from the cached layout, never
    cached itself, in the same single seat-service call per page
    (`SeatCategoryGateway.fetchPriceFrom(ids, zwg)` / `fetchSaleSummaries(ids,
    zwg)`; the one-argument forms give no ZiG figure).
  - The official rate comes from event-service's own copy of
    `LoyaltyExchangeRateClient` (`zwg/`, booking-service's twin: change them
    together): `GET http://loyalty-service/loyalty/internal/exchange-rates/ZWG`
    with `X-Internal-Token`, on the module's pool at 1 s / 2 s
    (`ZwgRateConfig`, `events.zwg.*`), a good answer kept 30 s (at most 60 s),
    "no rate" and failures never kept. `ZwgFromPrices` asks it once per page,
    and only when the page holds an OFFICIAL_RATE event. No rate or no answer
    leaves those events without a ZiG figure; the page always serves.
  - Pinned by `ZwgFromPriceTest`, `ZwgFromPricesTest`,
    `SeatCategoryGatewayContractTest.priceFrom_zwg*`,
    `EventServiceTest.theZigFromPrice_*`, event-service's
    `LoyaltyExchangeRateClientContractTest` and `OutboundClientsArePooledTest`.
- **Deploy:** booking-service, payment-service and event-service, any order.
  No migration. event-service needs InnRewards #305 (already a prerequisite of
  TIC-180) for the official-rate figure; without it the figure is simply
  absent. Rollback is clean for all three (the new fields disappear; the old
  wording comes back).

## Assigned ticket numbers: bib and seat numbers (booking-service V34)

**An organizer gives a seat category a number series (`PUT /bookings/numbering/{categoryId}`:
label "Bib", prefix "T", start 1, padding 3), and every ticket of it gets the
next number WHEN IT IS PAID FOR: T001, T002, … The number is a label, never an
entry credential: the gate admits on the ticket number alone.**

- **The series lives in booking-service, not on the seat category**
  (`category_number_series`), because numbers are handed out at confirm, under
  the booking row's lock, and confirm makes no remote call
  (`RemoteCallsOutsideTransactionTest`). Terms in seat-service would need a
  remote read on every paid confirm, or a cross-service freeze that races the
  first booking. The endpoints are under `/bookings/numbering` (the existing
  `/bookings/**` route), keyed by the seat category id; ownership is asked of
  seat-service (the category's event) and event-service (its owner) before any
  transaction, fail-closed like promo codes.
- **Given at payment, never at hold.** `BookingService.markConfirmed` (both the
  ordinary confirm and the resurrect) calls `TicketNumberAssigner.assignOnConfirm`:
  one look (`findNumberedCategoryIds`) for the booking's categories, then per
  numbered category, in `StockLedger.CATEGORY_ORDER`, ONE
  `UPDATE … SET assigned_count = assigned_count + k … RETURNING` that claims a
  block under the series row's lock, and ONE guarded write of the block
  (`assigned_number IS NULL`, an `unnest` of two array literals). Within a
  booking, tickets are numbered in the order the buyer listed them
  (`seat_number` is that index). A replayed confirm finds every ticket numbered
  and claims nothing. Lock order: booking row → (counter rows on a resurrect) →
  series rows; nothing holding a series row takes a booking or counter row.
- **Never reused, so a series has gaps.** The counter only grows; a refunded
  ticket keeps its number; every ticket is written once. The partial unique
  index `uq_booking_items_assigned_number (category_id, assigned_number)` is the
  backstop: a write that would repeat a number fails the confirm loudly (the
  payment then retries as `COMPLETED_UNCONFIRMED`) instead of printing two
  identical bibs. Nothing reachable writes one: every path holds the series
  lock, and `writeNumbers` refuses (and rolls back) a short write.
- **Locked once the first number is out.** The terms change, and the series is
  removed, only in statements guarded `WHERE assigned_count = 0` — upsert and
  delete each carry the guard, so a request cannot pass a check a concurrent
  confirm is about to invalidate. After that: 409 `NUMBERING_IN_USE`
  (`data.assigned`).
- **Numbering added after sales began** numbers only tickets paid from then on.
  `POST /bookings/numbering/{categoryId}/assign-sold` numbers the paid tickets
  that have none, in booking order, continuing the series: it locks the series
  row FIRST, then reads the candidates, so no confirm claims a block in
  between. Idempotent (a second call numbers 0).
- **Where it shows:** `assignedNumber` + `numberLabel` (both `NON_NULL`, absent
  when none) on every booking item view (buyer, staff, public view, wallet),
  the guest list (+ `GET /bookings/by-event/{id}?assignedNumber=`, any case,
  possibly several rows: two categories can each have a 14), the scan answer
  (ALLOWED / ALREADY_REDEEMED) and the gate lookup's tickets; "Bib T014" on both
  ticket pages, a "Numbers:" line on the buyer's receipt and "Your number:" on a
  guest's email; the bookings CSV's last column `assignedNumbers`. The WhatsApp
  QR caption is unchanged (template-variable length). It is not masked: it is
  not a credential.
- **Statement cost:** confirm is one statement more (the look) for a booking with
  no numbered category, 5 in `LazyAssociationsPostgresIT`; a numbered category
  adds a claim and a write.
- **Deploy:** booking-service alone. V34 adds a table, two nullable columns and
  a partial unique index on `booking_items` (built once under a SHARE lock:
  bookings wait for those seconds, so deploy at a quiet time). Rollback: the
  previous image ignores all of it; a confirm on it gives no number.

## Box office: cash sales at the organizer's outlet (booking-service V35)

**`POST /bookings/box-office` lets an event's organizer sell tickets for cash
from the Foundry portal; `POST /bookings/box-office/{bookingId}/void` voids a
sale; `GET /event-organizer/reports/cash-up` reconciles the till.** Owner
decisions (2026-11-03): only the organizer's OWN account sells (its login has a
second factor, which a team member's shared-handset login, retired since by
V55, did not; and the cash-up
reconciles by the account that sold); the organizer voids, with a reason, until
the event starts and while none of the sale's tickets is scanned; cash sales
count in the invoice commission like online ones; and the box office sells in
the same window as online.

- **A sale is an online sale, confirmed at once.** `BoxOfficeService.sell`
  asks event-service (live, fail-closed) that the caller is the event's
  organizer, then `BookingService.createBoxOfficeBooking` runs the ordinary
  create — sales window, terms and answers, add-ons, promo codes, the
  per-booking ceiling, the stock lock — and `confirmBoxOfficeSale` confirms it
  under the row lock through `markConfirmed`, so tickets, assigned numbers and
  messages are an online sale's exactly. It never touches payment-service. The
  per-number unpaid limit is not asked (the booking is paid the moment it
  exists). A failure between the two steps leaves an unpaid hold that expires
  on its own; the seller sees the error and takes no cash.
- **The buyer is the BODY, never the token.** The token is the organizer's, so
  the controller takes the buyer's name, phone (required: the tickets go to it)
  and email from the request only, validated exactly like `POST /bookings`'s.
- **A cash sale is `payment_rail = CASH` AND `sold_by_user_uuid` set.**
  `PaymentMethods.CASH` ("Cash (box office)"). `recordPaymentRail` drops a
  CASH rail from payment-service's confirm, so nothing but the box office can
  make a booking look like a cash sale. `soldBy` / `voidedBy` / `voidedAt` /
  `voidReason` are on staff views and the guest list only, never the buyer's.
- **`Idempotency-Key` is required** (400 `IDEMPOTENCY_KEY_REQUIRED`): a retry
  is answered with the first sale (section "An Idempotency-Key remembers its
  booking"), so a double click never sells twice. The gateway gives each
  session 2 sales a second (burst 20, `booking-box-office-route`).
- **A void** (`CASH_VOIDED`, never resurrected) is shaped like the admin
  reversal: read; the event's start asked live (fail-closed 503); event-service
  availability released; then one transaction that takes the booking row, then
  LOCKS ITS TICKETS (`lockByBookingId`) before re-checking that none is
  scanned, releases the stock, and cancels. Refusals: 404 for anyone but the
  organizer (no existence oracle), 409 `NOT_A_CASH_SALE`, `ALREADY_VOIDED`,
  `TICKET_SCANNED`, `EVENT_STARTED`. The buyer is told the tickets no longer
  admit and to see the box office (`cashVoidText`, SMS-safe), never "refund in
  progress". Assigned numbers stay with the voided tickets (never reused).
- **The scan's claim requires `is_active`** (`claimRedemption`), which the V5
  trigger clears on CANCELLED. Before it, a scan that read a CONFIRMED booking
  could claim a ticket after a void or an admin reversal committed. A claim that
  loses this way (the ticket never redeemed) answers `BOOKING_NOT_CONFIRMED`,
  not `ALREADY_REDEEMED`.
- **Reports:** the cash-up counts a sale on the day it was made and a void on
  the day it was made (UTC days, like every organizer report), per account,
  `net` = what the till should hold, with every entry. The revenue summary's
  `byPaymentMethod` gains a CASH row; a voided sale counts as a refund there
  (CANCELLED + `availabilityReleased`, the reversal's own shape). Invoicing
  sums confirmed totals, so cash sales carry commission. Since TIC-180 a till
  is one row per (seller, currency): ZWG cash is counted apart, never added to
  USD (`totals` is USD, `currencies` lists each).
- **Residuals, stated:** a void of a sale whose event event-service no longer
  answers for (deleted) is a 503 until it does; a void that loses the ticket
  re-check after releasing event-service's availability leaves that display
  mirror short by the sale's tickets.

## Organizer invoicing: catch-up, a billing start date, never a day twice

**The scheduler invoices every closed period whose settle grace ended within
the last `app.invoicing.catch-up-days` (28), oldest first, and nothing that
ended before `INVOICE_BILLING_START_DATE`. Blank, it invoices nothing.**
Organizers are billed for the events that ENDED in a period (#614), and only
`settle-grace-days` (7) after it closes, so refunds settle first.

- **Why not "the previous closed period".** That period is billable only once
  its grace has passed. A WEEKLY period with a 7-day grace becomes billable on
  the Monday after next, when it is no longer the previous week, so from #614
  the scheduler never invoiced a weekly organizer. MONTHLY worked only because
  a month stays "previous" for about 30 days. `InvoiceCalculations.billablePeriods`
  walks back to every period whose grace has passed, whatever the grace.
  Don't "fix" it by capping the grace below the cycle length. That leaves one
  run a week to bill a week, and shortens the refund window the grace exists
  for.
- **Forward only (owner decision, 2026-11-18).** Commission has been off on the
  ZW cell since 2026-09-22 (#613: rate 0 and scheduler off, in
  `deploy/k8s/04-services.yaml`). Switching it on means setting three values
  together: the rate, the scheduler, and `INVOICE_BILLING_START_DATE` = the day
  it resumes. Without the date, the first run would invoice every period still
  in the catch-up window, at the new rate, for weeks when commission was off,
  and email each organizer. So a blank or unparseable date means generation
  invoices nothing (ERROR at startup and on every run), and a typo never stops
  booking-service starting. A period the date falls in is invoiced from that
  day.
- **Never a day twice** (`InvoiceService.generateScheduled`). The exact
  `(organizer, period)` key cannot see a monthly and a weekly invoice over the
  same days, which a cycle change produces once the scheduler looks back. So
  the days up to the latest of the organizer's invoices overlapping the period
  count as billed, in ANY status: a CANCELLED invoice is never re-issued. Only
  the rest is invoiced, as a shorter period, from the events that ended in it.
  That costs one more event-service call; if it can't be answered, the
  organizer is skipped until the next run. An admin `POST /invoices/generate`
  invoice covers its days too. The unique key stays the backstop for races.
- **One invoice per currency (TIC-180, V51).** Commission on ZWG sales is
  billed in ZWG on its own invoice; the key is `(organizer, period, currency)`
  and "never a day twice" is applied per currency (a USD invoice never covers
  ZWG days). The invoice's `currency` is the sales currency, not the billing
  config's label. See "Reports, cash-up, agents and invoices split by
  currency".
- **Costs, stated:**
  - A commission rate set today applies to periods in the catch-up window that
    have no invoice yet. Rates carry no effective date, as before; the reach is
    now up to 28 days.
  - An invoice can cover part of a week or month: the first one after the start
    date, and the first one after a cycle change. `periodStart`/`periodEnd` say
    which days.
  - A period that leaves the window unbilled is never billed by the scheduler,
    and nothing alerts on invoicing.
- Pinned by `InvoiceSchedulerTest`, `InvoiceCalculationsTest`,
  `InvoiceServiceTest` and `InvoiceAggregationIT`. `InvoiceSchedulerTest` runs
  the scheduler daily over a quarter on the shipped defaults: every week is
  first tried on the Monday after next, and each month from the 8th, one month
  per run. `InvoiceAggregationIT` checks the overlap query on Postgres.

## Cloudflare blocks `PUT` + multipart — uploads take `POST`

**The banner upload accepts BOTH `POST` and `PUT` on `/events/{id}/banner`, and
`POST` is the one that works from a browser.** Cloudflare's WAF on the
`innbucks.co.zw` zone refuses a `PUT` carrying a `multipart/form-data` body
before it reaches origin. Any new upload endpoint must be reachable by `POST`.

- **The symptom is a lie, and that is the expensive part.** The CORS preflight
  is an `OPTIONS` with no body, so it passes cleanly — the browser therefore
  sends the upload, Cloudflare answers `403` with its HTML block page, and that
  page carries no `Access-Control-Allow-Origin`, so the browser cannot read the
  403 either. The console shows *"Network error. Please check your internet
  connection"*. **Nothing reaches nginx, the gateway or the service**, so every
  server-side log is empty and the endpoint looks broken in Java.
- **Measured on the ZW cell 2026-09-21**, identical 300 KB body, only the verb
  or content type varying: `PUT` multipart → `403 text/html` (4/4, `server:
  cloudflare`); `POST` multipart → `401` JSON (3/3); `PUT` with a JSON body,
  `PUT` with no body, and `DELETE` → `401` JSON. So the trigger is `PUT`
  **combined with** a multipart body — not the method alone (`DELETE` is fine),
  not multipart alone (`POST` is fine), and not the body size (nginx allows
  50 MB and never logged a rejection). Ray ID `a3e73ca4aea45b7c`.
- **`PUT` is kept, deliberately.** It is the correct verb, no existing client
  breaks, and the endpoint is right again the moment a WAF exception lands.
  `EventControllerTest.replaceBanner_acceptsPOST_asWellAsPUT_soTheEdgeCannotBlockTheUpload`
  fails if the alias is removed; a second test pins that the alias does NOT
  widen the ownership rule — one handler serves both verbs, so they cannot drift.
- **Debugging rule this bought:** an unexplained "network error" on a write is
  an EDGE question before it is a code question. Read nginx's access log first —
  a request with no line there never reached us, and no amount of reading Java
  will explain it. `curl` the same call unauthenticated from the box; a
  `text/html` body means Cloudflare answered, `application/json` means we did.
  Same family as the EcoCash Cloudflare bot-challenge trap above: a partner (or
  our own) edge refusing a request the application never sees.

## Branching

> [!IMPORTANT]
> **All feature work goes on a `feature/<short-kebab-description>` branch — no exceptions.**
> Claude Code / web sessions frequently start on an auto-assigned
> `claude/<random-words>` branch (e.g. `claude/happy-archimedes-4zz7fc`). That is
> a harness artifact, **NOT** our branch convention — do not commit to it, push
> it, or open a PR from it. Before committing, create a feature branch from the
> latest `master` (`git checkout -b feature/<name> origin/master`) and work
> there. If you only notice after committing, rename with
> `git branch -m feature/<name>` before you push.

New work goes on a **`feature/<short-kebab-description>`** branch cut from the
latest `master`, where the suffix names the feature being added (e.g.
`feature/api-gateway-route-tests`). One feature per branch; push with
`git push -u origin <branch>` and open the PR **ready for review, not a
draft**.

> [!IMPORTANT]
> **Don't open draft PRs here, and reach for the REST API rather than `gh pr *`.**
> A draft PR cannot be merged, and taking a PR out of draft is a **GraphQL-only**
> operation — there is no REST field for it. GraphQL on this account gets refused
> with `graphql_rate_limit` often enough to matter, and misleadingly: `gh api
> rate_limit` can report `graphql: 5000/5000` while mutations are still being
> refused, because it is a secondary limit rather than the hourly quota. That
> combination stranded PR #570 fully green but unmergeable, and it had to be
> merged by hand.
>
> `gh pr create`, `gh pr ready`, `gh pr merge` and `gh pr list` all go through
> GraphQL and fail the same way. The REST equivalents do not:
>
> ```sh
> # create (accepts "draft": false in the JSON body)
> gh api repos/MpofuSlim/ticketing-system/pulls --method POST --input pr.json
> # edit the body
> gh api repos/MpofuSlim/ticketing-system/pulls/<n> --method PATCH --input body.json
> # poll CI for a commit
> gh api repos/MpofuSlim/ticketing-system/commits/<sha>/check-runs \
>   --jq '.check_runs[] | "\(.name): \(.status) \(.conclusion)"'
> # merge: SQUASH only, merge.json = {"merge_method": "squash"} (see the owner rule
> # at the top: no Claude commits on master)
> gh api repos/MpofuSlim/ticketing-system/pulls/<n>/merge --method PUT --input merge.json
> ```
>
> Un-drafting is the one step with no REST equivalent, which is the whole reason
> not to open drafts in the first place.

Schema changes go in `src/main/resources/db/migration/V<N>__*.sql`
(PostgreSQL + Flyway, `ddl-auto: validate` on every data service). The
loyalty platform landed via `claude/add-loyalty-service` (merged in #91) and
the old H2 sibling branch was deleted — the legacy `claude/*` branch names
are history; use `feature/*` from now on.

## CI/CD & supply-chain integrity (OWASP A08)

**These are invariants — a change that weakens any of them needs a deliberate,
called-out reason, not a silent revert.**

- **Every third-party GitHub Action is pinned to an immutable commit SHA**, with
  a trailing `# vX.Y.Z` comment — never a movable tag (`@v4`, `@main`). A
  movable tag lets a hijacked/retagged release run arbitrary code in CI with the
  workflow's token. Dependabot's `github-actions` ecosystem bumps the SHA + the
  version comment together; keep them in lock-step. When adding a new action,
  resolve its SHA (`git ls-remote https://github.com/<owner>/<repo> refs/tags/<tag>`)
  and pin it — do NOT paste a floating tag.
- **Every workflow declares least-privilege `permissions:`.** Default to
  `contents: read`; escalate per-job only where required (`pull-requests: write`
  for the dependency-review comment; `packages: write` + `id-token: write` +
  `attestations: write` on the Release build for GHCR push + provenance).
- **The Release build scans before it pushes, then signs.** Trivy scans the
  locally-loaded image (CRITICAL/HIGH, os+library, `--ignorefile .trivyignore`)
  and gates the push; only then is the image pushed **with a SLSA provenance
  attestation + SBOM** (`provenance: mode=max`, `sbom: true`) and a GitHub-native
  signed build-provenance attestation. Verify a deployed digest with
  `gh attestation verify oci://ghcr.io/<owner>/<service>@<digest> --repo MpofuSlim/ticketing-system`.
  **Called-out exception (this repo is now PRIVATE):** the two `attest-build-provenance`
  steps are gated on `github.event.repository.private == false`. GitHub does not
  offer build-provenance attestations for **user-owned private** repos — the step
  fails `Failed to persist attestation: Feature not available for user-owned
  private repositories`. That's a permanent capability gap, not the transient OIDC
  blip the retry wrapper was built for, so the retry (which deliberately has no
  `continue-on-error`) failed on every run and **red-lined the whole Release
  workflow after the image was already scanned and pushed** — all 7 service jobs
  on the #472 merge commit failed exactly this way, at the final step, with the
  images sitting in GHCR. Only the GitHub-native attestation is lost: images still
  ship with buildx SLSA provenance (`provenance: mode=max`) + SBOM, and Trivy still
  gates the push. `gh attestation verify` will not work until the repo is public or
  org-owned. **Watch for this failure mode:** a red Release run no longer implies
  the image is missing — check whether the push step itself succeeded before
  concluding a deploy is blocked.
- **Lombok is declared as an explicit `annotationProcessorPaths` entry** in the
  root pom's `pluginManagement`, and the base images build on the SAME JDK the
  tests run on. Both halves matter. Recent JDKs (23+) no longer run annotation
  processors that javac merely discovers on the classpath, so when Dependabot
  bumped six `eclipse-temurin` builders from 21 to 24, Lombok silently stopped
  running and every Release build died with hundreds of `cannot find symbol:
  variable log / getEventId()`. **`ci.yml` stayed green throughout** — it pins
  `java-version: 21`, so only the Docker builds saw JDK 24. Watch for that
  asymmetry: a green CI does not mean the images build. The processor path makes
  Lombok work on any JDK; `<release>` (not `-source`/`-target`) makes bytecode
  genuinely target-compatible. If you DO want to adopt a newer JDK, move
  `ci.yml`'s `java-version` and `<java.version>` in the same PR as the base
  images, so tests run on what production runs. **It recurred** (#621-#626:
  six images moved 21 -> 24, a non-LTS JDK past end of support whose frozen
  Alpine 3.22 base failed the Trivy gate on 27 OS CVEs; reverted in #630), so
  `dependabot.yml` now **ignores `eclipse-temurin` semver-major bumps** on
  every Docker entry. Remove that ignore in the same PR that moves the JDK —
  and move to an LTS.
- **`.trivyignore` is a governed waiver list** — every entry needs an owner +
  reason + review-date comment (rules are in the file). Prefer fixing/upgrading
  over waiving; the root `pom.xml` carries the CVE version-overrides.
- **No service decrypts a token, and none may start while jjwt's waiver stands**
  (2026-12-25). CVE-2026-142242 is in jjwt's handling of ENCRYPTED tokens (JWE);
  no release fixes it yet, so it is waived until 2027-01-31 in `osv-scanner.toml`
  and `.trivyignore`. That holds because every `JwtUtil` refuses anything but a
  three-part signed token before jjwt sees it, and the other parsers (the
  sign-in assertion, the support note, the login ticket, the 2FA token) hold no
  key to decrypt with: never give a parser `decryptWith`, or a private key from
  its key locator. Pinned by `EncryptedTokensRefusedTest` in all five services.
  When a fixed jjwt is out, raise `jjwt.version` and drop both entries.
- **PR-time SCA**: `ci.yml`'s `dependency-review` job flags any *new* High/Critical
  direct dependency a PR introduces (diff-scoped — it won't fail on the existing
  baseline). Transitive/library CVEs are caught by the Release Trivy image scan.
  **Called-out exception (this repo is now PRIVATE):** the job is gated to public
  repos (`github.event.repository.private == false`) AND its step carries
  `continue-on-error: true`. The action needs GitHub's Dependency Graph, which on
  a private repo requires paid GitHub Advanced Security; without it the action
  hard-errors `Dependency review is not supported on this repository` and reds
  **every** PR regardless of its contents (PR #472 introduced no dependencies at
  all and still failed). Same fix, same rationale as InnRewards — where an
  earlier gate on `repository.visibility == 'public'` did NOT skip (that payload
  field reads as truthy on a private repo), which is why the `if` uses the
  canonical `repository.private` boolean AND `continue-on-error` as a second
  guard. This drops only the PR-time *direct-dependency* advisory surface;
  transitive/library CVEs remain covered by the Release Trivy image scan. The job
  auto-re-enables if the repo goes public again or GHAS is licensed.
- **OSV dependency scan on every PR and push (`ci.yml` `osv-scan`, 2026-12-09,
  owner decision, no ticket)** takes dependency-review's place on this private
  repo, with no GHAS. It scans the dependency set Maven RESOLVES (a CycloneDX
  SBOM of every module, test scope included, from
  `cyclonedx-maven-plugin:2.9.3:makeAggregateBom`, run from the command line:
  no pom change) with OSV-Scanner, and fails on a HIGH or CRITICAL advisory
  through `.github/scripts/osv_gate.py` (OSV-Scanner has no severity
  threshold of its own). The gate also fails closed on a severity it cannot
  read, on a report of fewer than 50 packages (a broken SBOM must never pass as
  "no findings"), and on an `osv-scanner.toml` waiver without
  `reason = "@owner: …"` and an `ignoreUntil` review date; its tests run in the
  same job. **Waivers live in `osv-scanner.toml`, governed like `.trivyignore`**;
  a fix is a pom override in the "CVE overrides" block. Lower findings are
  listed in the job summary (on 2026-12-09: `opentelemetry-api` 1.62.0,
  GHSA-ccrj-gw8r-854m, MODERATE, fixed in 1.67.0, Boot's BOM version).
  - **Why not OSV-Scanner on the poms directly:** its pom resolver could not
    resolve five of the eight modules (testcontainers' `junit-jupiter` comes
    from an imported BOM it does not follow) and skips such a module with a
    log line, so the scan could pass with most of the build unscanned.
  - **Why not Google's reusable workflow:** it needs `security-events: write`
    to upload SARIF to Code Scanning (GHAS on a private repo) and fails on
    every severity. The scanner action it wraps is used directly, pinned by
    commit SHA, in a `contents: read` job.
  - **Residual, stated:** that action runs `ghcr.io/google/osv-scanner-action`
    by TAG (`v2.7.1`), so the image is not pinned the way Trivy's tarball is.
    The job holds no write scope and no persisted token, but the image sees the
    source. Swapping it for the release binary pinned by SHA-256 (the Trivy and
    promtool pattern) closes it, at the cost of Dependabot no longer bumping it.
- **A Qodana scan that cannot import the project still "passes" or fails on
  phantoms.** When the linter's IDE cannot load the Maven project, it inspects
  with no classpath: master's full scan reports dozens of false problems
  (Lombok getters "never populated", narrow catches "redundant",
  `requireNonNull` "always fails"), and a PR's changed-files scan stays green.
  The log says so: `Roots jar:///data/cache/.m2/... were not resolved` and a
  "Sanity summary" of `Java sanity` problems. **Before fixing a Qodana
  finding, check the log for those two; if they are there, the findings are
  not real.** That happened when Dependabot moved the Maven wrapper to 3.10.0
  (2026-10-05): the 2025.3 linter cannot start a Maven 3.10 server ("Unable to
  create injector" in Qodana's `idea.log`). Master stayed green for four weeks
  on a model cached before then, and went red on 2026-11-03 when that cache
  was evicted. Fixed by the 2026.2 linter (`qodana.yaml`), `use-caches: false`
  (a broken import shows on the next push, never hidden by a cache), and
  dependencies resolved on the runner from setup-java's Maven cache. **A
  Maven wrapper bump may need a linter bump**: the CLI's "non-compatible
  Qodana linter" warning in the scan log is the signal.
- **Testcontainers pulls through `mirror.gcr.io` in CI** (2026-12-16, owner's
  go, no ticket): the `verify` steps of `ci.yml` and `release.yml` set
  `TESTCONTAINERS_HUB_IMAGE_NAME_PREFIX: mirror.gcr.io/`, Google's public
  mirror of Docker Hub. On 2026-12-16 from about 20:16 UTC Docker Hub answered
  GitHub's runners 401 "incorrect username or password" for anonymous pulls
  (CI never logs in), so every Postgres and Redis test failed to start
  (`Can't get Docker image`, `initializationError`) and no PR could pass. The
  prefix covers every image Testcontainers starts, `testcontainers/ryuk`
  included. **A new test image must exist on the mirror** (check
  `https://mirror.gcr.io/v2/<repo>/manifests/<tag>`), and local runs are
  unaffected. The Release image build uses the same mirror: `setup-qemu-action`
  pulls `mirror.gcr.io/tonistiigi/binfmt`, `setup-buildx-action` runs
  `mirror.gcr.io/moby/buildkit:buildx-stable-1` and mirrors `docker.io`
  (the `eclipse-temurin` base images) through `buildkitd-config-inline`. A new
  base image must be on the mirror too.
- **user-service's database tests share ONE Postgres of 100 connections**, and
  every distinct set of `@MockitoBean`s or test properties is a Spring context
  cached until the run ends, with a connection pool of its own. On 2026-12-25
  they ran out (`FATAL: sorry, too many clients already`, a context that fails to
  load, in a different class each run because the order varies).
  `application-it.yaml` now keeps one idle connection per context, which took the
  peak from 93 to 57. Reuse an existing mock set where you can, and a test that
  needs a small pool shrinks it, never fills it
  (`RequiredAuditOnOneConnectionPostgresIT`).
- **Only a job that runs `verify` saves setup-java's Maven cache.** Its key is
  the poms' hash alone, shared by CI, Release and Qodana, and a saved key is
  never overwritten. Qodana runs `test-compile` (no surefire/failsafe) and
  finishes first, so it saved an incomplete `~/.m2` after each pom change, and
  every CI and Release run fetched failsafe's `surefire-*` POMs from Central
  until a 429 on all four tries failed the build (master, c07a08a,
  2026-11-25). Qodana's `setup-java` is `cache-read-only: true`; a new job that
  resolves less than the whole build gets the same.
- **`innbucks-core-gateway` was retired** (A06) — it was an EOL Spring Boot
  3.2.4 connectivity spike, not a reactor module and not containerized, so
  nothing built or scanned it. It has been deleted from the repo. If the
  veengu/messenger integration it prototyped is rebuilt, do it on the Boot-4
  line as a proper reactor module (built + Trivy-scanned + attested like the
  rest) — do not resurrect a standalone 3.2.4 jar.

Deferred (documented, not yet done): base-image **digest**-pinning in the
Dockerfiles (would activate the already-configured Dependabot `docker`
ecosystem — currently a no-op against the floating `21-jre-alpine` tag; must be
paired so security point-releases still flow), and **verify-at-deploy** (a
`gh attestation verify` / cosign gate in the pull step so the box refuses an
unattested image).

## Cryptography & key management (OWASP A02)

**At-rest is keyed/hashed, never plaintext, for every sensitive field** — and
new sensitive columns MUST follow suit:

- Passwords + MFA backup codes: **Argon2id** (delegating `PasswordEncoder`,
  legacy-bcrypt verify only). TOTP secret: **AES-GCM-256** (`MfaSecretCipher`).
  National ID, audit rows, **OTP codes**, loyalty voucher/QR: **HMAC-SHA256**
  (keyed). Refresh/device/denylist tokens: SHA-256 (already high-entropy).
- **Low-entropy secrets (OTP is 6 digits) MUST be HMAC-keyed, not bare-hashed** —
  a fast unkeyed hash of a million-value space is trivially reversed from a DB
  read. `OtpHasher` (key `otp.hmac-secret`) mirrors `NationalIdHasher`.
- **Every keyed secret is env-var + guarded**: `ProductionSecretsGuard` refuses
  to boot under a deployment profile on a `change-me` placeholder. Boot-required
  set now includes `AUDIT_HMAC_SECRET` (A09) and **`OTP_HMAC_SECRET`** (A02) —
  provision both per cell (`openssl rand -base64 48`) or user-service won't start.
  `AUDIT_HMAC_SECRET` is now **also** guarded by payment-service, which grew its
  own tamper-evident `audit_events` table (A09 — money-movement events: payment
  code generation, confirmation, failure/unknown, settlement discrepancies) that
  seals each row with the same keyed HMAC + nightly `AuditIntegrityVerifier`
  (metric `payment.audit.integrity.broken`, alert `PaymentAuditIntegrityBroken`).
  Wire audit into new payment states via `PaymentRecordService.transition()` (the
  single lifecycle chokepoint). k8s auto-flows the secret via `envFrom: secretRef`
  (compose maps it explicitly — payment-service now has its own `AUDIT_HMAC_SECRET`).
  **Hash-chaining (A09, user-service, V32):** `row_hmac` only proves a row's
  *content* is intact — it can't detect a whole row being **deleted, reordered,
  or truncated** from the tail (each survivor still self-verifies). So every row
  also carries `chain_hmac = HMAC(key, prev_chain_hmac ‖ row_hmac)`, binding it to
  its predecessor; deleting any row breaks the link at the next survivor and the
  attacker can't repair the downstream chain without the key. Writes serialise on
  a single-row `audit_chain_head` table locked `SELECT … FOR UPDATE` inside the
  REQUIRES_NEW audit tx (DB-agnostic; stops two writers forking the chain).
  `AuditIntegrityVerifier` walks the chain oldest-first and exports
  `security.audit.chain.broken` → alert `AuditChainBroken` (**ticket**, vs the
  content-tamper `AuditIntegrityBroken` **page** — surviving content is intact and
  a break can also be a benign secret rotation). Pre-V32 rows have
  `chain_hmac = NULL` (legacy, never a break), same as pre-V29 for `row_hmac`.
  **Now also in payment-service** (V10, same design): `chain_hmac` +
  `audit_chain_head`, `payment.audit.chain.broken` → alert `PaymentAuditChainBroken`
  (ticket, vs the `PaymentAuditIntegrityBroken` page). Both services' audit logs
  now detect row deletion/reordering, not just content tampering.
  **A sealed field must be sealed exactly as the database will hand it back.**
  `occurred_at` is a `timestamptz` (microseconds) and the JVM's clock reads
  nanoseconds, so both services sealed `.868363512Z`, stored `.868363Z`, and
  every row failed its own HMAC: production paged TAMPERED=220 with the chain
  intact (the chain uses the STORED `row_hmac`, so it was the proof the key was
  fine). Both write paths now seal `Instant.now().truncatedTo(MICROS)`. Rows
  sealed before that verify through `sealedBeforeMicrosecondTruncation`, which
  retries the times within the driver's rounding (−500 to +999 ns), still needs
  the key, and is counted as `sealedAtNanoseconds` in the verifier's log line.
  A new sealed column gets the same check, and `AuditSealRoundTripPostgresIT`
  (both services) is the test that sees it: a mocked repository hands back the
  object it was given.
  The guard also **fails boot on a blank `spring.data.redis.password` under a
  deployment profile** (all six data services) — Redis holds session-revocation
  + rate-limit state, so an unauthenticated Redis is a tamper surface; compose/k8s
  already require `REDIS_PASSWORD`, and this makes a forgotten one fail fast.
  **A02-M3 (done):** the guard is now **fail-closed on an EMPTY active-profile
  set** across all six data services' guards (discovery-server had a seventh
  until it was deleted) —
  "deployment" = an active-profile set containing NO `dev/test/it/local` profile,
  which now includes the empty set. A prod container launched without
  `SPRING_PROFILES_ACTIVE` no longer boots on the placeholders; local dev / a
  stray `java -jar` must opt out explicitly with a `dev`/`test`/`local` profile.
  No test normalisation was needed — every `@SpringBootTest` already pins an
  explicit `test`/`it` profile (the earlier "~8 no-profile tests" concern was a
  false positive: those files only *mention* `@SpringBootTest` in comments).
  Contract pinned by `user-service/.../config/ProductionSecretsGuardTest.java`.

Deferred (the A02 A−→A crux — **infra migrations, needs the running cluster +
staged rollout, NOT a code-only PR**):

- **Retire shared-secret HS256 → RS256/JWKS.** Today `jwt.secret` is a symmetric
  key present in every service, so any compromised service can *mint* fleet-wide
  tokens (not just verify). Fix: user-service signs with a private key; others
  verify via a published public key (JWKS). Migrate with a dual-verify window
  (verifiers accept HS256 **and** RS256), then flip minting to RS256, then drop
  HS256 — the security benefit only lands after the flip. Touches all six
  `JwtUtil`s. No FE impact (backends verify, not the app).
  - **Stage 1 (dual-verify) is DONE in code** — all six `JwtUtil`s now select the
    verification key by the token's own `alg` header (`keyLocator`): RS* → an
    optional `jwt.public-key` (PEM), else the HS256 secret. user-service can also
    MINT RS256 behind `jwt.signing-algorithm=RS256` (+ `jwt.private-key`, optional
    `jwt.key-id` for a `kid`), defaulting to HS256 so merge is a no-op. All keys
    are optional env vars (`JWT_PUBLIC_KEY` / `JWT_PRIVATE_KEY` / `JWT_SIGNING_ALG`
    / `JWT_KEY_ID`); RS256-signing misconfig fails fast at boot. Contract pinned by
    `user-service/.../security/JwtUtilRs256Test.java`.
  - **Remaining (operational, per the "needs the running cluster" caveat):**
    (1) generate an RSA keypair per cell + provision `JWT_PUBLIC_KEY` fleet-wide
    and roll every service (verifiers now accept both); (2) set user-service
    `JWT_SIGNING_ALG=RS256` + `JWT_PRIVATE_KEY` and roll it (mint flips to RS256 —
    this is where the security benefit lands); (3) once no HS256 tokens remain in
    flight (≥ max token TTL after the flip), drop `JWT_SECRET`. Do NOT flip (2)
    before (1) is deployed everywhere or the fleet can't verify the new tokens.
- **KMS/Vault custody + rotation** for `jwt.secret`, `mfa.encryption-key`, the
  HMAC secrets, and internal tokens. No rotation exists today (JWT has no `kid`;
  `MfaSecretCipher`'s `v1:` prefix already scaffolds multi-key).
- **In-cluster TLS/mTLS.** Only the Cloudflare/nginx edge is encrypted; service↔
  service, ↔Postgres (`sslmode=verify-full`), ↔Redis (TLS) are plaintext behind
  the edge. `06-networkpolicy.yaml` is segmentation, not encryption. Needs a
  mesh or per-hop TLS + cert management.

## Shop checkout spends points; it never earns (2026-10-22)

**`POST /payments/shop-checkout` accepts `paymentMethod=POINTS` only.**
`CASH` and `CASH_AND_POINTS` are a 400 from `PaymentController.validateAmounts`,
before loyalty is called. Its cash amount was whatever the customer typed:
nothing here collects it and no till records the sale, so earning on it
credited points for money nobody saw (InnRewards audit finding F01).

- **Loyalty refuses it too** (`400 CASH_EARN_NOT_ACCEPTED` on
  `/loyalty/internal/shop-checkout`, InnRewards #204), so either service can
  deploy first.
- **Cash earns only where the shop vouches for the sale**: the till's guest
  checkout and a merchant QR, both in loyalty-service. Don't reopen a cash leg
  here without a COMPLETED payment that loyalty re-reads and binds to the earn.
- `CASH` / `CASH_AND_POINTS` stay on `PaymentMethod` so an older client gets
  the clear 400 rather than an unreadable-body error; `payment.shop_checkout`
  still counts them as `outcome=validation_failed`, `mode=cash|mixed`.
- Pinned by the `shopCheckout_*` cases in `PaymentControllerTest`.
- **Only a session that PROVED its phone spends points (the 2026-12-16
  bot-abuse review).** `JwtFilter` makes the principal the `phoneNumber` of
  any valid fleet token, and user-service puts phones nobody proved on many
  of them: a SHOP_ADMIN or MERCHANT_ADMIN types one when creating shop staff,
  `/auth/register` takes it as typed, an admin can set an account's roles to
  `[CUSTOMER]`, and a customer can sign in with a password set through an email
  reset. Whoever held such a token could spend the real phone holder's points
  here. Now `JwtFilter` records `PhoneProof` as the authentication's details,
  proven only for roles exactly `{CUSTOMER}` with `phoneProof: true` (the Super
  app's `/auth/exchange`, FC-90, kept on refresh) or for roles empty with the
  `loyalty-otp` / `loyalty-session` marker (the phone-scoped tokens, loyalty's
  own rule). Everything else is unproven: a gate sign-in (`[GATE_SCANNER]`,
  though it carries `phoneProof`), a mixed role set, a role nobody named.
  `shopCheckout` reads `PhoneProof.provenPhone`, never `getName()`, and refuses
  an unproven session **403** `data.errorCode` `PHONE_NOT_PROVEN`, "Sign in to
  the InnBucks app to pay with points.", before the amounts are checked or
  loyalty is called; counted on `payment.phone_proof.refused{endpoint}`
  (registered at 0).
  - **What callers see:** the Super app and InnRewards phone sessions, nothing
    new, except that an InnRewards session loyalty has signed out gets the 403
    here as loyalty already refuses it. Any other session, including a
    customer's password sign-in, gets the 403 where it used to spend points. No
    partner calls this endpoint (a POS key's token carries no phone and was
    already a 401).
  - **A new endpoint that spends or lists the caller's own money or points**
    reads `PhoneProof.provenPhone` and adds its `endpoint` to
    `PaymentMetrics.PHONE_PROOF_ENDPOINTS`. `POST /payments/innbucks` is left
    alone on purpose: it records the session's phone as the payer of a 2D code,
    but the code is paid from whichever InnBucks app approves it, so no money of
    that phone moves.
  - **Deploy:** payment-service alone, no migration, after user-service carries
    FC-90 (#921), or every Super app shop checkout is refused. **Rollback:** a
    clean `set image` to the previous pin, which reopens the hole.
  - **A loyalty phone session loyalty signed out is not proven either**
    (`LoyaltySessionRevocations`, the read side of InnRewards'
    `PhoneSessionRevocations`, its "Security hardening batch (2026-12-09)" item
    2; keep the two in lock-step). Those 12-hour tokens carry no `userUuid`, so
    the fleet's token version never reaches them; loyalty's logout and support
    sign-out write `loyalty:session:revoked-before:<sha256 of the trimmed phone>`
    = the sign-out's epoch second + 1. A token whose `iat` is before it, or that
    has no `iat` under it, is refused like any unproven session. **Read only,
    never written** (loyalty owns the key and its TTL), and only when an endpoint
    asks `provenPhone` about a loyalty-marker token: `JwtFilter` records the
    `iat` and does no I/O. **Fails OPEN**, as loyalty's own read does: Redis
    unable to answer (or an unreadable value) = allowed, the token's TTL is the
    bound. `payment.loyalty_session_revocation{outcome=revoked|unavailable}`
    (registered at 0); a sustained `unavailable` means signed-out sessions still
    spend.
  - Pinned by `ShopCheckoutPhoneProofTest` (the real filter chain and
    controller, tokens minted as their issuers mint them, loyalty's sign-out in
    a faked Redis), `PhoneProofTest`, `LoyaltySessionRevocationsTest` (the key
    byte for byte, the same-second and no-`iat` rules, Redis down, never a
    write) and `PaymentSecurityIT`.

## Core banking — none (Oradian removed)

**There is no server-side core-banking integration.** The Oradian middleware
client is gone from both services that used it; the frontend calls **Veengu
directly** for wallet operations. Do not reintroduce a server-side wallet rail
without a deliberate decision — the FE owning it is the current architecture,
not an accident.

What went with it:

- **user-service** — the whole `corebanking` package (`CoreBankingPort` and its
  only adapter), `OradianClient` + config/properties, and the two endpoints that
  existed solely to read Oradian deposit accounts: `GET /auth/customer/deposits`
  and `GET /auth/customer/send-money/details/{phone}`. **Tier-2 registration is
  now purely local** — it used to mirror the customer into Oradian and roll the
  whole transaction back if that call failed (surfacing as a 502), so the failure
  mode where a customer could not reach tier 2 because an upstream was down is
  gone with it. `INNBUCKS_CORE_BANKING` / `ORADIAN_*` env vars are removed.
- **payment-service** — the entire wallet-transfer subsystem:
  `POST /payments/transfer`, `POST /payments/withdraw`,
  `GET /payments/transactions[/{id}]`, `OradianMiddlewareClient`,
  `TransactionService`/`Repository`/entity, `TransferLimitService` (velocity
  caps), `ReconciliationJob`, and the `TransactionCompletedEvent` →
  `PaymentNotificationListener` WhatsApp side-effect. The **ticket/order payment
  rails are untouched** — `POST /payments` (InnBucks 2D code + ZimSwitch card),
  `POST /payments/shop-checkout`, `Payment`/`PaymentEvent`, the settlement
  reconciler and the audit chain all stay.

**Two tables are left dormant rather than dropped**, same call as `event_outbox`
after Kafka: payment-service's `transactions` (V1/V2) and user-service's
core-banking linkage columns on `customer_profiles` (`oradian_external_id`,
`oradian_client_id` from V10; `core_banking_provider`, `core_banking_profile_id`
from V19). Applied migrations are never edited, unmapped columns and tables are
harmless under `ddl-auto: validate`, and the existing rows are real history —
they name the Oradian record each pre-cutover tier-2 customer was mirrored into,
which is exactly what a support or reconciliation query would need. Drop them in
a later migration once that history is genuinely worthless.

Also note `Payments-Frontend-Integration.md` now documents only auth, device
binding, idempotency and gateway rate limits — its transfer/withdraw/history/
deposits sections described the removed API and were cut rather than left
lying about what the backend serves.

## Messaging — no broker (Kafka removed)

**There is no message broker.** Kafka was removed once the review found it was a
**producer-only bus**: booking/payment published `booking.*` / `payment.*`
events through an outbox + `KafkaTemplate`, but **nothing consumed any topic**
(loyalty earn ran on a synchronous Feign call + a DB retry table instead). The
broker (a StatefulSet + ~1.5GB/cell) was pure cost, so it was decommissioned —
producer code, the booking transactional-outbox subsystem
(`event/BookingEventPublisher`, `outbox/*`), the payment `TransactionEventPublisher`,
`spring-kafka` deps, and the Kafka container/StatefulSet/NetworkPolicy entries all
deleted. The **empty `event_outbox` table is left dormant** (harmless under
`ddl-auto: validate`; no entity maps it) rather than dropped — drop it in a later
migration if you want.

**The ticket loyalty-earn path is retired as well.** Ticket bookings stopped
earning points (product decision: points accrue only through shop checkout in
loyalty-service), which left booking-service's earn retry job a no-op. Its
classes, booking's `LoyaltyServiceClient` + fallback + DTOs, and the
`booking.loyalty_earn_retry.*` metrics are deleted. The `loyalty_earn_retry` table
is left dormant like `event_outbox`: its rows are history and must **never** be
credited, so do not resurrect a drain for them.

Domain events are now **in-process only**: `ApplicationEventPublisher` +
`@TransactionalEventListener(AFTER_COMMIT)` still drive the notification
side-effects (`BookingConfirmed/Cancelled` → notifications, `TransactionCompletedEvent`
→ payment WhatsApp), so a rolled-back tx never fires a ghost side-effect — there
is just no cross-service bus. **Do not reintroduce a producer-only Kafka bus.**
If a genuine event-consumer use case lands, add a broker deliberately *with real
consumers* (and consumer-side idempotency), not a publish-only spike.

## Tracing and compression

**Every request carries a trace id from the gateway onward, and every log line
prints it; nothing is EXPORTED until a cell names a collector.** Same
conventions in InnRewards, market-place and innbucks-loans — change them
together.

- **Why it was dead before.** Boot 4 moved tracing auto-configuration out of
  actuator into its own modules. The root pom had the libraries
  (`micrometer-tracing-bridge-otel`, `opentelemetry-exporter-otlp`) but not
  `spring-boot-micrometer-tracing-opentelemetry`, so no Tracer existed: every
  `%X{traceId}` printed empty and no `traceparent` crossed a hop, whatever
  `TRACING_ENABLED` said. The module is declared, NOT
  `spring-boot-starter-opentelemetry` — that starter also pushes OTLP METRICS.
- **Export is gated on the endpoint, and the endpoint is NOT in any
  application.yaml.** Boot maps `OTEL_EXPORTER_OTLP_TRACES_ENDPOINT` onto
  `management.opentelemetry.tracing.export.otlp.endpoint` itself and skips a
  blank value, so no exporter bean exists. **Never add
  `endpoint: ${OTEL_EXPORTER_OTLP_TRACES_ENDPOINT:}`**: an EMPTY property still
  satisfies the exporter's `@ConditionalOnProperty`, and the OTLP builder then
  refuses `""` — every pod crash-loops (measured; pinned by
  `OtlpExportGateTest.anEmptyEndpointProperty_failsTheBoot`). Likewise the old
  `management.otlp.tracing.endpoint` (a deprecated alias) defaulted to
  `localhost:4318` and would export to nothing, logging a failure every few
  seconds. `management.tracing.enabled` is now
  `management.tracing.export.enabled` (true). OTLP log export is off
  (`management.logging.export.otlp.enabled: false`): logs go to stdout.
- **Env keys** (`deploy/cells/cell.<iso>.env`): `OTEL_EXPORTER_OTLP_TRACES_ENDPOINT`
  (blank; set per host in the local file to export),
  `TRACING_SAMPLING_PROBABILITY` (0.1 — parent-based, so the gateway's
  decision rides the whole trace), `GATEWAY_COMPRESSION_ENABLED` (true). The
  retired `TRACING_ENABLED` / `OTLP_ENDPOINT` are read by nothing. On a live
  cell add/remove them ONE KEY AT A TIME (`PROD_UPGRADE_RUNBOOK.md` §5).
- **Propagation** is W3C `traceparent`. The gateway CONSUMES NOTHING
  (`management.tracing.propagation.consume: []`): it is the edge, a caller's
  `traceparent` would let the internet pick our trace ids and force sampling,
  and Spring Cloud Gateway replaces it with its own on the proxied request.
  Services consume the default. `X-Correlation-Id` is untouched and logged
  beside `traceId`/`spanId` — it is the support reference, the trace is not.
- **Clients are observed by a BeanPostProcessor, not by how they are built**
  (`TracingConfig` in every service): every `RestClient.Builder` and
  `RestTemplate` BEAN gets the `ObservationRegistry`. The services define
  their own builder beans and have no `spring-boot-restclient`, so Boot's
  observed builder never existed here. booking's `@FeignClient`s are observed
  through `feign-micrometer` (Spring Cloud OpenFeign applies the capability).
  `@Async` executors carry the trace with `ContextPropagatingTaskDecorator`
  (booking composes it with its MDC decorator and exposes it as the
  `TaskDecorator` bean Boot's `applicationTaskExecutor` picks up).
- **Trace context never reaches a partner** (InnBucks, ZimSwitch, EcoCash,
  WhatsApp, SES). `FleetOnlyTracePropagator` wraps the propagator: it injects
  only into a request whose host is a single DNS label — a k8s Service short
  name (or `localhost`); a partner always has a dotted name, an IP literal has
  dots or colons, an unreadable carrier is refused. The partner clients are
  built from a static `RestClient.builder()` and are not observed at all; the
  guard is what keeps that true if a refactor moves them onto the bean.
  EcoCash's edge allow-lists even the User-Agent — an unexpected header is a
  refused payment. Pinned by each service's `TracingConfigurationTest` and the
  `traceContext_never*` cases in the EcoCash / InnBucks contract tests.
- **Logs:** both layouts already print `traceId`/`spanId` from the MDC (the
  plain pattern and the JSON encoder's `includeMdcKeyName`); they now have
  values. The gateway sets `spring.reactor.context-propagation: auto` so its
  Reactor threads restore the trace too.
- **Compression lives in ONE place: the gateway** (`server.compression`,
  JSON/HTML/CSV/CSS/JS, ≥ 1 KB, plus `Vary: Accept-Encoding` from
  `CompressionVaryWebFilter`). The host nginx config is not in this repo and
  Cloudflare compresses for browsers, but Cloudflare fetches from the origin
  uncompressed, so the EC2 egress (billed) carried every body at full size.
  Never per service: S2S calls never leave the cell, and Netty passes an
  already-encoded body through rather than double-encoding. Images and other
  binary types keep their `Content-Length`; a compressed text body is chunked,
  which is what Cloudflare already did to it on the way to the client.
  Pinned by `GatewayCompressionAndTracingTest`.

## Deploying to the EC2 k3s cell after a merge

> [!IMPORTANT]
> **Every time a PR merges to `master` and its runs are green, deploy the
> changed service(s) to STAGING yourself and output the exact PRODUCTION deploy
> commands.** Standing expectation (owner rule, 2026-12-02): staging needs no
> go from Tawanda; production is Tawanda's to run.

The ZW cell runs on single-node **k3s** on the EC2 box (`10.0.146.246`), so
**deploys are manual via `kubectl`**. The Release workflow ends at build → scan →
push → attest and pushes every image twice: `:latest` and `:sha-<full commit>`.
(Its old `Deploy to EC2` job — a docker-compose-over-SSH deploy that predated
k3s and failed on every run at "Prepare SSH" — has been removed.)

> [!IMPORTANT]
> **The cell runs PINNED images, not `:latest`.** Every deployment's image is a
> `sha-<commit>` tag or an `@sha256:` digest (check with the `get deploy`
> command below). So **`kubectl rollout restart` deploys nothing new** — it
> re-runs the exact build already pinned, whatever was merged since. Measured
> 2026-09-30: loyalty-service was restarted after a merge, rolled out
> "successfully", and kept running the previous build (Flyway still reported the
> old schema version). A deploy is a `set image` to the merge's tag.

After a merge, once the merge commit's `Build, scan, push (<service>)` job in
the **Release** workflow is green:

```sh
git -C ~/ticketing-system pull
# pin ONLY the service(s) whose code changed to the merge commit's tag
# (full 40-char SHA; a short SHA is not a tag that exists):
kubectl -n ticketing set image deployment/<service> \
  '*=ghcr.io/mpofuslim/<service>:sha-<merge commit sha>'
kubectl -n ticketing rollout status deployment/<service>
```

- `set image` starts the rollout by itself — no restart needed after it.
- `<service>` = the owning module(s) of the merged diff (e.g. `user-service`,
  `api-gateway`). Pin just those.
- **See what each service is running:**
  `kubectl -n ticketing get deploy -o custom-columns='NAME:.metadata.name,IMAGE:.spec.template.spec.containers[0].image'`
- **Manifests still say `:latest`, so `kubectl apply -f deploy/k8s/` UN-PINS
  every Deployment it touches** back to whatever `:latest` is. Only apply when a
  manifest actually changed, apply the one file, and re-run the `set image` for
  each service in it afterwards so the cell is pinned again.
- Verify through the edge after the rollout — e.g. an unauthenticated call to a
  secured endpoint returns `401` (new image present) rather than `404` (old). A
  service with Flyway migrations can also be checked by its
  `flyway_schema_history` top row.
- InnRewards (`MpofuSlim/innrewards`) builds `loyalty-service` in its own repo
  and pins it the same way, with its own merge commit's SHA.

### Rolling back

There is no rollback workflow; a rollback is the same `set image`, to the
previous known-good pin (note it BEFORE you deploy — the `get deploy` output
above is the list):

```sh
kubectl -n ticketing set image deployment/<service> \
  '*=ghcr.io/mpofuslim/<service>:sha-<good-commit>'   # or @sha256:<digest>
kubectl -n ticketing rollout status deployment/<service>
```

- `kubectl rollout undo` also works now that images are pinned (each revision
  records its own tag), but an explicit `set image` says exactly which build you
  landed on — prefer it.
- A rollback across a Flyway migration is safe only if the migration was
  additive (new nullable column / table). The old build ignores columns it does
  not map; it cannot un-apply a migration.
- The old `Rollback` GitHub Action was a docker-compose-over-SSH deploy from
  before the k3s migration and never worked against the k3s cell; it has been
  **removed**.

## InnBucks Merchant API — the primary ticket-payment rail (2D code)

**Ticket payments (`POST /payments` in payment-service) run on THREE rails:
the InnBucks 2D-code rail (the default — `paymentRail` omitted), the
ZimSwitch COPYandPAY card rail (additive, `paymentRail=ZIMSWITCH_CARD`) and
the EcoCash EIP wallet rail (additive, `paymentRail=ECOCASH`; see the
sections below), plus three Paynow rails for TICKETS ONLY (`PAYNOW_CARD`,
`ONEMONEY`, `OMARI`; "Paynow" below).** The earlier "exclusively InnBucks" wording predates the
other rails; what remains
non-negotiable is that the earlier server-side wallet debit
(`/bank/api/payment`) was removed at the InnBucks team's direction — do not
reintroduce it.

All three rails collect for ANY product behind an `OrderGateway`
(`orderType` + `orderRef`): `BOOKING` (the historical `bookingId` contract),
`MARKETPLACE` (`MKT-...` refs) and **`LOYALTY_VOUCHER`** (`VCH-...` refs —
InnRewards V47 voucher purchase orders, where a gift voucher is PAID FOR
before it exists and loyalty issues it, and sends its WhatsApp messages, the
moment the payment confirms). `LoyaltyVoucherOrderGateway` +
`LoyaltyVoucherOrderClient` speak loyalty's internal
`/loyalty/internal/voucher-orders/**` surface — loyalty serves DECIMAL major
units and PLAIN-MAP bodies (no ApiResult envelope; a bad internal token is a
bodyless 401), so the gateway owns the cents conversion and the client's
parsing deliberately differs from `MarketplaceOrderClient`'s. Cash voucher
payments never touch payment-service (staff confirm them in loyalty).
The voucher confirm also sends `paymentRail` (`INNBUCKS_CODE` / `ZIMSWITCH_CARD` /
`ECOCASH`) through `OrderGateway.confirm(…, rail)` — a default method, so only
the loyalty gateway uses it — so loyalty's voucher report can filter by payment
type; it is omitted when null and loyalty treats a missing rail as "electronic".
**A new `OrderType`, `PaymentRail` or `PaymentStatus` needs a migration that
re-creates its CHECK** (`chk_payment_order_type` / `_rail` / `_status`):
`LOYALTY_VOUCHER` shipped without one and Postgres refused every voucher
payment row until V16 — reported as a 409 "already in progress", because
`openPending` read every integrity failure as the one-payment-per-order race.
Now only `uq_payment_active_order` maps to that 409
(`PaymentRecordService.isActiveOrderConflict`), and
`LedgerVocabularyMigrationTest` fails the build when an enum outgrows its CHECK. The InnBucks canonical spec is
`docs/api/InnBucks_Merchant_Api_Doc_v1.0.9.pdf`, distilled (greppable) at
`docs/api/innbucks-merchant-api.md`.

Non-negotiables when touching this integration:

- **Amounts are in CENTS** on the Merchant API (booking totals are decimal
  dollars). `InnbucksPaymentService.toCents` is the single conversion point
  and the client cross-checks the generation response's amount echo — keep
  both, they are the 100x-charge guard.
- **Code generation is NEVER retried** (a retry can mint a second live code);
  the status inquiry (`POST /api/code/inquiry`, keyed by the code) is the only retried call. A row whose upstream status is
  UNKNOWN is never auto-expired — blocked slot beats double charge.
- The FE contract is the historical stub shape: `bookingId` in,
  SUCCESS/PROCESSING/FAILED out. `paymentCode`/`paymentCodeExpiresAt` are
  additive. The code reaches the customer ONLY via the response — the FE
  renders the code + QR on the checkout screen; there is no out-of-band
  delivery (no WhatsApp/SMS for the payment code). Trade-off accepted: if
  the FE drops the response, the code is lost — but that beats a
  notification-dependency that hides outages.
- Env vars deliberately keep their `BANK_API_*` names (same platform creds);
  the credentials must belong to a MERCHANT-type client allowed to generate
  PAYMENT codes.
- Refunds: real-time reversals are NOT available for code-based transactions
  (doc §10) — paid-but-unconfirmable bookings are an operator queue, watch
  `payment.payments.unconfirmed_retry{outcome=still_failing}`.

## ZimSwitch Online (COPYandPAY) — the card rail

**The second collection rail on `POST /payments`** (`paymentRail=ZIMSWITCH_CARD`,
additive — the InnBucks 2D code stays the default). Spec distilled at
`docs/api/zimswitch-copyandpay.md`; read it before touching the integration —
it pins the four wire facts that are easy to get wrong. Non-negotiables:

- **Amounts are MAJOR units** (`"92.00"`) on this rail — the OPPOSITE of the
  InnBucks Merchant API's cents. `ZimswitchCopyPayClient` owns the one
  cents→major rendering; `ZimswitchCardPaymentService.echoMismatch` is the
  100x guard (a paid status read whose amount/currency/merchantTransactionId
  echo disagrees with the ledger parks the row IN_DOUBT for an operator —
  never confirmed, never guessed).
- **Prepare-checkout is NEVER retried** (a retry can mint a second live
  checkout); the status GET is the only retried call. The status URL is
  ALWAYS rebuilt from OUR stored checkoutId — a browser-supplied
  `resourcePath` is never accepted (SSRF: it would splice attacker input
  into a Bearer-authenticated server-side URL).
- **The status read of a final outcome is ONE-SHOT** (the checkoutId dies
  after it), so on a paid read the money fact is persisted FIRST
  (`COMPLETED_UNCONFIRMED`) and the order confirm runs after — the inverse
  of the code rail's confirm-then-mark order. Status reads are throttled
  upstream to two per checkout per minute, enforced through the persisted
  `card_status_checked_at` stamp shared by every caller.
- **Never read an unpaid checkout's status before its ceiling, except on the
  shopper's return.** Measured on staging (2026-11-12): a checkout we never
  read still drew its card form at six minutes; every one we had read
  (`200.300.404`) was "checkoutId is invalid" within three to five. The
  poller read every open checkout every 30 s and every re-POST read it too,
  so the form died under shoppers who were still typing. Now
  `resolveOpenCheckout` takes a `ReadTrigger`: before the ceiling (deadline +
  2 min grace) only `SHOPPER_RETURN` reads, i.e. a `POST /payments` whose
  `resourcePath` is exactly `/v1/checkouts/{the row's checkoutId}/payment`
  (compared, never used to build a request, never logged). The poller asks
  only for rows past the ceiling (`findOpenPastCeiling`), and a plain re-POST
  reads only past it. Every read writes a journal row with ZimSwitch's code
  and its trigger. Cost, accepted: a shopper who pays and never returns is
  confirmed at the ceiling (~30 min), inside the 33-minute hold. Don't add a
  caller that reads earlier; webhooks are the way to learn sooner.
- **A decline closes the attempt at once, before the ceiling too.** The read
  that reports it moves the row FAILED with `card_declined_at` stamped
  (`PaymentRecordService.markCardDeclined`, one transition), freeing the
  order's one payment slot. On the shopper's return the answer is stage
  `DECLINED` ("Your card was declined and you weren't charged. Try another card
  or pay another way."), no form; the next POST starts a new checkout or
  another rail at once. A return POSTed again for that closed checkout is
  answered with the decline, never with a new checkout. Why: on staging
  (2026-11-17) the next read of a declined checkout answered "No payment
  session found", so the documented multi-transaction reuse does not survive
  the read. Kept open (#826/#828's `lastAttemptDeclined`, removed), the row
  held the slot for 30 minutes and the website retried by booking again.
  Open with ZimSwitch (question 4): if a declined checkout CAN still be paid,
  revisit before cards go live, because the closed row is no longer watched.
  `200.300.404` ("no payment for this checkout") only counts as
  positively-unpaid once the checkout's 30-minute ceiling has passed.
- **The order hold is sized BEFORE prepare; the ledger deadline is stamped
  AFTER it.** The hold (`OrderGateway.extendHold`) must land before any
  instrument exists, so it is sized from the call instant: checkout TTL +
  grace + 3 min = 33 min. The row's `code_expires_at` is taken once the
  checkout exists, because the `200.300.404` rule above closes the row at
  that deadline + grace, and the gateway's ceiling runs from the checkout's
  creation — a deadline reused from the hold instant would close the row
  before the ceiling and orphan a payment made in between. The other two
  rails record the instant the hold was sized from. Consequence: a prepare
  that fails still leaves the order held for 33 minutes.
- **`shopperResultUrl` goes to ZimSwitch through the widget only, never on
  prepare-checkout.** The widget sends its `<form action>` with the payment,
  and ZimSwitch refuses a payment whose checkout already holds one:
  `200.300.404` with `parameterErrors` "shopperResultUrl: was already set and
  cannot be overwritten". The payment is never created, yet the widget still
  redirects the shopper back with `resourcePath`. That is how every UAT card
  attempt read "no payment" until 2026-11-17. The status read keeps
  ZimSwitch's `parameterErrors` in the journal note and the log for exactly
  this kind of refusal; read them before asking ZimSwitch anything.
- **A decline's reason is in `resultDetails`, not the result code.** Every
  UAT decline on 2026-11-17 was a bare `800.100.100` "transaction declined
  for unknown reason"; its `ExtendedDescription` said "Innbucks has not
  responded to the transaction request", i.e. the InnBucks host behind
  ZimSwitch never answered. The status read keeps that line (and the
  `AcquirerResponse` when it differs from the code) in the journal note, the
  row's `upstream_error_message` and the log (`resultDetailsOf`: those two
  keys only, never the connector ids). A card row's message is never shown to
  a customer. For an older row, the Transaction Reports lookup by our
  `merchantTransactionId` (`docs/api/zimswitch-copyandpay.md`) works with the
  rail's own token.
- Credentials (`ZIMSWITCH_ENTITY_ID` / `ZIMSWITCH_ACCESS_TOKEN`) are
  env-only secrets; blank = rail disabled (503 on card attempts). The
  Bearer token can create checkouts against the merchant — same custody
  rules as every other credential (A02).
- **Config must land in `deploy/cells/cell.<iso>.env`, not just
  `docker-compose.yml` / `.env.example`.** k3s services read their whole
  environment via `envFrom: [configMapRef: cell-zw, secretRef: cell-zw-secrets]`,
  so a key in neither source never reaches the pod — there is no per-service
  default to fall back on. Shipping only the credentials (which arrive via the
  gitignored `.local.env` → Secret) leaves the rail **half-provisioned**: it
  looks live but `ZIMSWITCH_SHOPPER_RESULT_URL` has no source and every card
  checkout is refused 503. That is exactly how the ZW cell shipped; the
  distinguishing signal is the boot-time `ZimSwitch card rail is
  HALF-PROVISIONED` ERROR and the `no_shopper_result_url` (vs `unconfigured`)
  metric tag. Blank credentials in the committed file are deliberate — blank
  fails SAFE (clean 503), whereas a `REPLACE_ME` placeholder is non-blank and
  would make the rail believe itself configured and fail at the gateway.
- Card-not-present refunds ARE supported by the platform
  (`paymentType=RF`) but are NOT modelled yet — refunds remain an operator
  procedure; see the spec doc's "Not yet modelled" list (also: webhooks,
  Transaction Reports, settlement recon for card rows).

## EcoCash Instant Payment (EIP) — the wallet rail

**The third collection rail on `POST /payments`** (`paymentRail=ECOCASH`,
additive). Spec distilled at `docs/api/ecocash-eip.md` — read it before
touching the integration; the PDF's own samples are unreliable in documented
ways (identity fields swapped, country code dropped, the merchant PIN echoed
back). Non-negotiables:

- **Amounts are decimal JSON NUMBERS in MAJOR units** (`3.00`) — a third
  convention (InnBucks: integer cents; ZimSwitch: major-unit strings).
  `EcocashEipClient` owns the one cents→major rendering; the echo guard on a
  COMPLETED read (`totalAmountCharged`/amount/currency vs ledger) parks
  mismatches IN_DOUBT for an operator.
- **The charge is NEVER retried** — `clientCorrelator` is the upstream
  idempotency key, and a fresh correlator on a blind retry could debit the
  customer twice. The Query (`GET .../{endUserId}/transactions/amount/
  {clientCorrelator}`) is the only retried call and the only truth source.
- **Ledger ordering is INVERTED vs the other rails**: PENDING →
  TOKEN_ISSUED (correlator persisted) happens BEFORE the upstream call,
  because the EIP "instrument" is a PIN prompt EcoCash delivers to the
  customer's phone — a crash mid-call can leave a payable prompt live. An
  AMBIGUOUS charge outcome therefore stays TOKEN_ISSUED for the poller,
  never markFailed.
- **`transactionOperationStatus` is the ONLY outcome field** (COMPLETED /
  FAILED / everything-else-is-open). Never gate on HTTP status or
  `responseCode`.
- **`EcocashCurrencies` is a hardcoded allow-list (`USD`, `ZWG`) and every
  charge resolves through it BEFORE the hold, the ledger row and the wire.**
  An unsupported `currencyCode` does not come back as a business rejection —
  measured on preprod it returns EcoCash's edge WAF `text/html` "Request
  Rejected" page, which the client correctly raises as transient (see the
  rule above), so the row would sit `TOKEN_ISSUED` forever holding the order's
  ONLY payment slot across all three rails. **The numeric ISO code is the
  quieter trap**: the charge echoes `840` back verbatim while the *query*
  normalises it to `USD`, and the query echo is what `echoMismatch` compares —
  so a numeric currency parks 100% of COMPLETED payments IN_DOUBT with no
  error at all. Hence also the `@PostConstruct` guard that logs an ERROR when
  `innbucks.currency` is unsupported and the rail is configured. **Do not make
  the set env-configurable** — that reintroduces exactly the footgun; adding a
  currency EcoCash later supports is a one-line reviewed code change.
  An order priced in an unsupported currency is a `422` (use another rail);
  an unsupported *cell* currency is a `503` (deployment fault, affects
  everyone). ZWG's query echo is still **unmeasured** — run one charge+query in
  ZWG before this cell transacts it, or those rows park IN_DOUBT.
- **A 2xx whose body is not a JSON object is INFRASTRUCTURE, not a status** —
  raise it as transient, never classify it. EcoCash sits behind Cloudflare and
  an F5 BIG-IP ASM, and the ASM serves its "Request Rejected / support ID"
  page with **HTTP 200** and `text/html`. Classifying that as `UNKNOWN` looks
  harmless but is not: `UNKNOWN` never closes a row, so a sustained block pins
  every charge in `TOKEN_ISSUED` holding the order's ONLY payment slot across
  all three rails — the customer can then never pay for that order by any
  method. Same trap by a second route: an unknown correlator answers **200
  with an all-null envelope** (NOT a 404), which is why "no status AND no
  echo" maps to `NOT_FOUND` while "no status WITH an echo" stays `UNKNOWN`.
  Both shapes are pinned verbatim in `EcocashEipClientContractTest`.
- **PREPROD IS `payonline.econet.co.zw` — the PDF's `payonline.ecocash.co.zw`
  is a trap.** The documented host sits behind a Cloudflare **bot challenge**,
  which a server-to-server client cannot pass by design (no browser to run the
  JS), so every charge is refused `403` there — with the `cf-mitigated:
  challenge` header proving it is Cloudflare mitigating, not EIP refusing.
  Confirmed by varying ONLY the User-Agent on an otherwise identical request:
  `ecocash.co.zw` answers `curl` 200 but our client 403; `econet.co.zw`
  answers **both** 200. This cost a full day of debugging while the
  credentials, merchant config, body and registered msisdns were all correct
  — so check the HOST first if EcoCash starts refusing. **PRODUCTION is
  `https://payonline.ecocash.co.zw/ecocashGateway`, live since 2026-10-28**,
  and its edge passes our User-Agent: a GET and an empty POST got EcoCash's
  own 401 JSON with no challenge, and the first live charge confirmed. So the
  `.ecocash` name challenges on preprod but not on production. Production's
  URL and credentials (merchant `073537`) are set in the production box's
  gitignored `cell.zw.local.env`; the committed `cell.zw.env` keeps preprod's.
- **The client sends an honest `User-Agent`** (`EcocashEipClient.USER_AGENT`),
  because EcoCash's edge runs a UA **allow-list**: `curl/8.x` passes,
  `Java-http-client/21` (the JDK default) and even `Ticketize-Payments/1.0`
  are refused with a bodyless 403. It is therefore NOT a self-service fix —
  it is the stable identity EcoCash allow-lists. Never spoof a browser or
  another tool's UA to get through a payment partner's edge.
- **The notify webhook (`POST /payments/ecocash/notify`) is a TRIGGER, not
  a truth source** — unauthenticated body, so it only re-runs the Query
  resolver; constant 200; the poller stays authoritative. Public via the
  gateway's IP-keyed `ecocash-notify-write-route` (BEFORE the write
  catch-all, pinned by `GatewayRouteTableTest`).
- **`ECOCASH_NOTIFY_URL` must be the ABSOLUTE public edge URL WITH the
  `/foundry` prefix** (the QR-media lesson: EcoCash fetches from the public
  internet, where nginx strips the prefix). The shared `cell.zw.env`
  carries production's value; the staging box overrides it in
  `cell.zw.local.env`. Blank credentials fail SAFE (clean 503); credentials
  present but no notify URL = the half-provisioned boot ERROR.
- Refunds ARE supported upstream (`/transactions/refund` keyed by
  `originalEcocashReference` — persisted as `payment.ecocash_reference`)
  but are NOT modelled yet; operator procedure, same as the card rail.
- **A wallet without the funds is FAILED before any PIN prompt** (measured on
  production 2026-10-28: about 2 s after the charge, `source: RMP_INIT`,
  `responseMessage: "You have insufficient funds to complete this
  transaction."`). EcoCash still sends the customer an SMS for it, so every
  charge costs one. Three things keep that to one SMS per tap:
  - **EcoCash's reason is kept** (`EcocashChargeStatus.responseMessage`, cleaned
    by `EcocashEipClient.customerMessage`) on the FAILED row
    (`upstream_error_message`, code `subscriber_rejected`). Only that code's
    message is ever shown to a customer (`EcocashPaymentService.declineReason`);
    our own placeholder for a reason-less FAILED never is.
  - **The decline hold** (`ecocash.decline-hold`, `ECOCASH_DECLINE_HOLD`, PT2M,
    0 = off): while the order's latest EcoCash attempt is an EcoCash decline
    younger than the hold, `POST /payments` with ECOCASH starts no charge and
    answers `400` with that decline (`stage: DECLINED`, `failureReason`,
    `retryAfterSeconds`). It sits after the active-payment check and before the
    order is read. An EXPIRED prompt does not hold (the customer may simply have
    missed it), nor does a refusal before any prompt (`ecocash_refused`).
    Without it a website that re-POSTed every 4 s sent one customer ~20 SMSes.
  - **`GET /payments/{transactionId}`** (public, like the POST; one path segment
    only in `SecurityConfig`): the attempt as the POST replays it, plus terminal
    rows (`DECLINED` for FAILED, `LAPSED` for EXPIRED/REJECTED, both
    `fundsCaptured: false`). Read-only: it never queries EcoCash, so it is safe to
    poll. Clients poll THIS, never `POST /payments`, which starts a new payment
    once an attempt has ended.
  Pinned by `EcocashPaymentServiceTest` (the decline cases),
  `PaymentDeclineAndStatusTest`, `PaymentStageTest` and the
  insufficient-funds shape in `EcocashEipClientContractTest`.

## Paynow — PAYNOW_CARD, ONEMONEY, OMARI (tickets only)

**Owner decisions (2026-11-25): Paynow carries only what our own rails do not —
a card payment on Paynow's page (Visa/Mastercard, and ZimSwitch cards, as a
second card route while the direct ZimSwitch link is down), OneMoney and
O'mari — for ticket bookings only; money that moves after we closed or
confirmed a payment goes to an operator, never an automatic step.** Spec
distilled at `docs/api/paynow.md`; read it first. EcoCash and InnBucks stay on
our own rails: never route them through Paynow (its fee, one more hop).

- **Three rails, one client** (`PaynowClient`, `PaynowPaymentService`).
  `PAYNOW_CARD` is Paynow's web checkout: `POST /payments` answers
  `redirectUrl`, the website sends the browser there, and Paynow returns it to
  `PAYNOW_RETURN_URL` as configured. **Never put our payment id on that URL**:
  history, the site's analytics and its host's logs would keep it, and the
  public `GET /payments/{id}` turns it into the booking (and, while id links
  are open, every QR code). The website keeps the `transactionId` from the POST
  in sessionStorage across the redirect. A FIRST card payment cannot use
  express checkout (express takes saved-card tokens only). `ONEMONEY` is a
  prompt on the phone, like EcoCash. `OMARI` texts a code the customer types
  into our checkout; `POST /payments/{transactionId}/otp` passes it on (never
  retried: O'mari cancels after 5 wrong codes). A non-BOOKING order is 422 in
  the service, answered 400 (the controller answers every 422 as a 400). The
  status read after an accepted code is ONE read (`pollOnce`, no retry): the
  customer waits on that reply behind the gateway's 60 s.
- **Every message is signed both ways** (SHA-512 of the values in MESSAGE
  ORDER + the integration key, upper-case hex). Paynow's two published examples
  are pinned in `PaynowHashTest`; replies are parsed in the order received and
  keys read in any case (Paynow's initiate example capitalises them). An `Ok`
  or a status whose hash does not verify is NO ANSWER, never acted on. The
  integration key is a secret: host `cell.zw.local.env` only.
- **One integration per currency** — Paynow's initiate has no currency field.
  `PAYNOW_USD_*` / `PAYNOW_ZWG_*`; the order's currency picks one; none = 422
  (another rail), an integration missing its result/return URL or auth email =
  503 + a HALF-PROVISIONED boot ERROR.
- **Initiate is NEVER retried** (no idempotency key). Each carries our
  `merchanttrace` (32 hex, on the row BEFORE the call, unique index V19), and
  `/interface/trace` resolves a lost reply. The row goes TOKEN_ISSUED before the
  call (EcoCash's order). No answer: ONEMONEY stays open (a prompt may be
  live); PAYNOW_CARD and OMARI close FAILED at once — without the reply the
  customer has no page and nowhere to send the code, so nothing can be paid.
  **Never sent** (`PaynowNotSentException`: our breaker was open, or no
  connection opened — refused, unknown host, connect timeout, no pooled
  connection) closes FAILED on every rail, OneMoney too. An O'mari code that
  was never sent is a 503 asking for it again, journalled "NOT sent" (the
  payment stays open); a sent code with no answer is the 502 "wait". A read
  timeout or a reset can follow the write, so it stays "no answer". A second tap while a card
  or O'mari start waits for the reply is IN_PROGRESS (`startInFlight`), never
  "expired".
- **Paid is recorded before the booking is confirmed** (`claimPaid`): TOKEN_ISSUED
  → COMPLETED_UNCONFIRMED only while the row is still open, then the confirm,
  then `resolveUnconfirmed` (strict: only from COMPLETED_UNCONFIRMED). Every
  transition reads its row `FOR UPDATE` (`findByIdForUpdate`) and `Payment` is
  `@DynamicUpdate`, so an informational write never puts back a status it read
  before. A paid status for a row another trigger closed is the
  `paid_after_close` case, never a confirm; the resolver re-reads the row
  before it acts, because the sweep's copy can be minutes old.
- **The result URL is a trigger, the poll is the answer** (Paynow's own
  advice). `POST /payments/paynow/result` acts only on an update whose hash
  verifies under the payment's own integration, then polls; 200 when handled or
  ignored, 503 when it could not check (Paynow resends up to ten times). A paid
  status must echo our amount and reference, else IN_DOUBT. An unknown status
  never closes. Paid / Awaiting Delivery / Delivered all mean paid; Cancelled
  and test mode's Failed close FAILED.
- **Don't poll for no reason** (Paynow asks merchants not to). The sweep
  (`pollPaynowPayments`, 30 s) checks only payments whose reply was lost, past
  their deadline (card 30 min, phone 10 min, + 2 min grace), or not checked for
  `PAYNOW_RECHECK_EVERY` (2 min); a customer re-POST checks at most every 15 s.
  The query does the filtering (`findPaynowDue`, least recently checked first),
  and a run stops starting checks after `PAYNOW_SWEEP_RUN_BUDGET` (25 s).
  Payments closed EXPIRED are looked at again for a late payment for
  `PAYNOW_CLOSED_RECHECK_FOR` (24 h: every 15 min in the first hour, then every
  3 h; `findPaynowClosedDue`, index `idx_payment_paynow_closed`).
- **A refusal about OUR integration is never a wallet decline** (TIC-150).
  Paynow sends no error codes, so `PaynowPaymentService.isSetupError` matches its
  words (`SETUP_ERROR_PHRASES`: "test mode", "id specified", "integration id",
  "invalid id", "hash"). Such a refusal is recorded `paynow_refused`, counted
  `refused`, logged at ERROR, and the buyer reads "OneMoney isn't available right
  now. Please pay another way." (any rail): no decline hold, no `failureReason`.
  Before it, staging's test-mode integration showed buyers "OneMoney: The ID
  specified is currently in test mode…" and held the option for 2 minutes. A new
  Paynow setup phrase goes in that list; a wallet's own words must never.
- **A decline holds that option for 2 minutes** (`PAYNOW_DECLINE_HOLD`, EcoCash's
  rule): after a OneMoney or O'mari attempt the customer cancelled or their
  wallet refused, `POST /payments` on that option for the same order is a 400
  carrying the declined attempt (stage DECLINED, `retryAfterSeconds`;
  `PaynowDeclinedException`), and `GET /payments/{id}` carries the wait.
  Ticketize web re-sends `POST /payments` every few seconds: without the hold
  each re-send after a cancel prompted (or texted) the customer again. Another
  option works at once.
- **Paynow's OneMoney test numbers are refused** (400) unless
  `PAYNOW_TEST_NUMBERS_ALLOWED=true`: a test-mode integration reports them paid
  with no money moved, so on a host selling real tickets they are free tickets.
  Only a staging host sets it (boot WARN while on). Never run a test-mode
  integration on a cell that sells real tickets.
- **Operator cases change nothing** (`payment.payments.paynow_resolution`
  `paid_after_close`, `reversed_after_paid`, `reversed_before_paid`,
  `echo_mismatch`, registered at 0; alert `PaynowPaymentNeedsOperator`): a
  payment paid after we closed it (the card page outlived our deadline), or
  refunded/disputed after the booking was confirmed. Journalled on the payment;
  the runbook says what to do. There is no Paynow refund or cancel API.
  - Raised ONCE per payment: `payment.paynow_flagged_at`, set by one
    conditional UPDATE (`flagPaynowOperatorCase`).
  - A closed (FAILED/EXPIRED) row with the flag is answered stage VERIFYING,
    "don't pay again: support will confirm or refund", never "nothing was
    charged" (`PaynowPaymentService.paidAfterClose`, the one definition). And
    every later `POST /payments` for its order answers that row, on ANY rail,
    and starts nothing: the order is paid for, and a second payment would be a
    second charge (`findFirstBy…PaynowFlaggedAtIsNotNull…`). A resolver that
    finds Paynow paid on a row another trigger had just closed answers
    `PAID_LATE`, never `CLOSED` ("slot free"). After a refund the customer
    books again; the old booking stays answered "don't pay again".
  - **A card attempt we closed is looked at once more before a customer is
    answered** (`lookAgainBeforeAnswering`): `GET /payments/{id}` on it, and
    `POST /payments` for its order before anything new starts. One read
    (`pollOnce`), at most every `PAYNOW_CHECK_MIN_GAP` (15 s), for
    `PAYNOW_CLOSED_RECHECK_FOR` after the close; a failure answers from the row.
    The return page reads right after a late payment, usually before Paynow's
    update has reached us. Card only: OneMoney and O'mari cannot be paid after
    their deadline. Residual: a late payment on a booking whose hold has
    already lapsed is still only caught for THAT booking; a customer who books
    again pays again.
  - Every case, `echo_mismatch` included, logs
    `[paynow] OPERATOR CASE <outcome>` with the order (search it with
    `grep -F`: `[paynow]` is a bracket expression to a plain grep). Logs do
    not survive a rollout, so the operator's list is the workbasket
    (`GET /payments/internal/exceptions`, cases raised in the last 30 days,
    with `paymentRail`). The flag means "paid" only because a late payment is
    the only case on a closed row: a new case there needs its own column.
  - Refunded/disputed while the booking is still unconfirmed
    (COMPLETED_UNCONFIRMED) parks the row IN_DOUBT (the new legal transition),
    so the confirm-retry issues no tickets for money that went back. The retry
    (all rails) re-reads each row just before its confirm and skips one that
    has moved. Residual, stated: an earlier confirm that timed out on our side
    may still have reached booking-service, so the operator checks the booking.
- **The O'mari code endpoint answers with the payment**: a code sent again for a
  paid (or being-confirmed) payment is 200 with it, O'mari not asked again; a
  payment that is over is a 409 whose `data` says how it ended.
- **Paynow's hosts get the JVM's own cipher list** (`TlsCiphersByHost`, wired
  into the pool from `PaynowProperties.hosts()`: the allowed hosts plus the base
  URL's). `www.paynow.co.zw` accepts only CBC ciphers (`ECDHE-RSA-AES*-CBC-SHA256/384`)
  and RESETS a connection it shares no cipher with, instead of sending a TLS
  alert. HttpClient, given no cipher list, filters the JVM's through
  `TlsCiphers.excludeWeak`, which also drops the whole HTTP/2 blocklist, i.e.
  every CBC cipher, so every Paynow call failed "Connection reset" before Paynow
  saw it (TIC-117). Measured from the payment-service pod 2026-11-26: plain Java
  TLS reached Paynow (TLSv1.2, `TLS_ECDHE_RSA_WITH_AES_256_CBC_SHA384`), and
  HttpClient, with or without any TLS setting of ours, was reset. Every other
  host keeps HttpClient's default. Protocols stay the system's for every host:
  Paynow has no TLS 1.3, so `openssl -tls1_3` is reset, but Java offers 1.3 and
  1.2 together and Paynow picks 1.2. **#858 pinned Paynow to TLS 1.2 on that
  openssl reading, and it fixed nothing; don't bring the pin back.** It is a
  strategy picked per host, because HttpClient 5.6's classic path ignores a
  per-host `TlsConfig`. `TlsCiphersByHostTest` runs real requests through
  HttpClient against a CBC-only TLS 1.2 server and fails without the list.
  Remove the host once Paynow offers a GCM cipher.
  **Debugging rule this bought:** when a partner answers curl but resets our
  client, run the same request from inside the pod twice, over plain Java TLS
  and over HttpClient (the probe in TIC-117), before changing anything. If plain
  Java gets through, the difference is HttpClient's (its cipher filter first);
  `openssl s_client` alone cannot tell a protocol from a cipher problem.
- **A card checkout sends the booking's email as `authemail`** (`PaynowPaymentService.cardBuyerEmail`,
  2026-12-10, after integration 28396 went live): Paynow then signs the buyer in
  as a guest and skips its own "enter your email" page. Only a plain address
  (one `@`, a dotted domain, no spaces or control characters, ≤ 254); anything
  else, or none, sends nothing and Paynow asks as before. Express checkout keeps
  sending the merchant login (`PAYNOW_AUTH_EMAIL`). **A test-mode integration
  refuses any `authemail` but a merchant login, so it needs
  `PAYNOW_SEND_BUYER_EMAIL=false`** or every card payment fails. Booking's
  `userEmail` reaches payment-service through `OrderSnapshot.payerEmail`
  (null for marketplace and voucher orders, which Paynow does not take).
- **Paynow's URLs are pinned** to `PAYNOW_ALLOWED_HOSTS` (https; a plain-http
  base URL allows only itself, for tests): we POST to the poll and O'mari URLs
  server-side and redirect browsers to the page URL, so any other host is
  refused and never called.
- **Test mode:** a new integration is in test mode until Paynow sets it live
  (after one successful test payment). Card payments are FAKED there — only the
  merchant's own Paynow login can press "Faked Success" — so staging proves the
  integration, not real cards. OneMoney test numbers: 0771111111 (success 5 s),
  0772222222 (30 s), 0773333333 (cancelled), 0774444444 (insufficient balance at
  the start). `PAYNOW_AUTH_EMAIL` must be a merchant login email. O'mari has no
  test numbers.
- **Config** (`cell.zw.env`, IDs/keys/email per host): `PAYNOW_BASE_URL`,
  `PAYNOW_ALLOWED_HOSTS`, `PAYNOW_{USD,ZWG}_INTEGRATION_{ID,KEY}`,
  `PAYNOW_RESULT_URL` (absolute, with `/foundry`; production's value committed,
  staging overrides), `PAYNOW_RETURN_URL`, `PAYNOW_AUTH_EMAIL`, and staging's
  `PAYNOW_TEST_NUMBERS_ALLOWED=true` (local file only). Gateway routes
  `paynow-result-write-route` and `payment-otp-write-route` (IP-keyed,
  fail-safe, before the write catch-all; `GatewayRouteTableTest`). The result
  route's one bucket is Paynow's own address carrying every customer's updates,
  and after a confirm it is the only way a refund or dispute arrives, so it is
  sized for all of Paynow (50/s, burst 500), never EcoCash's notify 5/20: a 429
  there never reaches payment-service, and Paynow stops after ten resends.
- booking-service shows them as "Bank card (Paynow)", "OneMoney", "O'mari"
  (`PaymentMethods`), each under its own code.

## Pay from this number: `payerPhone` on the wallet rails (TIC-151)

**`POST /payments` takes an optional `payerPhone`. On ECOCASH, ONEMONEY and
OMARI the prompt (or O'mari's code) goes to that number instead of the order's
phone; the tickets still go to the order's phone.** Owner's go (2026-12-03):
buyers pay from another wallet (a parent, a second SIM, a friend after a
decline), and testers pay with Paynow's test numbers while their tickets still
reach their own WhatsApp.

- **Checked only on a wallet rail** (`PayerPhones.WALLET_RAILS`), in the
  controller, before anything is read: a Zimbabwean mobile in any spelling,
  stored `+263…` (`PayerPhones.canonical`), else 400 "Enter the number to pay
  from as a Zimbabwean mobile number, like 0771234567.". Ignored on the
  InnBucks code and the cards, which prompt no phone. Left out: the order's
  phone, exactly as before.
- **It replaces the order's phone everywhere the wallet is concerned**: the
  wire, `payment.customer_msisdn`, the per-number prompt limits (so a payer
  number is never a way round them), and Paynow's test-number refusal.
- **The decline hold is per number** (`requireNoRecentDecline` in both
  services): a payer number different from the declined attempt's number is
  not held, so a buyer tries another wallet at once. With no payer number the
  hold is as before (the order's phone is only known after the order is read,
  and the hold is checked before).
- **No new exposure:** `POST /bookings` already takes any phone, and the
  per-number limits bound how often one number can be prompted.
- **Since batch 4 (2026-12-17) the ORDER's phone is checked the same way**
  when no `payerPhone` is sent, before anything is held ("The payer number is
  checked, and an unqueryable EcoCash charge goes to an operator").
- No migration, payment-service only. Pinned by `PayerPhonesTest`, the
  `payerPhone` cases in `EcocashPaymentServiceTest`, `PaynowPaymentServiceTest`
  and `PaynowPaymentControllerTest`, and the Swagger example check in
  `PaymentControllerTest`.

## Veengu API reference — source of truth for payment integrations

**Two veengu API surfaces are pinned in-tree, and every veengu-backed
client MUST be modelled against the matching one** — not against ad-hoc
field names from a chat or a Postman export. If the wire shape we observe
in production diverges, update the JSON in-tree and ship the change in the
same PR as the client change so the contract test (per the WireMock
convention above) is anchored to a versioned source.

1. **`docs/api/veengu-openapi.json`** — the official **Veengu Platform
   Frontend API v3.1.0** (168 endpoints, 50 tags, contact `dev@veengu.com`,
   sandbox base URL `https://demo.veengu.cloud/api/`). The customer-session
   surface: what a logged-in app user does (P2P, purchase, top-up,
   statements, own KYC).
2. **`docs/api/veengu-integration-openapi.json`** — the official **Veengu
   Platform Integration API v3.1.0** (212 endpoints, 91 schemas, partner
   sandbox `https://veengu.cloud/integration/api`; instance base URL is
   provided by the platform tenant). The **B2B/server-to-server partner
   surface**: onboarding individuals/businesses, accounts/cards/
   beneficiaries, remittance & cash payout, incoming/outgoing/direct
   transfers, payroll, debit orders, reversals, callbacks. Auth is
   per-request headers — `V-Tenant` (tenant code) + `V-Access-Token`
   (partner API key; separate test/live keys), both provisioned by the
   platform tenant at partner onboarding (NOT self-service); optional
   `V-Profile` (act on behalf of a profile UUID discovered at
   registration/search) and `V-Api-Channel` (defaults to `MIDDLEWARE`).
   The access token can create financial transactions — env-var/secret
   custody only, never committed, per the A02 rules above.

Each spec is ~1 MB — too large to inline anywhere or grep usefully. Use
the snippets below
to inspect either file (swap the filename):

```bash
# List endpoints under a tag (try: "P2P", "Purchase", "Payout", "Top-Up account",
# "Outgoing transfer", "Direct transfer", "Cash Withdrawal", "Authentication management"):
python3 -c "
import json
spec = json.load(open('docs/api/veengu-openapi.json'))
TAG = 'P2P'
for p, ops in sorted(spec['paths'].items()):
    for m, op in ops.items():
        if m in {'get','post','put','patch','delete'} and TAG in op.get('tags', []):
            print(m.upper(), p, '->', op.get('summary'))
"

# Inspect a specific request / response schema by name:
python3 -c "
import json
spec = json.load(open('docs/api/veengu-openapi.json'))
print(json.dumps(spec['components']['schemas']['<SchemaName>'], indent=2))
"

# Dump every tag with its endpoint count (handy for orienting on a new area):
python3 -c "
import json, collections
spec = json.load(open('docs/api/veengu-openapi.json'))
c = collections.Counter()
for p, ops in spec['paths'].items():
    for m, op in ops.items():
        if m in {'get','post','put','patch','delete'}:
            for t in op.get('tags', []): c[t] += 1
for t, n in c.most_common(): print(f'{n:4d}  {t}')
"
```

Do NOT try to model every field of every veengu DTO —
trim aggressively to only what we actually consume on the wire, and let
the unknown fields fall through as ignored JSON. The pinned spec exists
so anyone can re-derive the shape they need without rediscovering it
from runtime traces.
