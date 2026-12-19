package app.service;

import app.service.ChatProjectMaterials.Source;
import app.service.ChatProjectStructure.Link;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ChatProjectStructureTest {
    @TempDir Path root;
    ChatProjectMaterials project;

    @BeforeEach void prepare() throws Exception { project = new ChatProjectMaterials(root); }

    Source source(String name, String text) throws Exception {
        Path path = root.resolve(name);
        Files.createDirectories(path.getParent());
        return project.select(Files.writeString(path, text));
    }

    @Test void identifiesAnExplicitJavaImportByVisiblePackageAndTopLevelType() throws Exception {
        var main = source("app/Main.java", "/* doc */ package start;\nimport java.util.List;\nimport util.Box;\n"
                + "import static util.Box.open;\nclass Main {}\n");
        var implementation = source("tools/包/Box.java", "// library\npackage util;\n\npublic final class Box<T> {}\n");
        var similar = source("app/Box.java", "package local;\nclass Box {}\n");
        source("未选择/Box.java", "package util;\nclass Box {}\n");
        var report = project.structure(List.of(implementation, main, similar));
        assertEquals(List.of(new Link(2, 3, 1, 2, 4)), report.links());
        assertEquals(List.of(3, 2, 1), report.items().stream().map(ChatProjectStructure.Item::number).toList());
        assertTrue(report.summary().contains("tools/包/"));
        assertTrue(report.summary().contains("材料 2 第 3 行 → 材料 1（包名第 2 行，类型第 4 行）"));
        assertFalse(report.summary().contains("未选择"));
        assertFalse(report.summary().contains(root.toString()));
        assertFalse(report.summary().contains("java.util"));
        assertThrows(UnsupportedOperationException.class, report.links()::clear);
        assertTrue(project.structure(List.of(main.range(1,2), implementation)).links().isEmpty());
        assertTrue(project.structure(List.of(main.range(2,4), implementation)).links().isEmpty());
        assertTrue(project.structure(List.of(main, implementation.range(1,3))).links().isEmpty());
        var duplicate = source("second/Box.java", "package util;\npublic record Box(int count) {}\n");
        assertTrue(project.structure(List.of(main, implementation, duplicate)).links().isEmpty());
    }

    @Test void ignoresIncompleteAndQuotedJavaDeclarationsAndDoesNotTreatAPatchAsASource() throws Exception {
        var box = source("Box.java", "package util;\npublic class Box {}\n");
        for (var body : List.of("/* body\nimport util.Box;\n*/", "// import util.Box;",
                "class Other {\nString note = \"\"\"\nimport util.Box;\n\"\"\";\n}",
                "import util.*;\n", "import static util.Box.field;\n", "/*\n*/ /* more\nimport util.Box;\n*/",
                "// \\u000a /*\nimport util.Box;\n*/", "/* " + "n".repeat(1400) + "\nimport util.Box;\n*/")) {
            var file = source("Other.java", body);
            assertTrue(project.structure(List.of(file, box)).links().isEmpty(), body);
        }
        var other = source("Other.java", "import util.Box;");
        var change = new ChatProjectMaterials.Change(root.toRealPath(), "Box.java", ChatProjectMaterials.Version.STAGED, 'M');
        var diff = project.selectPatch(change, ignored ->
                ChatProjectPatchTest.diff("Box.java", "@@ -1 +1,2 @@\n-old\n+package util;\n+public class Box {}\n"));
        var report = project.structure(List.of(other, diff));
        assertTrue(report.links().isEmpty());
        assertTrue(report.summary().contains("已暂存差异"));
        assertFalse(report.summary().contains("package util"));
    }

    @Test void matchesOneSelectedRelativeScriptPathWithoutLoadingDependencies() throws Exception {
        var app = source("src/views/main.tsx", "'use client';\nimport Page from 'external';\n"
                + "import type { Item } from '../model';\nimport './local.js';\nimport './local.js';\n"
                + "import missing from '../not-picked';\nimport './nested';\nexport const x=1;");
        var model = source("src/model.ts", "export type Item = number;\n");
        var local = source("src/views/local.js", "private line\nexport const y = 1;").range(2, 2);
        var nested = source("src/views/nested/index.ts", "export const z = 2;");
        var report = project.structure(List.of(app, model, local, nested));
        assertEquals(List.of(new Link(1,3,2,0,0), new Link(1,4,3,0,0), new Link(1,7,4,0,0)), report.links());
        assertTrue(report.summary().contains("按相对路径匹配"));
        for (var value : List.of("private line", "external", "not-picked"))
            assertFalse(report.summary().contains(value));
        var ambiguous = source("src/model.js", "export const duplicate = false;");
        assertTrue(project.structure(List.of(app, model, ambiguous)).links().isEmpty());
        assertEquals(List.of(new Link(1,4,2,0,0)), project.structure(List.of(app, local)).links());
    }

    @Test void dynamicPathsOtherProjectsTemplatesAndAmbiguousIndexesNeverCreateEdges() throws Exception {
        var target = source("a.ts", "export const size = 1;");
        var folder = source("a/index.ts", "export const other = 1;");
        for (var text : List.of("import './a';", "import '/a.ts';", "import '../a.ts';", "import 'a.ts';",
                "import('./a.ts');", "const a = require('./a.ts');", "import '#alias/a';",
                "// import './a.ts';", "/*\nimport './a.ts';\n*/",
                "const t = \u0060\nimport './a.ts';\n\u0060;", "const x = 0;\nimport './a.ts';")) {
            var app = source("app.js", text);
            assertTrue(project.structure(List.of(app, target, folder)).links().isEmpty(), text);
        }
    }
}
