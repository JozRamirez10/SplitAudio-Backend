package com.app.splitaudio.orchestrator.services;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.springframework.stereotype.Service;

import com.app.splitaudio.constants.Constants;
import com.app.splitaudio.executors.FfmpegExecutor;
import com.app.splitaudio.storage.services.MinioService;
import com.app.splitaudio.utils.AudioFileUtils;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j 
@Service 
@RequiredArgsConstructor 
public class AudioPreviewService {

    private final MinioService minioService;
    private final FfmpegExecutor ffmpegExecutor;

    private static final int CONCURRENCY = 2;

    private static final String AAC_CODEC = "aac";

    private static final String AAC_BITRATE = "128k";

    private static final String SAMPLE_RATE = "44100";

    private static final String FASTSTART_FLAG = "+faststart";


    public Map<String, String> generatePreviews(List<String> trackObjectKeys, 
        String minioBaseFolder, Path workDir) throws IOException {

        Path previewDir = Files.createDirectories(workDir.resolve(Constants.Audio.PREVIEWS_DIR));
        Map<String, String> previewMap = new ConcurrentHashMap<>();

        log.info("*** Generating AAC previews for {} tracks...", trackObjectKeys.size());

        try (ExecutorService executor = Executors.newFixedThreadPool(CONCURRENCY)) {
            List<CompletableFuture<Void>> futures = trackObjectKeys.stream()
                .map(objectKey -> CompletableFuture.runAsync(() -> {
                    String previewKey = convertAndUploadTrack(objectKey, minioBaseFolder, 
                        previewDir);
                    previewMap.put(objectKey, previewKey);
                }, executor))
                .toList();

            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();
        }

        log.info("*** Successfully generated {} AAC previews", previewMap.size());
        return previewMap;
    }

    private String convertAndUploadTrack(String sourceObjectKey, String minioBaseFolder, 
        Path previewDir) {
        
        String tempPrefix = UUID.randomUUID().toString();
        Path tempInput = previewDir.resolve(tempPrefix + Constants.Audio.WAV_EXT);
        Path tempOutput = previewDir.resolve(tempPrefix + Constants.Audio.M4A_EXT);

        try {
            try (InputStream is = minioService.getObject(sourceObjectKey)) {
                Files.copy(is, tempInput, StandardCopyOption.REPLACE_EXISTING);
            }

            ffmpegExecutor.executeOrThrow(
                List.of(
                    "-y", "-loglevel", "error",
                    "-i", tempInput.toString(),
                    "-vn",
                    "-c:a", AAC_CODEC,
                    "-b:a", AAC_BITRATE,
                    "-ar", SAMPLE_RATE,
                    "-movflags", FASTSTART_FLAG,
                    tempOutput.toString()
                ), 
                "FFmpeg AAC conversion failed for " + sourceObjectKey
            );

            String previewObjectKey = buildPreviewObjectKey(sourceObjectKey, minioBaseFolder);
            minioService.uploadFile(tempOutput, previewObjectKey, Constants.Audio.AUDIO_MP4_MIME);

            return previewObjectKey;

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("AAC preview interrupted for track: " + sourceObjectKey, e);
        } catch (Exception e) {
            throw new RuntimeException("Failed to generate AAC preview for track: " 
                + sourceObjectKey, e);
        } finally {
            AudioFileUtils.deleteQuietly(tempInput);
            AudioFileUtils.deleteQuietly(tempOutput);
        }
    }

    private String buildPreviewObjectKey(String sourceObjectKey, String minioBaseFolder) {
        String baseName = AudioFileUtils.stripExtension(
            AudioFileUtils.extractFilename(sourceObjectKey)
        );

        return minioBaseFolder + Constants.Audio.PREVIEWS_DIR + "/" + baseName 
            + Constants.Audio.M4A_EXT;
    }
}