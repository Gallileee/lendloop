package io.github.gallileee.lendloop.item;

import io.github.gallileee.lendloop.item.UnusablePhotoException.Reason;
import java.io.ByteArrayOutputStream;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Set;

// An uploaded JPEG or PNG reduced to what is needed to draw it, before any decoder sees it. The type
// comes from the content: the file name and the Content-Type are whatever the sender wrote.
//
// Everything optional is left out: camera data and GPS, colour profiles, comments, embedded
// previews, data after the end of the picture. That is also what decoders are most often attacked
// through (a compressed text chunk in a PNG can unpack to gigabytes).
//
// format is the ImageIO name; orientation is the EXIF value, 1 (upright) to 8; progressive says that
// the decoder has to hold the whole picture in memory at once.
record ImageFile(String format, byte[] bytes, int orientation, boolean progressive) {

	// A progressive JPEG is drawn in passes ("scans") over the whole picture, usually about ten. A few
	// bytes are enough for one, so a small file could otherwise keep the decoder busy for minutes.
	private static final int MAX_SCANS = 100;

	private static final byte[] PNG_SIGNATURE = { (byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n' };
	private static final Set<String> PNG_CHUNKS = Set.of("IHDR", "PLTE", "tRNS", "IDAT", "IEND");

	private static final byte[] EXIF = { 'E', 'x', 'i', 'f', 0, 0 };
	private static final byte[] JFIF = { 'J', 'F', 'I', 'F', 0 };
	private static final int ORIENTATION_TAG = 0x0112;

	static ImageFile parse(byte[] file) throws UnusablePhotoException {
		if (startsWith(file, 0, PNG_SIGNATURE)) {
			return png(file);
		}
		if (file.length > 3 && u8(file, 0) == 0xff && u8(file, 1) == 0xd8 && u8(file, 2) == 0xff) {
			return jpeg(file);
		}
		throw new UnusablePhotoException(Reason.NOT_JPEG_OR_PNG);
	}

	private static ImageFile png(byte[] file) throws UnusablePhotoException {
		ByteArrayOutputStream kept = new ByteArrayOutputStream(file.length);
		kept.writeBytes(PNG_SIGNATURE);
		int at = PNG_SIGNATURE.length;
		// Length, type, data, checksum.
		while (at + 12 <= file.length) {
			long end = at + 12L + (ByteBuffer.wrap(file, at, 4).getInt() & 0xffffffffL);
			if (end > file.length) {
				break;
			}
			String type = new String(file, at + 4, 4, StandardCharsets.ISO_8859_1);
			if (PNG_CHUNKS.contains(type)) {
				kept.write(file, at, (int) end - at);
			}
			if (type.equals("IEND")) {
				return new ImageFile("png", kept.toByteArray(), 1, false);
			}
			at = (int) end;
		}
		throw new UnusablePhotoException(Reason.UNREADABLE);
	}

	private static ImageFile jpeg(byte[] file) throws UnusablePhotoException {
		ByteArrayOutputStream kept = new ByteArrayOutputStream(file.length);
		int orientation = 1;
		boolean progressive = false;
		int scans = 0;
		int at = 0;
		while (true) {
			// Up to the next marker: picture data after a scan header, otherwise nothing.
			int marker = nextMarker(file, at);
			if (scans > 0) {
				kept.write(file, at, marker - at);
			}
			if (marker + 1 >= file.length) {
				// Cut off. With some of the picture there, the decoder shows what it can.
				if (scans == 0) {
					throw new UnusablePhotoException(Reason.UNREADABLE);
				}
				break;
			}
			int code = u8(file, marker + 1);
			at = marker + 2;
			if (code == 0xd9) {
				break;
			}
			if (code == 0xd8 || code == 0x01 || (code >= 0xd0 && code <= 0xd7)) {
				// Markers without data: start of image, restarts.
				kept.write(file, marker, 2);
				continue;
			}
			int end = at + 2 > file.length ? Integer.MAX_VALUE : at + (u8(file, at) << 8 | u8(file, at + 1));
			if (end > file.length || end < at + 2) {
				throw new UnusablePhotoException(Reason.UNREADABLE);
			}
			if (code == 0xda && ++scans > MAX_SCANS) {
				throw new UnusablePhotoException(Reason.UNREADABLE);
			}
			// Every frame type but the two that are decoded row by row.
			if (code >= 0xc2 && code <= 0xcf && code != 0xc4 && code != 0xcc) {
				progressive = true;
			}
			if (code == 0xe1 && startsWith(file, at + 2, EXIF)) {
				orientation = orientation(file, at + 2 + EXIF.length, end);
			}
			if (isNeeded(file, code, at + 2)) {
				kept.write(file, marker, end - marker);
			}
			at = end;
		}
		kept.write(0xff);
		kept.write(0xd9);
		return new ImageFile("jpeg", kept.toByteArray(), orientation, progressive);
	}

	// Of the application segments, only the two that say how the colours are stored; no comments.
	private static boolean isNeeded(byte[] file, int code, int data) {
		if (code == 0xe0) {
			return startsWith(file, data, JFIF);
		}
		return code == 0xee || !((code >= 0xe1 && code <= 0xef) || code == 0xfe);
	}

	// The position of the 0xff right before the next marker code, or the end of the file. A 0xff
	// followed by 0 is picture data, and markers may be padded with more 0xff.
	private static int nextMarker(byte[] file, int from) {
		for (int i = from; i + 1 < file.length; i++) {
			if (u8(file, i) == 0xff && u8(file, i + 1) != 0 && u8(file, i + 1) != 0xff) {
				return i;
			}
		}
		return file.length;
	}

	// Phones save the picture as the sensor saw it and note here which way is up. Anything odd in the
	// EXIF block means upright: a wrong turn is no reason to refuse a photo.
	private static int orientation(byte[] file, int from, int to) {
		try {
			ByteBuffer tiff = ByteBuffer.wrap(file, from, to - from).slice();
			tiff.order(tiff.getShort(0) == 0x4949 ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN);
			int directory = tiff.getInt(4);
			int entries = tiff.getShort(directory) & 0xffff;
			for (int i = 0; i < entries; i++) {
				int entry = directory + 2 + i * 12;
				if ((tiff.getShort(entry) & 0xffff) == ORIENTATION_TAG) {
					int value = tiff.getShort(entry + 8);
					return value >= 1 && value <= 8 ? value : 1;
				}
			}
		}
		catch (IndexOutOfBoundsException | BufferUnderflowException e) {
			// not a usable EXIF block
		}
		return 1;
	}

	private static boolean startsWith(byte[] file, int from, byte[] expected) {
		return from + expected.length <= file.length
				&& Arrays.equals(file, from, from + expected.length, expected, 0, expected.length);
	}

	private static int u8(byte[] file, int at) {
		return file[at] & 0xff;
	}
}
