package io.github.gallileee.lendloop.item;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import javax.imageio.ImageIO;

// Image files for the photo tests, good and hostile ones.
final class TestImages {

	private TestImages() {
	}

	// Red on the left half, blue on the right.
	static BufferedImage redBlue(int width, int height) {
		BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
		Graphics2D graphics = image.createGraphics();
		graphics.setColor(Color.RED);
		graphics.fillRect(0, 0, width, height);
		graphics.setColor(Color.BLUE);
		graphics.fillRect(width / 2, 0, width - width / 2, height);
		graphics.dispose();
		return image;
	}

	static byte[] file(BufferedImage image, String format) {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		try {
			if (!ImageIO.write(image, format, out)) {
				throw new IllegalArgumentException(format);
			}
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		return out.toByteArray();
	}

	static BufferedImage read(byte[] file) {
		try {
			return ImageIO.read(new ByteArrayInputStream(file));
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	// The JPEG with one more segment right after its start marker.
	static byte[] withSegment(byte[] jpeg, int marker, byte[] data) {
		ByteBuffer out = ByteBuffer.allocate(jpeg.length + data.length + 4);
		out.put(jpeg, 0, 2).put((byte) 0xff).put((byte) marker).putShort((short) (data.length + 2)).put(data);
		return out.put(jpeg, 2, jpeg.length - 2).array();
	}

	// An EXIF block with the orientation and a text that stands for the GPS position.
	static byte[] exif(int orientation, String secret) {
		ByteBuffer out = ByteBuffer.allocate(6 + 8 + 2 + 12 + 4 + secret.length());
		out.put("Exif\0\0".getBytes(StandardCharsets.ISO_8859_1));
		out.put((byte) 'M').put((byte) 'M').putShort((short) 42).putInt(8);
		out.putShort((short) 1).putShort((short) 0x0112).putShort((short) 3).putInt(1);
		out.putShort((short) orientation).putShort((short) 0).putInt(0);
		return out.put(secret.getBytes(StandardCharsets.ISO_8859_1)).array();
	}

	// A valid header that promises this size, with next to no data behind it.
	static byte[] pngBomb(int width, int height) {
		byte[] header = ByteBuffer.allocate(13).putInt(width).putInt(height).put(new byte[] { 8, 2, 0, 0, 0 }).array();
		return png(chunk("IHDR", header), chunk("IDAT", deflated(new byte[1000])), chunk("IEND", new byte[0]));
	}

	// Half see-through, written without holding the pixels in memory.
	static byte[] seeThroughPng(int width, int height, int bitsPerChannel) throws IOException {
		byte[] header = ByteBuffer.allocate(13).putInt(width).putInt(height)
			.put(new byte[] { (byte) bitsPerChannel, 6, 0, 0, 0 }).array();
		byte[] row = new byte[1 + width * bitsPerChannel / 2];
		Arrays.fill(row, 1, row.length, (byte) 0x40);
		ByteArrayOutputStream data = new ByteArrayOutputStream();
		try (DeflaterOutputStream deflater = new DeflaterOutputStream(data)) {
			for (int y = 0; y < height; y++) {
				deflater.write(row);
			}
		}
		return png(chunk("IHDR", header), chunk("IDAT", data.toByteArray()), chunk("IEND", new byte[0]));
	}

	static byte[] png(byte[]... chunks) {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		out.writeBytes(new byte[] { (byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n' });
		for (byte[] chunk : chunks) {
			out.writeBytes(chunk);
		}
		return out.toByteArray();
	}

	static byte[] chunk(String type, byte[] data) {
		byte[] typed = (type + new String(data, StandardCharsets.ISO_8859_1)).getBytes(StandardCharsets.ISO_8859_1);
		CRC32 crc = new CRC32();
		crc.update(typed);
		return ByteBuffer.allocate(data.length + 12).putInt(data.length).put(typed).putInt((int) crc.getValue()).array();
	}

	static byte[] deflated(byte[] data) {
		Deflater deflater = new Deflater(9);
		deflater.setInput(data);
		deflater.finish();
		byte[] out = new byte[data.length + 100];
		return Arrays.copyOf(out, deflater.deflate(out));
	}
}
