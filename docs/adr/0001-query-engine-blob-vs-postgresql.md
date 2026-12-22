# ADR 0001: Query engine on blob storage (evolution) vs PostgreSQL (revolution)

- **Status:** Proposed. The decision is final only after the benchmark spike (section 10) passes.
- **Date:** 2026-12-22
- **Deciders:** AI DIAL Core architects and tech leads

## Summary

DIAL clients need listings that are paginated with exact totals, sorted, filtered and searchable across conversations,
projects, the catalog, prompts, publications, scheduled runs and files, at a server-side p95 of 500 ms or less. Core
cannot do this today: listing is a raw blob prefix listing in key order.

We compared two options:
- **Evolution:** build a query engine on top of blob storage, using index documents cached in Redis and on each pod.
- **Revolution:** make PostgreSQL the system of record for metadata, while bodies and files stay in blob storage.

**Recommendation: revolution.** It scores 3.55 against 2.55 for evolution on the weighted scorecard, and wins with equal
weights too. The deciding factors:
- It is the only option that delivers transactions and reference integrity.
- It meets the SLO at the 3-year ceiling without per-pod memory growing with the data.
- Adding a filter, a sort field or a resource type needs a migration, not new engine code.

It costs more, about 45–69 person-weeks against 40–61, and adds a mandatory datastore with real migration risk. Both
are mitigated by a mirror period and a per-type cutover. Section 9 lists the conditions that would flip the decision.

---

## 1. Context: how Core stores and lists resources today

| Area | Today | Code |
|---|---|---|
| Storage layout | One blob per resource at `{bucketLocation}{typeGroup}/{path}`. Buckets: `Users/{sub}/`, `Keys/{key}/`, `public/`, `platform/`. 44 resource types. | `ResourceDescriptor.getAbsoluteFilePath`, `ResourceTypes`, `BucketBuilder` |
| Listing | jclouds prefix listing (`afterMarker`, `maxResults`, `/` delimiter) in the provider's lexicographic key order. Query parameters: `token`, `limit` (0–1000, default 100), `recursive`, `permissions`. No sort, filter or search. | `ResourceService.getFolderMetadata` (`ResourceService.java:381`), `BlobStorage.list` (`BlobStorage.java:373`), `ProxyUtil.metadataQuery` (`ProxyUtil.java:261`) |
| Listed fields | Name and URL from the key; `createdAt`, `updatedAt` and `author` from blob user metadata. **Titles and custom fields exist only inside bodies.** Listings get no Redis overlay, so `updatedAt` can lag by the sync delay. | `ResourceService.storageToResourceMetadata` |
| Shared with me | One flat, unpaginated JSON document per user and type (`shared_with_me/{group}/share`). The listing reads it, then loads metadata per item (Redis batches of 50, a blob HEAD on a miss). A folder share covers every descendant. | `ShareService.listSharedWithMe` (`:96`), `populateTimestamps` (`:766`), `getPermissions` (`:438`) |
| Public visibility | A folder is readable only if, for it and every ancestor folder that has rules, some rule matches the JWT's roles or an arbitrary claim (EQUAL, CONTAIN, REGEX). Org units add role assignments that are themselves claim predicates. Forbidden items are filtered out after listing. | `RuleService.evaluate` (`:171`), `AccessService.filterForbidden` (`:976`), `docs/org-units.md` |
| Write path | Bodies up to 1 MB are written **to Redis only** and uploaded later by a sync job (`syncDelay` 120 s, `syncPeriod` 60 s); a new resource first gets a 0-byte stub blob so that it shows up in listings. Bodies over 1 MB go straight to blob. | `ResourceService.java:830-839`, sync job around `:1365-1435`, `aidial.settings.json` `resources.*` |
| Atomicity | Per-key and per-bucket Redis locks (300 s lease). Nothing is atomic across resources: move (copy, then move shares, then delete), publish and share-accept are chains of separate writes. Skills and projects commit atomically within one resource through a marker. | `LockService` (`LOCK_PERIOD`, `:34`), `ResourceOperationService.moveResource` (`:56`), `ShareService.acceptSharedResources` (`:364`), `ComplexResourceService` |
| Reference integrity | Deleting a resource revokes its shares and invitations. Nothing tracks references from a conversation to its files. `deleteFolder` does no share cleanup. | `ResourceOperationService.deleteResource` (`:206`) |
| Backup and migration | System export covers only the `public` and `platform` buckets. Blob JSON has no schema versioning; only the folder marker carries `schemaVersion=1`. | `docs/admin-system-export.md` |
| Missing concepts | Pins, favorites, unread marks, topics, catalog version history and a scheduled-run type do not exist in Core. Projects exist as complex resources, bounded by `complexResource.maxFiles` (default 100). | — |

## 2. Requirements

### 2.1 Non-functional requirements

| ID | Requirement |
|---|---|
| NFR-P | Server-side **p95 ≤ 500 ms per page** (limit 100, exact total included) and **p99 ≤ 1 s**, for a heavy user at the 3-year ceiling, at peak load (about 500 query RPS steady, 1,500 RPS bursts, about 50 write RPS). Permission evaluation is part of the query. |
| NFR-S | 50k users and 2k projects. Each user may create up to 20 conversations and 5 applications or toolsets per day. Size for 3 years of data. |
| NFR-E | New filter and sort fields can be added to the API, and a new entity or resource type can be made queryable. |
| NFR-M | Data migration, backup and DR: **RPO ≤ 5 min, RTO ≤ 1 h**. |
| NFR-R | Transactions across related metadata. Hard reference integrity for resource↔shares, user state (pins, favorites, unread), project↔contents, publication↔resources and versions. Soft references, where a dangling link is allowed, for conversation→attachments and application→toolsets or models. |
| NFR-K | Risks: data loss, consistency drift, availability, migration and rollback, scale and cost, ACL leaks, team skills. |

### 2.2 Use cases restated as queries

Every use case is a query with five parts:
- **scope:** own, shared, public (Org) or config
- **filter**
- **search:** a case-insensitive substring match on title or name
- **sort**
- **page:** offset, limit and an exact total

| ID | Use case | Scope | Filter / search | Sort |
|---|---|---|---|---|
| C1 | All conversations | own + shared (folders flattened) + allowed public | — | last activity desc |
| C2 | Tabs: All / Pinned / My chats / Shared / Organization | one or more of the scopes; Pinned joins user state | pinned flag | last activity desc |
| C3 | Chat vs scheduled-run | as C1 | `kind` | last activity desc |
| C4 | Search by title | as C1 | title contains | last activity desc |
| C5 | Unread marks | as C1 | per-row flag: `updatedAt > lastReadAt` and the last writer is not the caller | — |
| C6 | Titles | as C1 | title denormalized at write time | — |
| P1 | Projects list | own + shared + public projects | — | pinned first, then name / created desc / created asc |
| P2 | Project conversations | one project (≤ `maxFiles`) | type = conversation | last change desc |
| P3 | Project artifacts | one project | type = artifact | created desc |
| P4 | Search context files | one project | name contains | name |
| P5 | Search pinned projects | pinned projects and their conversations | project name or chat title contains | pinned order |
| K1 | Catalog search | config deployments + own + shared + public apps, toolsets and skills | name contains; role restriction | — |
| K2 | Filter by topic and folder | as K1 | topic ∈, folder prefix | — |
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

The hardest queries are **C1 with C4** (a 3-way merge with folder flattening, a public ACL, offset and an exact total),
**K1 with K3** (config and storage merged) and **C2 Organization with search** (a large public set).

## 3. Assumptions

### 3.1 Decisions taken for this evaluation

- **PostgreSQL deployment:** mandatory managed PostgreSQL (RDS or Aurora, Azure Flexible Server, Cloud SQL), with
  Multi-AZ HA. No blob-only mode is kept. Redis stays in both options for locks, rate limits, the body cache and
  write-behind.
- **PostgreSQL's role:** system of record for metadata: path, owner, type, title, `kind`, timestamps, author, topics,
  shares, invitations, publications, user state and versions. Bodies and files stay in blob storage. A resource
  becomes visible when its PostgreSQL row commits, and orphaned blobs are garbage-collected.
- **Evolution design:** per-bucket, per-type index documents in blob, updated synchronously under the existing locks and
  cached in Redis. Each pod keeps decoded documents in an LRU, checked per request against a pipelined etag lookup in
  Redis. Core filters, sorts and counts in memory.
- **API:** one new query API for both options, for example `POST /v1/query/{type}` with filters, sort, search, offset,
  limit and total. The existing metadata listing stays unchanged.
- **Pagination:** offset and exact totals, as required. Section 7.1 shows the cost and mitigations.
- **Search:** a case-insensitive substring match on title or name only. Full-text and fuzzy ranking are out of scope.
- **Freshness:** read-your-writes for the caller's own changes; other users' changes may show up to about 5 s late.
- **Titles and `kind`:** extracted from the body on PUT in both options. A one-time backfill reads every body.
- **Write-behind:** metadata and index writes become synchronous and durable in both options. Bodies keep Redis
  write-behind, a pre-existing and shared risk; a reconcile job repairs rows whose body was lost.
- **Public ACL:** folder rules and org-unit roles are compiled in Java per request into a set of allowed scopes, which is
  pushed into the query (section 4.2).
- **Organization and Shared tabs:** Organization means the readable items under `public/`. Shared means the items
  shared through invitations the caller accepted; shared folders are flattened into their items.
- **Catalog:** config deployments are projected into the index on every config reload, with their role restrictions as
  a filterable column.
- **3 years:** a sizing horizon only. Nothing is purged.
- **New concepts:** pins, favorites, unread, topics, versions and run type get a data model in both options and are
  costed separately as "feature storage".

### 3.2 Sizing

Formulas: D = 1,095 days (3 years); U = 50,000 users.

| Quantity | Ceiling | Expected (30% DAU, 5 conversations/day, 0.1 apps/day) |
|---|---|---|
| Conversations | U × 20 × D ≈ **1.10 B** | U × 0.3 × 5 × D ≈ **82 M** |
| Applications and toolsets | U × 5 × D ≈ **274 M** | U × 0.3 × 0.1 × D ≈ **1.6 M** |
| Files (assumed 1 attachment per conversation) | ≈ 1.10 B | ≈ 82 M |
| **Metadata rows in total** | **≈ 2.5 B** | **≈ 166 M** |
| A heavy user's own conversations | 20 × D ≈ **21.9 k** | average ≈ 1.6 k |
| Public items (assumed 1% of conversations; **the most uncertain parameter**) | ≈ 11 M | ≈ 0.8 M |
| Per-user state rows (one per opened resource) | ≈ 1.1 B (small rows) | ≈ 82 M |

**Bytes per row:**
- A PostgreSQL row with its indexes takes about 0.8 KB: about 350 B for the tuple, then the indexes: B-tree on
  (owner, type, last activity) about 60 B, path `text_pattern_ops` about 170 B, `pg_trgm` GIN on the title about
  150 B, primary key about 40 B.
- An evolution index row takes about 200 B as JSON, about 50 B compressed, and about 450 B once decoded on the Java
  heap.

| Store size | Ceiling | Expected |
|---|---|---|
| PostgreSQL metadata (all rows and indexes) | ≈ 2.0 TB, plus about 0.1 TB of user state | ≈ 135 GB |
| A heavy user's conversation index document (evolution) | 21.9 k × 200 B ≈ 4.4 MB JSON, about 1.1 MB compressed, ≈ 10 MB decoded | about 0.3 MB JSON, about 0.75 MB decoded |
| Public conversation index (evolution, decoded) | ≈ 5 GB, **too large for one pod** | ≈ 360 MB |

## 4. The contract common to both options

### 4.1 Query API

```http
POST /v1/query/conversations
{
  "scopes": ["own", "shared", "public"],        // or tab: "all" | "pinned" | "mine" | "shared" | "organization"
  "filter": { "kind": "chat", "pinned": true, "topic": ["finance"], "folder": "Projects/X/" },
  "search": "budget",                           // case-insensitive substring of title/name
  "sort": [{ "field": "lastActivityAt", "dir": "desc" }],
  "offset": 0, "limit": 100,                     // limit 0..1000, default 100
  "fields": ["title", "updatedAt", "unread"]
}
→ { "total": 1234, "items": [ { "url": "...", "title": "...", "lastActivityAt": ..., "unread": true, "permissions": [...] } ] }
```

- Filterable and sortable fields come from a per-type **field registry**: name, type, whether it can be sorted, and
  where it comes from (a metadata column or an extractor over the body).
- The query returns metadata only. Reading a body still goes through `AccessService`, so a stale index can leak
  metadata at worst, never content.

### 4.2 Permission evaluation, compiled once per request

1. **Own:** `owner = caller bucket`.
2. **Shared:** the caller's accepted share entries (path and access type, folder or item). A folder share matches every
   descendant.
3. **Public:** every row under `public/` is tagged with its **rule scope**: the deepest ancestor folder that has rules
   or is an org unit. Per request, Core evaluates each scope's chain of rules and org-unit assignments against the
   caller's roles and claims, giving a set of allowed scopes.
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

Adding a folder rule re-tags the rows under that folder: one `UPDATE … WHERE path LIKE 'p%'` in PostgreSQL, or a
rewrite of the affected index documents in evolution.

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
> Queries do not seek into it: Core **scans all rows** of the documents involved and filters, sorts and counts in
> Java. So any field present in the row can be filtered, sorted or searched, in any combination, without a per-field
> index. A heavy user's 22k rows scan in a few milliseconds.
>
> Two limits follow:
> - **A field that isn't in the row can't be queried.** Adding one means changing the extractor and rewriting every
>   index document, and reading every body if the field lives there.
> - **Full scans don't scale to large shared sets**, such as the public index at the ceiling (about 11 M rows). Making
>   them fast needs hand-built secondary structures per shard: a sorted copy per sortable field, an n-gram structure
>   for search, and counts for totals. These must be maintained on every write and rebuilt when a field is added.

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
4. Stream-merge, filter, search with a substring scan, sort and count. Exact totals come almost free from the
   in-memory scan; for offset plus limit, Core keeps the top k with k = offset + limit.

### 5.4 Estimated latency

The estimate is for C1 with C4, a heavy user at the ceiling.

| Step | Hot LRU | Cold |
|---|---|---|
| Permission compile | < 1 ms | ≈ 1 ms |
| Etag check (Redis pipeline) | 1–2 ms | 1–2 ms |
| Load own segments (about 36 per type) and the state document | — | 30–80 ms from Redis; 100–300 ms from blob, in parallel |
| Load the segments of 50 share owners | — | 50–300 ms; **the tail grows with the owner count** |
| Load public shards | — | **expected: ≈ 360 MB shared and hot; ceiling: does not fit in a pod**, so a scope-sharded k-way merge is needed, and **search with an exact total requires scanning every allowed shard** |
| Merge, filter, sort and count (≈ 25–150 k rows) | 5–30 ms | 5–30 ms |
| **Total** | **≈ 10–40 ms** | **≈ 150–700 ms at expected load; > 1 s at the ceiling with public search** |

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
  topics        text[],
  rule_scope    text,                    -- public only
  allowed_roles text[],                  -- config deployments only
  attrs         jsonb,                   -- extractor-defined extra fields (extensibility)
  body_ref      text,                    -- blob key / version
  etag          text, author text, last_writer text,
  created_at    timestamptz NOT NULL, updated_at timestamptz NOT NULL, last_activity_at timestamptz NOT NULL,
  PRIMARY KEY (bucket, id)
) PARTITION BY HASH (bucket);           -- 64 partitions at ceiling; 'public' isolated via list sub-partition

CREATE UNIQUE INDEX ON resource (bucket, type, path);
CREATE INDEX ON resource (bucket, type, last_activity_at DESC);
CREATE INDEX ON resource (bucket, type, path text_pattern_ops);         -- folder/prefix + folder shares
CREATE INDEX ON resource USING gin (title gin_trgm_ops) WHERE bucket = 'public';
CREATE INDEX ON resource (type, rule_scope, last_activity_at DESC) WHERE bucket = 'public';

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

1. Write the body to blob, or to Redis write-behind as today, under a new version key.
2. In one PostgreSQL transaction, upsert the `resource` row: title, kind, timestamps and `body_ref`. Shares, user state
   and versions change in the same transaction.
3. The commit is the point at which the resource becomes visible. If the commit fails, the orphaned body is collected
   by the GC.

Multi-resource operations become single transactions over metadata:
- move is `UPDATE … SET path = …` together with the share rows
- share-accept writes the owner and recipient sides together
- publish-approve writes rules, resources and publications together

Body copies still happen before the commit. Access to PostgreSQL uses the Vert.x Reactive PG client (non-blocking, on
the event loop), and the schema is managed by Flyway at startup.

### 6.3 Read path: C1 with C4

```sql
WITH visible AS (
  SELECT r.* FROM resource r WHERE r.bucket = $me AND r.type = 'conversation'
  UNION ALL
  SELECT r.* FROM share s JOIN resource r
    ON r.bucket = s.owner_bucket AND r.type = s.type
   AND (r.path = s.path OR (s.is_folder AND r.path LIKE s.path || '%'))
   WHERE s.recipient = $me AND s.type = 'conversation'
  UNION ALL
  SELECT r.* FROM resource r WHERE r.bucket = 'public' AND r.type = 'conversation' AND r.rule_scope = ANY($allowed)
)
SELECT v.*, st.pinned, (v.last_activity_at > coalesce(st.last_read_at, '-infinity') AND v.last_writer <> $me) AS unread,
       count(*) OVER () AS total
FROM visible v LEFT JOIN user_resource_state st ON st.user_id = $me AND st.resource_id = v.id AND st.bucket = v.bucket
WHERE ($search IS NULL OR v.title ILIKE '%' || $search || '%') AND ($kind IS NULL OR v.kind = $kind)
ORDER BY v.last_activity_at DESC, v.id OFFSET $offset LIMIT $limit;
```

**Expected plan and latency for a heavy user at the ceiling:**
- **Own branch:** an index range on (bucket, type, last activity) over 21.9k rows, with the title filter applied to the
  heap rows: 5–15 ms.
- **Share branch:** a primary-key range on `share`, then prefix index scans: 1–20 ms, growing with shared items, not
  owners.
- **Public branch:** an index on (type, rule scope, last activity) over the allowed scopes. With search, a `pg_trgm`
  bitmap on the public partition: 10–60 ms at the ceiling with 11 M public rows (worse for 1–2 character searches,
  which the API can reject).
- **Count, sort and window:** 5–30 ms.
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
| Cold-path or tail latency | 150–700 ms at expected load; **misses the SLO at the ceiling** for Organization search and for users with many share owners | p95 < 300 ms, predictable (index-backed) |
| Exact total | Free (in-memory count) | `count(*) OVER()` over the visible set: about 5–30 ms for a heavy user; a public total with search is the costliest part, and can be cached for about 5 s per (scopes, filter) |
| Deep offset (offset of 20k) | Top-k over the in-memory set, fine | Sort over the filtered set, ≤ about 50 ms at 22k rows; keyset pagination remains a cheap later improvement |
| Permission evaluation | Same compilation (section 4.2). Shares: one cached document, then one **index-document load per share owner** (the tail driver). Public: allowed-scope filter over shards loaded into memory | Same compilation. Shares: a join through the share index, independent of the owner count. Public: `rule_scope = ANY($allowed)` on an index |
| Catalog (K1 with K3) | Merge of the config projection, the user's index and public shards, in memory | One query over `resource`, with an `allowed_roles` predicate for config rows |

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
| Cross-type query (catalog) | Must merge several index families in Java | One `WHERE type IN (…)` |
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

### 7.5 Reliability

| Aspect | Evolution | Revolution |
|---|---|---|
| Transactions | None across body, index, shares and user state. Ordering plus reconcile; folder moves stay N writes | ACID over all metadata. Bodies sit outside the transaction (blob first, then commit), with orphan GC |
| Hard reference integrity | Application-level cleanup in every mutating path, as today, and today's cleanup is already partial | Foreign keys with `ON DELETE CASCADE` (user state, versions, project contents) plus transactional path-based share maintenance |
| Read-your-writes | Yes, because writes are synchronous to the index and the etag check is synchronous | Yes, through the primary for 5 s after the caller's write |

### 7.6 Risks

Scores are likelihood × impact, each from 1 (low) to 3 (high).

| Risk | Evolution | Revolution | Mitigation |
|---|---|---|---|
| **Data loss** | 2×2. Index documents are derived but slow to rebuild. Bodies have today's ~3-minute write-behind window | 1×3. PostgreSQL holds shares, state and titles; losing it without a backup loses sharing and user state. Bodies have the same window | Revolution: Multi-AZ, PITR, a daily logical export. Both: the reconcile job; optionally lower `syncDelay` |
| **Consistency drift** | 3×2. Any missed write path, or a crash between body and index, makes an item invisible or stale | 1×2. One system of record for metadata. Only a body/row mismatch is possible | Reconcile job, drift metrics, shadow comparison |
| **ACL leak through stale data** | 2×2. A stale share or rules cache can list titles the caller may no longer read | 1×2. Revocation is transactional | Bodies are always re-checked by `AccessService` |
| **Availability and new SPOF** | 1×2. Blob and Redis, as today | 2×3. A PostgreSQL outage stops listings **and writes**; failover takes 30–120 s | Multi-AZ, a retry budget, a read-only mode serving cached reads |
| **Migration and rollback** | 1×1. Additive, and a feature flag turns it off | 2×3. The system of record moves | Mirror release, shadow compare, per-type cutover, and a PostgreSQL-to-blob export tool kept until the mirror is dropped |
| **Scale, contention, cost** | 3×2. Pod memory, Redis egress, cold tails, the public set at the ceiling | 2×2. 2 TB of PostgreSQL at the ceiling, vacuum and bloat, connection limits, managed-database cost | Revolution: partitions, replicas, pooling. Evolution: sticky routing, scope shards |
| **Team skills and bespoke code** | 2×2. A custom engine (merge, compaction, rebuild) that only this team can maintain | 1×2. SQL and PostgreSQL skills are widespread; customer operations teams need a DBA runbook | Revolution: runbook and helm templates per cloud |
| **Total risk exposure** (sum) | **27** | **25** | Close overall: the risks differ in kind, not in total |

### 7.7 Effort and code

Effort is in person-weeks, as a low–high range.

| Component | Common to both | Evolution | Revolution |
|---|---|---|---|
| Query API, field registry, OpenAPI | 3–4 | | |
| Title and `kind` extraction plus body backfill | 2–3 | | |
| Permission compiler (rules, org units, scopes) | 2–3 | | |
| Config-deployment projection | 1–2 | | |
| Storage platform: index format, segments, compaction / PostgreSQL infra, Flyway, helm, docs per cloud | | 6–9 | 3–4 |
| Data access layer (Vert.x PG client) | | — | 4–6 |
| Write-path hooks in every mutating path | | 5–8 | 6–9 |
| Move shares, invitations and publications to the new store | | — | 4–6 |
| Caching (Redis and pod LRU, etag validation) | | 3–4 | — |
| Query executor (in-memory engine / SQL builder) | | 4–6 | 3–5 |
| Reconcile, rebuild and orphan GC | | 3–5 | 2–3 |
| Migration (initial build / backfill, mirror, shadow, cutover) | | 2–3 | 5–8 |
| Backup, DR, export integration and test harness | | — | 3–5 |
| Tests and performance work | | 4–6 | 4–6 |
| Feature storage (pins, favorites, unread, topics, versions) | | 5–8 | 3–5 |
| **Total, common included** | **8–12** | **40–61** | **45–69** |
| New or changed Java LOC (rough) | ≈ 2.5 k | ≈ 9–13 k | ≈ 10–14 k, plus about 1 k of SQL, minus about 2 k removed (share documents) |

The benchmark spike (section 10) adds 2–3 person-weeks before either option starts.

## 8. Scorecard

Scores run from 1 to 5; higher is better.

| Criterion | Weight | Evolution | Revolution | Rationale |
|---|---|---|---|---|
| Performance | 20 | 3 | 4 | Evolution is faster when hot but misses the SLO in cold and ceiling cases; revolution is predictable |
| Scalability | 15 | 2 | 4 | Evolution's pod memory and Redis egress grow with data; PostgreSQL scales within managed limits |
| Reliability | 15 | 2 | 4 | Only revolution gives transactions and foreign keys; bodies still sit outside the transaction |
| Risks | 15 | 3 | 3 | Evolution: drift and scale. Revolution: new SPOF and migration |
| Extensibility | 15 | 2 | 4 | A new field in evolution means a full index rebuild plus engine code; in revolution, a migration plus an index |
| Effort | 10 | 3 | 2 | 40–61 against 45–69 person-weeks |
| Maintenance | 10 | 3 | 3 | Bespoke rebuild and compaction against standard but additional database operations |
| **Weighted score** | 100 | **2.55** | **3.55** | |
| Equal weights | — | 2.57 | 3.43 | The winner does not change |

## 9. Decision and flip conditions

**Decision:** adopt **revolution**, PostgreSQL as the metadata system of record, gated by the spike. Roll out in phases:
1. Spike (section 10).
2. PostgreSQL infrastructure, the query API, and conversations (C1–C6) behind the mirror.
3. Shares, invitations and publications moved into PostgreSQL transactions.
4. Catalog, projects, prompts, files and scheduled runs.
5. Drop the metadata mirror.

**Re-open the decision in favour of evolution if any of these holds:**
- A material share of customer installations cannot run a managed PostgreSQL. Optional PostgreSQL is ruled out because
  it means two code paths forever.
- The spike shows PostgreSQL misses the p95 for C1 with C4 or for Organization search at the ceiling, while the
  evolution prototype meets it.
- Requirements shrink to expected load with keyset pagination (no exact totals) and the hard-integrity requirements
  (NFR-R) are dropped. Evolution then meets the SLO more cheaply.
- The team cannot commit to supporting PostgreSQL operations (runbooks, upgrades, DR drills).

**Revolution's design must change** (for example, with an external search engine for public search) if public items
greatly exceed the assumed 1% and trigram search on the public partition misses the SLO.

## 10. Benchmark spike: the decision gate

- **Dataset:**
  - 500 heavy users at the ceiling (21.9k conversations and 21.9k files each)
  - the remaining users at the expected profile
  - 11 M public conversations spread over about 300 rule scopes
  - 50 share owners × 500 items shared as folders to the test users
- **Environments:**
  - Revolution: a managed-equivalent PostgreSQL (16 vCPU, 64 GB) with one replica
  - Evolution: a prototype with S3 or MinIO plus Redis, 4 Core pods with an 8 GB heap
- **Queries:**
  - Q1: C1 with an exact total, at offsets 0, 1,000 and 20,000
  - Q2: C4 with a 3-character search
  - Q3: the Organization tab with search
  - Q4: the flattened folder share
  - Q5: K1 with K3, catalog search plus sort
- **Load:** k6 or Gatling at 500 RPS steady and 1,500 RPS in bursts, with 50 write RPS in the background.
- **Pass criteria:** p95 ≤ 500 ms and p99 ≤ 1 s for each query; for evolution, also a cold-start run after an LRU
  flush.
- **Effort:** 2–3 person-weeks.

## 11. Alternatives considered and rejected

- **PostgreSQL as a derived index** fed from blob through an outbox. It keeps blob as the system of record, so it gives
  no transactions or foreign keys, which NFR-R needs; it keeps the drift risk of evolution and adds the operations cost
  of revolution.
- **Embedded Lucene with segments in blob.** Rich querying, but it makes pods stateful and adds segment sync; this is
  evolution's complexity with a heavier engine.
- **Redis or RediSearch as the index.** It turns Redis, which is configured as an evictable cache, into a
  durability-critical store of about a terabyte.
- **OpenSearch or Elasticsearch.** It brings a datastore with no transactions; substring search over titles does not
  justify it. It stays a possible later add-on for full-text search on top of revolution.

## Appendix A: code references

- `storage/.../resource/ResourceDescriptor.java`: blob key layout
- `storage/.../resource/ResourceTypes.java`: the 44 types, their groups and cache TTLs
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
