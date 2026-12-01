# Build context is the repo root (the parent pom is needed).
FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
COPY sut/pom.xml sut/
COPY engine/pom.xml engine/
RUN mvn -q -pl sut dependency:go-offline
COPY sut/src sut/src
RUN mvn -q -pl sut package -DskipTests

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
COPY --from=build /src/sut/target/sut-exec.jar app.jar
EXPOSE 8081
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
