# syntax=docker/dockerfile:1
FROM maven:3.9.11-eclipse-temurin-8 AS build
WORKDIR /source/backend
COPY backend/ ./
RUN --mount=type=cache,id=forgeflow-maven,target=/root/.m2/repository,sharing=locked \
    mvn -B -pl forgeflow-admin -am package

FROM maven:3.9.11-eclipse-temurin-8
WORKDIR /app
RUN groupadd --gid 10001 forgeflow && useradd --uid 10001 --gid forgeflow forgeflow \
    && mkdir -p /runtime /app/logs \
    && chown -R forgeflow:forgeflow /runtime /app
COPY --from=build /source/backend/forgeflow-admin/target/forgeflow-admin.jar /app/forgeflow-admin.jar
COPY backend/sql/ /app/sql/
COPY infra/db/init.sh /app/init-database.sh
COPY infra/docker/backend-ready.sh /app/backend-ready.sh
USER 10001:10001
EXPOSE 8080
ENTRYPOINT []
CMD ["java", "-jar", "/app/forgeflow-admin.jar"]
