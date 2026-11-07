package io.opentools.ui;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class ExecutableFileDetectorTest {
    @TempDir
    Path tempDir;

    @Test
    void detectsElfExecutable() throws Exception {
        Path file = tempDir.resolve("tool");
        Files.write(file, new byte[]{0x7F, 'E', 'L', 'F', 2, 1, 1});

        ExecutableFileDetector.Detection detection = ExecutableFileDetector.detect(file);

        assertTrue(detection.executable());
        assertTrue(detection.kind().contains("ELF"));
    }

    @Test
    void detectsShebangScript() throws Exception {
        Path file = tempDir.resolve("run.sh");
        Files.writeString(file, "#!/bin/bash\necho hello\n");

        ExecutableFileDetector.Detection detection = ExecutableFileDetector.detect(file);

        assertTrue(detection.executable());
        assertTrue(detection.detail().contains("#!/bin/bash"));
    }

    @Test
    void detectsWindowsPeExecutable() throws Exception {
        byte[] bytes = new byte[128];
        bytes[0] = 'M';
        bytes[1] = 'Z';
        bytes[0x3C] = 0x40;
        bytes[0x40] = 'P';
        bytes[0x41] = 'E';
        Path file = tempDir.resolve("tool.exe");
        Files.write(file, bytes);

        ExecutableFileDetector.Detection detection = ExecutableFileDetector.detect(file);

        assertTrue(detection.executable());
        assertTrue(detection.kind().contains("PE"));
    }

    @Test
    void detectsMachOExecutable() throws Exception {
        Path file = tempDir.resolve("tool");
        Files.write(file, new byte[]{(byte) 0xFE, (byte) 0xED, (byte) 0xFA, (byte) 0xCF, 0, 0, 0, 0});

        ExecutableFileDetector.Detection detection = ExecutableFileDetector.detect(file);

        assertTrue(detection.executable());
        assertTrue(detection.kind().contains("Mach-O"));
    }

    @Test
    void detectsScriptByExtension() throws Exception {
        Path file = tempDir.resolve("run.ps1");
        Files.writeString(file, "Write-Host hello\n");

        ExecutableFileDetector.Detection detection = ExecutableFileDetector.detect(file);

        assertTrue(detection.executable());
    }

    @Test
    void ignoresPlainDataFile() throws Exception {
        Path file = tempDir.resolve("data.tsv");
        Files.writeString(file, "a\tb\n1\t2\n");

        ExecutableFileDetector.Detection detection = ExecutableFileDetector.detect(file);

        assertFalse(detection.executable());
    }
}
