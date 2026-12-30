# Lendloop as one container: build the jar with Maven, run it on a JRE as a non-root user.
# The prod profile is on, so the container refuses to start without its settings (docs/DEPLOY.md).
#
# Maven comes with the image, not from mvnw: that downloaded it on every build, and a failed
# download failed the build. The same version as .mvn/wrapper/maven-wrapper.properties; the digest
# keeps the tag from changing under us. Dependabot proposes updates (update the wrapper with it).
#
# Both stages use the same Java LTS release, 25. The code itself is compiled for Java 17 (pom.xml).
FROM maven:3.10.2-eclipse-temurin-25@sha256:25a72c8162e96dc6ed3a4e73abc5487bdf23860a57a0b5917f63ba6b8ff8eea2 AS build
WORKDIR /src
COPY pom.xml ./
COPY src src
RUN mvn -B -q -DskipTests package && cp target/lendloop-*.jar /src/app.jar \
	&& java -Djarmode=tools -jar app.jar extract --destination /out

FROM eclipse-temurin:25-jre@sha256:daac5882d913911e9e6a8636545b89fa774963a97a2f18f57825d288246ff15a
RUN useradd --system --uid 10001 --no-create-home app
WORKDIR /app
# Unpacked: the AOT cache below doesn't look into jars inside a jar.
COPY --from=build /out ./
# The heap gets a third of the memory: the JVM itself needs about 250 MB next to it, and with a larger
# heap the kernel can kill the container on a 512 MB host. MALLOC_ARENA_MAX keeps the image decoder's
# memory in two pools, not one per request thread.
ENV SPRING_PROFILES_ACTIVE=prod \
    PORT=8080 \
    JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=33 -XX:+UseSerialGC -XX:TieredStopAtLevel=1" \
    MALLOC_ARENA_MAX=2
# One start while the image is built (the demo needs no database) writes down the classes it loaded and linked, and
# every later start reads them from there. On a free host with a tenth of a processor that is minutes less.
# The garbage collector is named because the cache fits only the one it was made with, and Java picks by machine.
# Without AOTClassLinking: with it the cache also holds objects, and where the heap is too small for them (512 MB
# hosts) Java doesn't go on without the cache, it exits.
RUN SPRING_PROFILES_ACTIVE=demo java -XX:-AOTClassLinking -XX:AOTCacheOutput=app.aot -Dspring.context.exit=onRefresh -jar app.jar > /dev/null \
	&& test -s app.aot
USER app
EXPOSE 8080
ENTRYPOINT ["java", "-XX:AOTCache=/app/app.aot", "-jar", "/app/app.jar"]
