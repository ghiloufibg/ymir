package io.github.ghiloufibg.ymir.machine;

import java.nio.file.Path;
import java.util.Optional;

/**
 * What to boot.
 *
 * @param firmware an OpenSBI {@code fw_dynamic} image
 * @param kernel a flat image, started in supervisor mode
 */
public record BootImages(Path firmware, Path kernel, Optional<Path> initrd, String commandLine) {}
