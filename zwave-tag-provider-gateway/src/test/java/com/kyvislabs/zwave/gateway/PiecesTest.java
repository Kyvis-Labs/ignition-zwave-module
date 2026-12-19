package com.kyvislabs.zwave.gateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.inductiveautomation.ignition.common.model.values.BasicQualifiedValue;
import com.inductiveautomation.ignition.common.model.values.QualityCode;
import com.inductiveautomation.ignition.common.sqltags.model.types.DataType;
import com.inductiveautomation.ignition.common.tags.config.TagConfigurationModel;
import com.inductiveautomation.ignition.common.tags.config.model.TagConfigQuery;
import com.inductiveautomation.ignition.common.tags.model.SecurityContext;
import com.inductiveautomation.ignition.common.tags.model.WriteResult;
import com.inductiveautomation.ignition.common.tags.paths.parser.TagPathParser;
import org.junit.jupiter.api.Test;

class PiecesTest {

    @Test
    void sanitize() {
        assertEquals("Sensor Report After Inclusion_ Battery", TagNames.sanitize("Sensor Report After Inclusion: Battery"));
        assertEquals("Air temperature", TagNames.sanitize("Air temperature"));
        assertEquals("a_b_c", TagNames.sanitize("a/b.c"));
        assertEquals("_", TagNames.sanitize("  "));
        assertEquals("_x_", TagNames.sanitize("[x]"));
        assertEquals("Day _ Night", TagNames.sanitize("Day & Night"));
        assertEquals("Level _1_ 2", TagNames.sanitize("Level #1, 2"));
        assertEquals("Temp _C", TagNames.sanitize("Temp °C"));
        assertEquals("Ünïcode ok", TagNames.sanitize("Ünïcode ok"));
    }

    @Test
    void valueMapping() {
        assertEquals("5 seconds", ValueMapping.asString(JsonParser.parseString("{\"value\":5,\"unit\":\"seconds\"}")));
        assertEquals("[1,2]", ValueMapping.asString(JsonParser.parseString("[1,2]")));
        assertEquals(3, ValueMapping.convert(DataType.Int4, new JsonPrimitive(3.0)));
        assertEquals(true, ValueMapping.convert(DataType.Boolean, new JsonPrimitive(1)));
        assertEquals(21.5, ValueMapping.convert(DataType.Float8, new JsonPrimitive(21.5)));
        assertNull(ValueMapping.convert(DataType.Float8, JsonParser.parseString("{}")));
        assertNull(ValueMapping.convert(DataType.Float8, null));
    }

    @Test
    void storePrunesFoldersAndReplacesTypes() {
        TagStore s = new TagStore();
        List<String> removed = new ArrayList<>();
        s.setListener(new TagStore.Listener() {
            @Override
            public void changed(TagStore.Entry entry) {
            }

            @Override
            public void removed(String path) {
                removed.add(path);
            }
        });
        s.folder("Nodes");
        s.putGood("Nodes/1/A/0/x", DataType.Int4, 1);
        s.putGood("Nodes/1/A/0/y", DataType.Int4, 2);
        assertEquals(List.of("x", "y"), s.children("Nodes/1/A/0"));
        s.remove("Nodes/1/A/0/x");
        s.remove("Nodes/1/A/0/y");
        assertEquals(List.of(), s.children("Nodes/1"), "empty CC folders pruned");
        assertEquals(List.of("1"), s.children("Nodes"), "node folder kept");
        assertEquals(List.of("Nodes/1/A/0/x", "Nodes/1/A/0/y"), removed);

        s.putGood("Nodes/1/v", DataType.String, "a");
        s.putGood("Nodes/1/v", DataType.Float8, 2.0);
        assertEquals(DataType.Float8, s.get("Nodes/1/v").type);
        assertThrows(IllegalStateException.class, () -> s.putGood("Nodes/1/v/child", DataType.Int4, 1));
    }

    @Test
    void propertyReads() throws Exception {
        var e = new TagStore.Entry("Nodes/22/Multilevel Sensor/0/Air temperature", false, DataType.Float8,
                new BasicQualifiedValue(21.5, QualityCode.Good), Map.of("engUnit", "°C"));
        var unit = TagPathParser.parse("[ZWave]Nodes/22/Multilevel Sensor/0/Air temperature.EngUnit");
        var quality = TagPathParser.parse("[ZWave]Nodes/22/Multilevel Sensor/0/Air temperature.Quality");
        var bogus = TagPathParser.parse("[ZWave]Nodes/22/Multilevel Sensor/0/Air temperature.EngHigh");
        assertEquals("°C", ZWaveTagProvider.valueFor(e, unit.getProperty()).getValue());
        assertEquals(QualityCode.Good, ZWaveTagProvider.valueFor(e, quality.getProperty()).getValue());
        assertEquals(QualityCode.Bad_NotFound, ZWaveTagProvider.valueFor(e, bogus.getProperty()).getQuality());
        assertEquals(21.5, ZWaveTagProvider.valueFor(e, null).getValue());
        assertEquals(QualityCode.Bad_NotFound, ZWaveTagProvider.valueFor(null, null).getQuality());
    }

    @Test
    void settings() {
        var d = new ZWaveTagProviderSettings(null, null, null, null, null, null);
        assertTrue(d.includeStatistics());
        assertEquals("ws://localhost:3000", d.serverUrl());
        assertEquals(Set.of(), d.nodeIds());
        assertEquals(60, d.overdueMarginMinutes());
        var s = new ZWaveTagProviderSettings(" ws://x:3000 ", "5, 12,22", true, false, 30, 12);
        assertFalse(s.projectorOptions().statistics());
        assertEquals("ws://x:3000", s.serverUrl());
        assertEquals(Set.of(5, 12, 22), s.nodeIds());
        assertTrue(s.projectorOptions().includeConfiguration());
        assertThrows(NumberFormatException.class,
                () -> new ZWaveTagProviderSettings(null, "5,abc", null, null, null, null).nodeIds());
    }

    @Test
    void tagConfigQueryAndWriteResult() throws Exception {
        var provider = new ZWaveTagProvider(null, "ZWave", ZWaveTagProviderSettings.DEFAULT);
        provider.projector().started();

        var root = TagPathParser.parse("[ZWave]");
        var server = TagPathParser.parse("[ZWave]Server");

        List<TagConfigurationModel> selfOnly = provider.getTagConfigsAsync(
                TagConfigQuery.builder().tagPaths(List.of(server)).recursive(false).getChildren(false).build()).get();
        assertEquals(1, selfOnly.size());
        assertEquals("Server", selfOnly.get(0).getName());
        assertTrue(selfOnly.get(0).getChildren().isEmpty());

        List<TagConfigurationModel> childrenOnly = provider.getTagConfigsAsync(
                TagConfigQuery.builder().tagPaths(List.of(root)).recursive(false).getChildren(true).build()).get();
        List<String> rootChildNames = childrenOnly.stream().map(TagConfigurationModel::getName).toList();
        assertTrue(rootChildNames.contains("Server"));
        assertTrue(rootChildNames.contains("Commands"));
        assertTrue(childrenOnly.stream().allMatch(c -> c.getChildren().isEmpty()));

        List<TagConfigurationModel> childrenRecursive = provider.getTagConfigsAsync(
                TagConfigQuery.builder().tagPaths(List.of(root)).recursive(true).getChildren(true).build()).get();
        TagConfigurationModel serverChild = childrenRecursive.stream()
                .filter(c -> "Server".equals(c.getName())).findFirst().orElseThrow();
        assertFalse(serverChild.getChildren().isEmpty());

        List<TagConfigurationModel> missingChildren = provider.getTagConfigsAsync(
                TagConfigQuery.builder().tagPaths(List.of(TagPathParser.parse("[ZWave]DoesNotExist")))
                        .getChildren(true).build()).get();
        assertTrue(missingChildren.isEmpty());

        var propWrite = provider.writeAsync(
                List.of(TagPathParser.parse("[ZWave]Server/Connected.EngUnit")),
                List.of(new BasicQualifiedValue("x")),
                SecurityContext.emptyContext()).get();
        assertEquals(1, propWrite.size());
        assertEquals(QualityCode.Bad_ReadOnly, propWrite.get(0).quality());
        assertNull(propWrite.get(0).previousValue());

        var valueWrite = provider.writeAsync(
                List.of(TagPathParser.parse("[ZWave]Server/Connected")),
                List.of(new BasicQualifiedValue(true)),
                SecurityContext.emptyContext()).get();
        assertEquals(1, valueWrite.size());
        WriteResult wr = valueWrite.get(0);
        assertEquals(QualityCode.Bad_NotConnected, wr.quality());
        assertEquals(false, wr.previousValue().getValue());
    }
}
