package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ContextEstimateServiceTest {
    @TempDir Path repository;

    @Test
    void countsBuiltinAndAllControlledSchemasWithoutScanningUnrelatedFiles() throws Exception {
        var root = repository.resolve("agent-host");
        write(root, "skills/vimix-reference-recreation.md", "完整业务Skill正文");
        var tools = List.of("src/tools.ts", "src/video-execution-schema.ts", "src/audio-tools.ts",
                "src/creative-tools.ts", "src/canvas-schema.ts");
        for (String name : tools) write(root, name, "定义");
        write(root, "skills/reference-user-rule.md", "已采用规则由请求中单独计算，不能再次扫描加入");
        write(root, "secrets/host.env", "此文件不得参与估算");
        var material = ContextEstimateService.readPromptMaterial(root);
        assertEquals("完整业务Skill正文".length(), material.skillCharacters());
        assertEquals(2 * tools.size(), material.toolCharacters());
        assertEquals(material.skillCharacters() + material.toolCharacters(), material.characters());
        assertTrue(material.unavailable().isEmpty());
        assertTrue(material.basis().contains("保守预留"));
        assertFalse(material.basis().contains("未计入"));
    }

    @Test
    void absentOrInvalidSourcesKeepEstimateAvailableAndDescribeOmissions() throws Exception {
        var root = repository.resolve("agent-host");
        write(root, "skills/vimix-reference-recreation.md", "可读的内置正文");
        Files.createDirectories(root.resolve("src"));
        Files.write(root.resolve("src/tools.ts"), new byte[] { (byte) 0xc3, (byte) 0x28 });
        var material = assertDoesNotThrow(() -> ContextEstimateService.readPromptMaterial(root));
        assertEquals("可读的内置正文".length(), material.skillCharacters());
        assertEquals(0, material.toolCharacters());
        assertEquals(5, material.unavailable().size());
        assertTrue(material.basis().contains("src/tools.ts"));
        assertTrue(material.basis().contains("未计入"));
        assertTrue(material.basis().contains("可能偏低"));
        var absent = ContextEstimateService.readPromptMaterial(repository.resolve("missing"));
        assertEquals(0, absent.characters());
        assertTrue(absent.unavailable().contains("skills/vimix-reference-recreation.md"));
    }

    @Test
    void supportsRepositoryAndBackendWorkingDirectoriesAndBoundsSourceReads() throws Exception {
        var root = repository.resolve("agent-host");
        write(root, "skills/vimix-reference-recreation.md", "x".repeat(512 * 1024 + 1));
        assertEquals(root, ContextEstimateService.agentHostRoot(repository));
        assertEquals(root, ContextEstimateService.agentHostRoot(repository.resolve("backend")));
        var material = ContextEstimateService.readPromptMaterial(root);
        assertEquals(0, material.skillCharacters());
        assertTrue(material.unavailable().contains("skills/vimix-reference-recreation.md"));
    }

    private static void write(Path root, String relative, String text) throws Exception {
        var file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }
}
