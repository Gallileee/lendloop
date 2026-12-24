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
RUN mvn -B -q -DskipTests package && cp target/lendloop-*.jar /src/app.jar

FROM eclipse-temurin:25-jre@sha256:daac5882d913911e9e6a8636545b89fa774963a97a2f18f57825d288246ff15a
RUN useradd --system --uid 10001 --no-create-home app
WORKDIR /app
COPY --from=build /src/app.jar app.jar
USER app
ENV SPRING_PROFILES_ACTIVE=prod \
    PORT=8080 \
    JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75"
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
