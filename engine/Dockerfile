# Build context is the repo root: the engine jar also packages db/migration,
# requirements/ and eval/prompts/ from there. -am also builds the sut module,
# which the engine's end-to-end test depends on.
FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
COPY sut/pom.xml sut/
COPY engine/pom.xml engine/
COPY sut/src sut/src
COPY engine/src engine/src
COPY db db
COPY requirements requirements
COPY eval/prompts eval/prompts
RUN mvn -q -pl engine -am package -DskipTests

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
COPY --from=build /src/engine/target/engine.jar app.jar
# Hand-written fixture tests and cached LLM responses are read from disk at runtime.
COPY engine/fixtures /app/fixtures
COPY eval/cache /app/eval/cache
ENV FIXTURES_DIR=/app/fixtures LLM_CACHE_DIR=/app/eval/cache
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
