package io.github.gallileee.lendloop.demo;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.Polygon;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.function.Consumer;
import javax.imageio.ImageIO;

// Pictures for some of the demo's things, drawn here so that the repository needs no image files
// and nobody's photos. As PNG files, because they go through the same conversion as an upload.
final class DemoPhotos {

	private static final int WIDTH = 960;
	private static final int HEIGHT = 720;

	private DemoPhotos() {
	}

	static byte[] tent() {
		return draw(0x9cc7e0, 0xe4eee0, g -> {
			fill(g, 0x5d8a57, 0, 500, WIDTH, 500, WIDTH, HEIGHT, 0, HEIGHT);
			fill(g, 0x3f6b46, 0, 500, 0, 380, 90, 260, 200, 500);
			fill(g, 0x47764d, 760, 500, 870, 230, WIDTH, 420, WIDTH, 500);
			fill(g, 0xc9622d, 480, 190, 770, 590, 190, 590);
			fill(g, 0xe58a45, 480, 190, 860, 540, 770, 590);
			fill(g, 0x51281a, 480, 300, 570, 590, 390, 590);
			line(g, 0xf3e6cf, 5, 480, 190, 100, 610);
			line(g, 0xf3e6cf, 5, 480, 190, 900, 590);
		});
	}

	static byte[] drill() {
		return draw(0xd9b98c, 0xb98d5b, g -> {
			line(g, 0xa87c4c, 4, 0, 250, WIDTH, 230);
			line(g, 0xa87c4c, 4, 0, 500, WIDTH, 520);
			fill(g, 0x2b2f33, 430, 380, 560, 380, 520, 590, 390, 590);
			fill(g, 0x1f6f78, 380, 230, 700, 230, 720, 300, 690, 390, 380, 390, 350, 310);
			fill(g, 0x2b2f33, 340, 580, 570, 580, 570, 660, 340, 660);
			fill(g, 0x3b4147, 280, 265, 365, 245, 365, 375, 280, 355);
			fill(g, 0xb8bec4, 90, 304, 280, 296, 280, 324, 90, 316);
			fill(g, 0xd8542f, 420, 400, 450, 400, 440, 450, 410, 450);
			fill(g, 0x17555c, 600, 255, 680, 255, 690, 300, 670, 360, 600, 360);
		});
	}

	// A board of six-sided fields, like many games have.
	static byte[] boardGame() {
		return draw(0x3f7fa6, 0x2e668a, g -> {
			int[] colours = { 0xd9a441, 0x5f9a4e, 0xb5583a, 0x8fbf5a, 0x8b8f94, 0xe0c36a, 0x4c7f47 };
			int field = 0;
			for (int row = -2; row <= 2; row++) {
				int inRow = 5 - Math.abs(row);
				for (int i = 0; i < inRow; i++) {
					int x = WIDTH / 2 + (int) ((i - (inRow - 1) / 2.0) * 134);
					int y = HEIGHT / 2 + row * 116;
					hexagon(g, 0xeadcb6, x, y, 76);
					hexagon(g, colours[field++ * 3 % colours.length], x, y, 68);
				}
			}
			for (int[] house : new int[][] { { 413, 206 }, { 547, 438 }, { 279, 438 } }) {
				int x = house[0];
				int y = house[1];
				fill(g, 0xf5f1e6, x - 20, y + 20, x - 20, y - 6, x, y - 26, x + 20, y - 6, x + 20, y + 20);
			}
		});
	}

	static byte[] waffles() {
		return draw(0xe9e4da, 0xcfc6b6, g -> {
			oval(g, 0xb9ae9c, 160, 80, 660, 600);
			oval(g, 0xffffff, 150, 60, 660, 600);
			oval(g, 0xeef0f1, 210, 115, 540, 490);
			oval(g, 0xa9662a, 270, 160, 420, 400);
			oval(g, 0xd99a4a, 280, 160, 400, 380);
			g.setClip(new Ellipse2D.Float(280, 160, 400, 380));
			for (int at = 0; at < 420; at += 66) {
				line(g, 0xb57530, 16, 290 + at, 140, 290 + at, 560);
				line(g, 0xb57530, 16, 260, 180 + at, 700, 180 + at);
			}
			g.setClip(null);
			fill(g, 0xf7e7a1, 440, 300, 520, 285, 535, 360, 455, 375);
		});
	}

	private static byte[] draw(int top, int bottom, Consumer<Graphics2D> scene) {
		BufferedImage image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
		Graphics2D graphics = image.createGraphics();
		graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
		graphics.setPaint(new GradientPaint(0, 0, new Color(top), 0, HEIGHT, new Color(bottom)));
		graphics.fillRect(0, 0, WIDTH, HEIGHT);
		scene.accept(graphics);
		graphics.dispose();
		ByteArrayOutputStream file = new ByteArrayOutputStream();
		try {
			ImageIO.write(image, "png", file);
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		return file.toByteArray();
	}

	// points: x1, y1, x2, y2, …
	private static void fill(Graphics2D graphics, int colour, int... points) {
		Polygon polygon = new Polygon();
		for (int i = 0; i < points.length; i += 2) {
			polygon.addPoint(points[i], points[i + 1]);
		}
		graphics.setColor(new Color(colour));
		graphics.fillPolygon(polygon);
	}

	private static void hexagon(Graphics2D graphics, int colour, int x, int y, int radius) {
		int[] points = new int[12];
		for (int i = 0; i < 6; i++) {
			double angle = Math.PI / 6 + i * Math.PI / 3;
			points[2 * i] = x + (int) Math.round(radius * Math.cos(angle));
			points[2 * i + 1] = y + (int) Math.round(radius * Math.sin(angle));
		}
		fill(graphics, colour, points);
	}

	private static void line(Graphics2D graphics, int colour, int width, int x1, int y1, int x2, int y2) {
		graphics.setColor(new Color(colour));
		graphics.setStroke(new BasicStroke(width, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
		graphics.drawLine(x1, y1, x2, y2);
	}

	private static void oval(Graphics2D graphics, int colour, int x, int y, int width, int height) {
		graphics.setColor(new Color(colour));
		graphics.fillOval(x, y, width, height);
	}
}
