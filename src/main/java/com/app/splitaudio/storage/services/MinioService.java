package com.app.splitaudio.storage.services;

import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.app.splitaudio.constants.Constants;

import io.minio.GetObjectArgs;
import io.minio.GetPresignedObjectUrlArgs;
import io.minio.Http.Method;
import io.minio.ListObjectsArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.Result;
import io.minio.messages.Item;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@Service
public class MinioService {

    private final MinioClient internalMinioClient;
    private final MinioClient publicMinioClient;

    @Value("${minio.bucket-name}")
    private String bucketName;

    @Value("${minio.expiration-hours}")
    private int expirationHours;

    public MinioService(
        @Qualifier("internalMinioClient") MinioClient internalMinioClient,
        @Qualifier("publicMinioClient") MinioClient publicMinioClient
    ) {
        this.internalMinioClient = internalMinioClient;
        this.publicMinioClient = publicMinioClient;
    }

    public String uploadFile(Path localFilePath, String objectName) {
        try {
            String detectedType = Files.probeContentType(localFilePath);
            return uploadFile(localFilePath, objectName, detectedType);
        } catch (Exception e) {
            throw new RuntimeException("Failed to detect content type: " + e.getMessage(), e);
        }
    }

    public String uploadFile(Path localFilePath, String objectName, String contentType) {

        log.info("*** Uploading Local file to MinIO: {}/{}", bucketName, objectName);

        try (InputStream is = Files.newInputStream(localFilePath)) {
            internalMinioClient.putObject(
                PutObjectArgs.builder()
                    .bucket(bucketName)
                    .object(objectName)
                    .stream(is, Files.size(localFilePath), -1L)
                    .contentType(contentType != null ? contentType 
                        : Constants.App.APP_OCTET_STREAM)
                    .build()
            );

            log.info("*** Successfully uploaded: {}", objectName);
            return objectName;

        } catch(Exception e) {
            log.error("Error uploading Local file to MinIO", e);
            throw new RuntimeException("Failed to upload Local file to MinIO: " + e.getMessage(), 
                e);
        }
    }

    public InputStream getObject(String objectName) {
        try {
            return internalMinioClient.getObject(
                GetObjectArgs.builder()
                    .bucket(bucketName)
                    .object(objectName)
                    .build()
            );
        } catch (Exception e) {
            throw new RuntimeException("Error streaming object from MinIO: " + objectName, e);
        }
    }

    public void deleteFolder(String folderPrefix) {
        log.info("*** Triggering deletion for prefix: {}", folderPrefix);

        try {
            Iterable<Result<Item>> results = internalMinioClient.listObjects(
                ListObjectsArgs.builder()
                    .bucket(bucketName)
                    .prefix(folderPrefix)
                    .recursive(true)
                    .build()
            );

            List<String> objectsToDelete = new ArrayList<>();
            for (Result<Item> result : results) {
                objectsToDelete.add(result.get().objectName());
            }

            if (objectsToDelete.isEmpty()) {
                log.info("*** No files found to delete in prefix: {}", folderPrefix);
                return;
            }

            for (String objectName : objectsToDelete) {
                internalMinioClient.removeObject(
                    RemoveObjectArgs.builder()
                        .bucket(bucketName)
                        .object(objectName)
                        .build()
                );
            }

            log.info("*** Successfully deleted prefix (folder) and all its content: {}", 
                folderPrefix);

        } catch (Exception e) {
            log.error("*** Error trying to rollback/delete folder {}: {}", folderPrefix, 
                e.getMessage());
        }
    }

    public String getPresignedUrl(String objectName) {
        return generatePresignedUrl(objectName, null);
    }

    public String getPresignedDownloadUrl(String objectName, String downloadFilename) {
        String asciiFallback = downloadFilename
            .replaceAll("[^\\x20-\\x7E]", "_")
            .replace("\"", "");
        String encodedFilename = URLEncoder.encode(downloadFilename, StandardCharsets.UTF_8)
            .replace("+", "%20");

        String contentDisposition = String.format(
            "attachment; filename=\"%s\"; filename*=UTF-8''%s",
            asciiFallback, encodedFilename
        );

        return generatePresignedUrl(
            objectName, 
            Map.of("response-content-disposition", contentDisposition)
        );
    }

    private String generatePresignedUrl(String objectName, Map<String, String> extraQueryParams) {
        try {
            GetPresignedObjectUrlArgs.Builder builder = GetPresignedObjectUrlArgs.builder()
                .method(Method.GET)
                .bucket(bucketName)
                .object(objectName)
                .expiry(expirationHours, TimeUnit.HOURS);

            if (extraQueryParams != null && !extraQueryParams.isEmpty()) {
                builder.extraQueryParams(extraQueryParams);
            }

            return publicMinioClient.getPresignedObjectUrl(builder.build());
        } catch (Exception e) {
            throw new RuntimeException("Error generating presigned URL for: " + objectName, e);
        }
    }
}
