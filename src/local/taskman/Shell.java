package local.taskman;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import rikka.shizuku.Shizuku;

final class Shell {
    Shell() {
    }

    static final class Result {
        final int exitCode;
        final byte[] stdout;
        final byte[] stderr;

        Result(int exitCode, byte[] stdout, byte[] stderr) {
            this.exitCode = exitCode;
            this.stdout = stdout;
            this.stderr = stderr;
        }
    }

    static String run(String... command) throws Exception {
        Result result = execute(command);
        if (result.exitCode != 0) {
            String err = new String(result.stderr, StandardCharsets.UTF_8);
            throw new Exception("command failed (" + result.exitCode + "): " + err.substring(0, Math.min(500, err.length())).trim());
        }
        return new String(result.stdout, StandardCharsets.UTF_8);
    }

    static Result execute(String... command) throws Exception {
        Method newProcess = Shizuku.class.getDeclaredMethod("newProcess", String[].class, String[].class, String.class);
        newProcess.setAccessible(true);
        final Process process = (Process) newProcess.invoke(null, command, null, null);
        ExecutorService pool = Executors.newFixedThreadPool(3, runnable -> {
            Thread thread = new Thread(runnable, "shell-output");
            thread.setDaemon(true);
            return thread;
        });
        try {
            process.getOutputStream().close();
            try {
                int exitCode = pool.submit((Callable<Integer>) process::waitFor).get(15L, TimeUnit.SECONDS);
                byte[] stdout = pool.submit(() -> read(process.getInputStream(), process)).get(2L, TimeUnit.SECONDS);
                byte[] stderr = pool.submit(() -> read(process.getErrorStream(), process)).get(2L, TimeUnit.SECONDS);
                try {
                    process.destroy();
                } catch (Exception ignored) {
                }
                pool.shutdownNow();
                return new Result(exitCode, stdout, stderr);
            } catch (TimeoutException e) {
                throw new Exception("command timed out", e);
            }
        } catch (Throwable th) {
            try {
                process.destroy();
            } catch (Exception ignored) {
            }
            pool.shutdownNow();
            throw th;
        }
    }

    private static byte[] read(InputStream stream, Process process) throws Exception {
        try (InputStream in = stream; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) {
                if (out.size() + n > 524288) {
                    process.destroy();
                    throw new Exception("command output too large");
                }
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }
}
