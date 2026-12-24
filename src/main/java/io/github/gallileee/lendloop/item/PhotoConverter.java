package io.github.gallileee.lendloop.item;

import io.github.gallileee.lendloop.item.UnusablePhotoException.Reason;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.awt.image.DataBuffer;
import java.awt.image.SampleModel;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.InputStreamSource;
import org.springframework.stereotype.Component;

// Turns an uploaded file into two new JPEGs, a picture and a thumbnail. Only pixels get from the
// upload into them, so whatever else the file carried (where it was taken, something hidden) is gone.
//
// JPEG and PNG, because that is what the JDK can decode; WebP and HEIC would need another library.
@Component
public class PhotoConverter {

	public static final int MAX_BYTES = 10 * 1024 * 1024;

	// The size is read from the header, before any pixel. 25 million fits a 24-megapixel phone
	// photo; the side limit is for a picture that is one row high and millions of pixels wide.
	static final long MAX_PIXELS = 25_000_000;
	static final int MAX_SIDE = 12_000;

	// Progressive JPEGs can't be read row by row: the decoder keeps up to 6 bytes for every pixel,
	// outside the Java heap. Cameras and phones don't save photos this way.
	static final long MAX_PROGRESSIVE_PIXELS = 10_000_000;

	static final int PICTURE_SIDE = 1200;
	static final int THUMBNAIL_SIDE = 320;

	// Larger pictures are read with rows and columns skipped, so 25 megapixels never sit in memory. In
	// bytes, because see-through and 16-bit pictures need more for each pixel. Scaling a see-through
	// picture takes as much again.
	private static final long MAX_DECODED_BYTES = 20_000_000;

	// Far above a usual photo of this size. Only noise gets here, and it is compressed harder.
	static final int MAX_STORED_BYTES = 500_000;

	// One at a time: decoding needs tens of megabytes, and the free host has 512 MB for everything.
	// The file itself is read inside too, so waiting uploads stay on disk.
	private final Semaphore decoding = new Semaphore(1);

	public ConvertedPhoto convert(byte[] upload) throws UnusablePhotoException {
		return convert(new ByteArrayResource(upload), upload.length);
	}

	public ConvertedPhoto convert(InputStreamSource upload, long size) throws UnusablePhotoException {
		if (size > MAX_BYTES) {
			throw new UnusablePhotoException(Reason.TOO_MANY_BYTES);
		}
		if (!startDecoding()) {
			throw new UnusablePhotoException(Reason.BUSY);
		}
		try {
			ImageFile file = ImageFile.parse(read(upload));
			BufferedImage picture = turn(shrink(decode(file), PICTURE_SIDE), file.orientation());
			return new ConvertedPhoto(jpeg(picture), jpeg(shrink(picture, THUMBNAIL_SIDE)));
		}
		catch (IOException | RuntimeException e) {
			// The JDK's readers answer a damaged file with nearly any exception.
			throw new UnusablePhotoException(ranOutOfMemory(e) ? Reason.NO_MEMORY : Reason.UNREADABLE);
		}
		catch (OutOfMemoryError e) {
			// Asked for one large array too many; everything this photo took is free again after this.
			throw new UnusablePhotoException(Reason.NO_MEMORY);
		}
		finally {
			decoding.release();
		}
	}

	// In small pieces: FileInputStream.readAllBytes asks for the whole file at once, and the JVM then
	// takes a buffer of that size outside the heap, which isn't given back to the system.
	private static byte[] read(InputStreamSource upload) throws IOException {
		ByteArrayOutputStream file = new ByteArrayOutputStream();
		try (InputStream in = upload.getInputStream()) {
			byte[] piece = new byte[16 * 1024];
			for (int length = in.read(piece); length >= 0; length = in.read(piece)) {
				file.write(piece, 0, length);
			}
		}
		return file.toByteArray();
	}

	private boolean startDecoding() {
		try {
			return decoding.tryAcquire(20, TimeUnit.SECONDS);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return false;
		}
	}

	// The readers wrap it in an exception of their own sometimes.
	private static boolean ranOutOfMemory(Throwable e) {
		for (Throwable cause = e; cause != null; cause = cause.getCause()) {
			if (cause instanceof OutOfMemoryError) {
				return true;
			}
		}
		return false;
	}

	private static BufferedImage decode(ImageFile file) throws IOException, UnusablePhotoException {
		ImageReader reader = ImageIO.getImageReadersByFormatName(file.format()).next();
		try (MemoryCacheImageInputStream in = new MemoryCacheImageInputStream(new ByteArrayInputStream(file.bytes()))) {
			reader.setInput(in, true, true);
			int width = reader.getWidth(0);
			int height = reader.getHeight(0);
			if ((long) width * height > MAX_PIXELS || Math.max(width, height) > MAX_SIDE) {
				throw new UnusablePhotoException(Reason.TOO_MANY_PIXELS);
			}
			if (file.progressive() && (long) width * height > MAX_PROGRESSIVE_PIXELS) {
				throw new UnusablePhotoException(Reason.TOO_MANY_PIXELS_AT_ONCE);
			}
			int step = step((long) width * height * bytesPerPixel(reader));
			ImageReadParam param = reader.getDefaultReadParam();
			// A step larger than the short side would leave nothing of it.
			param.setSourceSubsampling(Math.min(step, width), Math.min(step, height), 0, 0);
			return reader.read(0, param);
		}
		finally {
			reader.dispose();
		}
	}

	// Never less than an int, the size of a pixel while it is scaled.
	private static int bytesPerPixel(ImageReader reader) throws IOException {
		SampleModel pixels = reader.getImageTypes(0).next().getSampleModel();
		return Math.max(4, pixels.getNumBands() * DataBuffer.getDataTypeSize(pixels.getDataType()) / 8);
	}

	// 2 reads every second row and column, 3 every third.
	private static int step(long bytes) {
		int step = 1;
		while (bytes / ((long) step * step) > MAX_DECODED_BYTES) {
			step++;
		}
		return step;
	}

	// Scaled so that the longer side is at most maxSide, on white where the original is see-through.
	// Never enlarged. Halved step by step, because one big bilinear step would skip pixels.
	private static BufferedImage shrink(BufferedImage image, int maxSide) {
		Rectangle target = fit(image.getWidth(), image.getHeight(), maxSide);
		BufferedImage current = image;
		do {
			int width = Math.max(target.width, (current.getWidth() + 1) / 2);
			int height = Math.max(target.height, (current.getHeight() + 1) / 2);
			BufferedImage next = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
			Graphics2D graphics = next.createGraphics();
			graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
			graphics.drawImage(current, 0, 0, width, height, Color.WHITE, null);
			graphics.dispose();
			current = next;
		}
		while (current.getWidth() > target.width || current.getHeight() > target.height);
		return current;
	}

	private static Rectangle fit(int width, int height, int maxSide) {
		double scale = Math.min(1, (double) maxSide / Math.max(width, height));
		return new Rectangle(Math.max(1, (int) Math.round(width * scale)), Math.max(1, (int) Math.round(height * scale)));
	}

	// Puts the picture the way up its EXIF orientation says.
	private static BufferedImage turn(BufferedImage image, int orientation) {
		if (orientation == 1) {
			return image;
		}
		int w = image.getWidth();
		int h = image.getHeight();
		boolean sideways = orientation >= 5;
		BufferedImage turned = new BufferedImage(sideways ? h : w, sideways ? w : h, BufferedImage.TYPE_INT_RGB);
		for (int y = 0; y < turned.getHeight(); y++) {
			for (int x = 0; x < turned.getWidth(); x++) {
				turned.setRGB(x, y, switch (orientation) {
					case 2 -> image.getRGB(w - 1 - x, y);
					case 3 -> image.getRGB(w - 1 - x, h - 1 - y);
					case 4 -> image.getRGB(x, h - 1 - y);
					case 5 -> image.getRGB(y, x);
					case 6 -> image.getRGB(y, h - 1 - x);
					case 7 -> image.getRGB(w - 1 - y, h - 1 - x);
					default -> image.getRGB(w - 1 - y, x);
				});
			}
		}
		return turned;
	}

	private static byte[] jpeg(BufferedImage image) throws IOException {
		byte[] encoded = jpeg(image, 0.82f);
		for (float quality = 0.6f; encoded.length > MAX_STORED_BYTES && quality > 0; quality -= 0.2f) {
			encoded = jpeg(image, quality);
		}
		return encoded;
	}

	private static byte[] jpeg(BufferedImage image, float quality) throws IOException {
		ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (MemoryCacheImageOutputStream out = new MemoryCacheImageOutputStream(bytes)) {
			writer.setOutput(out);
			ImageWriteParam param = writer.getDefaultWriteParam();
			param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
			param.setCompressionQuality(quality);
			writer.write(null, new IIOImage(image, null, null), param);
		}
		finally {
			writer.dispose();
		}
		return bytes.toByteArray();
	}
}
