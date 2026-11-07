package io.opentools.ui;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;

/**
 * Detects files that a desktop environment may execute instead of merely opening.
 *
 * <p>The detector reads a bounded prefix for ELF, PE, Mach-O, and shebang
 * signatures, then falls back to executable/script extensions and the POSIX
 * executable bit.</p>
 */
final class ExecutableFileDetector {
    private static final int PREFIX_LENGTH = 4096;
    private static final Set<String> EXECUTABLE_EXTENSIONS = Set.of(
            "exe", "com", "msi", "scr", "pif", "cpl", "jar", "lnk",
            "bat", "cmd", "ps1", "psm1", "vbs", "vbe", "js", "jse",
            "wsf", "wsh", "hta", "sh", "bash", "zsh", "fish", "command",
            "py", "pyw", "pl", "rb", "php", "lua", "tcl", "awk", "sed",
            "desktop"
    );
    private static final Set<String> DATA_EXTENSIONS = Set.of(
            "fa", "fasta", "fna", "fas", "ffn", "faa", "frn", "fastq", "fq",
            "gff", "gff3", "gtf", "bed", "tsv", "csv", "txt", "json", "xml",
            "html", "htm", "md", "png", "jpg", "jpeg", "gif", "svg", "pdf",
            "bam", "sam", "cram", "vcf", "bcf", "nwk", "newick", "ab1",
            "zip", "gz", "bz2", "xz", "zst", "tsv.gz", "csv.gz"
    );

    private ExecutableFileDetector() {
    }

    /**
     * Executable detection result.
     *
     * @param executable whether the file may be executed
     * @param kind short technical kind
     * @param detail extra detail such as a shebang or extension
     */
    record Detection(boolean executable, String kind, String detail) {
        static Detection none() {
            return new Detection(false, "", "");
        }
    }

    /**
     * Detects whether a file looks executable or script-like.
     *
     * @param path candidate file
     * @return detection result, never {@code null}
     */
    static Detection detect(Path path) {
        if (path == null || !Files.isRegularFile(path)) {
            return Detection.none();
        }
        String extension = extension(path);
        if ("class".equals(extension)) {
            return Detection.none();
        }
        byte[] prefix;
        try (InputStream input = Files.newInputStream(path)) {
            prefix = input.readNBytes(PREFIX_LENGTH);
        } catch (IOException ex) {
            return Detection.none();
        }
        if (startsWith(prefix, 0x7F, 'E', 'L', 'F')) {
            return new Detection(true, "ELF", "");
        }
        if (isPe(prefix)) {
            return new Detection(true, "PE", "");
        }
        if (isMachO(prefix)) {
            return new Detection(true, "Mach-O", "");
        }
        if (prefix.length >= 2 && prefix[0] == '#' && prefix[1] == '!') {
            return new Detection(true, "script", shebang(prefix));
        }
        if (EXECUTABLE_EXTENSIONS.contains(extension)) {
            return new Detection(true, "script/executable", "." + extension);
        }
        if (isPosixExecutable(path) && !DATA_EXTENSIONS.contains(extension)) {
            return new Detection(true, "executable", "permission bit");
        }
        return Detection.none();
    }

    private static boolean startsWith(byte[] bytes, int... signature) {
        if (bytes.length < signature.length) {
            return false;
        }
        for (int index = 0; index < signature.length; index++) {
            if ((bytes[index] & 0xFF) != signature[index]) {
                return false;
            }
        }
        return true;
    }

    private static boolean isPe(byte[] bytes) {
        if (bytes.length < 2 || (bytes[0] & 0xFF) != 'M' || (bytes[1] & 0xFF) != 'Z') {
            return false;
        }
        if (bytes.length < 0x40) {
            return true;
        }
        long offset = (bytes[0x3C] & 0xFFL)
                | ((bytes[0x3D] & 0xFFL) << 8)
                | ((bytes[0x3E] & 0xFFL) << 16)
                | ((bytes[0x3F] & 0xFFL) << 24);
        if (offset < 0 || offset + 4 > bytes.length) {
            return true;
        }
        int start = (int) offset;
        return bytes[start] == 'P' && bytes[start + 1] == 'E'
                && bytes[start + 2] == 0 && bytes[start + 3] == 0;
    }

    private static boolean isMachO(byte[] bytes) {
        if (startsWith(bytes, 0xFE, 0xED, 0xFA, 0xCE)
                || startsWith(bytes, 0xCE, 0xFA, 0xED, 0xFE)
                || startsWith(bytes, 0xFE, 0xED, 0xFA, 0xCF)
                || startsWith(bytes, 0xCF, 0xFA, 0xED, 0xFE)) {
            return true;
        }
        return startsWith(bytes, 0xCA, 0xFE, 0xBA, 0xBE)
                || startsWith(bytes, 0xBE, 0xBA, 0xFE, 0xCA);
    }

    private static String shebang(byte[] bytes) {
        int end = 2;
        while (end < bytes.length && bytes[end] != '\n' && bytes[end] != '\r') {
            end++;
        }
        if (end > 256) {
            end = 256;
        }
        return "#!" + new String(bytes, 2, Math.max(0, end - 2), StandardCharsets.UTF_8).trim();
    }

    private static boolean isPosixExecutable(Path path) {
        try {
            if (!FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
                return false;
            }
            return Files.isExecutable(path);
        } catch (Exception ex) {
            return false;
        }
    }

    private static String extension(Path path) {
        String name = path.getFileName() == null ? "" : path.getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot < 0 || dot == name.length() - 1
                ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }
}
