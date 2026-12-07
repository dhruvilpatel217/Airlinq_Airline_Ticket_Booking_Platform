# syntax=docker/dockerfile:1
#
# One Dockerfile for every AirLinq service. docker-compose.yml passes MODULE (e.g. booking-service).
#
# Stage 1 compiles ALL modules once. Because the stage is identical for every service, BuildKit
# builds it a single time and reuses it; the Maven repository is kept in a cache mount, so later
# builds only download what changed.

FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /workspace
COPY pom.xml ./
COPY services ./services
RUN --mount=type=cache,target=/root/.m2 mvn -B -q -DskipTests package

# Stage 2: small runtime image with just the JRE and one executable jar.
FROM eclipse-temurin:21-jre
ARG MODULE
RUN groupadd --system app && useradd --system --gid app --uid 10001 app
WORKDIR /app
COPY --from=build /workspace/services/${MODULE}/target/*.jar /app/app.jar
USER app
# Container-aware heap sizing; serial GC keeps the footprint small for 10 JVMs on one machine.
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+UseSerialGC -XX:TieredStopAtLevel=1"
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
