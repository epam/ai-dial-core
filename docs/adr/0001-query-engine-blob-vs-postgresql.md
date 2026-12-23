# ADR 0001: Query engine on blob storage (evolution) vs PostgreSQL (revolution)

- **Status:** Proposed. The decision is final only after the benchmark spike (section 10) passes.
- **Date:** 2026-12-22
- **Deciders:** AI DIAL Core architects and tech leads

## Summary

DIAL clients need listings that are paginated (keyset, with a "has more" flag), sorted, filtered and searchable across conversations,
projects, the catalog, prompts, publications, scheduled runs and files, at a server-side p95 of 500 ms or less. Core
cannot do this today: listing is a raw blob prefix listing in key order.

We compared two options:
- **Evolution:** build a query engine on top of blob storage, using index documents cached in Redis and on each pod.
- **Revolution:** make PostgreSQL the system of record for metadata, while bodies and files stay in blob storage.

**Recommendation: revolution.** It scores 3.55 against 2.55 for evolution on the weighted scorecard, and wins with equal
weights too. After the review relaxed NFR-R and exact totals, and with the load at the expected level rather than the
assumed ceiling, it still leads, but by 0.35 instead of 1.00 (section 8). The deciding factors:
- It adds transactions and reference integrity, which Core lacks today. This is a weighted benefit, not a requirement.
- It meets the SLO at the 3-year ceiling without per-pod memory growing with the data.
- Adding a filter, a sort field or a resource type needs a migration, not new engine code.

It costs more, about 50–76 person-weeks against 41–62, and adds a mandatory datastore with real migration risk.
- The mandatory datastore is a product decision, which product and delivery take before the spike (section 3.1).
- The migration risk is mitigated by a mirror period and a per-type cutover.

Section 9 lists the conditions that would flip the decision.

**First step, before either option:** ship option 0 (section 9.1): titles and last activity in a per-bucket listing
document, plus server-side sort and filter for the caller's own bucket (#2519). It removes most of the visible cost
today, for about 8–12 person-weeks. Then measure the load before choosing between the two options.

---

## 1. Context: how Core stores and lists resources today

| Area | Today | Code |
|---|---|---|
| Storage layout | One blob per resource at `{bucketLocation}{typeGroup}/{path}`. Buckets: `Users/{sub}/`, `Keys/{key}/`, `public/`, `platform/`. 42 resource types. | `ResourceDescriptor.getAbsoluteFilePath`, `ResourceTypes`, `BucketBuilder` |
| Listing | jclouds prefix listing (`afterMarker`, `maxResults`, `/` delimiter) in the provider's lexicographic key order. Query parameters: `token`, `limit` (0–1000, default 100), `recursive`, `permissions`. No sort, filter or search. | `ResourceService.getFolderMetadata` (`ResourceService.java:381`), `BlobStorage.list` (`BlobStorage.java:373`), `ProxyUtil.metadataQuery` (`ProxyUtil.java:261`) |
| Listed fields | Name and URL from the key; `createdAt`, `updatedAt` and `author` from blob user metadata where the provider's listing returns it. `BlobStorage.list` does not request details, and S3's list call never returns user metadata, so there the timestamps fall back to the blob's own and `author` is missing. **Titles and custom fields exist only inside bodies.** Listings get no Redis overlay, so `updatedAt` can lag by the sync delay. | `ResourceService.storageToResourceMetadata`, `BlobStorage.list` |
| Shared with me | One flat, unpaginated JSON document per user and type (`shared_with_me/{group}/share`). The listing reads it, then loads metadata per item (Redis batches of 50, a blob HEAD on a miss). A folder share covers every descendant. | `ShareService.listSharedWithMe` (`:96`), `populateTimestamps` (`:766`), `getPermissions` (`:438`) |
| Public visibility | A folder is readable only if, for it and every ancestor folder that has rules, some rule matches the JWT's roles or an arbitrary claim (EQUAL, CONTAIN, REGEX). Org units (off by default, `orgUnits.enabled`) replace the rules inside them: folder read rules grant nothing under a unit, and only the role assignments at the nearest unit decide, with no inheritance from units above. Forbidden items are filtered out after listing. | `RuleService.evaluate` (`:171`), `AccessService.filterForbidden` (`:976`), `docs/org-units.md` |
| Write path | Bodies up to 1 MB are written **to Redis only** and uploaded later by a sync job (`syncDelay` 120 s, `syncPeriod` 60 s); a new resource first gets a 0-byte stub blob so that it shows up in listings. Bodies over 1 MB go straight to blob. | `ResourceService.java:830-839`, sync job around `:1365-1435`, `aidial.settings.json` `resources.*` |
| Atomicity | Per-key and per-bucket Redis locks (300 s lease). Nothing is atomic across resources: move (copy, then move or revoke shares and invitations, then delete), publish and share-accept are chains of separate writes. A move keeps shares and invitations only inside one bucket; a move to another bucket revokes them. Only single resources move; folders cannot be moved. Skills and projects commit atomically within one resource through a marker. | `LockService` (`LOCK_PERIOD`, `:34`), `ResourceOperationService.moveResource` (`:56`), `ShareService.acceptSharedResources` (`:364`), `ComplexResourceService` |
| Reference integrity | Deleting a resource revokes its shares and invitations. Nothing tracks references from a conversation to its files. `deleteFolder` does no share cleanup. | `ResourceOperationService.deleteResource` (`:206`) |
| Backup and migration | System export covers only the `public` and `platform` buckets. Blob JSON has no schema versioning; only the folder marker carries `schemaVersion=1`. | `docs/admin-system-export.md` |
| Missing concepts | Pins, favorites, unread marks, catalog version history and a scheduled-run type do not exist in Core. Topics exist only for deployments (models, applications, including custom ones): `descriptionKeywords`, which serve as catalog topics; toolsets, skills and conversations have none. Projects exist as complex resources: a project is a file tree, its conversations live inside that tree, and `complexResource.maxFiles` (default 100) bounds it. | `Deployment.descriptionKeywords`, `ComplexResourceService` |

## 2. Requirements

### 2.1 Non-functional requirements

| ID | Requirement |
|---|---|
| NFR-P | Server-side **p95 ≤ 500 ms per page** (limit 100, a keyset page with a "has more" flag) and **p99 ≤ 1 s**, for a heavy user at the 3-year ceiling, at peak load (about 500 query RPS steady, 1,500 RPS bursts, about 50 write RPS). Permission evaluation is part of the query. |
| NFR-S | 50k users and 2k projects. Each user may create up to 20 conversations and 5 applications or toolsets per day. Size for 3 years of data. |
| NFR-E | New filter and sort fields can be added to the API, and a new entity or resource type can be made queryable. |
| NFR-M | Data migration, backup and DR: **RPO ≤ 5 min, RTO ≤ 1 h**. |
| NFR-R | **A weighted criterion, not a gate** (scored under Reliability, section 8). Desirable: transactions across related metadata, and reference integrity for resource↔shares, user state (pins, favorites, unread), project↔contents, publication↔resources and versions. Soft references, where a dangling link is allowed, for conversation→attachments and application→toolsets or models. The meeting notes list these as topics to evaluate, and no use case in 2.2 breaks without them: today's application-level cleanup (section 1) is the baseline. |
| NFR-K | Risks: data loss, consistency drift, availability, migration and rollback, scale and cost, ACL leaks, team skills. |

#### 2.1.1 Where the numbers come from

Only three numbers come from the meeting notes. The rest are the author's assumptions, and they decide the result: the
ceiling is what makes the public index too large for one pod and puts evolution over 1 s. A check during review found
production traffic today (one cluster, last 7 days) one to two orders of magnitude below the assumed rates.

| ID | Number | Value | Source | Owner |
|---|---|---|---|---|
| N1 | Users | 50k | Meeting notes | — |
| N2 | Projects | 2k | Meeting notes | — |
| N3 | Page latency | p95 ≤ 500 ms | Meeting notes | — |
| A1 | Conversations per user per day, ceiling | 20 | Assumption | TBD |
| A2 | Applications or toolsets per user per day, ceiling | 5 | Assumption | TBD |
| A3 | Query rate | 500 RPS steady, 1,500 RPS bursts | Assumption | TBD |
| A4 | Write rate | 50 RPS | Assumption | TBD |
| A5 | Public share of conversations | 1% | Assumption | TBD |
| A6 | Expected load | 30% DAU, 5 conversations and 0.1 applications per active user per day | Assumption | TBD |
| A7 | Tail latency, recovery, horizon | p99 ≤ 1 s; RPO ≤ 5 min, RTO ≤ 1 h; 3 years | Assumption | TBD |

**Rule for replacing them:** each assumption becomes a measured production value times a growth factor that its owner
agrees, recorded here with the date and the installation it was measured on. Until then the decision is provisional.

| Measured today | Value | Installation and period |
|---|---|---|
| Conversations created per active user per day | TBD | TBD |
| Query RPS (listing endpoints), steady and peak | TBD | TBD |
| Write RPS (resource PUT, POST, DELETE) | TBD | TBD |
| Share of conversations under `public/` | TBD | TBD |

**Sensitivity to A1** (the other inputs as in section 3.2; 450 B per decoded evolution row, 0.8 KB per PostgreSQL row
with its indexes):

| Conversations per user per day | Conversations in 3 years | A heavy user's index, decoded | Public index at 1%, decoded | PostgreSQL, conversations and their files |
|---|---|---|---|---|
| 1 | ≈ 55 M | ≈ 0.5 MB | ≈ 0.25 GB | ≈ 90 GB |
| 10 | ≈ 550 M | ≈ 5 MB | ≈ 2.5 GB | ≈ 0.9 TB |
| 20 (today's ceiling) | ≈ 1.10 B | ≈ 10 MB | ≈ 5 GB | ≈ 1.75 TB |
| 100 | ≈ 5.5 B | ≈ 50 MB | ≈ 25 GB | ≈ 8.8 TB |

The "public index does not fit in a pod" argument against evolution starts at about 10 conversations per user per day
(2.5 GB per pod) and holds at 20 or more, at a 1% public share. Below that, both options fit and the comparison rests on
the other criteria.

### 2.2 Use cases restated as queries

Every use case is a query with five parts:
- **scope:** own, shared, public (Org) or config
- **filter**
- **search:** a case-insensitive substring match on title or name
- **sort**
- **page:** a keyset cursor, a limit and a "has more" flag. No exact total and no jump to page N: none of the use cases
  below needs them.

| ID | Use case | Scope | Filter / search | Sort |
|---|---|---|---|---|
| C1 | All conversations | own + shared (folders flattened) + allowed public | — | last activity desc |
| C2 | Tabs: All / Pinned / My chats / Shared / Organization | one or more of the scopes; Pinned joins user state | pinned flag | last activity desc |
| C3 | Chat vs scheduled-run | as C1 | `kind` | last activity desc |
| C4 | Search by title | as C1 | title contains | last activity desc |
| C5 | Unread marks | as C1 | per-row flag: `updatedAt > lastReadAt` and the last writer is not the caller | — |
| C6 | Titles | as C1 | title denormalized at write time | — |
| P1 | Projects list | own + shared + public projects | — | pinned first, then name / created desc / created asc |
| P2 | Project conversations | one project; its conversations are files of the project tree, so ≤ `maxFiles` | type = conversation | last change desc |
| P3 | Project artifacts | one project | type = artifact | created desc |
| P4 | Search context files | one project | name contains | name |
| P5 | Search pinned projects | pinned projects and their conversations | project name or chat title contains | pinned order |
| K1 | Catalog search | config deployments + own + shared + public apps, toolsets and skills | name contains; role restriction | — |
| K2 | Filter by topic and folder | as K1 | topic ∈ (`descriptionKeywords` for deployments; new field for toolsets and skills), folder prefix | — |
| K3 | Sort the catalog | as K1 | — | name / updated desc / created desc |
| K4 | Favorites | as K1 | joins the favorite flag | — |
| K5 | Model selector search | K1 limited to selectable types | name contains | name |
| K6 | Version history | one resource | — | updated desc |
| R1 | Prompts | own + shared | — | folder, then name |
| U1 | Publications | own publications, or the pending list for admins | — | publish date desc |
| U2 | Public folder tree | allowed public folders | — | name |
| S1 | Scheduled-task runs | own conversations with `kind = scheduled_run` for one task | task id | created asc or desc |
| F1 | Attachment search | own files (uploaded and generated) | name contains | updated desc |
| F2 | Documents of a content source | one folder | — | name |

The hardest queries are **C1 with C4** (a 3-way merge with folder flattening, a public ACL and keyset paging),
**K1 with K3** (config and storage merged) and **C2 Organization with search** (a large public set).

### 2.3 Not covered by this ADR

| Topic | Status here | Before the decision? |
|---|---|---|
| One entitlement model for all object types (meeting notes) | Not evaluated. Section 4.2 keeps today's model: folder rules, org units, shares and `allowedRoles`. A unified model would change section 4.2 in both options | No; a separate decision |
| Sharing model | Kept as it is: path-based shares and invitations, folder shares covering descendants | No |
| Change feed or notifications for new resources | Not evaluated. Core already publishes resource events to subscribers (`ResourceTopic`); neither option changes that | No |
| Audit of metadata changes | Not evaluated | No |
| Running cost in money | Not costed: a managed PostgreSQL primary with replicas and about 2 TB at the ceiling, against larger pods and Redis egress for evolution | **Yes**, with the measured load of section 2.1.1 |
| Admin UI lists | Not analysed: the use cases in 2.2 come from Chat only | **Yes**: collect them, then check them against section 2.2 |
| Server-side sort and filter on the metadata listing (#2519) | Covered for the caller's own bucket by option 0 (section 9.1) | — |

## 3. Assumptions

### 3.1 Decisions taken for this evaluation

- **PostgreSQL deployment:** mandatory managed PostgreSQL (RDS or Aurora, Azure Flexible Server, Cloud SQL), with
  Multi-AZ HA. No blob-only mode is kept. Redis stays in both options for locks, rate limits, the body cache and
  write-behind.
  - **This is a product decision, not a design detail.** Today Core needs blob storage and Redis only
    (`docs/storage-requirements.md`); revolution makes three mandatory stores. An installation without a managed
    database service must run PostgreSQL HA itself.
  - Owner: product and delivery (names TBD). It must be answered before the spike starts (section 10), because the
    spike cannot answer it, and a "no" ends revolution regardless of the benchmark (flip condition 1).
- **PostgreSQL's role:** system of record for metadata: path, owner, type, title, `kind`, timestamps, author, topics,
  shares, invitations, publications, user state and versions. Bodies and files stay in blob storage at today's path
  keys (section 6.2). A resource becomes visible when its PostgreSQL row commits.
- **Evolution design:** per-bucket, per-type index documents in blob, updated synchronously under the existing locks and
  cached in Redis. Each pod keeps decoded documents in an LRU, checked per request against a pipelined etag lookup in
  Redis. Core filters and sorts in memory.
- **API:** one new query API for both options, for example `POST /v1/query/{type}` with filters, sort, search, a
  cursor and a limit. The existing metadata listing stays unchanged.
- **Pagination:** keyset. The response carries an opaque cursor (the sort key and id of the last item) and `hasMore`,
  computed by fetching limit + 1 rows. There are no exact totals and no offsets: no use case needs them, and they were
  the costliest part of both designs. If a UI later needs a count, it gets a separate, cached count query. For the
  Organization tab that count reads up to the whole public set (11 M rows at the ceiling), so it would need a row
  counter per rule scope, as evolution keeps per shard.
- **Search:** a case-insensitive substring match on title or name only. Full-text and fuzzy ranking are out of scope.
- **Freshness:** read-your-writes for the caller's own changes; other users' changes may show up to about 5 s late.
- **Titles and `kind`:** extracted from the body on PUT in both options. A one-time backfill reads every body.
- **Write-behind:** metadata and index writes become synchronous and durable in both options. Bodies keep Redis
  write-behind, a pre-existing and shared risk; a reconcile job repairs rows whose body was lost.
- **Public ACL:** folder rules (outside org units) and org-unit role assignments (inside them) are compiled in Java per
  request into a set of allowed scopes, which is pushed into the query (section 4.2).
- **Organization and Shared tabs:** Organization means the readable items under `public/`. Shared means the items
  shared through invitations the caller accepted; shared folders are flattened into their items.
- **Catalog:** in both options, config deployments are projected into an in-memory index on each pod on every config
  reload, with their role restrictions as a filterable field. They are **not written to PostgreSQL**:
  - Config lives in memory on each pod, and every pod reloads it on its own timer (`config.reload`, 60 s by default),
    so there is no single writer.
  - A table of config rows would be a derived index (section 11) that holds one pod's view during a rollout.
  - A catalog query fetches limit + 1 rows past the cursor from storage and from the config projection (hundreds of
    rows), merges them by the sort key and cuts at limit + 1.
  - During a rollout each pod answers from its own config, as every other config-driven API does today.
- **3 years:** a sizing horizon only. Nothing is purged.
- **New concepts:** pins, favorites, unread, versions and run type get a data model in both options and are costed
  separately as "feature storage". Topics reuse `descriptionKeywords` for deployments and are a new field only for
  toolsets, skills and conversations.

### 3.2 Sizing

Formulas: D = 1,095 days (3 years); U = 50,000 users.

| Quantity | Ceiling | Expected (30% DAU, 5 conversations/day, 0.1 apps/day) |
|---|---|---|
| Conversations | U × 20 × D ≈ **1.10 B** | U × 0.3 × 5 × D ≈ **82 M** |
| Applications and toolsets | U × 5 × D ≈ **274 M** | U × 0.3 × 0.1 × D ≈ **1.6 M** |
| Files (assumed 1 attachment per conversation) | ≈ 1.10 B | ≈ 82 M |
| **Metadata rows in total** | **≈ 2.5 B** | **≈ 166 M** |
| A heavy user's own conversations | 20 × D ≈ **21.9 k** | average ≈ 1.6 k |
| Public items (assumed 1% of conversations, A5; **the most uncertain parameter, to be measured**) | ≈ 11 M | ≈ 0.8 M |
| Per-user state rows (one per opened resource) | ≈ 1.1 B (small rows) | ≈ 82 M |

**Bytes per row:**
- A PostgreSQL row with its indexes takes about 0.8 KB: about 350 B for the tuple, then the indexes: B-tree on
  (owner, type, last activity) about 60 B, the unique `(bucket, type, path)` index about 170 B (it also serves folder
  ranges, so there is no separate `text_pattern_ops` index), `pg_trgm` GIN on the title about
  150 B, primary key about 40 B.
- An evolution index row takes about 200 B as JSON, about 50 B compressed, and about 450 B once decoded on the Java
  heap.

| Store size | Ceiling | Expected |
|---|---|---|
| PostgreSQL metadata (all rows and indexes) | ≈ 2.0 TB, plus about 0.1 TB of user state | ≈ 135 GB |
| A heavy user's conversation index document (evolution) | 21.9 k × 200 B ≈ 4.4 MB JSON, about 1.1 MB compressed, ≈ 10 MB decoded | about 0.3 MB JSON, about 0.75 MB decoded |
| Public conversation index (evolution, decoded) | ≈ 5 GB, **too large for one pod** | ≈ 360 MB |

**The public share (A5) carries the case against evolution** (the 5 GB public index), so it is measured, not assumed:
- **How:** in a production installation, count the conversation blobs under `public/conversations/` and under
  `Users/*/conversations/`, and take the ratio. Core cannot enumerate user buckets today, so use the storage
  provider's inventory report (S3 Inventory, Azure Blob inventory, GCS Storage Insights) or a one-off listing script.
- **Where it goes:** the "measured today" table in section 2.1.1, then the public row above and the spike dataset
  (section 10).

| Public share | Public rows, ceiling | Evolution public index, decoded, ceiling | Public rows, expected | Evolution public index, decoded, expected |
|---|---|---|---|---|
| 0.1% | ≈ 1.1 M | ≈ 0.5 GB | ≈ 82 k | ≈ 37 MB |
| 1% (assumed) | ≈ 11 M | ≈ 5 GB | ≈ 0.8 M | ≈ 370 MB |
| 5% | ≈ 55 M | ≈ 25 GB | ≈ 4.1 M | ≈ 1.8 GB |
| 10% | ≈ 110 M | ≈ 49 GB | ≈ 8.2 M | ≈ 3.7 GB |

Revolution is less sensitive, but not immune: trigram search on the public partition grows roughly with the matching
rows, so the 10–60 ms estimate at 11 M rows becomes about 50–300 ms at 55 M (an extrapolation, not measured). Above a
few percent, revolution's public search needs the design change named in section 9.

## 4. The contract common to both options

### 4.1 Query API

```http
POST /v1/query/conversations
{
  "scopes": ["own", "shared", "public"],        // or tab: "all" | "pinned" | "mine" | "shared" | "organization"
  "filter": { "kind": "chat", "pinned": true, "topic": ["finance"], "folder": "Projects/X/" },
  "search": "budget",                           // case-insensitive substring of title/name
  "sort": [{ "field": "lastActivityAt", "dir": "desc" }],
  "cursor": null, "limit": 100,                  // cursor from the previous page; limit 0..1000, default 100
  "fields": ["title", "updatedAt", "unread"]
}
→ { "items": [ { "url": "...", "title": "...", "lastActivityAt": ..., "unread": true, "permissions": [...] } ],
    "nextCursor": "...", "hasMore": true }
```

- Filterable and sortable fields come from a per-type **field registry**: name, type, whether it can be sorted, and
  where it comes from (a metadata column or an extractor over the body).
- The query returns metadata only. Reading a body still goes through `AccessService`, so a stale index can leak
  metadata at worst, never content.

### 4.2 Permission evaluation, compiled once per request

1. **Own:** `owner = caller bucket`.
2. **Shared:** the caller's accepted share entries (path and access type, folder or item). A folder share matches every
   descendant.
3. **Public:** every row under `public/` is tagged with its **rule scope**: the nearest org unit above it, when org units
   are enabled and there is one, otherwise the deepest ancestor folder that has rules. Per request, Core evaluates each
   scope against the caller's roles and claims, giving a set of allowed scopes:
   - Under a unit, only the role assignments at that unit count. Folder read rules grant nothing there, and units above
     do not reach down.
   - Under no unit, the chain of folder rules applies as today.
   - With `orgUnits.enabled` off (the default), every scope is a rule scope.
   - The result is cached under the key (rules etag, org-units etag, hash of roles and relevant claims).
   - Cost: about 0.1–1 ms uncached for hundreds of ruled folders, microseconds when cached.
   - Admins and global readers skip this filter.
4. **Config deployments:** `allowedRoles` is empty, or it intersects the caller's roles.
5. Grants carried by per-request keys, app data folders, review copies and app self-access stay in `AccessService`.
   UI listings do not use them.

This matches today's semantics (section 1) and turns per-item checks into a **set filter**. Today, by contrast, a
listing evaluates rules per folder and loads metadata per shared item.

The two options apply the filter differently:
- **Evolution:** scan rows in memory, testing `scope ∈ allowed`, the owner, or membership of a shared prefix (a prefix
  trie over the share entries).
- **Revolution:** a SQL predicate (section 6.3).

Adding a folder rule re-tags the rows under that folder: one `UPDATE … WHERE bucket = 'public' AND path >= 'p/' AND
path < 'p0'` in PostgreSQL (a range, not `LIKE`; section 6.3), or a rewrite of the affected index documents in evolution.

### 4.3 Denormalized fields and user state

- **Per resource:** `title`, `kind` (chat or scheduled_run), `taskId`, `topics[]`, `lastActivityAt`, `lastWriter`,
  `createdAt`, `updatedAt`, `author` and `ruleScope`. These are extracted on PUT.
- **Per user and resource:** `pinned`, `favorite` and `lastReadAt`. Unread means
  `lastActivityAt > lastReadAt AND lastWriter <> caller`.
- **Versions:** an entry per publication or update of a catalog item, with its timestamp, author and a pointer to the
  body blob.

## 5. Option A: Evolution, a query engine on blob storage

### 5.1 Data layout

> **Terminology: an "index document" is a projection, not a column index.** It is a compact copy of selected
> fields (path, title, kind, timestamps, topics, flags, an `attrs` map) for every resource of one bucket and type.
> Queries do not seek into it: Core **scans the rows** of the documents involved and filters and sorts in
> Java. So any field present in the row can be filtered, sorted or searched, in any combination, without a per-field
> index. A heavy user's 22k rows scan in a few milliseconds.
>
> Two limits follow:
> - **A field that isn't in the row can't be queried.** Adding one means changing the extractor and rewriting every
>   index document, and reading every body if the field lives there.
> - **Full scans don't scale to large shared sets**, such as the public index at the ceiling (about 11 M rows). Making
>   them fast needs hand-built secondary structures per shard: a sorted copy per sortable field and an n-gram structure
>   for search. These must be maintained on every write and rebuilt when a field is added.

- **Index documents:** `{bucket}/.index/{type}/seg-{yyyyMM}` holds compact rows, one per resource, with the fields of
  section 4.3.
  - **Segmented, LSM-style:** writes go only to the current segment. Older segments are immutable, except for
    tombstones collected by monthly compaction. A reader merges segments with newest-wins per path.
  - Bumping a conversation's last activity therefore rewrites the current segment (about 600 rows, about 120 KB), not
    the user's whole 22k-row index.
- **User state document:** `{bucket}/.index/state` holds pins, favorites and the `lastReadAt` map, about 22k entries
  for a heavy user.
- **Public:** index documents are sharded by rule scope and segment, then sorted by last activity, with a row count
  per shard.
- **Shares:** the existing `shared_with_me` documents, plus a reverse prefix map.
- **Versions:** `{resource}/.versions/{ts}` blobs, plus a version index document per resource.
- **Config:** a projected index rebuilt in memory on every config reload.

### 5.2 Write path

Every mutating path updates the body, then the index segment, under the bucket lock, synchronously. These paths are:
- `ResourceService` put, delete and copy
- `ResourceOperationService` move and delete
- `ShareService` accept, revoke, discard and copy
- `PublicationService` approve and reject
- `ComplexResourceService` commit
- `ApplicationService.deleteFolder`
- config reload
- system import

A missed path means a stale index. There is no transaction across the body, the index and the share documents: the
writes are ordered (body first, then index) and a **reconcile job** repairs gaps by scanning the bucket listing and
comparing it with the index.

### 5.3 Read path

1. Compile permissions (section 4.2).
2. Use one pipelined Redis call to get the etags of the documents involved: the caller's segments, the state document,
   the owners' segments behind each shared folder and the allowed public shards.
3. Reload changed or missing documents from Redis, or from blob on a Redis miss, into the pod LRU.
4. Stream-merge, filter, search with a substring scan and sort, skipping rows up to the cursor, and stop after
   limit + 1 matches. For the default sort by last activity, segments and public shards are read newest first and
   loaded lazily, so an unselective query touches only the first segments. A selective search still scans until it
   finds limit + 1 matches or runs out. Other sorts (by name) need every segment involved.

### 5.4 Estimated latency

The estimate is for C1 with C4, a heavy user at the ceiling.

| Step | Hot LRU | Cold |
|---|---|---|
| Permission compile | < 1 ms | ≈ 1 ms |
| Etag check (Redis pipeline) | 1–2 ms | 1–2 ms |
| Load own segments (about 36 per type) and the state document | — | 30–80 ms from Redis; 100–300 ms from blob, in parallel |
| Load the segments of 50 share owners | — | 50–300 ms; **the tail grows with the owner count** |
| Load public shards | — | **expected: ≈ 360 MB shared and hot; ceiling: does not fit in a pod**, so a scope-sharded k-way merge is needed. Search reads the allowed shards newest first until limit + 1 matches; **a rare term still scans every allowed shard** |
| Merge, filter and sort (≈ 25–150 k rows at most) | 5–30 ms | 5–30 ms |
| **Total** | **≈ 10–40 ms** | **≈ 150–700 ms at expected load; > 1 s at the ceiling for a selective public search** |

**Throughput and memory:**
- Steady state needs about 500 RPS × 15 ms ≈ 7.5 CPU cores, and about 22 cores in a burst.
- Without sticky routing, every pod sees every online user. At expected load the working set per pod is about
  5k × 1.6 MB ≈ 8 GB, so the LRU holds only part of it, which gives frequent cold loads.
- Cold loads cost Redis egress: about 75 MB/s at expected load, and more than 250 MB/s at the ceiling.

## 6. Option B: Revolution, PostgreSQL as the metadata system of record

### 6.1 Schema sketch

```sql
CREATE TABLE resource (
  id            bigint GENERATED ALWAYS AS IDENTITY,
  bucket        text  NOT NULL,          -- owner bucket location ('public', 'Users/<sub>', ...)
  type          text  NOT NULL,          -- conversation, prompt, file, application, toolset, skill, project, ...
  path          text  NOT NULL COLLATE "C",
  title         text,
  kind          text,                    -- chat | scheduled_run
  task_id       text,
  topics        text[],                  -- descriptionKeywords for deployments
  rule_scope    text,                    -- public only
  attrs         jsonb,                   -- extractor-defined extra fields (extensibility)
  etag          text, author text, last_writer text,   -- etag of the body the row was extracted from
  created_at    timestamptz NOT NULL, updated_at timestamptz NOT NULL, last_activity_at timestamptz NOT NULL,
  PRIMARY KEY (bucket, id)
) PARTITION BY HASH (bucket);           -- 64 partitions at ceiling; 'public' isolated via list sub-partition

CREATE UNIQUE INDEX ON resource (bucket, type, path);                  -- COLLATE "C": also serves folder ranges
CREATE INDEX ON resource (bucket, type, last_activity_at DESC);
CREATE INDEX ON resource USING gin (title gin_trgm_ops) WHERE bucket = 'public';
CREATE INDEX ON resource (type, rule_scope, last_activity_at DESC) WHERE bucket = 'public';
CREATE INDEX ON resource (type, last_activity_at DESC) WHERE bucket = 'public';   -- Organization tab, many scopes

CREATE TABLE share (recipient text, owner_bucket text, type text, path text, is_folder bool, access text[],
                    PRIMARY KEY (recipient, type, owner_bucket, path));
CREATE TABLE invitation (...);  CREATE TABLE publication (...);
CREATE TABLE user_resource_state (user_id text, bucket text, resource_id bigint, pinned bool, favorite bool,
                    last_read_at timestamptz, PRIMARY KEY (user_id, bucket, resource_id),
                    FOREIGN KEY (bucket, resource_id) REFERENCES resource ON DELETE CASCADE);
CREATE TABLE resource_version (bucket text, resource_id bigint, version_at timestamptz, author text, body_ref text,
                    FOREIGN KEY (bucket, resource_id) REFERENCES resource ON DELETE CASCADE);
```

`share` rows point at paths, not ids, because a folder share covers resources created later. Integrity is kept by a
trigger, or a statement in the same transaction, that deletes or rewrites share rows when a path is deleted or moved.

### 6.2 Write path

1. Write the body to blob, or to Redis write-behind as today, at its path key `{bucketLocation}{typeGroup}/{path}`,
   overwriting the previous body as today.
2. In one PostgreSQL transaction, upsert the `resource` row: title, kind, timestamps and the body's `etag`. An update
   is a compare-and-set, `UPDATE … WHERE etag = $expected`; zero rows updated means another writer got there first,
   and the write fails with a conflict. The Redis lock lease (300 s, `LockService.LOCK_PERIOD`) has no fencing, so a
   writer that outlives its lease must not overwrite a newer row. Shares, user state and versions change in the same
   transaction.
3. The commit is the point at which the resource becomes visible. If the commit fails, a new resource leaves an
   orphaned body, and an existing one has a body newer than its row. The reconcile job finds both by comparing the
   body etag with the row's `etag`: it deletes the orphan or re-extracts the row.

**Why path keys and not versioned body keys.** Versioned keys would make a move metadata-only, but every save would
leave a dead blob, so a GC would run as part of normal operation. They would also change the blob layout that the sync
job, system export and the complex-resource sweeper read today. Path keys keep that layout, and the GC only handles
failed commits.

Multi-resource operations become single transactions over metadata:
- move is `UPDATE … SET path = …` together with the share and invitation rows: rewritten inside one bucket, deleted on
  a move to another bucket, keeping today's semantics
- share-accept writes the owner and recipient sides together
- publish-approve writes rules, resources and publications together

A move still copies bodies, as today: it copies each body to its new path key before the commit and deletes the old
one after it; a crash in between leaves copies for the reconcile job. Version history (K6) is kept only for catalog
items, as `{resource}/.versions/{ts}` blobs written on publish or update, the same as in evolution, so a chat save
writes no version.

**Data access: JDBC on virtual threads.** `ResourceService` and the services around it are synchronous, and Core runs
blocking work on `AsyncTaskExecutor` virtual threads, never on the event loop (`openspec/config.yaml`). So PostgreSQL is
reached through plain JDBC (pgjdbc) with a connection pool (HikariCP), called from those virtual threads; transactions
are ordinary JDBC transactions inside the existing synchronous methods. Flyway, which manages the schema at startup,
needs a JDBC driver anyway. The Vert.x reactive PG client is not used: from synchronous code it means either blocking on
its futures from virtual threads, which gains nothing over JDBC, or making the service API asynchronous, a much larger
change than the data-access estimate in section 7.7. On Java 25 a virtual thread blocked in JDBC does not pin its
carrier (JEP 491), so pool size, not thread count, bounds concurrency.

### 6.3 Read path: C1 with C4

```sql
WITH visible AS (
  SELECT r.* FROM resource r WHERE r.bucket = $me AND r.type = 'conversation'
  UNION ALL
  SELECT r.* FROM share s JOIN resource r
    ON r.bucket = s.owner_bucket AND r.type = s.type
   AND (r.path = s.path OR (s.is_folder AND r.path >= s.path AND r.path < left(s.path, -1) || '0'))
   WHERE s.recipient = $me AND s.type = 'conversation'
  UNION ALL
  SELECT r.* FROM resource r WHERE r.bucket = 'public' AND r.type = 'conversation' AND r.rule_scope = ANY($allowed)
)
SELECT v.*, st.pinned, (v.last_activity_at > coalesce(st.last_read_at, '-infinity') AND v.last_writer <> $me) AS unread
FROM visible v LEFT JOIN user_resource_state st ON st.user_id = $me AND st.resource_id = v.id AND st.bucket = v.bucket
WHERE ($search IS NULL OR v.title ILIKE '%' || $search || '%') AND ($kind IS NULL OR v.kind = $kind)
  AND ($cursor_at IS NULL OR (v.last_activity_at, v.id) < ($cursor_at, $cursor_id))
ORDER BY v.last_activity_at DESC, v.id DESC LIMIT $limit + 1;    -- the extra row sets hasMore
```

**Folder matches are ranges, never `LIKE`.** A folder path ends with `/`, and `path` is `COLLATE "C"` (byte order),
so the descendants of `a/b/` are exactly the paths in `['a/b/', 'a/b0')`: `0` is the byte after `/`. A range has two
advantages over `LIKE s.path || '%'`:
- The planner turns it into an index range on the unique `(bucket, type, path)` index, in a nested loop per share row.
  A non-constant `LIKE` pattern cannot use the index, so it would read every conversation of each sharing owner.
- `_` and `%` in a path are plain characters. With `LIKE` they are wildcards, so a share on `a_b/` would also match
  `axb/…` and list titles that were never shared.

The same range is used for the rule re-tag (section 4.2) and folder deletes, and for folder moves if they are added
(Core moves single resources only today). The plans are to be
confirmed with `EXPLAIN` on the spike dataset (section 10).

**Expected plan and latency for a heavy user at the ceiling:**
- **Own branch:** an index range on (bucket, type, last activity) over 21.9k rows, with the title filter applied to the
  heap rows: 5–15 ms.
- **Share branch:** a primary-key range on `share`, then one index range per shared folder: 1–20 ms, growing with
  shared items, not owners.
- **Public branch:** two indexes, chosen by the planner from the size of the allowed set:
  - A caller who may read few scopes: the (type, rule scope, last activity) index over those scopes, then a top-N sort
    of their rows.
  - A caller who may read most scopes, or an admin who skips the filter: the (type, last activity) index read in
    order, filtering on `rule_scope = ANY($allowed)` and stopping after limit + 1 rows. A single scope-led index cannot
    do this: with hundreds of allowed scopes it returns rows per scope, not in last-activity order, so the planner
    would read every allowed row (up to 11 M) and sort them.
  - The hard middle is a caller who may read a few percent of a large public set; the spike measures it (Q3).
  - With search, a `pg_trgm` bitmap on the public partition: 10–60 ms at the ceiling with 11 M public rows (worse for
    1–2 character searches, which the API can reject).
- **Sort and limit:** a top-N sort of limit + 1 rows over the filtered set, 5–30 ms at most. With no count, a branch
  that can be read in index order stops after limit + 1 rows.
- **Total:** about 30–120 ms per page at p50, under 300 ms at p95.

**Database CPU:**
- The average user scans about 1.6k rows, about 5–10 ms of database time per query.
- 1,500 RPS × 7.5 ms ≈ 11 vCPU, so a 16 vCPU primary plus one or two read replicas is enough.
- To keep read-your-writes, a caller's queries are routed to the primary for 5 s after that caller's last write; the
  timestamp of that write is kept in Redis.
- Pod connections go through RDS Proxy or PgBouncer.

## 7. Evaluation by criterion

### 7.1 Performance, including permission evaluation

| Aspect | Evolution | Revolution |
|---|---|---|
| Hot-path latency (C1) | 10–40 ms | 30–120 ms |
| Cold-path or tail latency | 150–700 ms at expected load; **misses the SLO at the ceiling** for a selective Organization search and for users with many share owners | p95 < 300 ms, predictable (index-backed) |
| Has more (limit + 1) | Stop after limit + 1 matches. Cheap for unselective queries sorted by last activity; a selective search over public shards still scans them all | `LIMIT $limit + 1`, no `count(*) OVER ()`. The Organization tab without search reads about limit + 1 rows from the (type, last activity) index when the caller may read most scopes, or the few allowed scopes' rows otherwise (section 6.3); a caller allowed a few percent of a large public set is the case to measure. With search, the trigram bitmap still collects every match before the top-N sort |
| Deep pages | The cursor skips rows before it; for the default sort, whole segments newer than the cursor are skipped | An index seek to the cursor; the cost does not grow with depth |
| Permission evaluation | Same compilation (section 4.2). Shares: one cached document, then one **index-document load per share owner** (the tail driver). Public: allowed-scope filter over shards loaded into memory | Same compilation. Shares: a join through the share index, independent of the owner count. Public: `rule_scope = ANY($allowed)` on an index |
| Catalog (K1 with K3) | Merge of the config projection, the user's index and public shards, in memory | One query over `resource` for applications, toolsets and skills in storage, merged in memory with the config projection (section 3.1) |

### 7.2 Scalability

| Aspect | Evolution | Revolution |
|---|---|---|
| Ceiling, about 2.5 B items | Blob storage scales, but **pod memory and Redis egress grow with active data**. A public index of about 5 GB does not fit in a pod, and sticky routing would be needed to make the LRU effective | About 2 TB in one managed PostgreSQL with hash partitions. Within the limits of RDS, Azure and Cloud SQL, but vacuum, index bloat and backup time need active tuning |
| Expected, about 166 M items | Works with large pods (8 GB or more of heap for the LRU) | About 135 GB, a mid-size instance |
| Write amplification | One segment rewrite of about 120 KB per write (≈ 6 MB/s of blob PUTs at 50 write RPS), plus a sync blob PUT on the write path (+30–150 ms per write) | One row update per write. Changing `last_activity_at` is a non-HOT update (it is indexed), so fillfactor and autovacuum need tuning |
| Hot spots | Public shards and shared folder owners are cached by every pod | Hot public rows are read from shared buffers |

### 7.3 Extensibility

| Change | Evolution | Revolution |
|---|---|---|
| New filter or sort field | Add it to the field registry and the row format, then **bump the index format and rebuild every index document**. If the field lives in bodies, read every body (about 2.5 B GETs at the ceiling) | Add it to the field registry, then `ALTER TABLE ADD COLUMN`, or use `attrs` with an expression index, then `CREATE INDEX CONCURRENTLY`. A body backfill is needed only if the field lives in bodies; if it can be derived from metadata, one SQL `UPDATE` |
| New resource type | Write-path hooks, index documents and the type's merge logic | Write-path hooks and a new `type` value, with partial indexes if needed |
| Cross-type query (catalog) | Must merge several index families in Java | One `WHERE type IN (…)` over storage, plus the same in-memory merge with config deployments as evolution |
| New operator (range, IN, null) | New Java predicate code, with its tests and memory behaviour | A SQL whitelist entry in the query builder |

### 7.4 Maintenance

| Aspect | Evolution | Revolution |
|---|---|---|
| Initial migration | Build indexes by scanning buckets, online and idempotent. **The index can always be thrown away and rebuilt**, because blob stays the system of record | Backfill PostgreSQL from a bucket scan, then a mirror release (metadata dual-written to blob), shadow-compared listings, a per-type cutover, and the mirror dropped one release later |
| Schema evolution | A version field on each index document plus a lazy or batch rebuild; this is bespoke code | Versioned Flyway migrations, a standard practice |
| Backup and DR (RPO 5 min, RTO 1 h) | Blob versioning only. The index is derived, but a full rebuild at the ceiling takes **days** (listing 2.5 B objects), so the RTO depends on the backed-up index documents plus a reconcile | Blob versioning plus PostgreSQL PITR (RPO is seconds). Restore both to time T, then run the reconcile job (orphaned blobs, missing bodies). Two systems to coordinate, with standard tooling |
| System export and import | The index is rebuilt after import | The PostgreSQL part must be added to export and import (affects the `system-export` and `system-import` specs) |
| Operations | One store fewer, but custom compaction, rebuild and drift monitoring | Managed PostgreSQL operations: major-version upgrades, vacuum, connection pooling, capacity. Customers need this capability |
| Tests | Embedded Redis and filesystem storage, as today | Add embedded PostgreSQL (zonky) or Testcontainers to the integration test harness |

**Three migration details** (the first two apply to both options):
- **Bodies held only in Redis.** A body up to 1 MB sits in Redis for 2–3 minutes behind a 0-byte stub blob before the
  sync job uploads it. A backfill that reads blobs directly would extract no title or timestamps from these, and the
  shadow comparison would report them as mismatches. So the backfill and the shadow comparison read bodies through
  `ResourceService`, which checks Redis first, and treat a 0-byte stub as "read through Redis".
- **The bucket scan is new code.** Nothing in Core enumerates user buckets today. The backfill lists `Users/` and
  `Keys/` with a `/` delimiter to find the buckets, then walks each one; it is resumable from the last bucket done.
  Its effort is in the common backfill line of section 7.7.
- **Two stores under one lease (revolution).** During the mirror period every write goes to PostgreSQL and to the blob
  metadata under the Redis lock, whose 300 s lease has no fencing. The row update is the compare-and-set on `etag` of
  section 6.2, so a writer that outlives its lease fails instead of overwriting a newer row; the blob side is then
  repaired by the reconcile job.

### 7.5 Reliability

| Aspect | Evolution | Revolution |
|---|---|---|
| Transactions | None across body, index, shares and user state. Ordering plus reconcile; a multi-resource operation stays N writes | ACID over all metadata. Bodies sit outside the transaction at today's path keys (blob first, then commit); the reconcile job repairs a failed commit |
| Reference integrity | Application-level cleanup in every mutating path, as today, and today's cleanup is already partial | Foreign keys with `ON DELETE CASCADE` (user state, versions, project contents) plus transactional path-based share maintenance |
| Read-your-writes | Yes, because writes are synchronous to the index and the etag check is synchronous | Yes, through the primary for 5 s after the caller's write |

### 7.6 Risks

Scores are likelihood × impact, each from 1 (low) to 3 (high).

| Risk | Evolution | Revolution | Mitigation |
|---|---|---|---|
| **Data loss** | 2×2. Index documents are derived but slow to rebuild. Bodies have today's ~3-minute write-behind window | 1×3. PostgreSQL holds shares, state and titles; losing it without a backup loses sharing and user state. Bodies have the same window | Revolution: Multi-AZ, PITR, a daily logical export. Both: the reconcile job; optionally lower `syncDelay` |
| **Consistency drift** | 3×2. Any missed write path, or a crash between body and index, makes an item invisible or stale | 1×2. One system of record for metadata. Only a body/row mismatch is possible | Reconcile job, drift metrics, shadow comparison |
| **ACL leak through stale data** | 2×2. A stale share or rules cache can list titles the caller may no longer read | 1×2. Revocation is transactional | Bodies are always re-checked by `AccessService` |
| **Availability and new SPOF** | 1×2. Blob and Redis, as today | 2×3. A PostgreSQL outage stops listings, **every write including each chat message save**, and, once shares move (phase 3), **access checks on shared resources**; failover takes 30–120 s. See below | A retry budget that covers failover, a share-permission cache and a read-only mode for listings (below; costed in section 7.7) |
| **Migration and rollback** | 1×1. Additive, and a feature flag turns it off | 2×3. The system of record moves | Mirror release, shadow compare, per-type cutover, and a PostgreSQL-to-blob export tool kept until the mirror is dropped |
| **Scale, contention, cost** | 3×2. Pod memory, Redis egress, cold tails, the public set at the ceiling | 2×2. 2 TB of PostgreSQL at the ceiling, vacuum and bloat, connection limits, managed-database cost | Revolution: partitions, replicas, pooling. Evolution: sticky routing, scope shards |
| **Team skills and bespoke code** | 2×2. A custom engine (merge, compaction, rebuild) that only this team can maintain | 1×2. SQL and PostgreSQL skills are widespread; customer operations teams need a DBA runbook | Revolution: runbook and helm templates per cloud |
| **Total risk exposure** (sum) | **27** | **25** | Close overall: the risks differ in kind, not in total |

**What a PostgreSQL failover (30–120 s) stops in revolution, and how each is handled:**
- **Chat.** Every chat message save is a resource write, so chat stops for the failover window. Writes get a retry
  budget that covers the window: the save waits and then succeeds, instead of failing. A longer outage fails writes.
- **Model and application calls that read a shared attachment.** Once shares live in PostgreSQL (phase 3), every
  access check on a shared resource reads them (`AccessService` → `ShareService.getPermissions`), and that check has
  no in-memory cache today. A per-pod cache of share permissions per (user, resource), used only when PostgreSQL does
  not answer (stale-if-error, bounded at a few minutes), keeps them readable. In normal operation revocation stays
  transactional, because the cache is not consulted.
- **Listings.** A read-only mode serves the last listing pages from Redis for the window.

These three are costed together in section 7.7. Evolution has none of them: its stores are the ones Core already
depends on.

### 7.7 Effort and code

Effort is in person-weeks, as a low–high range.

| Component | Common to both | Evolution | Revolution |
|---|---|---|---|
| Query API, field registry, OpenAPI | 3–4 | | |
| Title and `kind` extraction plus body backfill, including a new bucket scan (section 7.4) | 3–4 | | |
| Permission compiler (rules, org units, scopes) | 2–3 | | |
| Config-deployment projection | 1–2 | | |
| Storage platform: index format, segments, compaction / PostgreSQL infra, Flyway, helm, docs per cloud | | 6–9 | 3–4 |
| Data access layer (JDBC and a pool on virtual threads; section 6.2) | | — | 4–6 |
| Write-path hooks in every mutating path | | 5–8 | 6–9 |
| Move shares, invitations and publications to the new store: about 2.2 k lines of `ShareService`, `InvitationService` and `PublicationService`, their API tests, and moving their existing documents into tables | | — | 6–9 |
| Caching (Redis and pod LRU, etag validation) | | 3–4 | — |
| Query executor (in-memory engine / SQL builder) | | 4–6 | 3–5 |
| Reconcile, rebuild and orphan GC | | 3–5 | 2–3 |
| Migration (initial build / backfill, mirror, shadow, cutover) | | 2–3 | 5–8 |
| Backup, DR, export integration and test harness | | — | 3–5 |
| Failover handling: write retry budget, share-permission cache, read-only listings (section 7.6) | | — | 2–3 |
| Tests and performance work | | 4–6 | 4–6 |
| Feature storage (pins, favorites, unread, topics, versions) | | 5–8 | 3–5 |
| **Total, common included** | **9–13** | **41–62** | **50–76** |
| New or changed Java LOC (rough) | ≈ 2.5 k | ≈ 9–13 k | ≈ 10–14 k, plus about 1 k of SQL, minus about 2 k removed (share documents) |

The benchmark spike (section 10) adds 2–3 person-weeks before either option starts.

## 8. Scorecard

Scores run from 1 to 5; higher is better.

| Criterion | Weight | Evolution | Revolution | Rationale |
|---|---|---|---|---|
| Performance | 20 | 3 | 4 | Evolution is faster when hot but misses the SLO in cold and ceiling cases; revolution is predictable |
| Scalability | 15 | 2 | 4 | Evolution's pod memory and Redis egress grow with data; PostgreSQL scales within managed limits |
| Reliability | 15 | 2 | 4 | Only revolution gives transactions and foreign keys; bodies still sit outside the transaction. NFR-R is weighted here, not a gate (section 2.1) |
| Risks | 15 | 3 | 3 | Evolution: drift and scale. Revolution: new SPOF and migration |
| Extensibility | 15 | 2 | 4 | A new field in evolution means a full index rebuild plus engine code; in revolution, a migration plus an index |
| Effort | 10 | 3 | 2 | 41–62 against 50–76 person-weeks |
| Maintenance | 10 | 3 | 3 | Bespoke rebuild and compaction against standard but additional database operations |
| **Weighted score** | 100 | **2.55** | **3.55** | |
| Equal weights | — | 2.57 | 3.43 | The winner does not change |

**Sensitivity after review.** The review relaxed two requirements (NFR-R is weighted, exact totals are gone) and showed
that the ceiling is assumed (section 2.1.1). The scenarios below apply these as favourably to evolution as can be
justified; revolution's scores are left unchanged in all of them.

| Scenario | Change from the base | Evolution | Revolution |
|---|---|---|---|
| A. Base | Keyset paging narrows evolution's ceiling miss to rare-term public search and cold tails, not enough to move a score | 2.55 | 3.55 |
| B. NFR-R desirable only | Reliability weight 15 → 5, the 10 points moved to Effort (20) | 2.65 | 3.35 |
| C. B at expected load | Evolution Performance 3 → 4 and Scalability 2 → 3: at about 166 M items the indexes fit in large pods | 3.00 | 3.35 |
| C with equal weights | As C, every criterion weighted equally | 2.86 | 3.43 |

**Result: the recommendation does not flip on the scorecard.** The gap narrows from 1.00 to 0.35 in the scenario most
favourable to evolution. What keeps revolution ahead is extensibility (a migration against a full index rebuild plus
engine code) and reliability. The decision now rests on the gates rather than the scores: product's acceptance of a
mandatory PostgreSQL (section 3.1), the measured load (section 2.1.1), and the spike.

## 9. Decision and flip conditions

**Decision:** first ship **option 0** (section 9.1) and measure. Then, if the measured load and use cases still need
it, adopt **revolution**, PostgreSQL as the metadata system of record, gated by the spike. Roll out in phases:
0. Option 0, then fill in the measured values of section 2.1.1.
1. Spike (section 10).
2. PostgreSQL infrastructure, the query API, and conversations (C1–C6) behind the mirror.
3. Shares, invitations and publications moved into PostgreSQL transactions.
4. Catalog, projects, prompts, files and scheduled runs.
5. Drop the metadata mirror.

**Re-open the decision in favour of evolution if any of these holds:**
- A material share of customer installations cannot run a managed PostgreSQL. Optional PostgreSQL is ruled out because
  it means two code paths forever. Product and delivery answer this before the spike (section 3.1).
- The spike shows PostgreSQL misses the p95 for C1 with C4 or for Organization search at the ceiling, while the
  evolution prototype meets it.
- Measured load stays near expected load (section 2.1.1) and few new filter or sort fields are expected. At expected
  load the scorecard gap is 0.35 (section 8, scenario C), small enough that evolution's lower effort and one store
  fewer outweigh it. Keyset pagination and NFR-R as a weighted criterion are already adopted (section 2.1).
- The team cannot commit to supporting PostgreSQL operations (runbooks, upgrades, DR drills).

**Revolution's design must change** (for example, with an external search engine for public search) if public items
greatly exceed the assumed 1% (measured as in section 3.2) and trigram search on the public partition misses the SLO.

**Neither option is started** if option 0 plus the measured load (section 2.1.1) already meets the use cases that
clients ship.

### 9.1 Option 0: the common part first

Today the client reads each conversation body to get its title, which is most of the visible cost. Option 0 removes
that and adds server-side sort and filter for the caller's own bucket (#2519), without a new store.

- **Title and `kind` extraction on PUT**, plus the body backfill: the common line of section 7.7, needed by both
  options anyway.
- **A listing document per bucket and type**, for example `{bucket}/.index/{type}/listing`: path, title, `kind`,
  created, updated and last-activity times and author for each resource. It is updated on every write under the
  bucket lock and cached in Redis.
  - Not blob user metadata: `BlobStorage.list` does not request details, and S3's list call never returns user
    metadata, so a title stored there would not reach S3 listings without a HEAD per item.
- **#2519 on the existing metadata listing**, for the caller's own bucket only: sort by name, created or updated time;
  filter by title or name substring, `kind`, author and time ranges; keyset continuation tokens. It is served from the
  listing document.

| | |
|---|---|
| Covers | The own-bucket part of C1, C3, C4 and C6; P2–P4 (one project tree); R1; S1; F1 and F2 |
| Does not cover | The Shared and Organization tabs and their merge with own items, the catalog merge (K1–K5), pins, favorites, unread marks and version history |
| Limit | The document is rewritten on each save: about 0.3 MB for an average user at expected load, but 4.4 MB for a heavy user at the ceiling, which needs evolution's segments |
| Effort | 8–12 person-weeks: 3–4 for extraction and backfill (common to both options, already in section 7.7), 3–5 for the listing document, its write hooks and cache, and 2–3 for #2519 |
| Reuse | Evolution grows the listing document into its segmented index documents. Revolution replaces it with rows, so its 3–5 weeks are not reused |

After option 0 ships, measure: the values of section 2.1.1, and how often clients use the Shared and Organization
tabs and the catalog. Then decide whether the remaining use cases justify either option.

## 10. Benchmark spike: the decision gate

- **Prerequisite:** product and delivery have accepted PostgreSQL as a third mandatory store (section 3.1). Without
  that, the spike is not run and evolution is chosen.
- **Dataset:**
  - 500 heavy users at the ceiling (21.9k conversations and 21.9k files each)
  - the remaining users at the expected profile
  - public conversations at the measured share (section 3.2) of the ceiling's 1.10 B, 11 M if the share is 1%, spread
    over about 300 rule scopes
  - 50 share owners × 500 items shared as folders to the test users
- **Environments:**
  - Revolution: a managed-equivalent PostgreSQL (16 vCPU, 64 GB) with one replica
  - Evolution: a prototype with S3 or MinIO plus Redis, 4 Core pods with an 8 GB heap
- **Queries:**
  - Q1: C1, the first page and a page 20,000 rows deep through the cursor
  - Q2: C4 with a 3-character search
  - Q3: the Organization tab, with and without search, for three callers: one who may read most public scopes, one
    who may read a few percent of the public rows, and an admin
  - Q4: the flattened folder share
  - Q5: K1 with K3, catalog search plus sort
- **Load:** k6 or Gatling at 500 RPS steady and 1,500 RPS in bursts, with 50 write RPS in the background.
- **Pass criteria:** each query's plan is recorded with `EXPLAIN (ANALYZE, BUFFERS)`, and the share branch must use
  an index range (section 6.3). p95 ≤ 500 ms and p99 ≤ 1 s for each query; for evolution, also a cold-start run after an LRU
  flush.
- **Effort:** 2–3 person-weeks.

## 11. Alternatives considered and rejected

- **PostgreSQL as a derived index** fed from blob through an outbox. It keeps blob as the system of record, so it gives
  no transactions or foreign keys. With NFR-R a weighted criterion that alone no longer rules it out, and it avoids
  revolution's migration of the system of record. It is still not preferred: it keeps the drift risk of evolution and
  adds the operations cost of revolution, including a mandatory PostgreSQL. It is the fallback if the spike favours
  PostgreSQL for queries but the migration risk is judged too high.
- **Embedded Lucene with segments in blob.** Rich querying, but it makes pods stateful and adds segment sync; this is
  evolution's complexity with a heavier engine.
- **Redis or RediSearch as the index.** It turns Redis, which is configured as an evictable cache, into a
  durability-critical store of about a terabyte.
- **OpenSearch or Elasticsearch.** It brings a datastore with no transactions; substring search over titles does not
  justify it. It stays a possible later add-on for full-text search on top of revolution.

## Appendix A: code references

- `storage/.../resource/ResourceDescriptor.java`: blob key layout
- `storage/.../resource/ResourceTypes.java`: the 42 types, their groups and cache TTLs
- `storage/.../service/ResourceService.java`:
  - listing at `:381`
  - write path and stub at `:830-839`
  - sync job and queue at `:1124`, `:1365-1435`
- `storage/.../blobstore/BlobStorage.java:373, 432`: jclouds listing options
- `storage/.../service/LockService.java:34`: the 300 s lock lease
- `server/.../util/ProxyUtil.java:258-269`: metadata query parameters
- `server/.../service/ShareService.java`:
  - `listSharedWithMe` at `:96`
  - `acceptSharedResources` at `:364`
  - `getPermissions` at `:438`
  - `revokeSharedAccess` at `:502`
  - `populateTimestamps` at `:766`
- `server/.../security/AccessService.java`: `lookupPermissions` at `:297-311`, `filterForbidden` at `:976`
- `server/.../service/RuleService.java`: `getCachedRules` at `:155`, `evaluate` at `:171`
- `server/.../service/ResourceOperationService.java`: `moveResource` at `:56`, `deleteResource` at `:206`
- `server/.../service/resource/ComplexResourceService.java`: marker commit, versions, sweep
- `server/src/main/resources/aidial.settings.json`: `resources.*` and `complexResource.*` defaults
- `docs/org-units.md`, `docs/storage-requirements.md`, `docs/admin-system-export.md`
- `openspec/specs/resource-listing`, `resource-access-control`, `system-export`, `system-import`
