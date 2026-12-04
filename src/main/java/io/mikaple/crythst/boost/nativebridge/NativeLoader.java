package io.mikaple.crythst.boost.nativebridge;

import io.mikaple.crythst.boost.CrythstBoost;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Extracts and loads the platform native library.
 *
 * <p>The jar layout is deliberately the same as Crythst's native layout:</p>
 * <pre>
 * native/linux/x86_64/libcrythst_boost.so
 * native/osx/arm64/libcrythst_boost.dylib
 * native/windows/x86_64/crythst_boost.dll
 * native/android/arm64-v8a/libcrythst_boost.so
 * </pre>
 *
 * <p>Loading order:</p>
 * <ol>
 *   <li>{@code -Dcrythstboost.nativePath=/absolute/path} (explicit file)</li>
 *   <li>extracted jar resource</li>
 *   <li>{@code System.loadLibrary("crythst_boost")} for launchers that already
 *       placed the library on {@code java.library.path}</li>
 * </ol>
 */
public final class NativeLoader {
    public static final String LIBRARY_NAME = "crythst_boost";

    private static boolean loaded;
    private static String failure = "not attempted";

    private NativeLoader() {
    }

    public static synchronized void load() {
        if (loaded) {
            return;
        }

        Throwable first = null;
        String explicit = System.getProperty("crythstboost.nativePath");
        if (explicit != null && !explicit.isBlank()) {
            try {
                System.load(Path.of(explicit).toAbsolutePath().toString());
                loaded = true;
                CrythstBoost.LOGGER.info("Loaded Crythst Boost native library from -Dcrythstboost.nativePath: {}", explicit);
                return;
            } catch (Throwable t) {
                first = t;
                CrythstBoost.LOGGER.warn("Could not load explicit Crythst Boost native library '{}'", explicit, t);
            }
        }

        String os = osDirectory();
        String arch = archDirectory(os);
        String fileName = fileName(os);
        String resource = "/native/" + os + "/" + arch + "/" + fileName;

        try (InputStream input = NativeLoader.class.getResourceAsStream(resource)) {
            if (input == null) {
                throw new UnsatisfiedLinkError("Native resource not found: " + resource
                        + " (platform=" + os + ", arch=" + arch + ")");
            }
            Path directory = extractDirectory();
            Files.createDirectories(directory);
            Path target = directory.resolve(fileName);
            Files.copy(input, target, StandardCopyOption.REPLACE_EXISTING);
            if (!os.equals("windows")) {
                // Shared objects only need read access on most platforms, but
                // some Android/launcher combinations require the executable
                // bit before dlopen succeeds.
                target.toFile().setExecutable(true, false);
            }
            System.load(target.toAbsolutePath().toString());
            loaded = true;
            CrythstBoost.LOGGER.info("Loaded Crythst Boost native library from jar resource {} -> {}", resource, target);
            return;
        } catch (Throwable t) {
            if (first == null) {
                first = t;
            }
            CrythstBoost.LOGGER.warn("Could not extract/load Crythst Boost native library '{}'", resource, t);
        }

        try {
            System.loadLibrary(LIBRARY_NAME);
            loaded = true;
            CrythstBoost.LOGGER.info("Loaded Crythst Boost native library via System.loadLibrary({})", LIBRARY_NAME);
            return;
        } catch (Throwable t) {
            if (first == null) {
                first = t;
            }
        }

        failure = first == null ? "unknown" : first.toString();
        throw new UnsatisfiedLinkError("Crythst Boost native library is unavailable; "
                + "vanilla neighbour updates will be used. Cause: " + failure);
    }

    public static synchronized boolean isLoaded() {
        return loaded;
    }

    public static synchronized String failure() {
        return failure;
    }

    private static Path extractDirectory() {
        String override = System.getProperty("crythstboost.nativeDir");
        if (override != null && !override.isBlank()) {
            return Path.of(override);
        }
        String temp = System.getProperty("java.io.tmpdir");
        Path base = temp == null || temp.isBlank()
                ? FabricLoader.getInstance().getGameDir().resolve(".crythst-boost/native")
                : Path.of(temp, "crythst-boost");
        return base.resolve(CrythstBoost.VERSION);
    }

    private static boolean isAndroid() {
        if (Boolean.getBoolean("crythstboost.android")) {
            return true;
        }
        try {
            Class.forName("android.os.Build", false, NativeLoader.class.getClassLoader());
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String osDirectory() {
        if (isAndroid()) {
            return "android";
        }
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        if (os.contains("win")) {
            return "windows";
        }
        if (os.contains("mac") || os.contains("darwin")) {
            return "osx";
        }
        return "linux";
    }

    private static String archDirectory(String os) {
        String arch = System.getProperty("os.arch", "").toLowerCase(java.util.Locale.ROOT);
        boolean arm64 = arch.contains("aarch64") || arch.contains("arm64");
        if (os.equals("android")) {
            if (arm64) {
                return "arm64-v8a";
            }
            if (arch.startsWith("arm")) {
                return "armeabi-v7a";
            }
            if (arch.contains("64")) {
                return "x86_64";
            }
            return "x86";
        }
        if (arm64) {
            return "arm64";
        }
        if (arch.contains("64")) {
            return "x86_64";
        }
        if (arch.contains("arm")) {
            return "arm32";
        }
        return "x86";
    }

    private static String fileName(String os) {
        return switch (os) {
            case "windows" -> LIBRARY_NAME + ".dll";
            case "osx" -> "lib" + LIBRARY_NAME + ".dylib";
            default -> "lib" + LIBRARY_NAME + ".so";
        };
    }

    static {
        try {
            load();
        } catch (Throwable t) {
            // The caller decides whether to fall back to vanilla. Keep the
            // message available for /crythstboost status.
            failure = t.getMessage();
        }
    }
}
