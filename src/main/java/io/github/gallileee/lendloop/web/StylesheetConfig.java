package io.github.gallileee.lendloop.web;

import java.time.Duration;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.CacheControl;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.resource.VersionResourceResolver;

// The stylesheet's address holds a hash of its content (/css/app-<hash>.css, see fragments.html), so
// a browser downloads it once and a changed one gets a new address. Without this Spring Security
// sends no-store for it too, and every page downloads it again. Pages and photos aren't affected.
@Configuration
public class StylesheetConfig implements WebMvcConfigurer {

	@Override
	public void addResourceHandlers(ResourceHandlerRegistry registry) {
		VersionResourceResolver byContent = new VersionResourceResolver().addContentVersionStrategy("/**");
		// Gives pages the address with the hash. Asked for without it, the file isn't kept.
		registry.addResourceHandler("/css/**")
			.addResourceLocations("classpath:/static/css/")
			.resourceChain(true)
			.addResolver(byContent);
		registry.addResourceHandler("/css/app-*.css")
			.addResourceLocations("classpath:/static/css/")
			.setCacheControl(CacheControl.maxAge(Duration.ofDays(365)).cachePublic().immutable())
			.resourceChain(true)
			.addResolver(byContent);
	}
}
