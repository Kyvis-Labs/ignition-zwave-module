# Z-Wave JS Tag Provider for Ignition

An Ignition module (`com.kyvislabs.zwave`) that connects to Z-Wave JS Server and shows every Z-Wave node as tags in an Ignition tag provider. Supports Ignition 2027.2+ (`main` branch, `2027.2.x` releases) and Ignition 8.3.9+ (`8.3` branch, `8.3.x` releases).

Z-Wave JS Server is the websocket API built into zwave-js-ui (formerly zwavejs2mqtt), the same one Home Assistant uses. The module talks to it directly, with no MQTT broker in between. Every time it connects it receives the full network state, so after a restart of Ignition, zwave-js-ui or the network your tags are complete straight away. Nothing depends on a broker keeping retained messages.

What you get:

- One tag per Z-Wave value, with units, ranges, descriptions and state labels taken from Z-Wave JS.
- Node health tags (status, last seen, battery, wake-up interval) and an **Overdue** flag that catches a battery sensor that has gone silent.
- Writable value tags. The write result is the device's actual answer, not a blanket Good.
- Command tags (refresh, ping, poll, dump state) with a result history.
- Optional driver statistics, and tags for command class notification events.
- A `system.zwave.*` scripting module.

zwave-js-ui stays your Z-Wave admin tool. The module doesn't include or exclude devices, heal the network or update firmware.

Developers: see [DEVELOPMENT.md](DEVELOPMENT.md) for building, testing and releasing.

## Contents

- [Requirements](#requirements)
- [Licensing](#licensing)
- [Installing](#installing)
- [Creating a tag provider](#creating-a-tag-provider)
- [The tag tree](#the-tag-tree)
- [Writing values](#writing-values)
- [Scripting](#scripting)
- [Troubleshooting and FAQ](#troubleshooting-and-faq)

## Requirements

| Item | Requirement |
|---|---|
| Ignition | 2027.2.0 or later (`2027.2.x` releases), or 8.3.9+ (`8.3.x` releases from the `8.3` branch): Standard, Edge, Cloud or Maker Edition. |
| Z-Wave JS Server | Must support API schema 44. Recent zwave-js-ui releases include one (tested with zwave-js-ui 11.8.1: server 3.4.0, driver 15.17.1). |
| Network | The Ignition gateway must reach the server's websocket port, 3000 by default. |

To turn the server on in zwave-js-ui, go to **Settings > Home Assistant > WS Server** and enable it. Keep port 3000 unless you have a reason to change it. It can run alongside zwave-js-ui's MQTT gateway.

Z-Wave JS Server has no authentication: anyone who can reach the port can control your Z-Wave network. Limit access to it with a firewall.

## Licensing

The module isn't free, but it is Maker Edition compatible.

| Gateway | Runs? |
|---|---|
| Maker Edition | Yes, free. No license needed. |
| Standard, Edge or Cloud with the module activated | Yes. |
| Standard, Edge or Cloud during the gateway's trial | Yes, until the trial expires. |
| Trial expired, or license invalid | No. |

When the module isn't licensed:

- Every Z-Wave JS tag provider disconnects from its server. The tags stay in the tree but go **Bad_NotConnected**.
- `Server/LastError` reads "Z-Wave JS Tag Provider module is not licensed: activate a license or reset the trial."
- Tag writes and `system.zwave.*` calls fail.

When you activate a license or reset the trial, the providers reconnect by themselves. You don't need to restart the gateway.

## Installing

1. Download `Z-Wave-JS-Tag-Provider-<version>.modl` from the [releases page](https://github.com/Kyvis-Labs/ignition-zwave-module/releases). Each release has a `SHA256SUMS` file to check the download against.
2. In the gateway web interface, open the Modules page and install the `.modl` file.
3. Accept the Kyvis Labs signing certificate and the license agreement when asked.

To upgrade, install the newer `.modl` the same way. Your tag providers and their settings are kept.

## Creating a tag provider

1. In the gateway web interface, open the realtime tag providers page and create a new provider.
2. Choose the type **Z-Wave JS Server**.
3. Give it a name. This manual uses `ZWave`, so paths look like `[ZWave]Nodes/22/...`.
4. Enter the server URL and save.

The provider connects within a few seconds. Check `[ZWave]Server/Connected` and `[ZWave]Server/LastError`.

### Settings

| Section | Setting | Default | What it does |
|---|---|---|---|
| Connection | Server URL | `ws://localhost:3000` | Z-Wave JS Server websocket URL, for example `ws://192.168.1.10:3000`. Required. |
| Tags | Nodes | blank | Comma-separated node ids to expose, for example `5,12,22`. Blank exposes every node. |
| Tags | Include Configuration Values | off | Also expose Configuration command class parameters. There are many of them, and they are usually better managed in zwave-js-ui. |
| Tags | Include Statistics | on | Expose the driver's statistics: per node under `Statistics/`, and the controller's under `Server/Statistics/`. |
| Health | Overdue Margin (minutes) | 60 | A battery node is Overdue when it hasn't been heard from for twice its wake-up interval plus this margin. |
| Health | Overdue Without Wake-Up Interval (hours) | 24 | How long a battery node with no usable wake-up interval may stay silent before it is Overdue. |

You can create several providers, for example one per Z-Wave network.

## The tag tree

```
[ZWave]
├── Server/                 connection, versions, network counts
│   └── Statistics/         controller statistics (optional)
├── Commands/               RefreshAll, with results and history
└── Nodes/
    └── 22/                 one folder per node id
        ├── Info/           name, status, health, battery, Overdue
        ├── Commands/       RefreshValues, Ping, PollValue, DumpState
        ├── Statistics/     per-node statistics (optional)
        ├── Events/         notification events (appears with the first event)
        └── <command class>/<endpoint>/<property>[/<key>]   the values
```

Nodes are keyed by node id, not name, so renaming or moving a node in zwave-js-ui never moves its tags. The name and location are in `Info/`.

### Server/

| Tag | Type | Meaning |
|---|---|---|
| Connected | Boolean | True while connected to Z-Wave JS Server. |
| URL | String | The configured server URL. |
| ServerVersion, DriverVersion | String | Z-Wave JS Server and driver versions. |
| SchemaVersion | Int4 | The API schema in use (44). |
| HomeId | String | The network's home id, in hex. |
| LastConnect, LastDisconnect | DateTime | When the connection last opened and closed. |
| LastError | String | Why the last connect failed or the connection dropped. Empty when all is well. |
| NodeCount | Int4 | Nodes exposed by this provider. |
| OverdueCount | Int4 | Exposed nodes that are Overdue. |
| DeadCount | Int4 | Exposed nodes that Z-Wave JS marks Dead. |
| EventsReceived | Int8 | Events received from the server. |
| LastEventTime | DateTime | When the last event arrived. |

### Nodes/&lt;id&gt;/Info/

| Tag | Type | Meaning |
|---|---|---|
| NodeId | Int4 | The node id. |
| Name, Location | String | As set in zwave-js-ui. Empty if not set. |
| DisplayName | String | A name to show for the node. |
| Product, Manufacturer, Description | String | From the Z-Wave JS device database. |
| FirmwareVersion | String | Device firmware version. |
| Status | String | Unknown, Asleep, Awake, Dead or Alive. |
| StatusCode | Int4 | 0 Unknown, 1 Asleep, 2 Awake, 3 Dead, 4 Alive. |
| Ready | Boolean | The driver has finished interviewing the node. |
| IsListening | Boolean | The node is always listening (mains powered). |
| IsSleeping | Boolean | The node is a sleeping, battery-powered node. |
| InterviewStage | String | The node's interview stage. |
| SecurityClass | String | Highest security class granted. |
| Battery | Int4 | Battery level in %. Only on nodes with the Battery command class. |
| WakeUpInterval | Int4 | Wake-up interval in seconds. Only on nodes with the Wake Up command class. |
| LastSeen | DateTime | When the node was last heard from. |
| SecondsSinceSeen | Int8 | Seconds since LastSeen. Updated every 10 s. |
| OverdueAfterSeconds | Int8 | How long a battery node may stay silent before it is Overdue; -1 for mains nodes. |
| Overdue | Boolean | See below. |
| Online | Boolean | The opposite of Overdue, for alarms that fire on false. |

**Overdue.** Z-Wave JS marks a node Dead only when a message to it fails. Nothing is sent to a sleeping battery node, so a sensor with a flat battery stays "Asleep" with Good values forever. The Overdue flag catches it:

- A battery node is Overdue when LastSeen is older than twice its wake-up interval plus the Overdue Margin. Without a usable wake-up interval, the Overdue Without Wake-Up Interval setting applies.
- Any node that Z-Wave JS marks Dead is Overdue.
- A mains node that isn't Dead is never Overdue.

Alarm on `Info/Overdue` (or on `Info/Online` = false) for anything safety-related, such as leak sensors.

### Value tags

Every value of a node becomes a tag at:

```
Nodes/<nodeId>/<command class>/<endpoint>/<property>[/<property key>]
```

For example:

```
[ZWave]Nodes/22/Notification/0/Water Alarm/Sensor status
[ZWave]Nodes/22/Multilevel Sensor/0/Air temperature
[ZWave]Nodes/8/Binary Switch/0/targetValue
```

- Names are the command class, property and key names that Z-Wave JS reports, the same ones zwave-js-ui shows.
- Names keep letters, digits, spaces and `_ - ( )`. Any other character becomes `_`.
- If two values end up with the same name, the later one gets a suffix: `_2`, `_3` and so on.
- If a property exists both with and without a key, the keyless value goes to `<path>/_value`.
- Configuration command class values are hidden unless you turn on **Include Configuration Values**.

**Data types**

| Z-Wave JS type | Tag type |
|---|---|
| number | Float8 |
| number with state labels | Int4 |
| boolean | Boolean |
| string, duration, color, buffer, arrays | String |
| any | Taken from the current value |

**State labels.** A value with state labels, such as a Notification status, gets a companion String tag named `<name>_Label` holding the current label. For example, `Sensor status` = 0 and `Sensor status_Label` = `idle`, or `Sensor status` = 2 and `Sensor status_Label` = `Water leak detected`.

**Tag properties.** Units, ranges and descriptions from Z-Wave JS metadata are tag properties: `engUnit`, `engLow`, `engHigh`, `documentation` and `tooltip`. Read them like any property, for example `[ZWave]Nodes/22/Multilevel Sensor/0/Air temperature.engUnit`.

**Timestamps.** Each value carries the time Z-Wave JS last updated it, not the time the provider connected.

### Quality

| Situation | Quality |
|---|---|
| Normal, including asleep nodes | Good |
| Node is Dead | Its value tags go Bad_Stale. Its `Info/` tags stay Good, so `Status` = Dead is readable. |
| Server unreachable, or module unlicensed | Every tag under `Nodes/` goes Bad_NotConnected. Last values and timestamps are kept. |

A dropped connection is detected within about 45 seconds, even when the network fails without closing the socket. The provider retries every few seconds (at most 10 s apart) and rebuilds the whole tree from the server's state when it reconnects.

An asleep node stays Good on purpose. Use `LastSeen` and `Overdue` to judge whether its data is fresh.

### Statistics tags

Present when **Include Statistics** is on.

`Nodes/<id>/Statistics/`:

| Tag | Type | Meaning |
|---|---|---|
| CommandsTX, CommandsRX | Int8 | Commands sent to and received from the node. |
| CommandsDroppedTX, CommandsDroppedRX | Int8 | Commands dropped in each direction. |
| TimeoutResponse | Int8 | Requests the node didn't answer in time. |
| RTT | Float8 | Round-trip time, in ms. |
| RSSI | Float8 | Signal strength in dBm. Null when the driver doesn't report it. |
| Route | String | Last working route, for example `direct, 100k` or `via 38 → 12, 40k`. |

`Server/Statistics/` (the controller):

| Tag | Type | Meaning |
|---|---|---|
| MessagesTX, MessagesRX | Int8 | Messages sent and received. |
| MessagesDroppedTX, MessagesDroppedRX | Int8 | Messages dropped. |
| NAK, CAN | Int8 | NAK and CAN frames. |
| TimeoutACK, TimeoutResponse, TimeoutCallback | Int8 | Timeouts by kind. |
| BackgroundRSSI/Channel&lt;n&gt; | Float8 | Average background noise per channel, in dBm. |

### Event tags

Command class notification events, such as Notification events, Entry Control keypad events and Multilevel Switch start/stop, land in:

```
Nodes/<id>/Events/<command class>/<endpoint>/
```

| Tag | Type | Meaning |
|---|---|---|
| Label | String | A one-line description, for example `Access Control: Keypad unlock operation`. |
| Args | String | The event's full arguments, as JSON. |
| Time | DateTime | When the event arrived. |
| Count | Int8 | Goes up by one on every event. |

A node's `Events/` folder appears with its first event. Because `Count` changes every time, a tag change script or alarm also fires on repeats of the same event.

### Command tags

Write `true` to a command tag to run it; it resets to false by itself. Any non-zero number, or any non-empty string other than `false` or `0`, also counts as true.

`Nodes/<id>/Commands/`:

| Tag | Type | What it does |
|---|---|---|
| RefreshValues | Boolean | Re-reads every value from the device. A sleeping node refreshes when it next wakes. |
| Ping | Boolean | Pings the node. The result says "responded" or "no response". |
| PollValue | String | Write a value path relative to the node, for example `Multilevel Sensor/0/Air temperature`, to ask the device for that value now. |
| DumpState | Boolean | Writes the node's raw Z-Wave JS state to the gateway log, for support. |
| LastCommand | String | The last command or write sent to the node. |
| LastResult | String | Its outcome. |
| LastResultTime | DateTime | When the outcome arrived. |
| History | Dataset | The last 20 results, newest first, with columns Time and Result. |

`Commands/` at the provider root has **RefreshAll** (RefreshValues on every exposed node) and its own LastCommand, LastResult, LastResultTime and History.

Value writes are recorded in the node's `LastResult` and `History` too.

## Writing values

Write to a value tag the usual way: from a Perspective component, a script (`system.tag.writeBlocking`) or the Tag Browser. The module sends `node.set_value`, and the write result reflects the device's answer:

| Device answer | Write quality |
|---|---|
| Success | Good |
| Working (accepted, still acting) | Good_WritePending |
| Node is asleep | Good_WritePending at once; the write completes when the node wakes |
| Invalid value, or outside the value's min/max | Bad_OutOfRange |
| Not supported by the device | Bad_Unsupported |
| Failed | Bad_Failure |
| No answer within 30 s | Error_TimeoutExpired |
| Read-only value | Bad_ReadOnly |
| Server not connected | Bad_NotConnected |

The tag's value doesn't change when you write. It changes when the device reports its new value, so what you see is always what the device says.

A write to a sleeping node can wait hours for the node to wake. Its final outcome appears in `Nodes/<id>/Commands/LastResult`.

What you can write:

- **Boolean values:** `true`/`false`, numbers (non-zero is true), and the strings `true`, `on`, `yes`, `1`, `false`, `off`, `no`, `0`.
- **Number values:** numbers, booleans (1 or 0), numeric strings, or a state label such as `"idle"`. Values outside the min/max are refused.
- **Duration values:** a number of seconds, or a Z-Wave JS duration string.

```python
# Turn a switch on
system.tag.writeBlocking(["[ZWave]Nodes/8/Binary Switch/0/targetValue"], [True])
```

## Scripting

The `system.zwave` module is registered in gateway scope: Perspective, gateway event scripts and tag event scripts. It isn't available in Vision clients or the Designer.

`provider` is the tag provider's name. `path` is a value path relative to the node folder, exactly as in the tag tree, for example `"Binary Switch/0/targetValue"`.

| Function | Returns | What it does |
|---|---|---|
| `getProviders()` | list of strings | Names of the Z-Wave JS tag providers on this gateway. |
| `getNodes(provider)` | list of dicts | Every exposed node, with keys `nodeId`, `name`, `location`, `product`, `manufacturer`, `status`, `ready`, `isSleeping`, `battery`, `wakeUpInterval`, `lastSeen` and `overdue`. |
| `getNode(provider, nodeId)` | dict | One node, with the same keys. |
| `setValue(provider, nodeId, path, value)` | string | Writes a value. Returns `"SUCCESS"`, `"WORKING"`, or `"QUEUED"` for a sleeping node. Raises an error if the device refuses, the value is read-only or unknown, or it times out. |
| `pollValue(provider, nodeId, path)` | value | Asks the device for a value now and returns it. Waits up to 35 s. Returns `None` for a sleeping node; the result then lands in `Commands/LastResult`. |
| `ping(provider, nodeId)` | bool | Pings the node. True if it answered. Waits up to 35 s. |
| `refreshValues(provider, nodeId)` | nothing | Re-reads every value of a node. Returns at once. |
| `refreshAll(provider)` | nothing | `refreshValues` on every exposed node. Returns at once. |
| `dumpNode(provider, nodeId)` | string | The node's raw Z-Wave JS state, as JSON text. |

The functions raise an error when the provider doesn't exist, or the node or path isn't found. Those that talk to the server also raise when it isn't connected.

```python
# Log battery nodes that have gone quiet
log = system.util.getLogger("zwave")
for n in system.zwave.getNodes("ZWave"):
    if n["overdue"]:
        log.warn("Node %d (%s) is overdue, battery %s%%" % (n["nodeId"], n["name"], n["battery"]))
```

```python
# Turn a switch off and check the answer
result = system.zwave.setValue("ZWave", 8, "Binary Switch/0/targetValue", False)
```

```python
# Read a temperature straight from the device
temp = system.zwave.pollValue("ZWave", 22, "Multilevel Sensor/0/Air temperature")
```

## Troubleshooting and FAQ

**`Server/Connected` stays false.** Read `Server/LastError`:

| LastError says | Fix |
|---|---|
| A connection error or timeout | Check the URL and port, that the WS Server is enabled in zwave-js-ui, and that a firewall lets the gateway reach it. If Ignition runs in a container, `localhost` is the container itself: use the host's address, or the zwave-js-ui container's name on a shared network. |
| `server driver not ready (1013)` | zwave-js-ui is still starting its Z-Wave driver. The provider keeps retrying. |
| `server schema … does not include 44` | The server is too old. Upgrade zwave-js-ui. |
| `… is not licensed …` | See [Licensing](#licensing). |

**The provider type "Z-Wave JS Server" isn't listed.** The module isn't installed or isn't running. Check the Modules page and the gateway log.

**A node's values are Good but old.** The node is probably asleep. Check `Info/Status`, `Info/LastSeen` and `Info/Overdue`. If it's Overdue, check its battery and range in zwave-js-ui.

**A battery sensor says "Asleep" but has stopped reporting.** That's what the Overdue flag is for: Z-Wave JS can't tell a sleeping sensor from a dead one. Alarm on `Info/Overdue`.

**A node is missing.** Check the **Nodes** setting: when it isn't blank, only the listed node ids are exposed.

**A value I see in zwave-js-ui is missing.** Configuration parameters are hidden by default; turn on **Include Configuration Values**. Otherwise look for a sanitized name: characters other than letters, digits, spaces and `_ - ( )` become `_`.

**My write returned Good_WritePending.** Either the node is asleep and the write waits until it wakes, or the device said it is still working. Watch `Commands/LastResult` for the outcome.

**A tag path changed after I upgraded zwave-js-ui.** Value paths use the names Z-Wave JS reports. If a driver update renames a command class or property, the path follows. Node ids never change.

**Can I use node names instead of ids?** No. Paths are keyed by node id so that a rename never breaks a binding. Use `Info/Name` or `getNodes()` to map names to ids.

**Can I include or exclude devices, heal the network or update firmware?** No. Use zwave-js-ui for that.

**Where do I report a problem?** Open an issue on [GitHub](https://github.com/Kyvis-Labs/ignition-zwave-module/issues). If it concerns one device, attach the node's `Commands/DumpState` output from the gateway log.
