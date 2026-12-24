package io.github.gallileee.lendloop.item;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeout;

import io.github.gallileee.lendloop.item.UnusablePhotoException.Reason;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.Random;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class PhotoConverterTest {

	private static final String SECRET = "50.4372N 15.3516E";

	private final PhotoConverter converter = new PhotoConverter();

	private void assertRefused(byte[] file, Reason reason) {
		assertThatThrownBy(() -> converter.convert(file))
			.isInstanceOfSatisfying(UnusablePhotoException.class, e -> assertThat(e.getReason()).isEqualTo(reason));
	}

	private static boolean isRed(BufferedImage image, double x, double y) {
		Color colour = colour(image, x, y);
		return colour.getRed() > 200 && colour.getBlue() < 60;
	}

	private static boolean isBlue(BufferedImage image, double x, double y) {
		Color colour = colour(image, x, y);
		return colour.getBlue() > 200 && colour.getRed() < 60;
	}

	private static Color colour(BufferedImage image, double x, double y) {
		return new Color(image.getRGB((int) (x * image.getWidth()), (int) (y * image.getHeight())));
	}

	@ParameterizedTest
	@ValueSource(strings = { "jpeg", "png" })
	void aLargePhotoIsScaledDownAndKeepsItsShape(String format) throws Exception {
		ConvertedPhoto photo = converter.convert(TestImages.file(TestImages.redBlue(4000, 3000), format));

		BufferedImage picture = TestImages.read(photo.picture());
		assertThat(picture.getWidth()).isEqualTo(1200);
		assertThat(picture.getHeight()).isEqualTo(900);
		assertThat(isRed(picture, 0.25, 0.5)).isTrue();
		assertThat(isBlue(picture, 0.75, 0.5)).isTrue();
		BufferedImage thumbnail = TestImages.read(photo.thumbnail());
		assertThat(thumbnail.getWidth()).isEqualTo(320);
		assertThat(thumbnail.getHeight()).isEqualTo(240);
	}

	@Test
	void aSmallPhotoIsNotEnlarged() throws Exception {
		BufferedImage picture = TestImages.read(converter.convert(TestImages.file(TestImages.redBlue(40, 1), "png")).picture());
		assertThat(picture.getWidth()).isEqualTo(40);
		assertThat(picture.getHeight()).isEqualTo(1);
	}

	@Test
	void seeThroughPartsBecomeWhite() throws Exception {
		byte[] clear = TestImages.file(new BufferedImage(20, 20, BufferedImage.TYPE_INT_ARGB), "png");
		assertThat(colour(TestImages.read(converter.convert(clear).picture()), 0.5, 0.5)).isEqualTo(Color.WHITE);
	}

	// Where the red half (left in the file) has to end up.
	@ParameterizedTest
	@CsvSource({ "1, 300, 200, 0.2, 0.5", "2, 300, 200, 0.8, 0.5", "3, 300, 200, 0.8, 0.5", "4, 300, 200, 0.2, 0.5",
			"5, 200, 300, 0.5, 0.2", "6, 200, 300, 0.5, 0.2", "7, 200, 300, 0.5, 0.8", "8, 200, 300, 0.5, 0.8",
			"9, 300, 200, 0.2, 0.5" })
	void theOrientationFromTheCameraIsApplied(int orientation, int width, int height, double x, double y)
			throws Exception {
		byte[] jpeg = TestImages.file(TestImages.redBlue(300, 200), "jpeg");
		BufferedImage picture = TestImages.read(
				converter.convert(TestImages.withSegment(jpeg, 0xe1, TestImages.exif(orientation, SECRET))).picture());

		assertThat(picture.getWidth()).isEqualTo(width);
		assertThat(picture.getHeight()).isEqualTo(height);
		assertThat(isRed(picture, x, y)).isTrue();
		assertThat(isBlue(picture, 1 - x, 1 - y)).isTrue();
	}

	// The two halves look the same turned either way up, so this checks a corner.
	@Test
	void aPhotoTakenWithThePhoneUprightIsTurnedClockwise() throws Exception {
		BufferedImage image = new BufferedImage(200, 200, BufferedImage.TYPE_INT_RGB);
		for (int i = 0; i < 100 * 100; i++) {
			image.setRGB(i % 100, 100 + i / 100, Color.RED.getRGB());
		}
		byte[] jpeg = TestImages.withSegment(TestImages.file(image, "jpeg"), 0xe1, TestImages.exif(6, SECRET));

		// Bottom left in the file, top left on the screen.
		assertThat(isRed(TestImages.read(converter.convert(jpeg).picture()), 0.2, 0.2)).isTrue();
	}

	@Test
	void nothingButThePixelsIsKept() throws Exception {
		byte[] secret = SECRET.getBytes(StandardCharsets.ISO_8859_1);
		byte[] jpeg = TestImages.file(TestImages.redBlue(300, 200), "jpeg");
		jpeg = TestImages.withSegment(jpeg, 0xfe, secret);
		jpeg = TestImages.withSegment(jpeg, 0xe1, TestImages.exif(1, SECRET));
		byte[] withTail = Arrays.copyOf(jpeg, jpeg.length + secret.length);
		System.arraycopy(secret, 0, withTail, jpeg.length, secret.length);
		assertThat(text(withTail)).contains(SECRET);

		ConvertedPhoto photo = converter.convert(withTail);

		for (byte[] stored : new byte[][] { photo.picture(), photo.thumbnail() }) {
			assertThat(text(stored)).doesNotContain(SECRET, "Exif", "GPS");
		}
		assertThat(text(ImageFile.parse(withTail).bytes())).as("what the decoder gets").doesNotContain(SECRET);
	}

	private static String text(byte[] file) {
		return new String(file, StandardCharsets.ISO_8859_1);
	}

	@Test
	void otherFilesAreRefusedWhateverTheyClaimToBe() throws Exception {
		assertRefused(new byte[0], Reason.NOT_JPEG_OR_PNG);
		assertRefused("<svg xmlns='http://www.w3.org/2000/svg' onload='alert(1)'/>".getBytes(), Reason.NOT_JPEG_OR_PNG);
		assertRefused("<html><script>alert(1)</script>".getBytes(), Reason.NOT_JPEG_OR_PNG);
		assertRefused("RIFF\0\0\0\0WEBPVP8 ".getBytes(), Reason.NOT_JPEG_OR_PNG);
		// The JDK could read these two, but nobody photographs in them.
		assertRefused(TestImages.file(TestImages.redBlue(10, 10), "gif"), Reason.NOT_JPEG_OR_PNG);
		assertRefused(TestImages.file(TestImages.redBlue(10, 10), "bmp"), Reason.NOT_JPEG_OR_PNG);
	}

	@Test
	void damagedFilesAreRefusedAndNeverAnythingElse() {
		assertRefused(new byte[] { (byte) 0xff, (byte) 0xd8, (byte) 0xff }, Reason.NOT_JPEG_OR_PNG);
		assertRefused(new byte[] { (byte) 0xff, (byte) 0xd8, (byte) 0xff, (byte) 0xe0 }, Reason.UNREADABLE);
		Random random = new Random(1);
		for (String format : new String[] { "jpeg", "png" }) {
			byte[] good = TestImages.file(TestImages.redBlue(60, 40), format);
			for (int i = 0; i < 1500; i++) {
				byte[] bad = i % 3 == 0 ? Arrays.copyOf(good, random.nextInt(good.length)) : good.clone();
				for (int change = 0; change < 1 + i % 5 && bad.length > 0; change++) {
					bad[random.nextInt(bad.length)] = (byte) random.nextInt(256);
				}
				try {
					converter.convert(bad);
				}
				catch (UnusablePhotoException expected) {
					// the only exception there may be
				}
			}
		}
	}

	@Test
	void theLimitsHoldBeforeAnyPixelIsDecoded() {
		assertRefused(new byte[PhotoConverter.MAX_BYTES + 1], Reason.TOO_MANY_BYTES);
		assertRefused(TestImages.pngBomb(30_000, 30_000), Reason.TOO_MANY_PIXELS);
		assertRefused(TestImages.pngBomb(Integer.MAX_VALUE, Integer.MAX_VALUE), Reason.TOO_MANY_PIXELS);
		assertRefused(TestImages.pngBomb(PhotoConverter.MAX_SIDE + 1, 1), Reason.TOO_MANY_PIXELS);
		// The same in a JPEG: 61,680 x 61,680 written into the frame header.
		byte[] jpeg = TestImages.file(TestImages.redBlue(16, 16), "jpeg");
		int frame = text(jpeg).indexOf("\u00ff\u00c0");
		Arrays.fill(jpeg, frame + 5, frame + 9, (byte) 0xf0);
		assertRefused(jpeg, Reason.TOO_MANY_PIXELS);
	}

	@Test
	void aCompressedTextInAPngIsNeverUnpacked() throws Exception {
		byte[] text = TestImages.deflated(new byte[50_000_000]);
		byte[] good = TestImages.file(TestImages.redBlue(10, 10), "png");
		byte[] header = Arrays.copyOfRange(good, 8, 33);
		byte[] rest = Arrays.copyOfRange(good, 33, good.length);
		byte[] file = TestImages.png(header, TestImages.chunk("zTXt", ("a\0\0" + text(text)).getBytes(StandardCharsets.ISO_8859_1)), rest);

		assertThat(ImageFile.parse(file).bytes()).isEqualTo(good);
		assertThat(TestImages.read(converter.convert(file).picture()).getWidth()).isEqualTo(10);
	}

	// Each repeated scan makes the decoder go over the whole picture again.
	@Test
	void aProgressiveJpegWorksButNotWithEndlessScans() throws Exception {
		byte[] progressive = progressive(TestImages.redBlue(300, 200));
		assertThat(isRed(TestImages.read(converter.convert(progressive).picture()), 0.2, 0.5)).isTrue();

		int lastScan = text(progressive).lastIndexOf("\u00ff\u00da");
		byte[] scan = Arrays.copyOfRange(progressive, lastScan, progressive.length - 2);
		ByteArrayOutputStream many = new ByteArrayOutputStream();
		many.write(progressive, 0, progressive.length - 2);
		for (int i = 0; i < 5000; i++) {
			many.writeBytes(scan);
		}
		many.write(0xff);
		many.write(0xd9);
		assertThat(many.size()).isLessThan(PhotoConverter.MAX_BYTES);
		assertTimeout(Duration.ofSeconds(2),
				() -> assertRefused(many.toByteArray(), Reason.UNREADABLE));
	}

	@Test
	void aProgressiveJpegHasALowerPixelLimit() throws Exception {
		assertRefused(progressive(new BufferedImage(4000, 2501, BufferedImage.TYPE_INT_RGB)),
				Reason.TOO_MANY_PIXELS_AT_ONCE);
		converter.convert(TestImages.file(new BufferedImage(4000, 2501, BufferedImage.TYPE_INT_RGB), "jpeg"));
	}

	private static byte[] progressive(BufferedImage image) throws IOException {
		ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		try (MemoryCacheImageOutputStream stream = new MemoryCacheImageOutputStream(out)) {
			writer.setOutput(stream);
			ImageWriteParam param = writer.getDefaultWriteParam();
			param.setProgressiveMode(ImageWriteParam.MODE_DEFAULT);
			writer.write(null, new IIOImage(image, null, null), param);
		}
		writer.dispose();
		return out.toByteArray();
	}

	@Test
	void noiseStaysUnderTheStorageLimit() throws Exception {
		BufferedImage noise = new BufferedImage(1200, 1200, BufferedImage.TYPE_INT_RGB);
		Random random = new Random(1);
		for (int i = 0; i < 1200 * 1200; i++) {
			noise.setRGB(i % 1200, i / 1200, random.nextInt());
		}
		assertThat(converter.convert(TestImages.file(noise, "png")).picture().length)
			.isLessThanOrEqualTo(PhotoConverter.MAX_STORED_BYTES);
	}
}
