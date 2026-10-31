package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ProjectImportCommandTest {
    @TempDir Path workspace;
    @Test void commandRequiresExplicitExecutionAndAnExistingWorkspaceRequest()throws Exception {
        Path request=Files.writeString(workspace.resolve("request.json"),"{}");
        assertEquals(request,ProjectImportCommand.requestPath(new String[]{"--execute","request.json"},workspace));
        assertEquals(request,ProjectImportCommand.requestPath(new String[]{"--check","request.json"},workspace));
        assertThrows(IllegalArgumentException.class,()->ProjectImportCommand.requestPath(new String[]{"request.json"},workspace));
        assertThrows(IllegalArgumentException.class,()->ProjectImportCommand.requestPath(new String[]{"--execute","missing.json"},workspace));
        assertThrows(IllegalArgumentException.class,()->ProjectImportCommand.requestPath(new String[]{"--execute","../request.json"},workspace));
        assertThrows(IllegalArgumentException.class,()->ProjectImportCommand.requestPath(new String[]{"--execute", "."},workspace));
    }
    @Test void commandCannotUseProductionOrRemoteDatabaseOperators() {
        for(String url:new String[]{"jdbc:mysql://127.0.0.1:3306/vimix?serverTimezone=UTC","jdbc:mysql://localhost/vimix","jdbc:mysql://[::1]:3306/vimix"})
            assertDoesNotThrow(()->ProjectImportCommand.localOnly("local",url));
        for(String url:new String[]{"jdbc:mysql://remote.example/vimix","jdbc:mysql://127.0.0.1.attacker/vimix","jdbc:mysql://root@127.0.0.1/vimix","jdbc:mysql://127.0.0.1/","jdbc:postgresql://localhost/vimix"})
            assertThrows(IllegalArgumentException.class,()->ProjectImportCommand.localOnly("local",url));
        assertThrows(IllegalArgumentException.class,()->ProjectImportCommand.localOnly("production","jdbc:mysql://127.0.0.1/vimix"));
    }
}
