package com.app.splitaudio.songs.dtos.internals;

import java.util.List;

public record SongZipDownload(
    String zipFilename,
    List<TrackEntry> tracks
) {
    public record TrackEntry(
        String entryName,
        String minioObjectKey
    ) {}
}