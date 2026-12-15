package com.app.splitaudio.storage.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

import io.minio.MinioClient;

@Configuration
public class MinioConfig {

    @Value("${minio.url}")
    private String publicUrl;

    @Value("${minio.internal-url}")
    private String internalUrl;

    @Value("${minio.access-key}")
    private String accessKey;

    @Value("${minio.secret-key}")
    private String secretKey;

    @Bean(name = "internalMinioClient")
    @Primary 
    public MinioClient internalMinioClient() {
        return MinioClient.builder()
            .endpoint(internalUrl)
            .credentials(accessKey, secretKey)
            .build();
    }

   @Bean(name = "publicMinioClient")
   public MinioClient publicMinioClient() {
      return MinioClient.builder()
        .endpoint(publicUrl)
        .region("us-east-1")
        .credentials(accessKey, secretKey)
        .build();
   }
}
