package com.kyvislabs.zwave.gateway;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

import com.inductiveautomation.ignition.common.model.values.BasicQualifiedValue;
import com.inductiveautomation.ignition.common.model.values.QualifiedValue;
import com.inductiveautomation.ignition.common.model.values.QualityCode;
import com.inductiveautomation.ignition.common.sqltags.model.types.DataType;

/**
 * The provider's tags: a flat map of slash-separated paths plus a child index for browsing.
 * Folders are created and pruned implicitly. Writers are serialised; readers don't lock.
 */
final class TagStore {

    /** Told about every change, while the store's lock is held. */
    interface Listener {
        void changed(Entry entry);

        void removed(String path);
    }

    /** Tag property values carried besides the value, keyed by Ignition property name (engUnit, …). */
    static final Map<String, Object> NO_PROPS = Map.of();

    static final class Entry {
        final String path;
        final boolean folder;
        final DataType type;
        volatile QualifiedValue value;
        volatile Map<String, Object> props;

        Entry(String path, boolean folder, DataType type, QualifiedValue value, Map<String, Object> props) {
            this.path = path;
            this.folder = folder;
            this.type = type;
            this.value = value;
            this.props = props;
        }

        String name() {
            int i = path.lastIndexOf('/');
            return i < 0 ? path : path.substring(i + 1);
        }
    }

    private final Map<String, Entry> entries = new ConcurrentHashMap<>();
    private final Map<String, Set<String>> children = new ConcurrentHashMap<>();
    private volatile Listener listener;

    void setListener(Listener l) {
        this.listener = l;
    }

    Entry get(String path) {
        return entries.get(path);
    }

    /** Child names of {@code path} ("" is the root), sorted. */
    List<String> children(String path) {
        Set<String> c = children.get(path);
        return c == null ? List.of() : List.copyOf(new TreeSet<>(c));
    }

    /** All non-folder paths at or under {@code prefix}. */
    List<String> tagsUnder(String prefix) {
        List<String> out = new ArrayList<>();
        for (Entry e : entries.values()) {
            if (!e.folder && (e.path.equals(prefix) || e.path.startsWith(prefix + "/"))) {
                out.add(e.path);
            }
        }
        return out;
    }

    long tagCount() {
        return entries.values().stream().filter(e -> !e.folder).count();
    }

    /**
     * Creates or updates a tag. A changed data type replaces the entry (types are fixed per
     * entry). Returns the stored value; listeners hear only real changes.
     */
    synchronized QualifiedValue put(String path, DataType type, QualifiedValue qv, Map<String, Object> props) {
        Map<String, Object> p = props != null ? props : NO_PROPS;
        Entry e = entries.get(path);
        if (e != null && e.folder) {
            throw new IllegalStateException(path + " is a folder");
        }
        if (e != null && e.type == type) {
            if (same(e.value, qv) && e.props.equals(p)) {
                return e.value;
            }
            e.value = qv;
            e.props = p;
        } else {
            ensureParent(path);
            e = new Entry(path, false, type, qv, p);
            entries.put(path, e);
        }
        fireChanged(e);
        return qv;
    }

    /** Sets value with Good quality and the current time; skipped if value is unchanged. */
    synchronized void putGood(String path, DataType type, Object value) {
        Entry e = entries.get(path);
        if (e != null && !e.folder && e.type == type && e.value.getQuality().isGood()
                && Objects.equals(e.value.getValue(), value)) {
            return;
        }
        put(path, type, new BasicQualifiedValue(value, QualityCode.Good, new Date()), NO_PROPS);
    }

    /** Replaces the quality of a tag, keeping its value and timestamp. */
    synchronized void setQuality(String path, QualityCode quality) {
        Entry e = entries.get(path);
        if (e == null || e.folder || e.value.getQuality().equals(quality)) {
            return;
        }
        e.value = new BasicQualifiedValue(e.value.getValue(), quality, e.value.getTimestamp());
        fireChanged(e);
    }

    /** Sets {@code ts} on a tag only if its value is still exactly {@code expected}. */
    synchronized boolean replaceTimestamp(String path, QualifiedValue expected, Date ts) {
        Entry e = entries.get(path);
        if (e == null || e.folder || e.value != expected) {
            return false;
        }
        e.value = new BasicQualifiedValue(expected.getValue(), expected.getQuality(), ts);
        fireChanged(e);
        return true;
    }

    synchronized void folder(String path) {
        if (!entries.containsKey(path)) {
            ensureParent(path);
            entries.put(path, new Entry(path, true, DataType.String,
                    new BasicQualifiedValue(null, QualityCode.Good), NO_PROPS));
        }
    }

    /** Removes a tag or a whole folder subtree, then prunes folders left empty. */
    synchronized void remove(String path) {
        Entry e = entries.get(path);
        if (e == null) {
            return;
        }
        if (e.folder) {
            for (String child : children(path)) {
                remove(path + "/" + child);
            }
        }
        entries.remove(path);
        children.remove(path);
        String parent = parentOf(path);
        Set<String> siblings = children.get(parent);
        if (siblings != null) {
            siblings.remove(e.name());
            if (siblings.isEmpty() && !parent.isEmpty() && prunable(parent)) {
                remove(parent);
            }
        }
        if (!e.folder) {
            Listener l = listener;
            if (l != null) {
                l.removed(path);
            }
        }
    }

    synchronized void clear() {
        entries.clear();
        children.clear();
    }

    /** Top-level folders and node folders stay even when empty. */
    private static boolean prunable(String folder) {
        return folder.contains("/") && !folder.matches(TagNames.NODES + "/\\d+");
    }

    private void ensureParent(String path) {
        String parent = parentOf(path);
        String name = path.substring(parent.isEmpty() ? 0 : parent.length() + 1);
        if (!parent.isEmpty()) {
            Entry pe = entries.get(parent);
            if (pe == null) {
                folder(parent);
            } else if (!pe.folder) {
                throw new IllegalStateException(parent + " is a tag, not a folder");
            }
        }
        children.computeIfAbsent(parent, k -> ConcurrentHashMap.newKeySet()).add(name);
    }

    static String parentOf(String path) {
        int i = path.lastIndexOf('/');
        return i < 0 ? "" : path.substring(0, i);
    }

    private static boolean same(QualifiedValue a, QualifiedValue b) {
        return Objects.equals(a.getValue(), b.getValue())
                && a.getQuality().equals(b.getQuality())
                && Objects.equals(a.getTimestamp(), b.getTimestamp());
    }

    private void fireChanged(Entry e) {
        Listener l = listener;
        if (l != null) {
            l.changed(e);
        }
    }
}
