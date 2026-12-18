FROM eclipse-temurin:21.0.13.1_2-jdk-noble@sha256:a14f6874e06bff96fbb3eba067a30fdb3581cf6ec59e1666b0e32b8635242138 AS build
WORKDIR /build
# Without unzip the Wrapper switches to tar.gz, which has a different checksum.
RUN apt-get update && apt-get install -y --no-install-recommends unzip
COPY --chmod=755 mvnw .
COPY .mvn/wrapper/maven-wrapper.properties .mvn/wrapper/
COPY pom.xml .
COPY analytics-service/pom.xml analytics-service/
COPY analytics-service/src/main analytics-service/src/main
# Docker-dependent tests run separately on the host.
RUN --mount=type=cache,id=linkpulse-maven,target=/root/.m2,sharing=locked \
    ./mvnw -B -ntp -f analytics-service/pom.xml -Dmaven.test.skip=true package

FROM eclipse-temurin:21.0.13.1_2-jre-noble@sha256:db4cf61361c5cea7f09b6bbfecfc909f5be488e00f8fb03a17c4426df1e05a25
WORKDIR /app
COPY --from=build /build/analytics-service/target/analytics-service-0.1.0-SNAPSHOT.jar app.jar
USER 10001:10001
EXPOSE 8081
ENV MANAGEMENT_ENDPOINT_HEALTH_PROBES_ENABLED=true \
    MANAGEMENT_ENDPOINT_HEALTH_GROUP_READINESS_INCLUDE=readinessState,db \
    MANAGEMENT_ENDPOINT_HEALTH_GROUP_BROKER_INCLUDE=rabbit \
    MANAGEMENT_ENDPOINT_HEALTH_GROUP_DATABASE_INCLUDE=db
HEALTHCHECK --interval=15s --timeout=5s --start-period=45s --retries=3 \
    CMD curl -fsS --max-time 4 "http://127.0.0.1:${ANALYTICS_SERVICE_PORT:-8081}/actuator/health/readiness" >/dev/null || exit 1
ENTRYPOINT ["java", "-jar", "app.jar"]
