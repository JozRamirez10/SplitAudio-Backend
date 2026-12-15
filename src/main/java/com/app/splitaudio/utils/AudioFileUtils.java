package com.app.splitaudio.utils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;

import com.app.splitaudio.constants.Constants;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class AudioFileUtils {

    public static String extractSongName(String filename) {
        return stripExtension(filename);
    }
    
    public static String stripExtension(String filename) {
        int lastDot = filename.lastIndexOf('.');
        return lastDot > 0 ? filename.substring(0, lastDot) : filename;
    }

    public static Path resolveNormalizePath(Path baseDir, String filename) {
        String cleanName = Path.of(filename).getFileName().toString();
        String normalized = Normalizer.normalize(cleanName, Normalizer.Form.NFD)
            .replaceAll("\\p{InCombiningDiacriticalMarks}+", "") 
            .replaceAll("\\s+", "_");
        return baseDir.resolve(normalized);
    }

    public static Path createDirIntoBaseDir(String baseDir, String dirToCreate) throws IOException {
        return Files.createDirectories(Path.of(baseDir, dirToCreate));
    }

    public static void validateFileExtension(String filename) {
        String lowerCaseName = filename.toLowerCase();
        if (Constants.ALLOWED_EXTENSIONS.stream().noneMatch(lowerCaseName::endsWith)) {
            throw new IllegalArgumentException("Unsupported file format. Allowed extensions: " + 
                Constants.ALLOWED_EXTENSIONS);
        }
    }

    public static String extractFilename(String pathOrKey) {
        int lastSlash = pathOrKey.lastIndexOf('/');
        return lastSlash >= 0 ? pathOrKey.substring(lastSlash + 1) : pathOrKey;
    }

    public static void deleteQuietly(Path path) {
        if (path == null) return;
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            log.warn("*** Could not delete temp file: {}", path);
        }
    }
}
