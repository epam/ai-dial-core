## ADDED Requirements

### Requirement: Encrypted function call arguments stamped
For a model with `upstreams`, Core SHALL stamp in each answer `function_call` the string value of every top-level
argument the tool marks `"encrypted": true` (in the request's `tools`, the mapping's, or the answer's). In a stream,
Core SHALL hold back the argument deltas of such a call and send one delta with the whole stamped arguments just
before its `done`.

#### Scenario: Streamed argument deltas match done
- **WHEN** a streamed answer of model `m`, whose request's `tools` mark `message` of `spawn_agent` encrypted, adds a
  `spawn_agent` call and streams its arguments in three deltas
- **THEN** the client receives one delta for the call, just before `function_call_arguments.done`, equal to the stamped
  arguments of that event, of `output_item.done` and of `response.completed`


### Requirement: Encrypted tool parameters in the response mapping
When Core writes a response mapping for a model with `upstreams` whose request's `tools` mark parameters
`"encrypted": true`, the record SHALL also hold `encryptedToolParameters`, a list of `{"namespace","name","parameters"}`,
and `GET /openai/v1/responses/<dial id>` SHALL stamp the answer's function calls by it.

#### Scenario: Stored response stamped by the tools kept in its mapping
- **WHEN** a stored response of model `m` was created with `tools` that mark `message` of `spawn_agent` encrypted, and
  `GET /openai/v1/responses/<dial id>` returns it with a `spawn_agent` call and without `tools`
- **THEN** the mapping holds `encryptedToolParameters` `[{"name":"spawn_agent","parameters":["message"]}]`, and the
  client receives the `message` value stamped

### Requirement: Echoed encrypted function call arguments restored
When a `POST /openai/v1/responses` to a model with `upstreams` echoes a `function_call` with stamped arguments, Core
SHALL restore them and route by them as by any stamp. When Core removes such a `function_call`, it SHALL also remove
the `function_call_output` items with its `call_id`.

#### Scenario: Child agent and parent go back to the issuer
- **WHEN** model `m` has upstreams `up-a` and `up-b`, the request's `tools` mark `message` of `spawn_agent` encrypted,
  the origin answers a `spawn_agent` call with arguments `{"message":"CIPHER","task_name":"child"}`, a second request
  holds an `agent_message` whose `encrypted_content` is the `message` value the client received, and a third request
  echoes the `function_call` with its `function_call_output`
- **THEN** the client receives `message` stamped and `task_name` unchanged; the second and third requests reach the
  upstream of the first; the second origin body carries `CIPHER`, and the third carries the arguments
  `{"message":"CIPHER","task_name":"child"}`

#### Scenario: Foreign function call removed with its output
- **WHEN** `input` holds a `reasoning` item stamped by `up-a`, a `function_call` with `call_id` `call_b` whose
  arguments are stamped by `up-b`, its `function_call_output`, and a `function_call_output` of another call
- **THEN** the request reaches `up-a` and the origin `input` holds the `reasoning` item and the other output

