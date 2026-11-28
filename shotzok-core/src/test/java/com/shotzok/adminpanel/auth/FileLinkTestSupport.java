package com.shotzok.adminpanel.auth;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

final class FileLinkTestSupport {
    private FileLinkTestSupport() {
    }

    static void createDirectoryLink(Path link, Path target) throws Exception {
        try {
            Files.createSymbolicLink(link, target);
            return;
        } catch (IOException | UnsupportedOperationException
                 | SecurityException exception) {
            if (!System.getProperty("os.name", "")
                    .toLowerCase(Locale.ROOT).contains("windows")) {
                throw exception;
            }
        }

        String command = "mklink /J \"" + link.toAbsolutePath()
                + "\" \"" + target.toAbsolutePath() + "\"";
        Process process = new ProcessBuilder("cmd.exe", "/d", "/c", command)
                .redirectErrorStream(true)
                .start();
        process.getInputStream().readAllBytes();
        if (process.waitFor() != 0 || !Files.exists(link)) {
            throw new IOException("Could not create a link fixture.");
        }
    }
}
