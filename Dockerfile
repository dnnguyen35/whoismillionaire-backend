# syntax=docker/dockerfile:1
FROM eclipse-temurin:21-jdk-alpine AS build

WORKDIR /build
COPY mvnw pom.xml ./
COPY .mvn/ .mvn/
RUN chmod +x mvnw

# Resolve build dependencies before copying frequently changed source files.
RUN --mount=type=cache,id=gambleking-maven-java21,target=/root/.m2,sharing=locked \
    mkdir -p target \
    && ./mvnw -B -ntp dependency:go-offline > target/dependencies.log 2>&1 \
    || { tail -n 80 target/dependencies.log; exit 1; }

COPY src/ src/
RUN --mount=type=cache,id=gambleking-maven-java21,target=/root/.m2,sharing=locked \
    ./mvnw -B -ntp verify > target/verify.log 2>&1 \
    || { tail -n 80 target/verify.log; exit 1; }; \
    tail -n 25 target/verify.log

# Export tested build outputs without changing the default runtime target.
FROM scratch AS ci-artifacts
COPY --from=build /build/target/gambleking-backend-0.0.1-SNAPSHOT.jar /app.jar
COPY --from=build /build/target/surefire-reports/TEST-*.xml /surefire-reports/
COPY --from=build /build/target/verify.log /verify.log

FROM eclipse-temurin:21-jre-alpine AS runtime

RUN apk add --no-cache curl \
    && addgroup -S -g 10001 app \
    && adduser -S -D -u 10001 -G app app \
    && mkdir -p /app \
    && chown 10001:10001 /app

WORKDIR /app
COPY --from=build --chown=10001:10001 /build/target/gambleking-backend-0.0.1-SNAPSHOT.jar /app/app.jar

ENV SPRING_PROFILES_ACTIVE=prod
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
