# syntax=docker/dockerfile:1.7
# One Dockerfile for every service: docker build --build-arg SERVICE=post-service .
# (docker-compose.yml passes SERVICE for each one)

# ---- build: compile the chosen module and the modules it depends on (common) ----
FROM maven:3.9-eclipse-temurin-21 AS build
ARG SERVICE
WORKDIR /src
COPY . .
# The cache mount keeps ~/.m2 between builds, so dependencies download once, not per image
RUN --mount=type=cache,target=/root/.m2 \
    mvn -B -q -pl "${SERVICE}" -am package -DskipTests \
 && cp "${SERVICE}"/target/*.jar /app.jar \
 && java -Djarmode=tools -jar /app.jar extract --layers --launcher --destination /extracted

# ---- runtime: JRE only, non-root, layers ordered from least to most often changed ----
FROM eclipse-temurin:21-jre-alpine
RUN addgroup -S app && adduser -S app -G app \
 && mkdir -p /app/uploads/images && chown -R app:app /app
WORKDIR /app
# Rebuilding after a code change only replaces the last layer; the ~100 MB of
# dependencies below stay cached on the host and in the registry
COPY --from=build /extracted/dependencies/ ./
COPY --from=build /extracted/spring-boot-loader/ ./
COPY --from=build /extracted/snapshot-dependencies/ ./
COPY --from=build /extracted/application/ ./
USER app
# Size the heap from the container's memory limit, not the host's RAM
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75"
ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]
