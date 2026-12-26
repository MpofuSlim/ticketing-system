# SLOs & alert runbook

Every page-able alert in [`alerts.yaml`](alerts.yaml) anchors here. When a
page fires, the responder lands on the matching `#section` and gets:

1. What the alert means in plain words.
2. The first thing to check.
3. The escalation path.

## SLO targets

| Surface                             | SLI                                                              | SLO    | Window |
| ----------------------------------- | ---------------------------------------------------------------- | ------ | ------ |
| Customer-facing HTTP (gateway out)  | `non-5xx` ratio over all `http_server_requests_seconds_count`    | 99.9%  | 30d    |
| `/payments/shop-checkout`           | p95 of `payment_shop_checkout_duration_seconds_bucket`            | < 1 s  | 30d    |
| Loyalty earn (PURCHASE)             | non-error rate of `loyalty_transaction_posted_total{type=PURCHASE}` | 99.95% | 30d    |
| Each service                        | `up{job="<svc>"}` == 1                                            | 99.9%  | 30d    |

Error budget burn (>2× normal rate for 1h) trips the ticket-tier alerts;
catastrophic burn (>14.4× — exhausts a 30d budget in 2 days) trips the
page-tier alerts. Tune the multipliers in `alerts.yaml` once you have a
month of real traffic to baseline against.

The current rules use threshold-based alerts (e.g. p95 > 1s) rather than
budget-burn alerts to keep the entry-level setup readable. Once a real
SRE workflow is in place, switch to multi-window multi-burn-rate
(<https://sre.google/workbook/alerting-on-slos/>).

## Severity legend

- **page** — wake someone up. Customer impact is happening now.
- **ticket** — create a ticket for the next business day. Symptom isn't
  customer-visible yet, but the trend will be if ignored.

---

## Runbook entries

### `ServiceDown`

Prometheus can't scrape `<service>` for 2 minutes.

1. Check the pod / container status. If it's in `CrashLoopBackOff`,
   pull the last 200 lines of logs (the JSON pipeline now lets you
   filter by `service` + `level=ERROR` in Loki/CloudWatch Insights).
2. If the process is up but `/actuator/health` is `DOWN`, look at the
   `components` block in the response — the health indicator that's
   red points at the root cause (DB, Redis, etc.).
3. Restart only after capturing a heap dump if memory looked high
   beforehand (see `JvmHeapPressure`).

### `ServiceCrashLooping`

Also used by `ServiceRestartsUnmonitored`. The service's JVM started again at
least twice in 30 minutes (`process_start_time_seconds` moved twice). One
restart is a deploy, a `kubectl set env` or a `rollout restart` and never
fires this; two in half an hour is a service that keeps dying, or a deploy
followed straight away by a rollback.

1. Was it a deploy? `kubectl -n ticketing rollout history deployment/<service>`
   and the image it runs now:
   `kubectl -n ticketing get deploy <service> -o jsonpath='{.spec.template.spec.containers[0].image}'`.
2. Why did the last one die? `kubectl -n ticketing describe pod -l app=<service> | grep -A6 'Last State'`.
   `Reason: OOMKilled` is the container passing its memory limit: check the
   heap setting is `MaxRAMPercentage=55.0` with a 1Gi limit
   (CLAUDE.md, "JVM memory"), and `JvmHeapPressure`. `Error` with an exit
   code is a crash: `kubectl -n ticketing logs <pod> --previous | tail -100`.
3. If a deploy is the cause, roll back with `set image` to the previous pin.

`ServiceRestartsUnmonitored` (ticket): a running service reports no
`process_start_time_seconds`, so this alert cannot see it restart. Find it:
`count by (job) (process_start_time_seconds)` on the Prometheus page against
`up == 1`.

### `NodeMemoryLow`

Also used by `NodeMemoryCritical` (under 5% free for 2 minutes) and
`NodeMemoryUnmonitored`. Under 15% of the server's memory has been available
(`MemAvailable`, which counts reclaimable cache as free) for 10 minutes. When
it runs out, the kernel OOM-kills the largest process: a JVM or Postgres, with
no Java error and no log line.

1. What is using it: `kubectl top pods -n ticketing --sort-by=memory` (if
   metrics-server runs) or `free -m` and `ps aux --sort=-rss | head` on the host.
2. Has anything been killed already? `dmesg -T | grep -i 'killed process' | tail`
   on the host, and `ServiceCrashLooping`.
3. Every JVM has a 1Gi limit; the limits add up to more than the server holds,
   which is fine only while they do not all fill at once. Lower load first
   (pause a bulk job, wait out a sale burst), then restart the largest
   service if it keeps growing (`kubectl -n ticketing rollout restart deployment/<service>`).
4. If it comes back, the server needs more memory or fewer pods: that is a
   capacity decision, not a restart.

`NodeMemoryUnmonitored` (ticket): no `node_memory_MemAvailable_bytes` series.
The node-clock exporter must run with `--collector.meminfo`
(`deploy/k8s/monitoring/monitoring.yaml`); see `NodeClockUnmonitored` for
checking the exporter itself.

### How alerts reach a person

Prometheus evaluates the rules and hands firing alerts to Alertmanager, which
groups them and calls the `alert-notifier` (`prometheus/alert-notifier/`).
That pod sends through the InnBucks notification API: an SMS for every `page`
alert to the numbers in the `alert-notifier` Secret (production only), and an
email for every alert. Until 2026-11-17 Alertmanager sent every alert to a
placeholder address and nobody was told anything.

If texts stop arriving:

1. `kubectl -n ticketing get pods -l app=alert-notifier`: not Ready means it
   cannot deliver. Its log says why:
   `kubectl -n ticketing logs deploy/alert-notifier | grep -E 'NOT READY|failed'`.
2. `kubectl -n ticketing logs deploy/alertmanager | grep 'Notify for alerts failed'`:
   Alertmanager could not reach the notifier, or the notifier answered 502
   (the notification API refused or was unreachable; its log names the
   HTTP status).
3. Send a test page through the whole path:
   `kubectl -n ticketing exec deploy/alertmanager -- amtool alert add AlertPathTest severity=page job=test --annotation=summary='Test alert, please ignore' --alertmanager.url=http://localhost:9093`.
   A text arrives within a minute, and a RESOLVED one about 5 minutes later.

Mute a known alert for a while (silences live in Alertmanager's memory, so
`scripts/apply-monitoring.sh`, which restarts it, clears them):
`kubectl -n ticketing exec deploy/alertmanager -- amtool silence add alertname=<name> --duration=2h --comment='<why>' --alertmanager.url=http://localhost:9093`.

This path is inside the server. If the server itself stops, nothing here can
say so.

### `HighHttp5xxRate`

A backend service is throwing > 1% 5xx for 5 minutes.

1. Open Sentry → filter by service. Top issue is almost always the
   cause.
2. If Sentry shows nothing new, check the matching trace in
   Tempo/Jaeger via the `traceId` MDC on a recent error log.
3. Cross-reference against `HikariPoolExhausted`, `JvmHeapPressure`,
   and any infrastructure pages that fired in the same window.

### `ShopCheckoutP95Slow`

The end-to-end shop payment p95 has crossed 1 second. Customers will
notice — POS terminals appear "stuck".

1. Check `payment_shop_checkout_total{outcome="loyalty_unavailable"}`
   — if non-zero, loyalty-service is the cause; see
   `LoyaltyUnavailableFromPayment` below.
2. If loyalty is fine, look at the trace breakdown: `payment-service →
   loyalty-service → DB`. The slowest span is the cause. Common ones:
   - JPA N+1 on the loyalty side (look for repeated SELECTs in the span)
   - DB lock contention (look at PgBouncer queue depth)
   - GC pause (correlate with `JvmHeapPressure`)
3. If everything individually looks fast but the total is slow,
   suspect interceptor / filter overhead.

### `LoyaltyUnavailableFromPayment`

payment-service tried to call loyalty-service and got a 503 or network
timeout. **Customers cannot pay** while this is firing.

1. Check `ServiceDown{job="loyalty-service"}` — if firing, treat that
   as the root cause and follow its runbook.
2. If loyalty-service is up, the issue is between the two pods: DNS,
   network policy, service mesh. Curl from a payment-service pod:
   `curl -v http://loyalty-service:8086/actuator/health`.
3. There is no fall-back. A shop checkout spends points (it takes no
   cash), so it cannot complete without loyalty-service. Customers can
   still pay with money at the till while loyalty is down.

### `ShopCheckoutRejectionSpike`

Loyalty rejected 5× its baseline number of checkouts. The `reason`
label tells you which:

- `MERCHANT_INACTIVE` — someone deactivated a merchant. Likely
  intentional but worth confirming with merchant ops.
- `SHOP_INACTIVE` — same, but at shop level.
- `USER_BLOCKED` — a single fraud rule is suddenly matching a lot of
  customers; cross-check `FraudRejectionsHigh`.
- `BAD_AMOUNT` / `RECIPIENT_REQUIRED` — a POS integration is sending
  malformed requests. Find the merchant_id in the spans and call them.
- `INSUFFICIENT_BALANCE` — many customers tried to redeem more than
  they had. Likely a frontend / app regression that mis-displays the
  balance.

### `FraudRejectionsHigh`

`loyalty_fraud_rejected_total` is firing > 0.5/s sustained. Either an
attack or a regression in our signing/QR generation. Look at the
`reason` tag:

- `BAD_SIGNATURE` — someone is replaying / forging vouchers. Rotate
  `LOYALTY_VOUCHER_SECRET` if confirmed external.
- `EXPIRED` at high rate — clock skew between pods, or the issuer
  service is stamping wrong expiry timestamps.
- `VELOCITY_LIMIT` — a single customer/merchant pair is hitting the
  per-window cap; investigate before relaxing.

### `PointsEarnedFlatlined`

PURCHASE transactions keep posting but the rules engine returns 0
points for all of them. This is almost always a config error:

1. `GET /loyalty/rules` for the affected tenant. Is there an active
   PURCHASE rule with a positive `pointsPerUnit`?
2. If yes, check whether a recent campaign override set the multiplier
   to 0 (a UI bug allowed it once before).
3. If no, restore the rule from the audit log.

### `HttpP99Slow`

A service's HTTP p99 has been above 2s for 15 minutes. The buckets stop at
5s, so a value of `+Inf` means "slower than 5s", not a broken query.

1. Break it down by endpoint:
   `histogram_quantile(0.99, sum by (le, uri) (rate(http_server_requests_seconds_bucket{job="<svc>"}[5m])))`.
   One `uri` dominating is the usual case — a CSV export or report is
   expected to be slow; a hot read path is not.
2. Cross-check `HikariPoolExhausted` (waiting for a connection shows up as
   latency, not errors) and `JvmGcTimeHigh`.
3. If every endpoint is slow at once, look at the dependency they share:
   Postgres, Redis, or an upstream rail.

### `HikariPoolExhausted`

All DB connections held for > 1 minute. Requests are queueing and will
time out.

1. Find the slow query: `SELECT * FROM pg_stat_activity WHERE state =
   'active' ORDER BY query_start;` on Postgres.
2. If a single slow statement is the cause, `SELECT pg_cancel_backend(
   <pid>);` to free a connection while investigating.
3. Long-term fix is almost never "increase pool size" — it's an
   uncached query or a transaction that forgot to commit.

### `PostgresConnectionBudgetExceeded`

The Hikari pools the cell can open (or has open, for `PostgresConnectionsHigh`)
are near Postgres's `max_connections` (150, `deploy/k8s/01-infra.yaml`). Past
it, Postgres refuses the next connection with `FATAL: sorry, too many clients
already` — to whichever pool grows next, often a rollout's new pod or
booking/seat in a sale, and to an operator's `psql`, since every service
connects as the superuser and so can use the superuser-reserved slots too.

1. Compare the live pools with the manifests:
   `kubectl -n ticketing get deploy -o custom-columns='NAME:.metadata.name,REPLICAS:.spec.replicas,POOL:.spec.template.spec.containers[0].env[?(@.name=="DB_POOL_MAX")].value'`
   — every value should match `deploy/k8s` (PostgresConnectionBudgetTest pins
   those to fit). A pool raised or a replica added by hand is the usual cause.
2. See who holds what:
   `kubectl -n ticketing exec postgres-0 -- psql -U postgres -c "SELECT datname, state, count(*) FROM pg_stat_activity GROUP BY 1, 2 ORDER BY 3 DESC;"`
3. Fix by lowering a `DB_POOL_MAX` (`kubectl -n ticketing set env
   deployment/<svc> DB_POOL_MAX=<n>` restarts that service's pod, no Postgres
   restart) and committing the same value to the manifest. Raising
   `max_connections` restarts Postgres and costs ~5–10 MB per connection — the
   last resort (the test reads it from the manifest; move the two thresholds in
   `alerts.yaml` with it).

### `JvmHeapPressure`

Heap > 85% for 10 minutes. Next major GC will pause the app for
seconds.

1. Capture a heap dump *before* restarting:
   `jmap -dump:format=b,file=/tmp/heap.hprof <pid>`.
2. Rolling-restart the affected pod (k8s deployment patch with a
   no-op env var change works).
3. Analyse the dump after the incident. Common offenders: caches with
   no eviction, log appenders queueing under back-pressure, Hibernate
   first-level cache on a long-running transaction.

### `JvmGcTimeHigh`

The JVM has spent more than 5% of wall time in GC pauses for 10 minutes.
Usually the heap is too small for the live set, or something allocates
heavily (a large export, a bulk issue).

1. Check `JvmHeapPressure` for the same pod — high GC time with a nearly
   full heap means the live set no longer fits.
2. Confirm the collector: `kubectl -n ticketing exec deploy/<svc> -- java
   -XX:+PrintFlagsFinal -version | grep -E ' Use(Serial|G1)GC '`. The pods
   set `-XX:+UseG1GC`; SerialGC here means `JAVA_TOOL_OPTIONS` was lost.
3. If one endpoint correlates (see `HttpP99Slow`), fix that allocation
   before raising the memory limit.

### `OtelExportFailing`

Spans can't reach the OTel collector. App keeps running but you lose
trace visibility — every alert that says "look at the trace" becomes
guesswork until this is fixed.

1. Check `OTEL_EXPORTER_OTLP_TRACES_ENDPOINT` env var on the pod matches the
   live collector address.
2. Curl the collector from inside the pod:
   `curl -v $OTEL_EXPORTER_OTLP_TRACES_ENDPOINT`.
3. If the collector is up but rejecting: check its receive logs for
   schema/protocol mismatch (usually a major OTel version skew between
   SDK and collector).

### `RedisDown`

`redis-exporter` reports `redis_up == 0`: Redis itself is not answering.

What that does to the fleet, by family (CLAUDE.md, "Redis — noeviction"):
revocation reads (`auth:tokenver:*`, `auth:revoked:*`) fail OPEN until each
access token expires (≤ 15 min); booking/payment requests carrying an
`Idempotency-Key`, and seat holds, fail CLOSED (5xx); `/auth/exchange` answers
503; the login, support and voucher-guess limiters and the gateway's fail-safe
routes fall back to per-replica windows; the gateway's other routes lose their
limiter.

1. `kubectl -n ticketing get pod redis-0` and its events / logs. A pod
   OOM-killed by the container limit (not Redis's own maxmemory) shows as
   `OOMKilled` — the limit is too close to `maxmemory`; see `RedisMemoryHigh`.
2. Redis runs with `appendonly yes` on a PVC, so a restarted pod replays its AOF
   and comes back with every session-revocation key it had.

### `RedisExporterDown`

Prometheus cannot scrape `redis-exporter:9121`. Redis may be fine; what is
lost is every other alert in the `redis` group.
`kubectl -n ticketing get pod -l app=redis-exporter` and its logs (an auth
error means `REDIS_PASSWORD` in `cell-zw-secrets` changed — restart the
exporter).

### `RedisMemoryHigh`

Redis memory is above 75% (ticket) / 90% (page) of `maxmemory`. The policy is
`noeviction`, so at 100% Redis refuses every write (`RedisRefusingWrites`)
rather than dropping keys.

1. See where it goes: `kubectl -n ticketing exec redis-0 -- sh -c 'redis-cli --no-auth-warning -a "$REDIS_PASSWORD" INFO memory; redis-cli --no-auth-warning -a "$REDIS_PASSWORD" INFO keyspace'`.
   The expected bulk is the on-sale queues' places and the booking/payment
   idempotency entries (24 h TTL at most; ~350 bytes for a booking, ~2 KB for a
   payment); count the entries with
   `kubectl -n ticketing exec redis-0 -- sh -c 'redis-cli --no-auth-warning -a "$REDIS_PASSWORD" --scan --pattern "POST /*" --count 1000 | wc -l'`.
2. Every key carries a TTL, so memory drains on its own as they lapse; a
   sale spike recedes within 24 h. If it will not wait, raise `maxmemory`
   live — **only while it stays ≤ ~2/3 of the container memory limit**
   (`kubectl -n ticketing get sts redis -o jsonpath='{.spec.template.spec.containers[0].resources.limits.memory}'`):
   `kubectl -n ticketing exec redis-0 -- sh -c 'redis-cli --no-auth-warning -a "$REDIS_PASSWORD" CONFIG SET maxmemory <n>mb'`. Beyond that, raise the limit and
   `maxmemory` together in `deploy/k8s/01-infra.yaml` (restarts `redis-0`).
3. **Never** switch the policy to an evicting one to make room — that is the
   silent fail-open this setup exists to prevent.

### `RedisRefusingWrites`

Redis answered writes with `-OOM command not allowed when used memory >
'maxmemory'`. Each caller is on its Redis-outage path (see `RedisDown` for the
list) — the loud, fail-closed-where-it-matters outcome `noeviction` was chosen
for. Act as for `RedisMemoryHigh`: make room by raising `maxmemory`
within the container limit, then find what grew.

### `RedisEvictingKeys`

Redis evicted keys, or reports a `maxmemory-policy` other than `noeviction`.
Under `noeviction` this never happens, so the policy drifted — usually a pod
restarted from a manifest without the change, or a manual `CONFIG SET`.
Evicted keys may include session revocations (a signed-out or deactivated
account's tokens accepted again downstream) and idempotency keys (a retried
payment or booking processed twice).

1. Put it back: `kubectl -n ticketing exec redis-0 -- sh -c 'redis-cli --no-auth-warning -a "$REDIS_PASSWORD" CONFIG SET maxmemory-policy noeviction'`.
2. Check `deploy/k8s/01-infra.yaml` on the host says `noeviction` too, or the
   next restart reverts it.
3. Evicted revocations stop mattering once the access tokens they covered
   expire (≤ 15 min). An account that must be cut off downstream sooner gets
   its version re-published by hand:
   `SET auth:tokenver:<userUuid> <users.token_version> PX 604800000`.

### `RedisKeysWithoutTtl`

`redis_db_keys - redis_db_keys_expiring > 0` for an hour: something stored a
key with no TTL. Under `noeviction` such a key never leaves memory, and a
counter without a TTL (the old `auth:rl:*` INCR-then-EXPIRE race) is a
permanent lockout.

1. List them (O(keys) — run off-peak):
   ```sh
   kubectl -n ticketing exec redis-0 -- sh -c 'R="redis-cli --no-auth-warning -a $REDIS_PASSWORD"
     $R --scan --count 1000 | while read -r k; do [ "$($R PTTL "$k")" = "-1" ] && echo "$k"; done'
   ```
2. `auth:rl:*` leftovers are stale counters: `DEL` them (the current limiter
   heals one on its next hit anyway). Anything else: find the writer, fix it
   to set the TTL in the same command or script, then `DEL` or `PEXPIRE` the
   strays.

### `PostgresDown`

`postgres-exporter` cannot run a query on the cell's Postgres. Every service
keeps answering Prometheus, so `ServiceDown` stays quiet, but every booking,
payment, sign-in and loyalty call that touches the database fails.

1. `kubectl -n ticketing get pod postgres-0` and
   `kubectl -n ticketing describe pod postgres-0 | tail -20`. `OOMKilled` means
   the memory limit (`deploy/k8s/01-infra.yaml`) was reached; see the memory
   section of CLAUDE.md before raising it.
2. `kubectl -n ticketing logs postgres-0 --tail=50`. `No space left on device`
   is the disk: see `NodeDiskFilling`. `too many clients already` is the
   connection budget (`PostgresConnectionsHigh`).
3. `df -h /` on the server. A full disk stops Postgres.
4. When Postgres is back, the services reconnect on their own; restart one
   only if its pool stays broken.

### `PostgresExporterDown`

Prometheus cannot scrape `postgres-exporter:9187`. Postgres may be fine; what
is lost is `PostgresDown`.
`kubectl -n ticketing get pod -l app=postgres-exporter` and its logs (an
authentication error means `POSTGRES_PASSWORD` in `cell-zw-secrets` changed:
restart the exporter).

### `NodeDiskFilling`

Also used by `NodeDiskCritical` (90%, a page) and `NodeDiskUnmonitored`. The
server's root disk holds Postgres, Redis, Prometheus, every container image
and the system journal. When it fills, Postgres stops, and every service with
it. On 2026-12-09 production was at 84%: 34 GB of old container images and
2.2 GB of journal.

1. Where it goes: `sudo du -xh /var/lib --max-depth=1 | sort -h | tail`. The
   image store is `/var/lib/rancher/k3s/agent/containerd`; the database is
   under `/var/lib/rancher/k3s/storage` (**never delete anything there**).
2. Old images, safe to remove (a running container keeps its image; a
   rollback pulls an old one again from GHCR):
   `sudo k3s crictl --timeout 5m rmi --prune`.
3. The journal: `sudo journalctl --vacuum-size=500M`. It is capped at 500 MB
   by `/etc/systemd/journald.conf.d/size.conf` (`SystemMaxUse=500M`); create
   that file on a host that lacks it.
4. Old local backups: `ls -lh ~/backups/ticketing/`. The script keeps 7 days.
5. `df -h /` again.

### `BackupStale`

Also used by `BackupNeverRecorded`. No Postgres backup has succeeded for 26
hours, or none has ever been recorded on this server.

1. The cron job: `crontab -l | grep backup`. If it is missing, add it
   (header of `scripts/backup-postgres.sh`).
2. The log: `tail -20 ~/backups/backup.log`. `kubectl: command not found`
   means the cron line has no `PATH=`; `BACKUP_S3_URI is not set` means it has
   neither `BACKUP_S3_URI` nor `ALLOW_LOCAL_ONLY=1`.
3. Run it by hand and watch it:
   `ALLOW_LOCAL_ONLY=1 ~/ticketing-system/scripts/backup-postgres.sh` (or with
   `BACKUP_S3_URI=...`). It ends by writing the `backup-status` ConfigMap;
   `kubectl -n ticketing get configmap backup-status -o yaml` shows the time.
   The alert clears within a few minutes of a success.

### `NodeClockNotSynchronised`

Also used by `NodeClockOffsetHigh`. Nothing is correcting the node's clock, or
it is more than a second off its time source. Every pod reads the node's
clock: 2FA codes (TOTP allows one 30 s step either side), token expiry,
scheduled jobs and every stored timestamp. On 2026-10-30 production's chronyd
had been stopped since Jul 22. The clock was 63 s slow and every staff 2FA
sign-in failed with `Failed MFA attempt` in user-service's log.

On the node (EC2, Amazon Linux):

1. Confirm: `timedatectl | grep synchronized` (want `yes`) and
   `systemctl status chronyd --no-pager | head -4` (want `active (running)`).
2. Measure the drift without changing anything:
   `sudo chronyd -Q 'server 169.254.169.123 iburst'` prints
   `System clock wrong by N seconds`.
3. Find out why it stopped before starting it:
   `sudo journalctl -u chronyd --no-pager -n 20`, then the whole journal around
   the last `Stopped chronyd.service`. A stop that is not followed by a boot was
   someone's `systemctl stop` or a script, which can happen again.
4. Fix: `sudo systemctl enable --now chronyd`, wait about 10 s for a source,
   then `sudo chronyc makestep`. Check `chronyc tracking`: `Reference ID`
   should name `169.254.169.123` (Amazon Time Sync), and `Leap status` should
   be `Normal`. If `chronyc sources` lists nothing reachable, add
   `server 169.254.169.123 prefer iburst minpoll 4 maxpoll 4` to
   `/etc/chrony.conf` and restart chronyd.
5. Pods read the new time at once; nothing needs a restart. After a large
   step, sessions minted on the old clock may expire early or late, and people
   may have to sign in again. An account that hit the 2FA lockout (7 wrong codes,
   30 min) while the clock was off can wait it out, or be cleared in
   `user_service`:
   `UPDATE users SET mfa_failed_attempts = 0, mfa_locked_until = NULL WHERE email = '<email>';`

### `NodeClockUnmonitored`

Prometheus has no `node_timex_sync_status` series, so the clock alerts are
blind. Check the exporter: `kubectl -n ticketing get pods -l app=node-clock`,
its logs, and the `node-clock` job on the `/targets` page. The DaemonSet and
its headless Service come from `deploy/k8s/monitoring/`
(`scripts/apply-monitoring.sh`). Prometheus finds the pods by DNS, so a pod
that is not Ready is not scraped.

### `AuditIntegrityBroken`

A row in `audit_events` failed its `row_hmac` recompute — its **content**
was altered after write. The HMAC key lives in app config/env
(`AUDIT_HMAC_SECRET`), never in the DB, so an attacker with only DB write
access can't forge a matching tag. Page severity: treat as an incident.

1. Find the row(s): the verifier logs `AUDIT_ROW_TAMPERED id=… eventType=…`
   on the service that scanned (user-service or payment-service).
2. Rule out the benign cause first: was `AUDIT_HMAC_SECRET` rotated without
   re-sealing existing rows? A rotation invalidates every prior tag at once —
   you'll see a large `checked`-sized spike, not one or two rows. If so, this
   is a process failure, not an intrusion; re-seal or accept the gap and
   document it.
3. If it's a handful of rows: pull the DB write/audit log for those `id`s,
   diff against any replica/backup, and open a security incident — someone
   with DB write access edited the forensic log.

### `AuditChainBroken`

A `chain_hmac` link failed to recompute — a whole row was **deleted,
reordered, or truncated** from the append-only log (V32 hash-chaining).
`row_hmac` can't see this because the surviving rows are individually
intact; the chain catches it because each row is bound to its predecessor.
Ticket severity (surviving content is intact; can also be a benign
rotation).

1. Find the break point: the scanning service logs `AUDIT_CHAIN_BROKEN
   id=… eventType=…` at the row *after* the gap — the deleted/moved row sat
   immediately before it.
2. Cross-check `AuditIntegrityBroken`: a chain break with **no** content-tamper
   alert points at deletion/reordering specifically (content edits would trip
   both). A chain break across *many* rows at once is the rotation signature —
   `AUDIT_HMAC_SECRET` changed without re-chaining.
3. If it's a genuine gap: reconstruct the missing row from the gateway access
   log / OTel spans for that window, pull the DB write log to see who deleted
   it, and escalate to a security incident.

### `AuditWriteFailed`

**Trigger:** `security_audit_write_failed_total` moved — user-service could not
append a row to `audit_events` (the REQUIRES_NEW write threw: a database
outage, a lock timeout on `audit_chain_head`, a constraint violation).

- `mode="best_effort"`: the action went ahead **unrecorded**. Logins, logouts,
  MFA steps and most admin actions are deliberately never blocked by the audit
  path. Grep user-service for `AUDIT_WRITE_FAILED` for the event type and actor,
  and reconstruct the gap from the gateway access log / OTel spans.
- `mode="required"`: a change to who can do what — `USER_ROLES_CHANGED`,
  `ROLE_CREATED`, `ROLE_PERMISSIONS_CHANGED`, `ROLE_DELETED` — was **refused**
  with `503 audit_unavailable` and rolled back, because it may not happen
  unrecorded. Nothing to reconcile; the administrator retries once the audit
  path is healthy. A sustained run means role administration is down.

In both cases treat the cause as a database incident first (connectivity, pool
exhaustion, `audit_chain_head` lock contention).

### `TokenVersionPublishFailing`

**Trigger:** `user_tokenver_publish_failed_total` moved — user-service bumped a
`users.token_version` (deactivation, role change, password change or reset,
logout, MFA reset) but could not write `auth:tokenver:<userUuid>` to the shared
Redis. The publish runs after the database commit, so Postgres and
user-service's own JwtFilter are already correct; the gap is every OTHER
service, which fails open on a Redis miss and keeps accepting the ended
session's access token until it expires (at most the access-token TTL).

**Action:** treat as a Redis incident (connectivity, auth, memory). Grep
user-service for `Failed to publish token version` to see which users were
affected; nothing is retried, so if a specific deactivation must bite
downstream before the TTL runs out, `SET auth:tokenver:<userUuid>
<current token_version> PX 604800000` by hand once Redis is back — always with
the `PX` (the refresh-token lifetime): under `noeviction` a key without a TTL
never leaves (`RedisKeysWithoutTtl`).

The publish only ever RAISES the stored value (a Lua compare-and-set, so two
bumps whose after-commit writes land out of order cannot move it backwards). The
one time that bites: after restoring user-service's Postgres to an earlier
point, the published values can be higher than the restored ones, and
downstream would refuse those users' fresh tokens until their versions overtake.
Delete the keys as part of any such restore:
`redis-cli --scan --pattern 'auth:tokenver:*' | xargs -r -n 500 redis-cli DEL`.

### `PaymentAuditIntegrityBroken`

Same as `AuditIntegrityBroken` above, but on **payment-service**'s
`audit_events` — the money-movement log (code generation, confirmation,
failure, UNKNOWN status, settlement discrepancies). A content edit here is a
**money-movement incident**: someone altered the record of who was charged or
which settlement disagreed. Follow the `AuditIntegrityBroken` steps; the
verifier logs `AUDIT_ROW_TAMPERED` from payment-service, and the metric is
`payment_audit_integrity_broken_total`.

### `PaymentAuditChainBroken`

Same as `AuditChainBroken` above, but on **payment-service**'s `audit_events`
(V10 hash-chaining). A deleted/reordered money-movement row — e.g. the record
of a fraudulent confirmation removed to hide it. Follow the `AuditChainBroken`
steps; the verifier logs `AUDIT_CHAIN_BROKEN` from payment-service, and the
metric is `payment_audit_chain_broken_total`. Cross-check
`PaymentAuditIntegrityBroken`: a chain break with no content-tamper alert
points at deletion specifically.

### `DeviceSecurityFraudDeskSignal`

**Trigger:** `device_security_fraud_desk_alerts_total{kind}` moved in 15m. Kinds:
`otp_velocity` (a number crossed 5 OTP challenges an hour / 20 a day — someone is
working that number, or bombing it), `sim_without_pin` (a correct OTP followed by
wrong PINs until staging locked the PIN — the SIM is in someone else's hands),
`otp_relay` (a code typed on a different phone than the one that asked for it).

**Action:** grep user-service logs for `FRAUD_DESK_ALERT` to get the masked number
and device id, then open `GET /admin/device-security/customers/{msisdn}`. The
phone is usually already paused (TEMP_BLOCKED) when blocks are enforced; decide
whether to ban it (`POST .../devices/{id}/ban`, FRAUD_SUSPECTED) and whether to
call the customer. In watch mode nothing was blocked — the signal is the only record.

### `DeviceSecurityPartnerKeyProbing`

**Trigger:** the broker or the *569# USSD service is presenting a missing or wrong
`x-api-key` on `/auth/client-service/**` or `/device-security/**`.

**Action:** check the `DEVICE_SECURITY_PARTNER_KEY_FAILURE` rows in `audit_events`
(path, presented key LENGTH, IP). A single IP with the right key length = a
partner running a stale key after a rotation; roll it. Many IPs or odd lengths =
probing; the edge limiter (`device-security-partner-route`) is holding, but confirm
the keys have not leaked and rotate if unsure.

### `DeviceSecurityNotificationsUndelivered`

**Trigger:** security notices (new phone bound, paused, blocked, unlocked,
removed, PIN set) failed on SMS and WhatsApp alike.

**Action:** treat as an SMS-gateway plus WhatsApp-gateway incident (see the OTP
delivery path). Nothing is retried: the decision log and the admin console remain
the record of what happened to each phone.

### `GatewayClientIpFallback`

**Trigger:** `gateway_client_ip_fallback_total{reason}` has risen for 10 minutes.
The gateway keys every per-IP rate limit on the `X-Real-IP` header the host
nginx sets (`ClientIpResolver`). Requests that fall back share one bucket per
route (`anonymous`, `anonymous-pre-auth`, `anonymous-payments-innbucks`). The
OTP, MFA, password-reset and `/payments/innbucks` limits then apply to everyone
at once: one caller can drain them, and an on-sale gets mass 429s.

- `reason="absent"`: requests arrive without `X-Real-IP`. Either nginx's gateway
  `location` lost its `proxy_set_header X-Real-IP $remote_addr;` line, or
  something other than that nginx is calling NodePort 30080 (a load test on the
  box, or a NodePort reachable from outside).
- `reason="invalid"`: `X-Real-IP` arrives but is not one IP address. It may hold
  a hostname, or two values that disagree (a second `proxy_set_header X-Real-IP`
  from an `include` or a server-level line with another variable).

**Action:** on each host, run `sudo nginx -T | grep -n -e proxy_pass -e
proxy_set_header -e include` and compare every gateway `location` with
`deploy/k8s/README.md` §3.1 step 2. Fix it, run `nginx -t`, then reload. Then
run the §3.1 **Verify** steps. If nginx is correct, check that 30080 cannot be
reached from outside the box (§3.1 step 3).

### `TicketNumberCollision`

**Trigger:** `booking_claim_reference_collision_total{reference="ticket"}` moved.
A `POST /bookings` claim generated a ticket number that `booking_items` already
held (`uk_booking_items_ticket_number`). The attempt rolled back, stock claim
included, and ran again with fresh references: up to 3 times, then `503
TRY_AGAIN`. A ticket number is the UTC date plus ten Crockford base32 symbols
from `SecureRandom` (`BookingReferences`), 50 bits a day, so a million tickets in
one day expect 4.4e-4 clashes. One clash is not bad luck. The generator has most
likely regressed: fewer or narrower symbols, or randomness that repeats (a fixed
seed, a non-cryptographic generator). Buyers are still served by the retry; the
danger is that the same regression makes ticket numbers guessable, and a ticket
number is the entry credential the gate admits on.

`reference="confirmation"` moving is expected and not alerted. A confirmation
number keeps its short `INN-yyyyMMdd-XXXXXX` shape because people type it at the
gate: 24 bits a day, so b bookings in one day expect about b²/33.5M clashes (27 at
30,000). Each one is retried with a fresh number and the buyer never sees it.
Look only if it runs far above that, or if `TRY_AGAIN` 503s appear.

**Action:** grep booking-service for `number collision`. Each line names the kind
of reference and the retry, never the value: the ticket number is a credential,
and the JDBC driver runs with `logServerErrorDetail=false` so the database error
does not print it either. Then diff `BookingReferences` and `TicketNumbers`
(common) between the running pin and the last good release: the alphabet must
still be 32 symbols, the tail 10 symbols, and the Spring bean built on
`SecureRandom`. If a change there is the cause, roll back to the previous pin
(CLAUDE.md, "Rolling back") and fix forward. If the generator is unchanged, look
for ticket numbers written outside it: a script or a migration inserting rows.

### `ExpirySkipping`

**Trigger:** `booking_expiry_skipped_total` moved — booking-service's expiry
sweep (`BookingExpirationService`) tried to cancel a lapsed PENDING hold and
its transaction failed. The sweep cancels each hold in a transaction of its
own, so the failure rolled back only that hold: its tickets stay claimed (they
read as sold) and it stays PENDING, while every other lapsed hold is still
cancelled. A hold skipped because a confirm or a cancel held its row is not
counted.

**Action:** grep booking-service for `Expiry sweep could not cancel` — each line
names the booking and the exception. The same booking failing every run points
at its data (a counter row the release cannot update, a constraint); many
bookings failing at once points at the database (connectivity, pool,
`lock_timeout`). Fix the cause; the next run retries every one of them. A
paying customer is never blocked by it: confirm honours a lapsed hold that is
still PENDING.

### `EcocashChargeUnqueryable`

**Trigger:** payment-service parked an EcoCash charge IN_DOUBT
(`payment_payments_ecocash_resolution_total{outcome="unqueryable_parked"}`):
the payment's stored phone number (or correlator) cannot be spliced into
EcoCash's status query, so no answer can ever come for it, and its prompt's
deadline has passed. The charge was sent with that same value, so EcoCash may
have prompted the phone and taken the money. The order's one payment slot stays
held (IN_DOUBT counts as active) until it is settled. New charges cannot get
here: since batch 4 the number is a canonical `+263…` mobile before it is sent
or stored. `PaymentStaleInDoubt` pages on the same row later.

**Action:** payment-service logs `UNQUERYABLE CHARGE parked IN_DOUBT` with the
payment reference and `clientCorrelator`. Look the charge up in EcoCash's
merchant records by that correlator (or the payment reference). Paid: confirm
the order by hand and set the row `SUCCEEDED` with EcoCash's reference. Not
paid (or refused): set it `FAILED`, which frees the order's slot. The row's
journal (`payment_event`) says what happened.

### `PaynowPaymentNeedsOperator`

**Trigger:** `payment_payments_paynow_resolution_total` moved with one of the
outcomes that change nothing automatically (`docs/api/paynow.md`):

- `paid_after_close` — Paynow reports a payment Paid that we had already
  closed (FAILED or EXPIRED): the customer paid, usually on Paynow's page after
  our deadline, and has no ticket from it. Found by Paynow's update or by the
  sweep's re-check of closed payments (24 h), or by the customer's own next
  read or payment attempt (a card attempt we closed is looked at again before
  the customer is answered). The payment's answer to the customer is "don't pay
  again; support will confirm or refund", and `POST /payments` for that booking
  answers the same on every rail and starts nothing, until you deal with it.
  After a refund the customer makes a new booking.
- `reversed_after_paid` — Paynow reports Refunded or Disputed after the booking
  was confirmed: the customer has tickets and the money has gone back or is held.
  Only Paynow's update brings this (nothing polls a confirmed payment), so a
  refund made in Paynow's portal with no case here means the update was lost:
  check the payment by hand.
- `reversed_before_paid` — Refunded or Disputed on a payment whose booking we
  never confirmed (open, or paid but its confirm still failing); parked IN_DOUBT,
  so the confirm-retry issues no tickets.
- `echo_mismatch` — a paid status whose amount or reference is not the
  payment's; parked IN_DOUBT, never confirmed.

**Action:** find the case. Pod logs do not survive a rollout, so start from the
database, not a grep:

- the operator workbasket, `GET /payments/internal/exceptions`
  (X-Internal-Token): paid-after-close and reversed-after-paid cases raised in
  the last 30 days are listed with `paymentRail` and their own `why`; the
  IN_DOUBT ones are under IN_DOUBT;
- or SQL, in database `payment_service`:
  `SELECT id, payment_reference, order_ref, status, payment_rail, paynow_reference, paynow_flagged_at FROM payment WHERE paynow_flagged_at IS NOT NULL ORDER BY paynow_flagged_at DESC;`
- the log line `[paynow] OPERATOR CASE` (outcome, payment reference, order) is
  there too while the pod lives. Search it as a fixed string, never a pattern
  (to grep, `[paynow]` is a set of letters):
  `kubectl -n ticketing logs deploy/payment-service | grep -F '[paynow] OPERATOR CASE'`.

A case is raised once per payment (`payment.paynow_flagged_at`). A later update
for a flagged payment is not checked again (it counts as
`payment_payments_paynow_result_update_total{outcome="ignored"}`); `already
raised` (INFO) appears only when two checks race. The payment's journal
(`payment_event`, database `payment_service`) carries the same note. Check the
transaction in the merchant's Paynow account by our payment reference (the
`reference` Paynow shows) or Paynow's own, then:

- paid after close: confirm the booking by hand if tickets are still available
  and the customer still wants them, or refund through Paynow;
- refunded or disputed after paid: decide with the organizer what happens to
  the tickets (a disputed payment's funds are held by Paynow until resolved);
- IN_DOUBT rows: resolve from Paynow's records before any confirm or refund.

### `ResurrectFailed`

**Trigger:** `booking_confirm_resurrected_total{outcome="failed"}` moved. A
payment confirmed a booking that had already been cancelled — its hold expired
(`reason="expired"`), the buyer cancelled it (`customer_cancelled`) or released
it (`buyer_released`) — and booking-service tried to bring it back, but could
not re-claim its tickets. The customer has paid and has no ticket.
payment-service keeps the payment `COMPLETED_UNCONFIRMED` and retries the
confirm every minute, so the counter keeps moving until the booking is resolved
(and `payment.payments.unconfirmed_retry{outcome=still_failing}` moves with it).

**Action:** grep booking-service for `Resurrect refused` — each line names the
booking and why:

- `not enough tickets left` — the category sold out after the cancellation.
  **Raising the category's capacity in seat-service does NOT help on its own:**
  booking-service's counter (`category_inventory.remaining`, database
  `booking_service`) is seeded from seat-service once, the first time the
  category is booked, and after that only claims and releases move it. What
  works:
  - free a ticket through booking-service — cancel a PENDING hold or reverse a
    CONFIRMED booking in that category. The release returns the ticket to the
    counter and the next retry (within a minute) claims it, unless a new
    booking claims it first;
  - if the venue really has the room: raise the capacity in seat-service so the
    two stay in step, THEN add the same number to the counter by hand, and
    write down why in the incident:
    `kubectl -n ticketing exec postgres-0 -- psql -U postgres -d booking_service -c "UPDATE category_inventory SET remaining = remaining + <n> WHERE category_id = '<category id>';"`
    (a counter raised past what the venue holds oversells it);
  - or refund the payment through the payment operator queue.
- `category no longer exists` — seat-service answered 200 with no data for a
  category; refund.
- no `Resurrect refused` line, but `seat-service ... fallback engaged` — seat-
  service could not be asked. **This is also how a DELETED category shows up**:
  seat-service answers 404 for it, and the Feign fallback reports that exactly
  like an outage, so the confirm is a 503 on every retry, for ever. If
  seat-service is up and the same booking keeps failing, check
  `GET /seat-categories/{id}` for each of its categories: a 404 there is a
  deleted category (refund).

An admin-reversed booking, or one cancelled before V25 (`cancel_reason` NULL),
is never resurrected and never counted here; its payment sits in the payment
operator queue as before.

**Right after the V25 rollout, check once for NULL reasons written by the old
pods.** For as long as an old booking-service pod runs beside a new one (the
rolling update's surge, after the new pod has applied V25), the old pod's sweep
and customer cancel write CANCELLED with `cancel_reason` NULL. Those are never
resurrected — a buyer who pays late for one is refused as before H2, and nothing
counts or alerts. List the paid-but-unconfirmed bookings, then the ones among
them the old pods cancelled (both clocks are UTC on the cell):

```sh
kubectl -n ticketing exec postgres-0 -- psql -U postgres -d payment_service -At -c \
  "SELECT order_ref FROM payment WHERE order_type = 'BOOKING' AND status = 'COMPLETED_UNCONFIRMED';"
kubectl -n ticketing exec postgres-0 -- psql -U postgres -d booking_service -c \
  "SELECT id, updated_at, cash_amount, availability_released FROM bookings
    WHERE id IN (<ids from above>) AND status = 'CANCELLED' AND cancel_reason IS NULL
      AND updated_at >= (SELECT installed_on FROM flyway_schema_history WHERE version = '25');"
```

A row there with `cash_amount` NULL was never confirmed, so it was an expiry or
a buyer cancel, never a reversal (reversal is of a CONFIRMED booking, and every
confirm sets `cash_amount`). To let the next retry resurrect it, give it the
reason by hand and note it in the incident:
`UPDATE bookings SET cancel_reason = 'EXPIRED', version = version + 1 WHERE id = '<id>' AND status = 'CANCELLED' AND cancel_reason IS NULL AND cash_amount IS NULL;`
(`EXPIRED` and `CUSTOMER_CANCELLED` resurrect alike; the reason only labels the
counter). Never set a reason on a row with `cash_amount` set: that is a refund.

### `HoldExtensionRefused`

**Trigger:** `booking_hold_extension_refused_total{reason="max_per_call"}` moved
— payment-service asked booking-service to hold a booking more than
`BOOKING_MAX_HOLD_EXTENSION` (default PT45M) from now. That bound sits above
every rail's instrument (card checkout, the longest, is 33 minutes), so it only
fires when a rail's TTL was raised without raising it. Every such payment was
refused (409, "Your booking has expired") before anything was minted, so
customers on that rail cannot pay at all.

**Action:** grep booking-service for `Hold extension refused, more than` — the
line shows the deadline asked for. Raise `BOOKING_MAX_HOLD_EXTENSION` above the
rail's real payable deadline + 3 minutes (one key in the `cell-zw` ConfigMap,
patched on its own, then roll booking-service), or lower the rail's TTL back.
Never raise it past `BOOKING_MAX_TOTAL_HOLD` (PT60M): a hold cannot outlive the
absolute cap anyway. `reason="max_total"` is not alerted: it is a buyer who
kept starting payments for an hour, refused by design (D26).

### `PartnerHoldingLedgerMismatch`

**Trigger:** InnRewards' daily partner holding reconciliation (V70) found
`ledger_difference` other than 0 for a currency. Expected in holding (Flow 1
sales confirmed into holding, minus uses paid out of it) is not what the unspent
voucher balances, the uses not yet paid to their merchants and the funded sales
with no voucher add up to. No outside event explains that: a money path wrote
something inconsistent, or someone edited a row by hand.

**Action:** read the run (InnBucks staff, SUPER_ADMIN):
`GET /loyalty/partner-vouchers/reconciliation?limit=7` shows each run's figures,
so the day the difference appeared narrows the search. Run it again by hand
after a fix: `POST /loyalty/partner-vouchers/reconciliation/run`. Look for a
voucher whose `remaining_balance` does not equal its face value minus its
SUCCESS uses, and for a redemption whose amount differs from what the voucher
lost. Treat it as a money incident; never "correct" a balance without finding
the write that broke it.

### `PartnerHoldingBankMismatch`

**Trigger:** the funding provider's holding balance differs from what our
records expect. Dormant until the real provider reports a balance (the
simulator does not). A leg the bank has booked and we have not yet recorded
(`fundingInFlight` on the run) can explain a small, short-lived difference.

**Action:** compare the run's `bankDifference` with `fundingInFlight` and the
stuck items. A difference that survives the next run is a reconciliation with
the provider's statement.

### `PartnerMoneyStuck`

**Trigger:** at the last reconciliation, an item was older than the stuck
threshold (`LOYALTY_VOUCHER_PARTNER_RECONCILIATION_STUCK_AFTER`, PT1H):
`kind="funding"` (a sale's payment with no answer, or an InnBucks code past its
expiry nothing closed), `settlement` (a use not paid to its merchant),
`payment` (a Flow 2 agent payment with no answer, or confirmed with no voucher),
`paid_without_voucher` (a funded sale whose voucher was never issued).

**Action:** `GET /loyalty/partner-vouchers/reconciliation` lists them live
(`stuckNow`, oldest first, with ids and references). The 15-second partner
reconciler retries every one of them; one that stays is a provider that does not
answer, or a settlement marked ATTENTION that needs an operator.

### `PartnerReconciliationFailed`

**Trigger:** the daily run threw (counted `outcome="failed"`). Nothing was
stored for that run.

**Action:** grep loyalty-service for `Partner holding reconciliation failed`,
fix the cause, then run it by hand: `POST /loyalty/partner-vouchers/reconciliation/run`.

### `PartnerReconciliationStale`

**Trigger:** no reconciliation has completed for two days on a pod that has run
one. The job runs at 04:17 UTC under ShedLock `partnerHoldingReconciliation`,
only where `LOYALTY_VOUCHER_PARTNER_ENABLED=true`.

**Action:** check `LOYALTY_VOUCHER_PARTNER_RECONCILIATION_ENABLED` and the
`shedlock` row for `partnerHoldingReconciliation` (a lock held past its
`lock_until` by a dead pod frees itself within 30 minutes).

### Floods

The `floods` group (TIC-185) says when someone is hammering the platform rather
than when something broke. Each alert emails, and `OutboundSmsFlood` texts. The
thresholds are first settings, well above this cell's ordinary traffic; after a
week, read each series' normal peak on the Prometheus graph page and set the
threshold at about five times it. A planned big on-sale can trip
`GatewayRequestFlood`, `BookingCreationFlood` and `GatewayRateLimitedSpike`:
silence those three in Alertmanager for the on-sale's window rather than raising
them.

**Finding who it is (every flood alert).** The gateway sees every request with
its real address (`X-Real-IP`). On the host, count the busiest addresses in the
nginx access log for the alert's window:
`sudo awk '{print $1}' /var/log/nginx/access.log | sort | uniq -c | sort -rn | head`.
A handful of addresses carrying most of the traffic is a bot; block them at
Cloudflare (Security, WAF, a custom rule on `ip.src`), which stops them before
they reach the box. Many addresses with one shared pattern (one path, one
user agent) call for a Cloudflare rate-limiting rule on that path instead.

### `GatewayRateLimitedSpike`

**Trigger:** more than 2 requests a second answered 429 by the gateway's limiters
for 10 minutes. Either a bot pushing past a limit (expected, and the limit is
holding), or real customers behind one carrier address meeting a limit sized for
one person.

**Action:** find the addresses (above). One or two addresses: block them. Many
addresses on one path during an on-sale: real buyers; raise that route's
`*_RATE_LIMIT_*` for the on-sale on the host and lower it afterwards.

### `GatewayRequestFlood`

**Trigger:** more than 150 requests a second through the gateway for 10 minutes.

**Action:** find the addresses (above) and the paths. If it is not a planned
on-sale, block at Cloudflare. Watch `HikariPoolExhausted`, `RedisMemoryHigh` and
`HighHttp5xxRate`: a flood that reaches the services shows there next.

### `BookingCreationFlood`

**Trigger:** more than one booking a second created for 15 minutes, box office
sales included. Every unpaid booking holds stock for up to its hold time, so a
stream of them makes an event look sold out.

**Action:** in booking-service's database, look at the newest PENDING bookings:
`SELECT event_id, count(*), count(DISTINCT phone_number) FROM bookings WHERE
status = 'PENDING' AND created_at > now() - interval '30 minutes' GROUP BY 1
ORDER BY 2 DESC;`. Many phones on one event, none paying, is bots holding
stock. Block the addresses (above). For an event under attack, InnBucks staff can
put it behind the queue (`PUT /events/{id}/queue`) and set a per-buyer limit
(`PUT /events/{id}/ticket-limit`), or pause its sales while the attack lasts.
Box office sales name their seller: `SELECT event_id, sold_by_name,
sold_by_agent_id, payment_rail, count(*) FROM bookings WHERE sold_by_user_uuid
IS NOT NULL AND created_at > now() - interval '30 minutes' GROUP BY 1, 2, 3, 4
ORDER BY 5 DESC;`. One selling faster than a person can: ask the organizer, who
can switch a sales agent off.

### `BookingLimitsRefusing`

**Trigger:** the per-number unpaid cap, the per-buyer ticket limit or the queue's
admission pass refused more than one booking every 5 seconds for 10 minutes.
The limits are holding; someone is working through numbers or skipping the
line.

**Action:** find the addresses (above) and block them. Nothing is broken.

### `OnSaleQueueFull`

**Trigger:** a buyer asked to join an event's queue and was answered
`QUEUE_FULL`. Either `BOOKING_QUEUE_MAX_WAITING` (100,000) people are waiting
for that one event, or every event's queue together holds
`BOOKING_QUEUE_MAX_PLACES` (150,000) places. Everyone already in a queue keeps
their place, and new buyers get in as the line moves; booking-service and Redis
are fine.

**Action:**
1. See which event it is and how long its line is. For each event in
   `kubectl -n ticketing exec redis-0 -- sh -c 'redis-cli --no-auth-warning -a "$REDIS_PASSWORD" SMEMBERS bq:events'`,
   `kubectl -n ticketing exec redis-0 -- sh -c 'redis-cli --no-auth-warning -a "$REDIS_PASSWORD" ZCARD "bq:{<event id>}:line"'`.
2. Are they buyers? `sum(rate(booking_queue_join_total{outcome="joined"}[5m]))`
   says how fast places are taken; find the addresses behind the joins (above,
   `POST /bookings/queue/`). A few addresses taking most of them is a script:
   block them. The places it took go on their own, 30 to 60 minutes after their
   turn comes.
3. Buyers: let them through faster by raising the event's rate
   (`PUT /events/{id}/queue`, `admitPerMinute`), as far as the seats and the
   payment partners allow.
4. To hold more people, raise the two settings on the host
   (`kubectl -n ticketing set env deployment/booking-service BOOKING_QUEUE_MAX_WAITING=… BOOKING_QUEUE_MAX_PLACES=…`)
   **only as far as Redis has room**: a place takes about 700 bytes, so 150,000
   are about 110 MB of its 256 MB. Past half of `maxmemory`, raise
   `maxmemory` first (`RedisMemoryHigh`).
5. Taking the queue off the event (`admitPerMinute: null`) lets everyone book at
   once, with no pass; its places are cleared from Redis an hour later.

### `UnpaidHoldsLapsing`

**Trigger:** more than 500 places were held and given back unpaid in the last
hour (`booking_expiry_places_released_total`).

**Action:** as `BookingCreationFlood`: find the event and the addresses, and
protect the event with the queue, a per-buyer limit or a sales pause.

### `RegistrationFlood`

**Trigger:** more than one business sign-up request every 10 seconds for 15
minutes. Each sign-up reserves a phone number and an email, and a phone code
sends an SMS.

**Action:** find the addresses (above) and block them. In user-service, junk
registrations stay pending: reject them from the Foundry portal's pending list
(`PUT /admin/users/{id}/reject`), which frees their phone and email.

### `PaymentPromptFlood`

**Trigger:** more than one EcoCash, OneMoney or O'mari prompt every 2 seconds for
10 minutes. Each one puts a PIN prompt or a code on someone's phone.

**Action:** in payment-service's database, look at the newest wallet payments:
`SELECT payment_rail, count(*), count(DISTINCT customer_msisdn) FROM payment
WHERE payment_rail IN ('ECOCASH','ONEMONEY','OMARI') AND created_at > now() -
interval '30 minutes' GROUP BY 1;`. Many numbers, few paid: someone is prompting
strangers. Block the addresses (above). To stop a rail outright while it lasts,
switch the rail off on the host (blank its credentials) and tell the frontend
team.

### `PromptCapRefusing`

**Trigger:** the 5-prompts-per-number cap refused a payment start more than once
every 20 seconds for 10 minutes. Someone keeps aiming prompts at the same
numbers; the cap is holding.

**Action:** find the addresses (above) and block them.

### `OutboundMessageFlood`

**Trigger:** more than one message a second on one channel (`sms`, `whatsapp`,
`email`) for 15 minutes, counted by booking, user and payment
(`notification_messages_total`).

**Action:** find which service sends them: `sum by (job) (rate(notification_messages_total{outcome="sent"}[5m]))`.
Then find what triggers them in that service's logs (lapsed-hold notices,
ticket messages, sign-up codes, gate codes) and the addresses behind the
requests (above).

### `OutboundSmsFlood`

**Trigger:** more than 5 SMS a second for 10 minutes: 18,000 an hour, paid for by
us, many of them to strangers. Texts you.

**Action:** as `OutboundMessageFlood`, at once. If the source cannot be blocked
quickly, stop the sending service's SMS on the host until it can: SMS goes out
through the notification API on the `BANK_API_*` credentials.

### Abuse controls

The `abuse-controls` group follows the limits and holds added in the bot-abuse
review (2026-12-16). Every alert here is a ticket (email). The loyalty limits
ship in WATCH mode: `outcome="would_refuse"` means a request crossed a limit
and went ahead; `outcome="refused"` appears only on a host that enforces the
check. Before enforcing a check on a host, read a week of its `would_refuse`
there: that is what enforcing would have refused, partners' traffic included.
The queries below run in the `loyalty_service` database
(`kubectl -n ticketing exec -it postgres-0 -- psql -U <cell superuser> loyalty_service`).

### `LoyaltyIssuanceLimitCrossed`

**Trigger:** an earn crossed one of the issuance checks in the last hour. The
`check` label says which: `type` (an earn of type TRANSFER, REDEMPTION or
ADJUSTMENT), `sale_ceiling` (the sale's USD value), `points_ceiling` (points
one earn gives), `rate_ceiling` (points per USD after the rule's and the
campaign's multipliers), or `poster_budget` / `shop_budget` / `merchant_budget`
(points one till key or cashier, one shop, or one merchant issued in the rolling
window).

**Action:** loyalty-service logs one WARN per check and subject an hour:
grep it for `Issuance limit`. The line names the tenant, merchant, shop, poster
and the value against the limit (never a phone). Then look at what that poster
or shop issued:
`SELECT posted_by, shop_id, count(*), sum(points_delta) FROM loyalty_transactions WHERE status = 'POSTED' AND points_delta > 0 AND created_at > now() - interval '24 hours' GROUP BY 1, 2 ORDER BY 4 DESC LIMIT 20;`.
A burst of earns from one till key with round amounts, or to many new phones,
is a bot or a leaked key: revoke the till's POS key (`pos-keys:manage`) or
switch the shop off. A `rate_ceiling` crossing is usually a rule or campaign set
with a huge multiplier: fix the rule. A real large sale means the limit is too
low for that merchant: raise it on the host (`LOYALTY_EARN_*`,
`LOYALTY_ISSUANCE_*`).

### `LoyaltyTransferValueLimitCrossed`

**Trigger:** a points transfer crossed a value limit in the last hour:
`check="per_transfer"` (more than `LOYALTY_TRANSFER_MAX_POINTS_PER_TRANSFER` in
one transfer) or `per_window` (more than `LOYALTY_TRANSFER_MAX_POINTS_PER_WINDOW`
sent from one wallet in the window).

**Action:** grep loyalty-service for `Transfer value limit` to find the wallet,
then read what it sent:
`SELECT created_at, delta FROM points_ledger WHERE wallet_id = '<wallet>' AND reason = 'transfer-out' AND created_at > now() - interval '24 hours' ORDER BY created_at DESC;`.
A wallet draining in large transfers to many numbers is the shape of a taken
account or a points-laundering bot: support puts the phone under a fraud hold
(`POST /loyalty/support/lookups/{lookupId}/block`), which also signs it out.

### `LoyaltyPhoneHeldAutomatically`

**Trigger:** the fraud velocity rule put at least one phone under a hold in the
last 30 minutes (`loyalty_phone_hold_total{action="placed",kind="automatic"}`).
Only a customer's own proven phone is ever held, after repeated guessed or
someone else's voucher codes. A held phone cannot earn or spend in any
programme, can still receive points and vouchers, and is signed out of every
loyalty session.

**Action:** see which phones and why:
`SELECT phone_number, held_at, tenant_id, note FROM phone_holds WHERE kind = 'AUTOMATIC' ORDER BY held_at DESC LIMIT 20;`
and their attempts:
`SELECT created_at, reason, tenant_id FROM fraud_attempts WHERE caller_phone = '<phone>' ORDER BY created_at DESC LIMIT 20;`.
A run of `INVALID_CODE` is guessing, and the hold is right. A real customer who
was refused for something else has a support supervisor lift it from the support
console (or SUPER_ADMIN through `POST /loyalty/users/{userId}/unblock`), which
releases every programme. Many phones held within minutes of each other is
either a bot run with many numbers or a fault in what the rule counts: read
the attempts before lifting any of them.

### `ShopCheckoutPhoneProofRefused`

**Trigger:** payment-service has refused points spends at shop checkout with
`403 PHONE_NOT_PROVEN` for 15 minutes: the session named a phone that no phone
proof stands behind (a shop-staff or Foundry account's typed phone, a password
sign-in to a customer account), or a loyalty session of a phone that was signed
out. Nothing was spent.

**Action:** grep payment-service for `shop-checkout refused: the session did
not prove its phone`. If `payment_loyalty_session_revocation_total{outcome="revoked"}`
rises with it, these are signed-out phones (held for fraud, or signed out by
support) still trying to spend: expected, and the hold or sign-out is working.
A steady stream from one client is an app sending a token that is not a Super
app session: the client must sign in through `/auth/exchange`, whose sessions
user-service marks `phoneProof: true`. If every Super app checkout is refused at
once, check that user-service runs a build that mints the `phoneProof` claim
(ticketing #921). Many numbers from a few addresses is someone trying other
people's numbers: block the addresses at Cloudflare (see Floods).

### `PhoneSignOutNotEnforced`

**Trigger:** loyalty-service could not record a phone's sign-out cutoff
(`outcome="unavailable"`: no Redis; `failed`: the Redis write failed), or
payment-service could not read one (`unavailable`). The refresh chains were
still revoked in the database; the signed-out phone's access tokens keep
working until they expire (at most 12 hours).

**Action:** check Redis first (`RedisDown`, `RedisRefusingWrites`,
`RedisMemoryHigh`). Once Redis is back, a sign-out that mattered (a lost or
stolen phone) is run again from the support console: it writes the cutoff even
when the phone has no session left. The cutoff keys carry their own TTL, so
nothing needs cleaning up.

### `OtpCellCeilingRefusing`

**Trigger:** user-service has sent `otp.cell-ceiling.per-hour` verification
codes to phones this clock hour (every number together) and is refusing every
further code until the hour ends (`user_otp_cell_ceiling_total{outcome="refused"}`).
Customers cannot sign in to the Super app by code, register, reset a password by
phone or sign in at the gate until then. It pages because it stops sign-ins.

**Action:** almost always SMS pumping: a bot asking for codes to many numbers.
1. See how many numbers asked this hour:
   `SELECT count(*) FROM otp_retry_attempts WHERE window_starts_at > now() - interval '1 hour';`
   (user_service). Hundreds of numbers no customer would use, or numbers outside
   the usual prefixes, is the bot.
2. Find the addresses in nginx's access log (`/auth/otp/request`,
   `/auth/gate/code`, `/auth/register/phone-code`, `/auth/password/forgot`) and
   block them at Cloudflare (`prometheus/slo.md#floods`).
3. Only if real traffic needs it: raise `OTP_CELL_CEILING_PER_HOUR` in the
   host's local cell file and `kubectl -n ticketing set env deployment/user-service
   OTP_CELL_CEILING_PER_HOUR=<n>` (one restart). Never set the mode to `watch`
   during an attack: that pays for every code the bot asks for.

### `OtpCellCeilingCrossed`

**Trigger:** in the last hour user-service sent codes past its hourly ceiling
because the host runs the ceiling in `watch` mode (`over_ceiling`), or sent
codes without asking it because Redis did not answer (`unavailable`).

**Action:** `unavailable`: check Redis first (`RedisDown`, `RedisRefusingWrites`).
`over_ceiling`: read the hour's volume as above and decide whether the ceiling
is too low for real traffic (raise it) or the host should enforce it
(`OTP_CELL_CEILING_MODE=enforce`).

### `PosKeyExchangeBudgetCrossed`

**Trigger:** in the last hour a POS API key exchanged for more tokens than
`pos-keys.exchange-budget.per-hour` (200) or `.per-day` (2000) allow
(`user_pos_key_exchange_budget_total{outcome}`). `would_refuse`: the host runs
the budget in `watch` mode (the default), so nothing was refused. `refused`: the
host enforces it, and that key's backend got `429 pos_key_rate_limited`.

**Action:** find the key: user-service logs `POS key exchange budget crossed`
(watch) or `reached` (enforce) with the key id. `GET /admin/pos-keys` names the
merchant. A real till needs about 4 tokens an hour: a partner that asks for one
per sale is a partner to talk to (reuse the token until `expiresIn`), not a
reason to raise the limit. A key minting thousands from addresses the merchant
does not use is a stolen key: revoke it (`DELETE /admin/pos-keys/{id}`), issue a
new one with an `allowedIps` list, and tell the merchant. Enforce on a host only
once a week of `would_refuse` shows no real partner crosses the budget
(`POS_KEY_EXCHANGE_BUDGET_MODE=enforce` in its local cell file).


### `LoyaltyMessagesSuppressed`

**Trigger:** for 30 minutes loyalty-service's customer-message guard has dropped
more than 10 messages an hour of one `kind` (`voucher`, `voucher_notice`,
`points`, `guest_checkout`, `tenant_member`) for one `reason`
(`loyalty_message_suppressed_total{reason,kind}`):
`recipient_budget` (one phone got `LOYALTY_MESSAGES_RECIPIENT_BUDGET`, 20, in the
window), `merchant_budget` (one merchant caused
`LOYALTY_MESSAGES_MERCHANT_BUDGET`, 10000) or `not_local_mobile` (recipients
that are not this cell's mobiles). The earn, voucher or transfer behind each
message went ahead; only the SMS or WhatsApp was not sent.

**Action:** the guard logs at DEBUG only, so start from the series. A
`recipient_budget` or `merchant_budget` run is someone making us message one
phone (or through one merchant) over and over: find the till or account in
loyalty-service's issuance and transfer logs for the same window
(`LoyaltyIssuanceLimitCrossed` above), and revoke the key or hold the phone.
`not_local_mobile` with `kind="voucher"` means vouchers whose holders were never
told their codes: a partner or till typing foreign numbers. Support can resend a
code once the recipient is right. Raise a budget only for a real merchant's
real volume, in the host's local cell file. `LOYALTY_MESSAGES_LOCAL_MOBILE_ONLY=false`
is the rollback lever, never a fix.

### `LoyaltyMessageBudgetUnavailable`

**Trigger:** for 10 minutes loyalty-service could not ask Redis for the message
budgets (`loyalty_message_budget_unavailable_total{kind}`) and sent every
message unchecked: the guard fails open, because a message is not a safety key.

**Action:** check Redis first (`RedisDown`, `RedisRefusingWrites`,
`RedisMemoryHigh`). Nothing needs cleaning up afterwards: the budget keys carry
their own TTL. While it lasts, watch `OutboundSmsFlood` and the notification
API's bill: nothing bounds a bot making us text one phone.

### `LoyaltyVoucherCodeDropped`

**Trigger:** loyalty-service's voucher delivery queue (`voucherDeliveryExecutor`,
1000 tasks, voucher codes only) was full and dropped at least one voucher code
message in the last 10 minutes
(`loyalty_notify_rejected_total{executor="voucher_delivery"}`). It pages: each
drop is a voucher, often one a customer paid for, whose holder never got the
code.

**Action:**
1. Find the drops: loyalty-service logs one WARN per dropped task naming the
   executor (`voucher_delivery`). `kubectl -n ticketing logs deploy/loyalty-service --since=30m | grep -i 'voucher_delivery'`.
2. Find what filled the queue: a bulk voucher issue or list upload of thousands
   of rows, or the notification API answering slowly (each send waits on it).
   `OutboundMessageFlood` and the notification API's own status say which.
3. Resend the codes once the queue has drained: the vouchers issued in the
   window are in `vouchers` (`SELECT id, assignee_phone, created_at FROM vouchers WHERE created_at > now() - interval '1 hour' ORDER BY created_at;`,
   loyalty_service); support resends a code from the support console. Never
   read a code out of the database to a caller.

### `LoyaltyLegacyVoucherSignatureAccepted`

**Trigger:** for a whole day, vouchers signed with the old placeholder secret
have kept being redeemed (`loyalty_voucher_legacy_signature_total{outcome="accepted"}`).
`VoucherSignatureRekeyJob` re-signs every such voucher within hours of a deploy
(`outcome="resigned"`), so after a day none should be left.

**Action:** check the job ran: loyalty-service logs "none left on the
placeholder secret" when it has nothing left to do. If it did, a voucher is
being redeemed whose row was written with the placeholder after the re-sign:
someone with database write access, or a restore of an old backup. Find it in
the redeem logs and treat it as a fraud question. If the job is off
(`LOYALTY_VOUCHER_REKEY_ENABLED=false`) or failing, fix that first. Only once
`accepted` stays flat, set `LOYALTY_VOUCHER_ACCEPT_LEGACY_SIGNATURE=false` in the
host's local cell file (one restart).

### `LoyaltyLookupLimitCrossed`

**Trigger:** for 15 minutes a caller's customer lookups by phone have kept
crossing its hourly or daily budget
(`loyalty_lookup_limit_total{caller,lookup,outcome}`). `caller` is `pos_key`
(a till's API key, watch by default), `staff` (a Foundry portal account,
enforced by default) or `support` (the bank's support portal, watch by
default). `would_refuse`: counted, nothing refused. `refused`: the caller got
`429 LOOKUP_LIMIT_EXCEEDED`.

**Action:** loyalty-service logs the breach once an hour per caller with a
hashed reference (`Lookup budget`); the key id or account comes from the POS
key or user tables. A POS key or staff account testing thousands of numbers is
enumerating customers: revoke the key, or deactivate the account. A partner
whose real traffic crosses the watch budget is a reason to raise it on that
host (`LOYALTY_LOOKUPS_POS_KEY_PER_HOUR`), never to enforce it without a POS
guide update.

### `LoyaltyQrLimitCrossed`

**Trigger:** for 15 minutes QR codes have kept being issued past the cap on
unused, unexpired codes per issuer
(`loyalty_qr_limit_total{check="live",caller,outcome}`). `till` (a merchant QR,
watch by default) or `customer` (a Super app transfer QR, enforced). TTL clamps
(`check="ttl"`) are left out: they refuse nothing.

**Action:** `SELECT issued_by, count(*) FROM qr_tokens WHERE used_at IS NULL AND expires_at > now() GROUP BY 1 ORDER BY 2 DESC LIMIT 10;`
(loyalty_service) names the issuers. A till issuing hundreds of codes nobody
scans is a broken integration or a script: talk to the merchant, or revoke the
key. Enforce on tills (`LOYALTY_QR_TILL_LIMITS=enforce`) only with a POS guide
update.

### `LoyaltyQrGuessing`

**Trigger:** for 15 minutes callers have kept consuming QR tokens that do not
exist past their hourly evidence budget (`LOYALTY_QR_MISS_EVIDENCE_PER_HOUR`,
20), so those misses are answered 404 with no fraud row
(`loyalty_qr_consume_miss_total{outcome="not_recorded"}`). A till scanning real
codes almost never misses; this is guessing.

**Action:** the misses within the budget are fraud rows:
`SELECT caller_phone, merchant_id, count(*) FROM fraud_attempts WHERE reason = 'QR_NOT_FOUND' AND created_at > now() - interval '1 hour' GROUP BY 1, 2 ORDER BY 3 DESC LIMIT 10;`
(loyalty_service). Revoke the till's key or hold the phone behind it.

### `LoyaltyLookupBudgetUnavailable`

**Trigger:** for 10 minutes loyalty-service could not ask Redis for the
per-caller lookup budgets (`loyalty_lookup_budget_unavailable_total{caller}`) or
the QR-miss evidence budget (`loyalty_qr_consume_miss_total{outcome="unchecked"}`).
Both fail open: every lookup went ahead and every miss was recorded.

**Action:** check Redis first (`RedisDown`, `RedisRefusingWrites`,
`RedisMemoryHigh`). The budget keys carry their own TTL; nothing to clean up.
While it lasts, nothing bounds how many numbers one key can test.

### Batches 4 and 6 of the bot-abuse review (loyalty-service)

The alerts below read the counters and gauges loyalty-service added in
InnRewards #314 (outage bounds), the kill switches that act, and the
caller-named access log with the staff voucher caps and the top issuers. The
access log now names the caller on every line (`<< METHOD path status=…
caller=… caller_id=… shop=… merchant=… ip=… code=…`), so for any refusal below, grep loyalty-service's log for
the code or the path first:
`kubectl -n ticketing logs deploy/loyalty-service --since=1h | grep '<CODE or path>'`.

**No alert on the voucher order purge.** `loyalty_retention_purged_rows_total{table="voucher_purchase_orders"}`
(note the `_rows` unit Micrometer adds) only moves when the nightly
`VoucherOrderPurgeJob` deletes something, and a quiet cell has nothing to
delete, so a flat line cannot tell "stopped" from "nothing abandoned". The job
writes no last-run time to alert on. A failed run is an ERROR line
(`Voucher order purge failed`), and a run that hit its batch cap a WARN.
Check it by hand (the job's own filter, with a week of margin on the 30 days'
retention; it should stay near 0):
`SELECT count(*) FROM voucher_purchase_orders o WHERE o.expires_at < now() - interval '37 days' AND o.status IN ('PENDING_PAYMENT','EXPIRED','CANCELLED') AND o.paid_at IS NULL AND o.voucher_id IS NULL AND o.partner_id IS NULL AND o.payment_ref IS NULL AND o.pay_at_redeem = FALSE AND o.reserved_code IS NULL;`. A last-run gauge in
loyalty-service, like `loyalty_partner_reconciliation_last_run_seconds`, would
make a `…Stale` alert possible.

### `LoyaltyLockWaitsRefused`

**Trigger:** more than 5 requests in 5 minutes answered `503 TRY_AGAIN`
because a database lock wait was refused (`loyalty_db_lock_refused_total{cause}`:
`lock_timeout` after `DB_LOCK_TIMEOUT` (5s), `deadlock`, `serialization`,
`other`). Nothing was written; the caller was told to retry after 2 seconds.

**Action:** loyalty-service WARNs each one (`A lock wait was refused`), with the
request's access line beside it. Many on one wallet or voucher is a burst of
requests on one row (a bot, or a till retrying in a loop): find the caller in
the access log. A steady spread across rows means something holds locks for
long: `SELECT pid, now() - xact_start AS age, state, left(query, 80) FROM pg_stat_activity WHERE datname = 'loyalty_service' AND xact_start IS NOT NULL ORDER BY age DESC LIMIT 10;`.
Deadlocks are a code bug: send the log lines to the InnRewards repo. Never raise
`DB_LOCK_TIMEOUT` to make this quiet.

### `LoyaltyExportFailed`

**Trigger:** a CSV export (`export="transactions"` or `"vouchers"`) failed after
its first row in the last 30 minutes (`loyalty_export_total{outcome="failed"}`).
The client's file is cut short with no marker, so it looks complete.

**Action:** loyalty-service logs the error with the request; the access line
names who ran it. Tell them to export again, a shorter range if it timed out
(`LOYALTY_EXPORT_STATEMENT_TIMEOUT`, 30s a page). Repeated failures on every
export are the database: check `PostgresDown` and slow queries.

### `LoyaltySweepPageFailed`

**Trigger:** a page of one of the paged sweeps (`voucher_expiry`,
`pending_heal`, `pending_age_out`; hourly) rolled back in the last hour
(`loyalty_sweep_pages_total{outcome="failed"}`). Its rows are tried again on the
next run.

**Action:** grep loyalty-service for `sweep: a page of` (or `reading a page
failed`): the exception says why. A voucher changed under the page (its
version) clears itself on the next run. The same page failing every hour is a
row the sweep cannot write: send the log to the InnRewards repo.

### `LoyaltySweepBacklog`

**Trigger:** the same sweep has stopped at its page cap
(`LOYALTY_SWEEP_MAX_PAGES`, 200 pages) with rows left in three hourly runs in a
row (`loyalty_sweep_pages_total{outcome="capped"}` in every 90 minutes for two
hours). One capped run after an outage is normal: the rest goes on the next.

**Action:** see how far behind it is:
`SELECT count(*) FROM vouchers WHERE status IN ('ISSUED','VIEWED','PARTIALLY_USED') AND expires_at < now();`
for `voucher_expiry`. A backlog that grows each hour means more rows fall due
than a run can move: something created them in bulk (a voucher bulk issue, a
wave of unregistered PENDING users from a bot). Find the source before raising
`LOYALTY_SWEEP_MAX_PAGES`, which makes each run longer.

### `LoyaltyVoucherOrderLimitCrossed`

**Trigger:** for 15 minutes voucher purchase orders have kept being created past
the cap on unpaid orders (`loyalty_voucher_order_limit_total{check,caller,outcome}`):
`check="caller"` (`LOYALTY_VOUCHER_ORDER_MAX_OPEN_PER_CALLER`, 10, per creating
account) or `check="payer"` (`…_PER_PAYER`, 10, per payer phone). `caller` is
`pos_key` (watch by default: counted, allowed) or `staff` (enforced: 429
`VOUCHER_ORDER_LIMIT_REACHED`).

**Action:** loyalty-service WARNs once an hour per subject (`Voucher order
limit`), with a hashed reference. Then:
`SELECT issuer_user_id, payer_phone, count(*) FROM voucher_purchase_orders WHERE status = 'PENDING_PAYMENT' AND expires_at > now() GROUP BY 1, 2 ORDER BY 3 DESC LIMIT 10;`.
A till key making orders nobody pays is a broken integration or a script:
revoke the key. Enforce on POS keys (`LOYALTY_VOUCHER_ORDER_POS_KEY_MODE=enforce`)
only with a POS guide update.

### `LoyaltyVoucherRefusalFlood`

**Trigger:** for 15 minutes callers have kept redeeming vouchers that are
expired, revoked or already redeemed past their hourly evidence budget
(`LOYALTY_REFUSAL_EVIDENCE_PER_HOUR`, 20), so those refusals write no
redemption or fraud row (`loyalty_voucher_refusal_evidence_total{reason,outcome="not_recorded"}`).
The caller still got the same refusal.

**Action:** the refusals within the budget are rows:
`SELECT caller_phone, merchant_id, reason, count(*) FROM fraud_attempts WHERE created_at > now() - interval '1 hour' GROUP BY 1, 2, 3 ORDER BY 4 DESC LIMIT 10;`
(loyalty_service), and the access log names the caller of each refused
redeem. One spent code replayed in a loop is a script or a stuck till: revoke
the key, hold the phone, or call the merchant.

### `LoyaltyKillSwitchWouldRefuse`

**Trigger:** for 30 minutes a partner caller has kept moving value somewhere
closed (`loyalty_kill_switch_total{gate,outcome="would_refuse"}`):
`tenant_suspended`, `merchant_inactive` or `shop_inactive`. A partner (a POS
key's till, the partner voucher API, the bank's support portal) runs in
`LOYALTY_KILL_SWITCH_PARTNER_MODE` (watch by default), so it was let through;
people are refused.

**Action:** loyalty-service WARNs once an hour per subject (`Kill switch`),
naming the tenant, merchant or shop and the caller kind. Either the place was
closed by mistake (or long ago, when closing it changed nothing): reopen it.
Or it is closed on purpose and the partner must stop: tell them, and only then
set `LOYALTY_KILL_SWITCH_PARTNER_MODE=enforce` on the host. The read-only
check: `SELECT id, code, status FROM tenants WHERE status <> 'ACTIVE'; SELECT id, name FROM merchants WHERE status <> 'ACTIVE'; SELECT id, merchant_id, name FROM shops WHERE status <> 'ACTIVE';`.

### `LoyaltyRuntimeSwitchOff`

**Trigger:** one of the five runtime off-switches (`transfers`, `adjustments`,
`exports`, `voucherIssue`, `customerMessages`) has been OFF for 24 hours
(`loyalty_kill_switch_off{switch} = 1`). An OFF switch refuses everyone with
`503 FEATURE_PAUSED` (customer messages are skipped instead).

**Action:** read who pulled it and why:
`GET /loyalty/admin/switches/history?name=<switch>` (SUPER_ADMIN), or
`SELECT * FROM runtime_switch_changes WHERE switch_name = '<switch>' ORDER BY changed_at DESC LIMIT 5;`.
If the abuse is over, turn it on: `PUT /loyalty/admin/switches/<switch>`
`{"enabled": true, "reason": "…"}`. If it must stay off, the ticket repeats
every 4 hours: say so to whoever receives it. A Prometheus restart within the
day keeps the 24-hour count (its `for` state is restored).

### `LoyaltyStagingFeatureOnProduction`

**Trigger:** for an hour a `LOYALTY_PRODUCTION=true` cell has run a staging-only
feature by its explicit opt-in (`loyalty_production_test_feature{feature} = 1`):
`simulated_funding` (partner vouchers issued with no money moved),
`public_test` (`/loyalty/public/**`, which reads and spends any phone's points)
or `retired_registration_mode` (partner registration that mints sessions on a
proof that does not hold). Staging never sets `LOYALTY_PRODUCTION`, so it never
fires there.

**Action:** find who set the opt-in (`LOYALTY_VOUCHER_PARTNER_SIMULATED_FUNDING_PRODUCTION_ALLOWED`,
`LOYALTY_PUBLIC_TEST_PRODUCTION_ALLOWED`,
`LOYALTY_PARTNER_REGISTRATION_RETIRED_MODE_PRODUCTION_ALLOWED`) and the
feature itself in production's local cell file, and why. Unless the owner
asked for it for a set time, clear BOTH the feature and its opt-in and restart
loyalty-service. Clearing only the feature is enough; clearing only the opt-in
stops the boot (the new pod refuses to start, the old one keeps serving).

### `LoyaltyVoucherActionLimitCrossed`

**Trigger:** in the last hour an operator passed the per-operator cap on staff
voucher actions (`loyalty_voucher_action_limit_total{action,caller,outcome}`):
`action="revoke"` (`LOYALTY_MAX_VOUCHER_REVOKES_PER_OPERATOR`, 50 a day) or
`"transfer"`; `caller` is `pos_key`, `shop_staff` or `staff` (Foundry portal).
`would_refuse`: watch mode, allowed. `refused`: `429 REVOKE_LIMIT_EXCEEDED` or
`TRANSFER_LIMIT_EXCEEDED`.

**Action:** loyalty-service WARNs once an hour per operator (`Voucher action
limit`), with the merchant, shop and a hashed reference; the access log names
the account. Ask the merchant whether the revokes or transfers were theirs. An
account revoking or re-pointing many customers' vouchers it did not issue is a
taken account: deactivate it, and support restores the vouchers.

### `LoyaltyVoucherActionLimitUnavailable`

**Trigger:** for 15 minutes staff voucher revokes or transfers have kept going
ahead with no cap check, because Redis could not answer
(`loyalty_voucher_action_limit_unavailable_total{action}`; the cap fails open).

**Action:** check Redis first (`RedisDown`, `RedisRefusingWrites`). While it
lasts, read who is revoking: `kubectl -n ticketing logs deploy/loyalty-service --since=30m | grep -E 'POST .*/vouchers/.*(revoke|transfer)'`.
The keys carry their own TTL; nothing to clean up.

### `LoyaltyPaidVouchersRevoked`

**Trigger:** more than 5 vouchers that a customer paid for (through a paid
voucher purchase order) were revoked while they still held value in the last
hour, by one kind of operator (`loyalty_voucher_paid_revoked_total{caller}`:
`pos_key`, `shop_staff`, `staff`, `super_admin`). Each holder was sent an SMS.
Revoking a paid voucher is not refused: whether staff may do it is the owner's
open decision.

**Action:** loyalty-service logs each one (`Paid voucher revoked`, the voucher,
merchant and caller kind). Ask the merchant why: a customer who paid and lost
the voucher is owed a refund or a new voucher. Many from one account is a
taken account or an insider: deactivate it.

### `LoyaltyRefusalsHigh`

**Trigger:** loyalty-service answered more than 200 requests in 10 minutes with
the same 403 or 429 code (`loyalty_http_refused_total{status,code}`). `403
FORBIDDEN` is a permission refusal (something calling endpoints its role may
not use); a domain code (`CROSS_TENANT`, `MERCHANT_INACTIVE`…) or a 429 code
(`LOOKUP_LIMIT_EXCEEDED`, `ISSUANCE_LIMIT_REACHED`…) names the check.

**Action:** every refused access line carries `code=<CODE>` and the caller:
`kubectl -n ticketing logs deploy/loyalty-service --since=15m | grep 'code=<CODE>' | grep -o 'caller=[^ ]* caller_id=[^ ]*' | sort | uniq -c | sort -rn | head`. One caller walking ids is a bot or a leaked
key: revoke it. A real client stuck retrying a 429 needs to be told about
`Retry-After`. The narrower limit alerts above usually fire too.

### `LoyaltyTopIssuerHigh`

**Trigger:** the merchant or shop that issued the most points in the last hour
issued more than a quarter of a day's issuance budget in that hour
(`loyalty_issuance_top_points{window="1h",rank="1"}`: above 5,000,000 points
for a merchant, 500,000 for a shop, against the default 24-hour budgets of
20,000,000 and 2,000,000, `LOYALTY_ISSUANCE_MERCHANT_BUDGET` /
`LOYALTY_ISSUANCE_SHOP_BUDGET`). The alert names it (`id`, joined from
`loyalty_issuance_top_subject`). The budgets run in watch mode, so nothing
stops it. Texts you. A host that raises its budgets should raise these
thresholds in the same change.

**Action:**
1. Who posted it:
   `SELECT posted_by, type, count(*), sum(points_delta) FROM loyalty_transactions WHERE (merchant_id = '<id>' OR shop_id = '<id>') AND points_delta > 0 AND created_at > now() - interval '1 hour' GROUP BY 1, 2 ORDER BY 4 DESC LIMIT 10;`
   (loyalty_service).
2. A till key or cashier minting large earns, or to many new phones: revoke the
   key (`pos-keys:manage`) or deactivate the account, then close the shop or
   merchant if it keeps going. A rule or campaign with a huge multiplier: fix
   the rule.
3. A real promotion with real sales: note it, and agree a higher budget for that
   merchant.
`LoyaltyIssuanceLimitCrossed` (a ticket) says when a budget itself is crossed.

### `LoyaltyTopIssuersStale`

**Trigger:** `IssuanceTopJob` (every 5 minutes, ShedLock `issuanceTop`) has not
refreshed the top-issuer series for more than 15 minutes
(`loyalty_issuance_top_refreshed`, the epoch second of the last refresh). The
series stay frozen, so `LoyaltyTopIssuerHigh` cannot see new minting. Never
refreshed (the job switched off with `LOYALTY_ISSUANCE_TOP_ENABLED=false`, or a
pod just started) stays quiet.

**Action:** grep loyalty-service for `Top-issuer refresh failed` (the
exception says why: usually a slow query or the database). A stuck ShedLock row
frees itself after 4 minutes (`lockAtMostFor`). With more than one replica, the
scrape may land on a pod that never refreshed: read every pod's value before
calling it stuck.

### `LoyaltyStaffVoucherGuessLock`

**Trigger:** in the last 30 minutes a staff identity (a till key, a cashier or
an admin account) entered enough unknown voucher codes
(`LOYALTY_VOUCHER_GUARD_MAX_FAILURES`, 5 in a minute) to be locked out of
redeeming for 30 minutes (`loyalty_voucher_guard_locked_total{kind="staff"}`).

**Action:** grep loyalty-service for `Voucher redemption locked for`: it names
the identity kind and a hashed reference; the access log of the same minute
names the account. Call the merchant: a cashier fighting a damaged code is
help; a till typing many different codes is a till being used to guess. Revoke
the key or deactivate the account.

### `LoyaltyVoucherGuessLockWave`

**Trigger:** more than 20 callers were locked out of voucher redeems for unknown
codes in 15 minutes (`loyalty_voucher_guard_locked_total`, any kind). One
guesser is one lock; this many is a campaign across many phones or accounts.
Texts you.

**Action:** the misses are fraud rows:
`SELECT caller_phone, merchant_id, count(*) FROM fraud_attempts WHERE reason = 'INVALID_CODE' AND created_at > now() - interval '30 minutes' GROUP BY 1, 2 ORDER BY 3 DESC LIMIT 20;`
(loyalty_service). The phones behind it are held automatically
(`LoyaltyPhoneHeldAutomatically`). Look for what they share (a merchant, an
address in the access log) and block that: the shop, the key, or the address at
the edge. If it keeps going, pull `voucherIssue` only if new codes are leaking;
the guard already stops each guesser.

### `LoyaltySessionReuse`

**Trigger:** more than 2 loyalty refresh tokens that were already spent were
presented again in 10 minutes (`loyalty_session_rejected_total{reason="reuse_detected"}`).
A replay is a stolen session; each chain was revoked, so the thief and the
owner were both signed out. The twin of `RefreshTokenReuse` (user-service).
Texts you.

**Action:** grep loyalty-service for `Loyalty refresh token REUSE detected`: it
names the masked phone and the chain. Many phones at once is a leak (a client
logging tokens, a compromised device fleet), not one thief: find what the phones
share. One phone again and again is a device with malware: support puts the
phone under a hold and the customer signs in again on a clean device. An app
release that refreshes twice in parallel shows up as many phones with exactly
one reuse each: tell the app team.

### `LoyaltyPresenceCodeLocked`

**Trigger:** more than 5 presence-code attempts in 15 minutes were refused
because the till, or every till at its outlet, was locked out after wrong codes
(`loyalty_presence_code_total{outcome="locked"}`: 5 wrong codes lock a till, 20
lock its outlet, for 30 minutes).

**Action:** grep loyalty-service for `Presence codes locked for`: it names the
identity (`till` or the outlet) and a hashed reference; the access log names the
till's key or account. A till still trying while locked is guessing customers'
codes or stuck in a retry loop: call the merchant, and revoke the key if it is
not theirs.
