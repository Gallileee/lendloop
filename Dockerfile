# Lendloop as one container: build the jar with Maven, run it on a JRE as a non-root user.
# The prod profile is on, so the container refuses to start without its settings (docs/DEPLOY.md).
#
# Maven comes with the image, not from mvnw: that downloaded it on every build, and a failed
# download failed the build. The same version as .mvn/wrapper/maven-wrapper.properties; the digest
# keeps the tag from changing under us. Dependabot proposes updates (update the wrapper with it).
FROM maven:3.10.2-eclipse-temurin-27@sha256:f290c21ed5f807f94c4d9cb4bfd7d73fa2be3b3905ee508130352935eea0e23f AS build
WORKDIR /src
COPY pom.xml ./
COPY src src
RUN mvn -B -q -DskipTests package && cp target/lendloop-*.jar /src/app.jar

FROM eclipse-temurin:17-jre
RUN useradd --system --uid 10001 --no-create-home app
WORKDIR /app
COPY --from=build /src/app.jar app.jar
USER app
ENV SPRING_PROFILES_ACTIVE=prod \
    PORT=8080 \
    JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75"
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
