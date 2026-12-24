package io.github.gallileee.lendloop.item;

// What PhotoConverter makes of an upload: two JPEGs without any metadata.
public record ConvertedPhoto(byte[] picture, byte[] thumbnail) {
}
