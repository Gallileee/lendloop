package io.github.gallileee.lendloop.item;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

// Converting photos in a JVM of its own with a small heap. In the 512 MB container the heap is 170 MB,
// and the running app leaves about half of it free.
class PhotoMemoryTest {

	@TempDir
	Path folder;

	// Runs in the small JVM: a line with the result for each file.
	public static void main(String[] files) throws IOException {
		System.setProperty("java.awt.headless", "true");
		PhotoConverter converter = new PhotoConverter();
		for (String file : files) {
			String result;
			try {
				converter.convert(Files.readAllBytes(Path.of(file)));
				result = "converted";
			}
			catch (UnusablePhotoException e) {
				result = e.getReason().name();
			}
			System.out.println(Path.of(file).getFileName() + " " + result);
		}
	}

	private List<String> convertWithHeap(String heap, List<String> files) throws Exception {
		List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
				"-Xmx" + heap, "-XX:+UseSerialGC", "-cp", System.getProperty("java.class.path"),
				PhotoMemoryTest.class.getName()));
		command.addAll(files);
		File output = folder.resolve("output.txt").toFile();
		Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(output).start();
		assertThat(process.waitFor(90, TimeUnit.SECONDS)).isTrue();
		return Files.readAllLines(output.toPath(), StandardCharsets.UTF_8);
	}

	private String png(String name, int width, int height, int bitsPerChannel) throws IOException {
		return Files.write(folder.resolve(name), TestImages.seeThroughPng(width, height, bitsPerChannel)).toString();
	}

	@Test
	void largeSeeThroughAndDeepPicturesFitIntoTheSmallHeap() throws Exception {
		List<String> files = List.of(png("a", 3000, 3000, 8), png("b", 3400, 2550, 8), png("c", 3600, 3600, 8),
				png("d", 5000, 5000, 8), png("e", 3500, 3500, 16), png("f", 5000, 5000, 16),
				Files.write(folder.resolve("g"), TestImages.file(
						new BufferedImage(3600, 3600, BufferedImage.TYPE_INT_RGB), "jpeg")).toString());

		assertThat(convertWithHeap("85m", files)).containsExactly("a converted", "b converted", "c converted",
				"d converted", "e converted", "f converted", "g converted");
	}

	@Test
	void runningOutOfMemoryIsSaidAsItIsAndTheNextPhotoWorks() throws Exception {
		assertThat(convertWithHeap("24m", List.of(png("big", 2400, 2400, 8), png("small", 100, 100, 8))))
			.containsExactly("big NO_MEMORY", "small converted");
	}
}
