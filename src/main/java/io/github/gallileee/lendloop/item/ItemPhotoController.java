package io.github.gallileee.lendloop.item;

import io.github.gallileee.lendloop.security.AppUserDetails;
import java.time.Duration;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

// Photos of items, for the people who may see the item; everyone else gets the same 404 as for an
// item that doesn't exist. (X-Content-Type-Options: nosniff comes from Spring Security.)
@Controller
class ItemPhotoController {

	// Private: only the viewer's own browser may keep it, no proxy. The address changes with the
	// photo, so a kept copy is never outdated; a day bounds how long one outlives its permission.
	private static final CacheControl CACHE = CacheControl.maxAge(Duration.ofDays(1)).cachePrivate();

	private final ItemPhotoRepository photos;

	ItemPhotoController(ItemPhotoRepository photos) {
		this.photos = photos;
	}

	@GetMapping("/items/{id}/photo/{version}")
	ResponseEntity<byte[]> picture(@AuthenticationPrincipal AppUserDetails me, @PathVariable Long id,
			@PathVariable String version) {
		return jpeg(id, photos.findPicture(id, version, me.id()));
	}

	@GetMapping("/items/{id}/thumbnail/{version}")
	ResponseEntity<byte[]> thumbnail(@AuthenticationPrincipal AppUserDetails me, @PathVariable Long id,
			@PathVariable String version) {
		return jpeg(id, photos.findThumbnail(id, version, me.id()));
	}

	private static ResponseEntity<byte[]> jpeg(Long id, List<byte[]> found) {
		if (found.isEmpty()) {
			throw new ItemNotFoundException(id);
		}
		return ResponseEntity.ok().contentType(MediaType.IMAGE_JPEG).cacheControl(CACHE).body(found.get(0));
	}
}
