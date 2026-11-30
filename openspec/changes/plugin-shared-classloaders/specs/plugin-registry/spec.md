## MODIFIED Requirements

### Requirement: Plugin directories loaded apart
Each plugin directory SHALL be loaded apart from Core and from the other directories: its code sees the JDK's platform
modules, the jars directly in its directory and Core's classes of the shared packages listed in `SharedPackages` of
the plugin API (the plugin API package without its subpackages; Vert.x core, Netty, Jackson core/databind/annotations,
SLF4J, OpenTelemetry API/context with theirs), and no other class of Core or of another plugin directory. A class of
a shared package SHALL always be Core's, never a copy in the plugin's jars, and Core SHALL log one warning per plugin
directory whose jars carry such copies. A lookup of `META-INF/services`
descriptors through a plugin directory's code SHALL return only that directory's descriptors.

#### Scenario: Two plugins with their own copy of a class
- **WHEN** `<plugins.dir>/custom/a/` and `<plugins.dir>/custom/b/` each hold a provider and a different class of the
  same name
- **THEN** Core starts, and each provider's code gets the class of its own directory

#### Scenario: Core's private library not visible
- **WHEN** a plugin directory's code asks for a class Core carries outside the shared packages (a Core class, Guava,
  Kotlin) and its jars do not hold it
- **THEN** the class is not found

#### Scenario: Plugin's copy of a Core-private class
- **WHEN** a plugin directory's jars hold a class of the same name as a Core class outside the shared packages
- **THEN** the plugin's code gets the copy from its own jars

#### Scenario: Provider in a subpackage of the plugin API
- **WHEN** `<plugins.dir>/samples/forward/` holds the jar of the repository's sample plugin, whose provider is
  `com.epam.aidial.core.plugin.samples.ForwardOriginPluginProvider`
- **THEN** Core starts and serves plugin id `forward`

#### Scenario: Jar named by a manifest Class-Path
- **WHEN** a plugin directory holds a jar whose manifest `Class-Path` names a jar outside the directory, and that jar
  and a later jar of the directory both hold a class
- **THEN** the plugin's code gets the class from the directory's jar

#### Scenario: Shared class is Core's
- **WHEN** a plugin directory's jars hold a copy of a shared-package class such as `io.vertx.core.Vertx`, and a
  shared-package class Core does not have
- **THEN** the plugin's code gets Core's `io.vertx.core.Vertx`, and the class Core does not have is not found

#### Scenario: Bundled shared classes warned once
- **WHEN** twelve jars of `<plugins.dir>/custom/echo/` hold classes under `io/vertx/core/`, some under
  `META-INF/versions/25/`
- **THEN** Core starts and logs one warning naming `custom/echo`, `12 jars`, the first ten jar names and the count of
  such entries per shared package

#### Scenario: Service descriptors of the directory only
- **WHEN** a plugin directory's code looks up `META-INF/services/com.epam.aidial.core.plugin.PluginProvider`
- **THEN** it gets the descriptors of its own jars and none of Core's
