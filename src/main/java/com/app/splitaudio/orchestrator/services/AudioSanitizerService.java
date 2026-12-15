package com.app.splitaudio.orchestrator.services;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;

import com.app.splitaudio.constants.Constants;
import com.app.splitaudio.executors.FfmpegExecutor;
import com.app.splitaudio.utils.AudioFileUtils;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j 
@Service
@RequiredArgsConstructor
public class AudioSanitizerService {

    private final FfmpegExecutor ffmpegExecutor;

    private static final double ACTIVE_SIGNAL_THRESHOLD_DB = -55.0;
    private static final double SEVERE_IMBALANCE_DIFF_DB = 15.0;
    private static final double SILENCE_FLOOR_DB = -120.0;

    private static final int MONO = 1;
    private static final int STEREO = 2;
    private static final String TEMP_SUFFIX = "_centered_tmp";

    private static final String ASTATS_FILTER = "astats=metadata=0:reset=0";
    private static final String PAN_FILTER_FORMAT = "pan=stereo|c0=%s|c1=%s";
    private static final String CHANNEL_LEFT = "c0";
    private static final String CHANNEL_RIGHT = "c1";
    private static final String OVERALL_MARKER = "Overall";
    private static final String NEGATIVE_INFINITY = "-inf";

    private static final Pattern CHANNEL_PATTERN = Pattern.compile("Channel:\\s*(\\d+)");
    private static final Pattern RMS_DB_PATTERN = 
        Pattern.compile("RMS level dB:\\s*(-?\\d+(?:\\.\\d+)?|-inf)");

    public Path sanitizeChannelsIfNeeded(Path inputPath) throws IOException, InterruptedException {

        Map<Integer, Double> channelRmsDb = analyzeChannelRmsDb(inputPath);
        log.info("*** Audio channel analysis for {}: {}", inputPath.getFileName(), 
            channelRmsDb);

        if (channelRmsDb.isEmpty()) {
            log.warn("*** Could not parse channel RMS stats for {}. Skipping sanitization.",
                inputPath.getFileName());
            return inputPath;
        }

        if (channelRmsDb.size() == MONO) {
            log.info("*** Mono audio detected for {}. Converting to centered Dual-Mono...", 
                inputPath.getFileName());
            return rewriteCenteredAudio(inputPath, null);
        }

        if (channelRmsDb.size() == STEREO) {
            return handleStereoImbalance(inputPath, channelRmsDb);
        }

        return inputPath;
    }

    private Path handleStereoImbalance(Path inputPath, Map<Integer, Double> channelRmsDb)
        throws IOException, InterruptedException {

        double leftDb = channelRmsDb.getOrDefault(1, SILENCE_FLOOR_DB);
        double rightDb = channelRmsDb.getOrDefault(2, SILENCE_FLOOR_DB);

        double maxDb = Math.max(leftDb, rightDb);
        double minDb = Math.min(leftDb, rightDb);
        double diffDb = maxDb - minDb;

        boolean hasActiveSignal = maxDb > ACTIVE_SIGNAL_THRESHOLD_DB;
        boolean hasSevereImbalance = diffDb >= SEVERE_IMBALANCE_DIFF_DB;

        if (!hasActiveSignal || !hasSevereImbalance) {
            return inputPath;
        }
        String activeChannel = leftDb > rightDb ? CHANNEL_LEFT : CHANNEL_RIGHT;
        String panFilter = String.format(PAN_FILTER_FORMAT, activeChannel, activeChannel);

        log.warn("*** Severe stereo imbalance detected in {} (L: {} dB, R: {} dB, diff: {} dB). "
            + "Fixing to Dual-Mono using {}...", inputPath.getFileName(), leftDb, rightDb,
            String.format("%.2f", diffDb), activeChannel);

        return rewriteCenteredAudio(inputPath, panFilter);
    }

    private Map<Integer, Double> analyzeChannelRmsDb(Path inputPath) throws IOException, 
        InterruptedException {

        FfmpegExecutor.ExecutionResult result = ffmpegExecutor.execute(List.of(
            "-nostats",
            "-i", inputPath.toString(),
            "-vn",
            "-af", ASTATS_FILTER,
            "-f", "null",
            "-"
        ));

        if (!result.isSuccess()) {
            log.warn("*** FFmpeg channel analysis failed (code {}) for {}. " 
                + "Proceeding with original file.", result.exitCode(), inputPath.getFileName());
            return Map.of();
        }

        return parseChannelRmsDb(result.output());
    }

    private Map<Integer, Double> parseChannelRmsDb(String ffmpegOutput) {
        Map<Integer, Double> rmsByChannel = new HashMap<>();
        int currentChannel = -1;

        for (String line : ffmpegOutput.split("\\R")) {
            if (line.contains(OVERALL_MARKER)) {
                currentChannel = -1;
                continue;
            }

            Matcher channelMatcher = CHANNEL_PATTERN.matcher(line);
            if (channelMatcher.find()) {
                currentChannel = Integer.parseInt(channelMatcher.group(1));
                continue;
            }

            if (currentChannel > 0) {
                Matcher rmsMatcher = RMS_DB_PATTERN.matcher(line);
                if (rmsMatcher.find()) {
                    String rawValue = rmsMatcher.group(1);
                    double db = NEGATIVE_INFINITY.equals(rawValue) 
                        ? SILENCE_FLOOR_DB 
                        : Double.parseDouble(rawValue);
                    rmsByChannel.put(currentChannel, db);
                }
            }
        }
        
        return rmsByChannel;
    }

    private Path rewriteCenteredAudio(Path inputPath, String panFilter) throws IOException, 
        InterruptedException {
        
        String baseName = AudioFileUtils.stripExtension(inputPath.getFileName().toString());
        Path parentDir = inputPath.getParent();

        Path tempOutput = parentDir.resolve(baseName + TEMP_SUFFIX + Constants.Audio.WAV_EXT);
        Path finalOutput = parentDir.resolve(baseName + Constants.Audio.WAV_EXT);

        List<String> args = new ArrayList<>(List.of(
            "-y", "-loglevel", "error",
            "-i", inputPath.toString(),
            "-vn"
        ));

        if (panFilter != null) {
            args.addAll(List.of("-af", panFilter));
        } else {
            args.addAll(List.of("-ac", String.valueOf(STEREO)));
        }
        args.add(tempOutput.toString());

        try {
            ffmpegExecutor.executeOrThrow(args, "FFmpeg channel fix failed");
        } catch (IOException | InterruptedException e) {
            AudioFileUtils.deleteQuietly(tempOutput);
            throw e;
        }

        Files.move(tempOutput, finalOutput, StandardCopyOption.REPLACE_EXISTING);
        
        if (!finalOutput.equals(inputPath)) {
            AudioFileUtils.deleteQuietly(inputPath);
        }

        return finalOutput;
    }
}
