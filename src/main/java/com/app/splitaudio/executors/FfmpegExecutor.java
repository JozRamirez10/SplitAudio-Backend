package com.app.splitaudio.executors;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Component;

@Component 
public class FfmpegExecutor {

    private static final String FFMPEG_BIN = "ffmpeg";
    private static final String FLAG_HIDE_BANNER = "-hide_banner";

    public record ExecutionResult(int exitCode, String output) {
        public boolean isSuccess() {
            return exitCode == 0;
        }
    }

    public ExecutionResult execute(List<String> args) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(args.size() + 2);
        command.add(FFMPEG_BIN);
        command.add(FLAG_HIDE_BANNER);
        command.addAll(args);

        ProcessBuilder pb = new ProcessBuilder(command);
        pb.redirectErrorStream(true);

        Process process = pb.start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int exitCode = process.waitFor();

        return new ExecutionResult(exitCode, output);
    }

    public void executeOrThrow(List<String> args, String errorContext)
        throws IOException, InterruptedException {

        ExecutionResult result = execute(args);
        if (!result.isSuccess()) {
            throw new IOException(
                String.format("%s (exit code %d): %s", errorContext, result.exitCode(), 
                    result.output()
                )
            );
        }
    }
}
