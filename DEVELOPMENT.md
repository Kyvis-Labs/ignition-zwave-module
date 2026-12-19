# Developing the Z-Wave JS Tag Provider

How to build, test, deploy and release the module. For what the module does and how to use it, see [README.md](README.md).

## Prerequisites

| Tool | Version | Notes |
|---|---|---|
| JDK | 25 | `main` targets Java 25 / Ignition 2027.2 (the `8.3` branch uses Temurin 17). |
| Maven | 3.x | |
| Ignition SDK | 2027.2.0-beta4 | Pulled by Maven from Inductive Automation's Nexus repositories (`nexus.inductiveautomation.com`), which `pom.xml` configures (including `inductiveautomation-beta`). The first build needs network access to them. |
| `unzip` | any | `scripts/build.sh` uses it to check the module's contents. |
| Node.js | 22+ | Only for the fixture capture scripts in `tools/` (they use the built-in `WebSocket`). |

The SDK targets Ignition 2027.2 (`ignition-sdk-version` = `2027.2.0-beta4`, `requiredIgnitionVersion` = `2027.2.0`). `requiredIgnitionVersion` is a floor, so a module built against 2027.2.0 runs on later 2027.2 releases. Ignition 8.3 builds live on the `8.3` branch (SDK 8.3.9, Java 17).

## Modules

| Maven module | What it is |
|---|---|
| `zwave-client` | A standalone Z-Wave JS Server client with no Ignition dependency: websocket connection, handshake, reconnect and keepalive, network model, commands and event parsing. Uses Java-WebSocket and gson. Has a small CLI (`ZWaveCli`). |
| `zwave-tag-provider-gateway` | The Ignition gateway code: module hook, tag provider, settings record, write handling and the `system.zwave` script module. |
| `zwave-tag-provider-build` | Packages the `.modl` with `ignition-maven-plugin` and, when given a key, signs it. Holds `license.html` and `doc/index.html`. |

## Building

```sh
./scripts/build.sh
```

This runs `mvn -B -q package` (tests included) and writes to `zwave-tag-provider-build/target/`:

- `Z-Wave-JS-Tag-Provider-unsigned.modl`, always.
- `Z-Wave-JS-Tag-Provider.modl`, signed, when a signing key is available.

Extra arguments go to Maven, for example `./scripts/build.sh -DskipTests`.

After the build, the script checks the jars inside the module and fails if:

- **Java-WebSocket is missing.** It must be bundled. A test-scoped dependency once dropped it from the module without any error.
- **gson is bundled.** Ignition provides gson 2.8.9 and loads it ahead of the module's copy, so the module must not ship its own (see [Ignition 8.3 traps](#ignition-83-traps)).

A plain `mvn -B -q package` also works but skips those checks.

### Signing

Set `SIGNING_DIR` to a directory holding:

| File | Contents |
|---|---|
| `module-signing.pfx` | The keystore, with the key under alias `kyvis-module-signing`. |
| `module-signing.crt` | The certificate chain. |
| `module-signing.password` | The keystore and key password. |

```sh
SIGNING_DIR=/path/to/keys ./scripts/build.sh
```

The script reads the password into the `SIGNING_PASSWORD` environment variable and turns on the `sign` profile with `-Dsigning.dir`. Without `SIGNING_DIR`, the script looks in a default maintainer location; if no key is found there it prints a notice and builds unsigned only.

Never print, log or commit the password or the key files. Keep them outside the repo; `*.modl` and `target/` are already ignored.

## Testing

```sh
mvn -B -q test
```

The tests run offline. Nothing connects to a real Z-Wave network:

- `zwave-client` tests replay recorded fixtures (`zwave-client/src/test/resources/fixtures/`) and run against `FakeZWaveServer`, a local websocket server on `127.0.0.1`.
- `zwave-tag-provider-gateway` tests project the fixtures into a tag store, exercise writes against the fake client, and check `LicenseGate` with the SDK's real license state classes.

`scripts/build.sh` runs the tests as part of `package`.

### Smoke test against a server

```sh
tools/zwave-cli.sh ws://<host>:3000 [watchSeconds]
```

Connects, prints every node with status, battery, wake-up interval, last seen and the Overdue flag, then exits. With `watchSeconds`, it also prints live events for that long. It is read-only.

### Fixtures

The fixtures were recorded from a live server with the scripts in `tools/`:

| Script | What it does |
|---|---|
| `tools/capture.mjs <url> <outDir> <seconds>` | Read-only. Records `version`, `set_api_schema`, `start_listening` and every event for the given time. |
| `tools/queries.mjs <url> <outDir>` | Read-only. Records `node.get_value`, `node.get_value_timestamp` and a `node_not_found` error. Edit the node id and value id in the script first. |
| `tools/set_value_capture.mjs` | **Writes to a device.** Sends one `node.set_value` and records the reply. See [Safety](#safety). |

Fixtures are recorded from a real home network. Before committing new ones, remove anything you don't want public, such as node names and locations.

## Safety

Z-Wave networks often include safety devices such as leak sensors, smoke alarms and locks. When working against a live network:

- Use read-only commands only: `start_listening`, `node.get_value`, `node.get_value_timestamp`, `node.refresh_values`, `node.ping`, `node.poll_value`.
- Never send `node.set_value` to a real device, and never include, exclude, heal, remove failed nodes or update firmware, without the network owner's explicit go-ahead.
- Don't run `tools/set_value_capture.mjs` without that approval.
- Automated tests must never need a live network. Use the fixtures and `FakeZWaveServer`.

## Deploying to a gateway

The usual route is the gateway's web interface: install the `.modl` from the Modules page.

For a gateway that loads modules from an external modules folder (common in Docker setups):

1. Copy the `.modl` into the external modules folder. Keep the same file name across upgrades.
2. With the gateway **stopped**, add an entry to the gateway's `data/modules.json`. Without it, a module in the external folder is silently not loaded:

   ```json
   {
     "filename": "/modules/Z-Wave-JS-Tag-Provider.modl",
     "onStartup": "enabled",
     "certFingerprint": "<SHA-1 of the signing certificate, lowercase hex>",
     "licenseAgreementHash": <CRC32 of license.html inside the .modl>
   }
   ```

   - `certFingerprint` is the SHA-1 fingerprint of the signing certificate, lowercase with no colons, for example from `openssl x509 -in module-signing.crt -noout -fingerprint -sha1`. An unsigned module uses `""`.
   - `licenseAgreementHash` is the CRC32 of `license.html` inside the `.modl`, as a number:

     ```sh
     python3 -c "import zipfile,sys;print(zipfile.ZipFile(sys.argv[1]).getinfo('license.html').CRC)" Z-Wave-JS-Tag-Provider.modl
     ```

     Changing `license.html` changes this hash, so update the entry when it changes.
3. Start the gateway.

To upgrade an installed module: bump `module-base-version`, build, copy the new `.modl` over the old one, and restart the gateway.

## Version stamps

The module version is `${module-base-version}.${maven.build.timestamp}`, for example `2027.2.0.2026121904` on `main` and `8.3.0.2026121904` on the `8.3` branch.

- The timestamp format must stay `yyyyMMddHH`. Ignition parses each version segment as an `int`, so a finer stamp such as `yyyyMMddHHmm` overflows and the module fails to load with "Exception parsing module.xml".
- Two builds in the same hour get the same version. Bump `module-base-version` in the root `pom.xml` to tell redeploys apart.
- The release workflow overrides it with `-Dmodule-base-version=<tag version>`.

## Releasing

Two release tracks are maintained in parallel:

| Branch | Ignition target | JDK | Tag series | GitHub release title |
|---|---|---|---|---|
| `main` | 2027.2+ | 25 | `v2027.2.x` | `v2027.2.x.<timestamp> (Ignition 2027.2)` |
| `8.3` | 8.3.9+ | 17 | `v8.3.x` | `v8.3.x.<timestamp> (Ignition 8.3)` (`--latest=false`) |

For each branch being released:

1. Make sure the branch builds and the tests pass.
2. Bump `module-base-version` in `pom.xml` to the release version and merge to the target branch (`main` or `8.3`).
3. Push a tag `vX.Y.Z` on that branch:

   ```sh
   git tag v2027.2.0
   git push origin v2027.2.0
   ```

`.github/workflows/release.yml` then:

1. Checks the tag looks like `vX.Y.Z`.
2. Builds and runs the tests with `module-base-version` set to the tag's version, before the signing key is on the runner.
3. Writes the key from the `release` environment's secrets `ZWAVE_SIGNING_PFX_BASE64` and `ZWAVE_SIGNING_PASSWORD`, and exports the certificate with `keytool`.
4. Builds the signed module with `scripts/build.sh -DskipTests`, then deletes the key.
5. Checks the module is signed, verifies its version matches the tag, and reads `requiredIgnitionVersion` from `module.xml`.
6. Publishes a GitHub release titled `v<full version> (Ignition <line>)` with `Z-Wave-JS-Tag-Provider-<full version>.modl` and `SHA256SUMS`.

`tools/set-release-secrets.sh` sets the two secrets from the key files in `SIGNING_DIR`, using `gh`. Run it yourself; it reads the password.

## Licensing internals

The module is not free (`freeModule` false, `isFreeModule()` false) and is Maker compatible (`isMakerEditionCompatible()` true).

`LicenseGate` decides whether the module may run:

| License state | Allowed |
|---|---|
| Maker Edition | Yes |
| `Activated`, `Free` | Yes |
| `Trial`, not expired | Yes |
| `Trial`, expired | No |
| `Invalid`, or no license state | No |

Flow:

- `ZWaveGatewayHook.startup` and `notifyLicenseStateChanged` both call `applyLicense`. It sets `LicenseGate.setLicensed(...)`, logs the change, and calls `licenseChanged(allowed)` on every provider in `ZWaveProviderRegistry`.
- `ZWaveTagProvider.licenseChanged(true)` starts a `ZWaveClient`. `licenseChanged(false)` closes it and calls `projector.disconnected(LicenseGate.STOPPED, ...)`, so every tag goes Bad_NotConnected and `Server/LastError` carries the message. The tags stay in the tree.
- When the license comes back, the provider starts a new client and clears `LastError`. No gateway restart is needed.
- The platform starts providers about 2 s before the hook's `startup`. Until the hook has checked the license, `LicenseGate.licensed()` is `null` and a provider waits quietly instead of reporting "not licensed". The provider registers itself before reading the flag, so a decision made in between still reaches it.
- `LicenseState` is sealed in SDK 8.3.9, so tests use the SDK's own state classes (for example `FreeLicenseState.getSharedInstance()`) instead of stubs.

The stop and resume path is unit-tested only for the decision rule. It hasn't been run end to end on a non-Maker gateway.

## Architecture

**Client (`zwave-client`).** `ZWaveClient` owns the connection:

- Handshake: read the server's `version` message, require that its schema range includes 44 (`SCHEMA_VERSION`), send `set_api_schema 44`, then `start_listening`. Below 44 it refuses and reports why.
- `start_listening` returns the full state, which becomes a `ZWaveNetwork` model. Every reconnect rebuilds from a fresh state rather than patching.
- Close code 1013 (Try Again Later, the driver isn't ready) is a normal retry.
- Reconnect backoff starts at 1 s and doubles to a 10 s cap (`ZWaveClientOptions`).
- Keepalive: a websocket ping every 30 s; with no pong within 1.5 times that, the connection is dropped. This catches a half-open socket after a network failure.
- Events are parsed by `EventParser` into `ZWaveEvent`s and applied to the model. Unknown events are logged at debug and ignored.
- gson `JsonElement` holds values, properties and property keys, since they can be any JSON type.

**Gateway (`zwave-tag-provider-gateway`).**

| Class | Role |
|---|---|
| `ZWaveGatewayHook` | Module hook: registers bundles, the extension point and `system.zwave`, and applies the license. |
| `ZWaveTagProviderExtensionPoint`, `ZWaveTagProviderSettings` | The "Z-Wave JS Server" provider type and its settings record. |
| `ZWaveTagProvider` | Implements `GatewayTagProvider` directly (not `ManagedTagProvider`): browse, read, subscriptions, async `writeAsync`. Runs a 10 s health task. |
| `NetworkProjector` | Turns the client's model into tags: builds the tree on connect, applies events, sets quality, keeps health, statistics, events and command history current. No Ignition runtime needed, so it's unit-tested against the fixtures. |
| `TagStore` | The in-memory tag tree and its change notifications. |
| `TagNames`, `ValueMapping` | Tag path rules and sanitizing; Z-Wave JS types to Ignition types, and write values to JSON. |
| `WriteHandler` | Value writes (`node.set_value`) and command tags. Maps set-value results to quality codes. Never waits on a sleeping node. |
| `Diagnostics` | Statistics and notification event tags. |
| `ZWaveScriptModule`, `ZWaveProviderRegistry` | `system.zwave.*` and the lookup of running providers by name. |
| `LicenseGate` | The license rule. |

Key decisions:

- The tree is keyed by node id so renames never move tags.
- `writeAsync` returns a future that completes from the server's set-value result, never from "sent". Writes to sleeping nodes return Good_WritePending at once.
- Value timestamps come from `node.get_value_timestamp` after each connect, throttled to 16 concurrent requests, because `start_listening` values carry none.
- Quality: disconnect gives Bad_NotConnected on everything under `Nodes/`; a dead node's values are Bad_Stale (8.3 has no CommLost code); asleep stays Good, with staleness shown through `LastSeen` and `Overdue`.

## Ignition 8.3 traps

- **Every settings record field needs an explicit `@FormField`.** A missing one crashes the 8.3.10 config form in the browser, and nothing is logged on the server. Use boxed types so a field missing from stored config reads as null and gets its default in the record's constructor.
- **Ignition ships gson 2.8.9** and loads it ahead of the module's copy. The client compiles against 2.8.9 and the module doesn't bundle gson. Don't use newer gson APIs such as `JsonObject.isEmpty` or `JsonArray.asList`.
- **Java-WebSocket must be bundled.** Keep it a compile/runtime dependency; `scripts/build.sh` checks it.
- **Version stamps must stay `yyyyMMddHH`** (see [Version stamps](#version-stamps)).
- **A module in the external modules folder needs a `modules.json` entry**, written while the gateway is stopped (see [Deploying](#deploying-to-a-gateway)).
- **Provider type names** come from the `TagProviderTypes` bundle. Without it, the gateway shows the raw key.
- **Providers start before the hook's `startup`**, so don't assume the hook has run when a provider starts (see [Licensing internals](#licensing-internals)).
- **The gateway REST API** uses the `X-Ignition-API-Token` header. Never print or commit a token.
