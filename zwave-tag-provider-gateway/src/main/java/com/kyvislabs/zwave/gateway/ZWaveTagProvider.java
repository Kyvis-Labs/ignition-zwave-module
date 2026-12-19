package com.kyvislabs.zwave.gateway;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import com.inductiveautomation.ignition.common.NamedValue;
import com.inductiveautomation.ignition.common.browsing.BrowseFilter;
import com.inductiveautomation.ignition.common.browsing.Results;
import com.inductiveautomation.ignition.common.config.ConfigurationPropertyModel;
import com.inductiveautomation.ignition.common.config.Property;
import com.inductiveautomation.ignition.common.model.values.BasicQualifiedValue;
import com.inductiveautomation.ignition.common.model.values.QualifiedValue;
import com.inductiveautomation.ignition.common.model.values.QualityCode;
import com.inductiveautomation.ignition.common.opc.BrowseElement;
import com.inductiveautomation.ignition.common.tags.browsing.NodeDescription;
import com.inductiveautomation.ignition.common.tags.config.BasicTagConfigurationModel;
import com.inductiveautomation.ignition.common.tags.config.CollisionPolicy;
import com.inductiveautomation.ignition.common.tags.config.EditRights;
import com.inductiveautomation.ignition.common.tags.config.TagConfiguration;
import com.inductiveautomation.ignition.common.tags.config.TagConfigurationModel;
import com.inductiveautomation.ignition.common.tags.config.TagGroupConfiguration;
import com.inductiveautomation.ignition.common.tags.config.model.TagConfigQuery;
import com.inductiveautomation.ignition.common.tags.config.model.TagReference;
import com.inductiveautomation.ignition.common.tags.config.model.TagReferenceQuery;
import com.inductiveautomation.ignition.common.tags.config.properties.WellKnownTagProps;
import com.inductiveautomation.ignition.common.tags.config.types.TagObjectType;
import com.inductiveautomation.ignition.common.tags.model.SecurityContext;
import com.inductiveautomation.ignition.common.tags.model.TagPath;
import com.inductiveautomation.ignition.common.tags.model.TagProviderInformation;
import com.inductiveautomation.ignition.common.tags.model.TagProviderProps;
import com.inductiveautomation.ignition.common.tags.model.WriteResult;
import com.inductiveautomation.ignition.common.tags.model.event.TagChangeEvent;
import com.inductiveautomation.ignition.common.tags.query.TagQueryFilter;
import com.inductiveautomation.ignition.common.tags.status.TagDiagnostics;
import com.inductiveautomation.ignition.gateway.historian.TagHistoryQueryInterface;
import com.inductiveautomation.ignition.gateway.model.GatewayContext;
import com.inductiveautomation.ignition.gateway.model.ProfileStatus;
import com.inductiveautomation.ignition.gateway.tags.model.GatewayTagProvider;
import com.inductiveautomation.ignition.gateway.tags.model.TagStructureListener;
import com.inductiveautomation.ignition.gateway.tags.model.TagSubscription;
import com.inductiveautomation.ignition.gateway.tags.model.TagSubscriptionChangeEvent;
import com.inductiveautomation.ignition.gateway.tags.model.TagSubscriptionChangeListener;
import com.inductiveautomation.ignition.gateway.tags.model.TagSubscriptionModel;
import com.kyvislabs.zwave.client.ZWaveClient;
import com.kyvislabs.zwave.client.ZWaveClientOptions;
import com.kyvislabs.zwave.client.ZWaveListener;
import com.kyvislabs.zwave.client.event.ZWaveEvent;
import com.kyvislabs.zwave.client.model.ZWaveNetwork;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Tag provider backed by a {@link ZWaveClient}. The client owns the connection (reconnect,
 * keepalive); {@link NetworkProjector} turns its model into tags; this class is the Ignition
 * plumbing: browse, read (including tag properties such as {@code .Quality} and {@code .EngUnit}),
 * subscriptions and status. Writes and command tags go to {@link WriteHandler}.
 */
class ZWaveTagProvider implements GatewayTagProvider, ZWaveListener {

    private static final String MODULE_ID = ZWaveGatewayHook.MODULE_ID;
    /** How often SecondsSinceSeen / Overdue are recomputed. */
    private static final int HEALTH_PERIOD_MS = 10_000;
    /** Concurrent node.get_value_timestamp lookups after a connect. */
    private static final int TIMESTAMP_WINDOW = 16;

    private final GatewayContext context;
    private final String name;
    private final ZWaveTagProviderSettings settings;
    private final Logger logger;

    private final TagStore store = new TagStore();
    private final NetworkProjector projector;
    private final List<TagStructureListener> structureListeners = new CopyOnWriteArrayList<>();
    /** Subscriptions by path without property. */
    private final Map<String, Set<TagSubscription>> subscriptions = new ConcurrentHashMap<>();
    private final TagSubscriptionChangeListener subscriptionChangeListener = this::onSubscriptionChanged;

    private TagSubscriptionModel subscriptionModel;
    private volatile ZWaveClient client;
    /** True while the connection is running: started and licensed. Guarded by {@code this}. */
    private boolean running;
    private boolean started;
    private final WriteHandler writer;

    ZWaveTagProvider(GatewayContext context, String name, ZWaveTagProviderSettings settings) {
        this.context = context;
        this.name = name;
        this.settings = settings;
        this.logger = LoggerFactory.getLogger(getClass().getName() + "." + name);
        this.projector = new NetworkProjector(store, settings.projectorOptions());
        this.writer = new WriteHandler(projector, () -> client, logger);
        store.setListener(new TagStore.Listener() {
            @Override
            public void changed(TagStore.Entry entry) {
                notifySubscribers(entry);
            }

            @Override
            public void removed(String path) {
                notifyRemoved(path);
            }
        });
    }

    // ---------------------------------------------------------------- lifecycle

    @Override
    public String getName() {
        return name;
    }

    @Override
    public void setup(TagSubscriptionModel model, boolean b) {
        this.subscriptionModel = model;
        model.addListener(name, subscriptionChangeListener);
        Collection<TagSubscription> existing = model.getSubscriptions(name);
        if (existing != null) {
            existing.forEach(this::indexSubscription);
        }
    }

    @Override
    public void startup() {
        projector.started();
        context.getExecutionManager().register(MODULE_ID, "ZWaveHealth-" + name,
                () -> projector.refreshHealth(Instant.now()), HEALTH_PERIOD_MS);
        synchronized (this) {
            started = true;
        }
        // Register before reading the license flag: the hook sets the flag and then walks the
        // registry, so a change in between reaches this provider one way or the other.
        ZWaveProviderRegistry.register(name, this);
        Boolean licensed = LicenseGate.licensed();
        if (licensed == null) {
            logger.debug("Z-Wave JS tag provider '{}' waiting for the module's license check", name);
        } else {
            licenseChanged(licensed);
        }
    }

    /**
     * Starts or stops the connection for the module's license state. Unlicensed, the provider
     * keeps its tags but they go Bad_NotConnected, writes and {@code system.zwave.*} fail, and
     * Server/LastError says why; licensed again, it reconnects without a gateway restart.
     */
    synchronized void licenseChanged(boolean allowed) {
        if (!started) {
            return;
        }
        if (allowed && !running) {
            running = true;
            projector.connectFailed("");
            ZWaveClient c = new ZWaveClient(URI.create(settings.serverUrl()), ZWaveClientOptions.defaults(), this);
            client = c;
            logger.info("Starting Z-Wave JS tag provider '{}' for {}", name, settings.serverUrl());
            c.start();
        } else if (!allowed && running) {
            running = false;
            stopClient();
            projector.disconnected(LicenseGate.STOPPED, Instant.now());
            logger.warn("Z-Wave JS tag provider '{}' stopped: {}", name, LicenseGate.STOPPED);
        } else if (!allowed) {
            projector.connectFailed(LicenseGate.STOPPED);
            logger.warn("Z-Wave JS tag provider '{}' not started: {}", name, LicenseGate.STOPPED);
        }
    }

    private void stopClient() {
        ZWaveClient c = client;
        client = null;
        if (c != null) {
            c.close();
        }
    }

    @Override
    public void shutdown() {
        ZWaveProviderRegistry.unregister(name, this);
        try {
            context.getExecutionManager().unRegister(MODULE_ID, "ZWaveHealth-" + name);
        } catch (Exception e) {
            logger.debug("Error unregistering health task", e);
        }
        synchronized (this) {
            started = false;
            running = false;
            stopClient();
        }
        if (subscriptionModel != null) {
            subscriptionModel.removeListener(name, subscriptionChangeListener);
        }
        store.clear();
        subscriptions.clear();
    }

    WriteHandler writer() {
        return writer;
    }

    NetworkProjector projector() {
        return projector;
    }

    /** The connected client, for the script module. */
    ZWaveClient requireClient() {
        ZWaveClient c = client;
        if (c == null || !c.isConnected()) {
            throw new IllegalStateException("Z-Wave tag provider '" + name + "' is not connected to "
                    + settings.serverUrl());
        }
        return c;
    }

    // ---------------------------------------------------------------- ZWaveListener

    @Override
    public void onConnected(ZWaveNetwork network) {
        List<NetworkProjector.TimestampRequest> requests = projector.connected(network, Instant.now());
        logger.info("Connected to {}: {} nodes, {} tags; fetching {} value timestamps",
                settings.serverUrl(), network.nodes().size(), store.tagCount(), requests.size());
        fetchTimestamps(requests, 0);
    }

    @Override
    public void onDisconnected(String reason) {
        logger.warn("Disconnected from {}: {}", settings.serverUrl(), reason);
        projector.disconnected(reason, Instant.now());
    }

    @Override
    public void onConnectFailed(String reason) {
        projector.connectFailed(reason);
    }

    @Override
    public void onEvent(ZWaveEvent event) {
        projector.event(event, Instant.now());
    }

    /** Looks timestamps up {@link #TIMESTAMP_WINDOW} at a time; each window starts when the last ends. */
    private void fetchTimestamps(List<NetworkProjector.TimestampRequest> requests, int from) {
        ZWaveClient c = client;
        if (c == null || from >= requests.size()) {
            return;
        }
        int to = Math.min(requests.size(), from + TIMESTAMP_WINDOW);
        List<CompletableFuture<?>> window = new ArrayList<>(to - from);
        for (var r : requests.subList(from, to)) {
            window.add(c.getValueTimestamp(r.nodeId(), r.valueId())
                    .thenAccept(ts -> projector.timestamp(r, ts.orElse(null)))
                    .exceptionally(err -> {
                        logger.debug("No timestamp for {}: {}", r.path(), err.getMessage());
                        return null;
                    }));
        }
        CompletableFuture.allOf(window.toArray(CompletableFuture[]::new))
                .whenComplete((ok, err) -> fetchTimestamps(requests, to));
    }

    // ---------------------------------------------------------------- browse / read / write

    @Override
    public void addStructureListener(TagStructureListener listener) {
        structureListeners.add(listener);
    }

    @Override
    public void removeStructureListener(TagStructureListener listener) {
        structureListeners.remove(listener);
    }

    @Override
    public CompletableFuture<Results<NodeDescription>> browseAsync(
            TagPath parent, BrowseFilter filter, SecurityContext securityContext) {
        String parentPath = pathOf(parent);
        List<NodeDescription> out = new ArrayList<>();
        for (String child : store.children(parentPath)) {
            TagStore.Entry e = store.get(parentPath.isEmpty() ? child : parentPath + "/" + child);
            if (e == null) {
                continue;
            }
            var b = NodeDescription.newBuilder().name(child).hasChildren(e.folder);
            if (e.folder) {
                b.objectType(TagObjectType.Folder);
            } else {
                b.objectType(TagObjectType.AtomicTag).dataType(e.type).value(e.value);
            }
            out.add(b.build());
        }
        return CompletableFuture.completedFuture(Results.of(out));
    }

    @Override
    public CompletableFuture<List<QualifiedValue>> readAsync(List<TagPath> paths, SecurityContext securityContext) {
        List<QualifiedValue> out = new ArrayList<>(paths.size());
        for (TagPath p : paths) {
            out.add(valueFor(store.get(pathOf(p)), p.getProperty()));
        }
        return CompletableFuture.completedFuture(out);
    }

    @Override
    public CompletableFuture<List<WriteResult>> writeAsync(
            List<TagPath> paths, List<QualifiedValue> values, SecurityContext securityContext) {
        List<CompletableFuture<WriteResult>> results = new ArrayList<>(paths.size());
        for (int i = 0; i < paths.size(); i++) {
            TagPath p = paths.get(i);
            Property<?> prop = p.getProperty();
            if (prop != null && !"value".equals(prop.getName())) {
                results.add(CompletableFuture.completedFuture(WriteResult.onlyQuality(QualityCode.Bad_ReadOnly)));
                continue;
            }
            String path = pathOf(p);
            TagStore.Entry entry = store.get(path);
            QualifiedValue previous = entry != null && !entry.folder ? entry.value : null;
            CompletableFuture<QualityCode> f;
            try {
                f = writer.write(path, values.get(i).getValue());
            } catch (RuntimeException e) {
                logger.warn("Write to {} failed", p, e);
                f = CompletableFuture.completedFuture(QualityCode.Bad_Failure);
            }
            results.add(f.exceptionally(e -> QualityCode.Bad_Failure)
                    .thenApply(q -> new WriteResult(q, previous)));
        }
        return CompletableFuture.allOf(results.toArray(CompletableFuture[]::new))
                .thenApply(v -> results.stream().map(CompletableFuture::join).toList());
    }

    /** The value of a tag, or of one of its properties, as Ignition reads it. */
    static QualifiedValue valueFor(TagStore.Entry e, Property<?> property) {
        if (e == null) {
            return new BasicQualifiedValue(null, QualityCode.Bad_NotFound);
        }
        // Ignition property names are camelCase; the path parser normalises ".EngUnit" to "engUnit".
        String prop = property != null ? property.getName() : "value";
        return switch (prop) {
            case "value" -> e.value;
            case "quality" -> new BasicQualifiedValue(e.value.getQuality());
            case "timestamp" -> new BasicQualifiedValue(e.value.getTimestamp());
            case "dataType" -> new BasicQualifiedValue(e.type);
            case "name" -> new BasicQualifiedValue(e.name());
            case "tagType" -> new BasicQualifiedValue(e.folder ? TagObjectType.Folder : TagObjectType.AtomicTag);
            default -> e.props.containsKey(prop)
                    ? new BasicQualifiedValue(e.props.get(prop))
                    : new BasicQualifiedValue(null, QualityCode.Bad_NotFound);
        };
    }

    // ---------------------------------------------------------------- subscriptions

    private void onSubscriptionChanged(TagSubscriptionChangeEvent event) {
        for (TagSubscription sub : event.getRemovedSubscriptions()) {
            Set<TagSubscription> set = subscriptions.get(pathOf(sub.getPath()));
            if (set != null) {
                set.remove(sub);
            }
        }
        for (TagSubscription sub : event.getAddedSubscriptions()) {
            indexSubscription(sub);
            TagStore.Entry e = store.get(pathOf(sub.getPath()));
            if (e != null) {
                deliver(sub, valueFor(e, sub.getPath().getProperty()));
            }
        }
    }

    private void indexSubscription(TagSubscription sub) {
        subscriptions.computeIfAbsent(pathOf(sub.getPath()), k -> ConcurrentHashMap.newKeySet()).add(sub);
    }

    private void notifySubscribers(TagStore.Entry e) {
        Set<TagSubscription> subs = subscriptions.get(e.path);
        if (subs != null) {
            for (TagSubscription sub : subs) {
                deliver(sub, valueFor(e, sub.getPath().getProperty()));
            }
        }
    }

    private void notifyRemoved(String path) {
        Set<TagSubscription> subs = subscriptions.get(path);
        if (subs != null) {
            QualifiedValue gone = new BasicQualifiedValue(null, QualityCode.Bad_NotFound);
            for (TagSubscription sub : subs) {
                deliver(sub, gone);
            }
        }
    }

    private void deliver(TagSubscription sub, QualifiedValue qv) {
        try {
            sub.getListener().tagChanged(new TagChangeEvent(sub.getPath(), qv));
        } catch (Exception ex) {
            logger.debug("Error notifying subscriber for {}", sub.getPath(), ex);
        }
    }

    /** Slash-joined path components, without provider or property. */
    static String pathOf(TagPath path) {
        if (path == null || path.getPathLength() == 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < path.getPathLength(); i++) {
            if (i > 0) {
                sb.append('/');
            }
            sb.append(path.getPathComponent(i));
        }
        return sb.toString();
    }

    // ---------------------------------------------------------------- status and configs

    @Override
    public CompletableFuture<TagProviderInformation> getStatusInformation() {
        ZWaveClient c = client;
        boolean connected = c != null && c.isConnected();
        String status = connected
                ? ProfileStatus.RUNNING.getMessage().toString()
                : "Disconnected from " + settings.serverUrl()
                        + (c != null ? c.lastError().map(e -> ": " + e).orElse("") : "");
        TagProviderInformation info = new TagProviderInformation(name, status, true);
        info.setProperties(Map.of("tags", NamedValue.of("tags", (int) store.tagCount())));
        return CompletableFuture.completedFuture(info);
    }

    @Override
    public CompletableFuture<TagProviderProps> getPropertiesAsync() {
        return CompletableFuture.completedFuture(
                TagProviderProps.newBuilder().name(name).editRights(EditRights.noRights()).build());
    }

    @Override
    public CompletableFuture<List<TagConfigurationModel>> getTagConfigsAsync(TagConfigQuery query) {
        List<TagPath> paths = query.tagPaths();
        boolean recursive = query.recursive();
        boolean getChildren = query.getChildren();
        List<TagConfigurationModel> out = new ArrayList<>(paths.size());
        for (TagPath p : paths) {
            if (getChildren) {
                String key = pathOf(p);
                TagStore.Entry e = store.get(key);
                if (key.isEmpty() || (e != null && e.folder)) {
                    for (String child : store.children(key)) {
                        BasicTagConfigurationModel cm = buildConfig(p.getChildPath(child), recursive);
                        if (cm != null) {
                            out.add(cm);
                        }
                    }
                }
            } else {
                BasicTagConfigurationModel m = buildConfig(p, recursive);
                if (m != null) {
                    out.add(m); // never add null: the tag exporter dereferences every element
                }
            }
        }
        return CompletableFuture.completedFuture(out);
    }

    private BasicTagConfigurationModel buildConfig(TagPath path, boolean recursive) {
        String key = pathOf(path);
        TagStore.Entry e = store.get(key);
        boolean root = key.isEmpty();
        if (e == null && !root) {
            return null;
        }
        boolean folder = root || e.folder;
        BasicTagConfigurationModel m = BasicTagConfigurationModel.newTag(path);
        m.setType(folder ? TagObjectType.Folder : TagObjectType.AtomicTag);
        if (!folder) {
            m.set(WellKnownTagProps.DataType, e.type);
            m.set(WellKnownTagProps.Value, e.value);
            Object unit = e.props.get("engUnit");
            if (unit instanceof String s) {
                m.set(WellKnownTagProps.EngUnit, s);
            }
            Object doc = e.props.get("documentation");
            if (doc instanceof String s) {
                m.set(WellKnownTagProps.Documentation, s);
            }
        }
        if (recursive && folder) {
            for (String child : store.children(key)) {
                BasicTagConfigurationModel cm = buildConfig(path.getChildPath(child), true);
                if (cm != null) {
                    m.addChild(cm);
                }
            }
        }
        return m;
    }

    // ---------------------------------------------------------------- unsupported

    @Override
    public CompletableFuture<List<QualityCode>> moveTagsAsync(
            List<TagPath> tags, TagPath dest, CollisionPolicy policy, SecurityContext secCtx) {
        return CompletableFuture.completedFuture(tags.stream().map(t -> QualityCode.Bad_Unsupported).toList());
    }

    @Override
    public CompletableFuture<Results<NodeDescription>> queryAsync(TagQueryFilter filter, SecurityContext secCtx) {
        return CompletableFuture.completedFuture(Results.of(List.of()));
    }

    @Override
    public CompletableFuture<List<TagReference>> getTagReferences(TagReferenceQuery query) {
        return CompletableFuture.completedFuture(List.of());
    }

    @Override
    public CompletableFuture<QualityCode> deleteTagReferences(TagPath path, Long start, Long end) {
        return CompletableFuture.completedFuture(QualityCode.Good);
    }

    @Override
    public CompletableFuture<QualityCode> deleteAllTagReferences() {
        return CompletableFuture.completedFuture(QualityCode.Good);
    }

    @Override
    public Optional<TagHistoryQueryInterface> getHistoryQueryInterface() {
        return Optional.empty();
    }

    @Override
    public CompletableFuture<Results<BrowseElement>> browseTagDataSourcesAsync(BrowseElement parent, BrowseFilter filter) {
        return CompletableFuture.completedFuture(Results.of(List.of()));
    }

    @Override
    public CompletableFuture<List<QualityCode>> saveTagConfigsAsync(
            List<TagConfiguration> configs, CollisionPolicy policy, SecurityContext secCtx) {
        return CompletableFuture.completedFuture(configs.stream().map(c -> QualityCode.Bad_Unsupported).toList());
    }

    @Override
    public CompletableFuture<List<QualityCode>> removeTagConfigsAsync(List<TagPath> paths, SecurityContext secCtx) {
        return CompletableFuture.completedFuture(paths.stream().map(p -> QualityCode.Bad_Unsupported).toList());
    }

    @Override
    public CompletableFuture<List<TagGroupConfiguration>> getTagGroupsAsync() {
        return CompletableFuture.completedFuture(List.of());
    }

    @Override
    public CompletableFuture<List<QualityCode>> saveTagGroupsAsync(
            List<TagGroupConfiguration> groups, SecurityContext secCtx) {
        return CompletableFuture.completedFuture(groups.stream().map(g -> QualityCode.Bad_Unsupported).toList());
    }

    @Override
    public CompletableFuture<List<QualityCode>> removeTagGroupsAsync(List<String> names, SecurityContext secCtx) {
        return CompletableFuture.completedFuture(names.stream().map(n -> QualityCode.Bad_Unsupported).toList());
    }

    @Override
    public CompletableFuture<ConfigurationPropertyModel> getTagGroupConfigModelAsync() {
        return CompletableFuture.completedFuture(null);
    }

    @Override
    public CompletableFuture<ConfigurationPropertyModel> getTagConfigModelAsync() {
        return CompletableFuture.completedFuture(null);
    }

    @Override
    public CompletableFuture<TagDiagnostics> getDiagnosticsAsync(TagPath path) {
        return CompletableFuture.completedFuture(null);
    }

    @Override
    public CompletableFuture<List<QualityCode>> importTagsAsync(
            TagPath root, String json, String importPolicy, CollisionPolicy collisionPolicy, SecurityContext secCtx) {
        return CompletableFuture.completedFuture(List.of(QualityCode.Bad_Unsupported));
    }

    @Override
    public CompletableFuture<List<QualityCode>> importTagsZippedAsync(
            TagPath root, byte[] data, String importPolicy, CollisionPolicy collisionPolicy, SecurityContext secCtx) {
        return CompletableFuture.completedFuture(List.of(QualityCode.Bad_Unsupported));
    }

    @Override
    public void requestTagGroupExecution(String groupName) {
    }
}
