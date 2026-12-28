package io.github.ghiloufibg.ymir.devices;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.ghiloufibg.ymir.core.YmirDeviceException;
import io.github.ghiloufibg.ymir.core.YmirImageException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileBlockStorageTest {
  @TempDir private Path directory;

  private Path image(final int size) throws IOException {
    return Files.write(directory.resolve("disk"), new byte[size]);
  }

  @Test
  void reads_back_what_it_wrote() throws IOException {
    try (FileBlockStorage storage = FileBlockStorage.open(image(1024))) {
      storage.write(512, ByteBuffer.wrap(new byte[] {1, 2, 3}));
      storage.flush();
      final ByteBuffer read = ByteBuffer.allocate(3);
      storage.read(512, read);

      assertThat(read.array()).containsExactly(1, 2, 3);
      assertThat(storage.size()).isEqualTo(1024);
    }
  }

  @Test
  void reports_a_missing_image() {
    assertThatThrownBy(() -> FileBlockStorage.open(directory.resolve("nothing")))
        .isInstanceOf(YmirImageException.class)
        .hasMessageContaining("Disk image not found");
  }

  @Test
  void reports_an_image_of_partial_sectors() throws IOException {
    final Path image = image(1000);

    assertThatThrownBy(() -> FileBlockStorage.open(image))
        .isInstanceOf(YmirImageException.class)
        .hasMessageContaining("is 1000 bytes, not a multiple of 512");
  }

  @Test
  void reports_an_image_truncated_while_in_use() throws IOException {
    final Path image = image(1024);
    try (FileBlockStorage storage = FileBlockStorage.open(image)) {
      Files.write(image, new byte[0]);

      assertThatThrownBy(() -> storage.read(0, ByteBuffer.allocate(512)))
          .isInstanceOf(YmirDeviceException.class)
          .hasMessageContaining("truncated");
    }
  }
}
