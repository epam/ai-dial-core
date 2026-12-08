## ADDED Requirements

### Requirement: Consent asked during the call
When a per-request key is refused a read, write or listing of one resource through the Resource API, and a consent of
the user would allow it ("When a refusal asks"), Core SHALL answer the OpenAI shape of "The coded refusal" with
`applications`: the key's application, or the alias the call reached it by. Copy, move, attachments, publications,
sharing and toolsets SHALL keep the plain `403`.

#### Scenario: Read of the user's file without the star
- **WHEN** the user calls an application with a list that declares the star, has not consented to it, and the
  application reads `files/<user bucket>/a.txt` with its key, the user's request having carried a client channel
- **THEN** Core answers `403` with code `resource_consent_required` and `applications` `["applications/<bucket>/app"]`

#### Scenario: Application without a list
- **WHEN** the application declares no `resource_dependencies` and reads `files/<user bucket>/a.txt` with its key
- **THEN** Core answers the same coded `403`

#### Scenario: Through an alias
- **WHEN** the same call reached the application through `aliases/public/a1`
- **THEN** `applications` is `["aliases/public/a1"]`

#### Scenario: Listing inside the user's project
- **WHEN** the application lists the metadata of `projects/<user bucket>/p/` with its key
- **THEN** Core answers the same coded `403`

#### Scenario: Copy keeps the plain refusal
- **WHEN** the application copies `files/<user bucket>/a.txt` with `POST /v1/ops/resource/copy`
- **THEN** Core answers the plain `403` of today

#### Scenario: After the consent
- **WHEN** the user then consents to the star, and the application reads the file again with the same key
- **THEN** Core answers `200`

### Requirement: When a refusal asks
A refusal SHALL ask only when all hold: the initiator is a user's JWT with a user id; the key carries a client channel;
the key's star is decided on use ("A star no administrator covers is decided on use"); the star could give the right (the declared
`access`, at most `READ` on applications and toolsets); the user holds it on the resource; the user may call the
application along the path of the call; no No of the user to it is in force. Otherwise the plain `403`.

#### Scenario: The user cannot read the resource either
- **WHEN** the application reads another user's file that is not shared with the user
- **THEN** Core answers the plain `403`

#### Scenario: Call without a client channel
- **WHEN** the user's request carried no `X-DIAL-CLIENT-CHANNEL-ID`, and the application reads the user's file
- **THEN** Core answers the plain `403`

#### Scenario: API key
- **WHEN** a project API key calls the application, and it reads `files/<project bucket>/a.txt`
- **THEN** Core answers the plain `403`

#### Scenario: Write beyond the declared rights
- **WHEN** the application declares the star with `["read"]` and writes the user's file
- **THEN** Core answers the plain `403`

#### Scenario: Write with a read-only consent
- **WHEN** the application declares the star with `["read", "write"]`, the user consented with `read`, and the
  application writes the user's file
- **THEN** Core answers the coded `403`

#### Scenario: Write on the user's application
- **WHEN** the application writes `applications/<user bucket>/other` with its key
- **THEN** Core answers the plain `403`

#### Scenario: Star covered by the administrator
- **WHEN** an administrator's approval covered the star at issue and is withdrawn during the call, and the application
  reads the user's file
- **THEN** Core answers the plain `403`

#### Scenario: Application the user may no longer call
- **WHEN** the user lost the right to call the application during the call, and it reads the user's file
- **THEN** Core answers the plain `403`

### Requirement: The root call's client channel
A per-request key SHALL carry the `X-DIAL-CLIENT-CHANNEL-ID` of the user's request that started the call, and the keys
of the applications it calls SHALL carry the same channel; a called application's own header SHALL NOT set or replace
it. A key without one SHALL carry none.

#### Scenario: Nested application
- **WHEN** the user's request with channel `c1` calls application A, which calls application B with header
  `X-DIAL-CLIENT-CHANNEL-ID: c2`
- **THEN** B's key carries `c1`

#### Scenario: No channel at the root
- **WHEN** the user's request carries no channel and A calls B with header `X-DIAL-CLIENT-CHANNEL-ID: c2`
- **THEN** B's key carries no channel

### Requirement: Asking through the client channel
`interact` `resource/consent` with a per-request key SHALL go to the key's channel whatever the header, under an id
Core sets under the key's application and with params `{"application", "path"}` (the id to consent to, the call path),
dropping the request's id and params; only from a key a consent could still widen ("When a refusal asks", without the
resource). A question asked while one of the application waits SHALL share its id; a later one SHALL get a new id.

#### Scenario: The question reaches the root chat
- **WHEN** application B, called by A in the user's request with channel `c1`, sends `interact` `resource/consent`
  with id `q-7`, params `{"text": "x"}` and no header
- **THEN** the subscriber of `c1` gets `{"method": "resource/consent", "id": "<B>/<question id>", "params":
  {"application": "<B's id>", "path": ["<A>", "<B>"]}}`, and B gets the answer under id `q-7`

#### Scenario: Two questions of one application
- **WHEN** the application sends `resource/consent` twice with ids `q-1` and `q-2` before the user answers
- **THEN** every question the subscriber gets has the same id, and one report answers both requests

#### Scenario: A question after an answer
- **WHEN** the user answered the application's question, and the application sends `resource/consent` again
- **THEN** the subscriber gets a question with a new id

#### Scenario: Who may ask
- **WHEN** `resource/consent` is sent with a user's token, with a key whose initiator is an API key, with a key without
  a channel, with the key of an interceptor or a route, or with a key whose star the user's consent covers with every
  right it could have
- **THEN** the answer is a JSON-RPC error and nothing reaches a subscriber

#### Scenario: Without an id
- **WHEN** `resource/consent` is sent as a notification, with no id
- **THEN** the answer is a JSON-RPC error and nothing reaches a subscriber

#### Scenario: In a batch
- **WHEN** `resource/consent` is sent in a batch with other requests
- **THEN** the answer is a JSON-RPC error and nothing of the batch reaches a subscriber

### Requirement: Saying No
`POST /v1/consent/{id}` with `{"resourceDecline": true}` SHALL record the user's No to the application, for the users
and the checks of "Who may give a resource consent", and change no consent. For the period
`applications.resourceConsentDeclinePeriod` (default 10 minutes) a refusal SHALL NOT ask and `resource/consent` SHALL be
answered `"denied"` without a question. A resource consent naming `*` SHALL end the No.

#### Scenario: Refusal after a No
- **WHEN** the user posts `{"resourceDecline": true}` for the application, and it reads the user's file
- **THEN** Core answers the plain `403`, and `resource/consent` gets `{"result": "denied"}` and reaches no subscriber

#### Scenario: After the period
- **WHEN** the period has passed and the application reads the user's file
- **THEN** Core answers the coded `403`

#### Scenario: Consent after a No
- **WHEN** the user consents to the star within the period, and the application reads the user's file
- **THEN** Core answers `200`

#### Scenario: Decline with a consent
- **WHEN** a body carries `resourceDecline` and `resourceConsent`
- **THEN** Core answers `400` and records nothing

#### Scenario: Per-request key
- **WHEN** a per-request key posts `{"resourceDecline": true}`
- **THEN** Core answers `403` with body `User consent is not allowed for per-request keys`

### Requirement: A star no administrator covers is decided on use
For a user's call of an application with a list whose star, declared or not, no administrator's approval covers when
the key is issued, the key's star SHALL be decided on each request made with it, as for an application without a list,
from the user's record, the creation time, the current list and the user's right to call the application. A consent
given, or a call right lost, during the call SHALL reach the key.

#### Scenario: Consent during the call
- **WHEN** the user calls an application declaring the star, without a consent, and consents while the call runs
- **THEN** the key's next read of `files/<user bucket>/a.txt` is answered `200`

#### Scenario: List without the star
- **WHEN** the application's list declares only `files/{current-user}/reports/`, and the user consents to the star while
  the call runs
- **THEN** the key's next read of `files/<user bucket>/a.txt` is answered `200`

#### Scenario: Wider consent during the call
- **WHEN** the application declares the star with `["read", "write"]`, the user consented with `read`, and during the
  call consents with `read` and `write`
- **THEN** the key's next write of `files/<user bucket>/a.txt` is answered `200`

#### Scenario: Call right lost during the call
- **WHEN** the user consented to the star with all its rights, the key is alive, and the user loses the right to call
  the application
- **THEN** the key's next read of `files/<user bucket>/a.txt` is answered `403`

#### Scenario: Required star
- **WHEN** the application declares the star `required` and it is not covered
- **THEN** the call is refused before the start, as today

## MODIFIED Requirements

### Requirement: When a user's consent covers
A user's consent SHALL cover only for a user initiator, only while the user may call the application with their own
rights along the path of the call: the application itself, or the alias the call came through; a grant of a delegated
link SHALL NOT count. For an API-key initiator Core SHALL not read user consents.

#### Scenario: The user may no longer call the application
- **WHEN** the user consented to the star of a config application with a list, it holds a key of a call, and its
  `userRoles` then stop admitting the user
- **THEN** that key's next request gets `403` on `files/<user bucket>/a.txt`, and the key of a later call minted
  through a delegated link carries no star

#### Scenario: The user may no longer call an application without a list
- **WHEN** the user consented to the star of a config application without a list, it holds a key of a call, and its
  `userRoles` then stop admitting the user
- **THEN** that key's next request gets `403` on `files/<user bucket>/a.txt`

#### Scenario: Through an alias that admits the user
- **WHEN** a config application T's `userRoles` do not admit the user, the user consented through
  `aliases/public/a1`, whose `userRoles` admit the user, and T is then called once through `a1` and once by another
  application through a delegated link to T
- **THEN** T's key carries the star on the call through `a1` and no star on the call through the link

#### Scenario: API-key initiator
- **WHEN** `proxyKey1` calls an application declaring the star and no administrator approved its list
- **THEN** the application gets `403` on `files/<b1>/a.txt`; once the list is approved, it reads it

### Requirement: When the cover is decided
Core SHALL decide the cover at key issue, except for a star decided on use (its own requirements). A lost call right
and an administrator's edit of the approved list SHALL reach an issued key only from the next call, and an explicit
entry SHALL stay granted on it after a revocation or a re-creation; the star follows its record and the application's
creation time on every request ("What the star grants"). An overwrite keeps the creation time and SHALL count as an
edit.

#### Scenario: Explicit entry after a revocation
- **WHEN** the user consented to `files/{current-user}/reports/`, an application holds a key granted under it, and the
  user revokes the entry
- **THEN** that key still reads under the folder, and the key of the next call does not

#### Scenario: Administrator edits the approved list
- **WHEN** an administrator approved the list of an application declaring the star, a key of it carries the star with
  `"coveredBy": "admin"`, and an administrator then changes the list
- **THEN** that key still reads `files/<user bucket>/a.txt`, and the key of the next call carries no star until the new
  list is approved

#### Scenario: Move and copy
- **WHEN** the user consented to the star of `applications/<own bucket>/x`, and the application is moved to `y` or
  copied to `z`
- **THEN** the consent covers neither `y` nor `z`

#### Scenario: Overwrite is an edit
- **WHEN** the user consented to the star of `applications/<own bucket>/x`, which is then overwritten by a copy of
  another application
- **THEN** the consent still covers `x`
