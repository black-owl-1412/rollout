# syntax=docker/dockerfile:1
# One image for the demo: the server (serving the dashboard), the flags-as-code CLI and the demo shop.

FROM node:22-alpine AS dashboard
WORKDIR /src
# The dashboard bundles the Node SDK's evaluator from source.
COPY sdk-js/src sdk-js/src
COPY dashboard/package.json dashboard/package-lock.json dashboard/
RUN cd dashboard && npm ci --no-audit --no-fund
COPY dashboard dashboard
RUN cd dashboard && npm run build

FROM eclipse-temurin:21-jdk AS java
WORKDIR /src
COPY mvnw pom.xml ./
COPY .mvn .mvn
# Every module's pom is needed for Maven to read the build; only these modules are built.
COPY bench/pom.xml bench/pom.xml
COPY core core
COPY stats stats
COPY sdk-java sdk-java
COPY cli cli
COPY server server
COPY demo demo
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -q package -DskipTests -pl server,cli,demo -am

FROM eclipse-temurin:21-jre
WORKDIR /app
RUN useradd --uid 10001 --no-create-home --shell /usr/sbin/nologin rollout
COPY --from=java /src/server/target/rollout-server.jar server.jar
COPY --from=java /src/cli/target/rollout-cli-*-exec.jar cli.jar
COPY --from=java /src/demo/target/rollout-demo-*-exec.jar shop.jar
COPY --from=dashboard /src/dashboard/dist static
COPY examples examples
USER rollout
ENV SPRING_WEB_RESOURCES_STATIC_LOCATIONS=file:/app/static/
EXPOSE 8080
CMD ["java", "-jar", "server.jar"]
