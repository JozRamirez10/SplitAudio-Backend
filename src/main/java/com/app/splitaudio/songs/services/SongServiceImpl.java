package com.app.splitaudio.songs.services;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.app.splitaudio.constants.Constants;
import com.app.splitaudio.songs.dtos.internals.SongZipDownload;
import com.app.splitaudio.songs.dtos.requests.SongDtoRequest;
import com.app.splitaudio.songs.dtos.responses.SongDtoResponse;
import com.app.splitaudio.songs.dtos.responses.SongTrackDtoResponse;
import com.app.splitaudio.songs.entities.Song;
import com.app.splitaudio.songs.entities.SongTrack;
import com.app.splitaudio.songs.repositories.SongRepository;
import com.app.splitaudio.storage.services.MinioService;
import com.app.splitaudio.utils.AudioFileUtils;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j 
@Service 
@RequiredArgsConstructor 
public class SongServiceImpl implements SongService {
    
    private final SongRepository songRepository;
    private final MinioService minioService;

    @Override
    @Transactional(readOnly = true)
    public Optional<SongDtoResponse> findById(UUID songId) {
        return songRepository.findById(songId)
            .map(this::mapToDtoWithPresignedUrls);
    }

    @Override
    @Transactional(readOnly = true)
    public List<SongDtoResponse> findByUserEmail(String userEmail) {
        return songRepository.findByUserEmailOrderByCreatedAtDesc(userEmail)
            .stream()
            .map(this::mapToDtoWithPresignedUrls)
            .toList();
    }
    
    @Override
    @Transactional 
    public SongDtoResponse save(SongDtoRequest songDtoRequest) {

        String songName = songDtoRequest.songName();
        String userEmail = songDtoRequest.userEmail();

        log.info("*** Saving song {} for user {} in database...", songName, userEmail);

        Song song = Song.builder()
            .userEmail(userEmail)
            .songName(songName)
            .bpm(songDtoRequest.bpm())
            .tuningHz(songDtoRequest.tuningHz())
            .musicalKey(songDtoRequest.musicalKey())
            .minioFolder(songDtoRequest.minioFolder())
            .build();

        Map<String, String> previewMap = songDtoRequest.previewObjectKeys() != null
            ? songDtoRequest.previewObjectKeys()
            : Map.of();

        for (String objectKey : songDtoRequest.uploadedObjectKeys()) {
            String trackType = extractType(objectKey, songName);
            SongTrack track = SongTrack.builder()
                .trackType(trackType)
                .minioObjectKey(objectKey)
                .previewObjectKey(previewMap.get(objectKey))
                .build();
            song.addTrack(track);
        }

        Song songSaved = songRepository.save(song);

        log.info("*** Song saved successfully with ID: {}", songSaved.getId());

        return mapToDtoWithPresignedUrls(songSaved);
    }

    @Override
    @Transactional
    public boolean deleteById(UUID songId) {

        Optional<Song> songOpt = songRepository.findById(songId);

        if (songOpt.isPresent()) {

            Song song = songOpt.get();
            String minioFolder = song.getMinioFolder();

            log.info("*** Deleting MinIO folder {} and db records for song ID {}", 
                minioFolder, songId);

            minioService.deleteFolder(minioFolder);
            songRepository.delete(song);

            return true;
        }

        return false;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<SongZipDownload> prepareSongZipDownload(UUID songId) {
        return songRepository.findById(songId)
            .map(song -> {
                String safeSongName = sanitizePathSegment(song.getSongName());
                String zipFilename = String.format(
                    "%s_%s_%sHz_%dBPM.zip",
                    safeSongName,
                    sanitizePathSegment(song.getMusicalKey()),
                    formatTuningHz(song.getTuningHz()),
                    song.getBpm()
                );

                List<SongZipDownload.TrackEntry> entries = song.getTracks().stream()
                    .filter(track -> !Constants.Audio.ORIGINAL_TRACK
                        .equalsIgnoreCase(track.getTrackType()))
                    .map(track -> new SongZipDownload.TrackEntry(
                        safeSongName + "/" + buildTrackFilename(safeSongName, track),
                        track.getMinioObjectKey()
                    ))
                    .toList();

                return new SongZipDownload(zipFilename, entries);
            });
    }

    @Override 
    public void streamSongZip(SongZipDownload zipDownload, OutputStream outputStream) 
        throws IOException {

        log.info("*** Streaming ZIP package: {} ({} tracks)", zipDownload.zipFilename(),
            zipDownload.tracks().size());

        try (ZipOutputStream zos = new ZipOutputStream(outputStream)) {
            zos.setLevel(Deflater.NO_COMPRESSION);

            for (SongZipDownload.TrackEntry entry: zipDownload.tracks()) {
                zos.putNextEntry(new ZipEntry(entry.entryName()));
                try (InputStream is = minioService.getObject(entry.minioObjectKey())) {
                    is.transferTo(zos);
                }
                zos.closeEntry();
            }
            zos.finish();
        }
    }

    private String extractType(String objectKey, String songName) {
        String nameWithoutExt = AudioFileUtils.stripExtension(
            AudioFileUtils.extractFilename(objectKey)
        );

        if (nameWithoutExt.equals(songName)) {
            return Constants.Audio.ORIGINAL_TRACK;
        }

        String prefix = songName + "_";
        return nameWithoutExt.startsWith(prefix)
            ? nameWithoutExt.substring(prefix.length())
            : nameWithoutExt;
    }

    private SongDtoResponse mapToDtoWithPresignedUrls(Song song) {
        List<SongTrackDtoResponse> trackDtos = song.getTracks().stream()
            .map(track -> {
                String downloadFilename = buildTrackFilename(song.getSongName(), track);
                String downloadUrl = minioService.getPresignedDownloadUrl(
                    track.getMinioObjectKey(),
                    downloadFilename
                );
                String previewUrl = track.getPreviewObjectKey() != null
                    ? minioService.getPresignedUrl(track.getPreviewObjectKey())
                    : null;

                return new SongTrackDtoResponse(
                    track.getId(),
                    track.getTrackType(),
                    downloadUrl,
                    previewUrl
                );
            })
            .toList();
        
        return new SongDtoResponse(
            song.getId(),
            song.getUserEmail(),
            song.getSongName(),
            song.getBpm(),
            song.getTuningHz(),
            song.getMusicalKey(),
            song.getCreatedAt(),
            trackDtos
        );
    }

    private String buildTrackFilename(String songName, SongTrack track) {
        String ext = extractExtension(track.getMinioObjectKey());
        return String.format("%s_%s.%s", songName, track.getTrackType(), ext);
    }

    private String extractExtension(String objectKey) {
        int lastDot = objectKey.lastIndexOf(".");
        int lastSlash = objectKey.lastIndexOf("/");
        if (lastDot > lastSlash && lastDot < objectKey.length() - 1) {
            return objectKey.substring(lastDot + 1);
        }

        return Constants.App.WAV;
    }

    private String formatTuningHz(Float tuningHz) {
        if (tuningHz == null) {
            return "440";
        }

        return tuningHz % 1 == 0
            ? String.valueOf(tuningHz.intValue())
            : String.valueOf(tuningHz);
    }

    private String sanitizePathSegment(String value) {
        if (value == null) {
            return "";
        }
        return value.replaceAll("[/\\\\:*?\"<>|]", "_").trim();
    }
}