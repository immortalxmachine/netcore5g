package com.netcore5g.upf;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * Tiny logger: "2026-01-01T12:00:00.123 INFO  [thread] message" on stdout.
 * The UPF is plain Java with only Jackson as a dependency, so instead of pulling in
 * SLF4J/Logback we print timestamped lines ourselves. Including the thread name makes
 * the threading model visible in the logs (receiver threads, workers, control handlers).
 *
 * println on System.out is internally synchronized, so lines from different threads
 * never interleave mid-line.
 */
public final class Log {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS");

    private Log() {
    }

    public static void info(String msg) {
        print("INFO ", msg);
    }

    public static void warn(String msg) {
        print("WARN ", msg);
    }

    private static void print(String level, String msg) {
        System.out.println(LocalDateTime.now().format(TS) + " " + level + " [" + Thread.currentThread().getName() + "] " + msg);
    }
}
