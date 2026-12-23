# Build:  docker build -t ccsa .   (podman: podman build -t ccsa .)
# Run:    see "Docker" in README.md

FROM docker.io/library/eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY . .
# The Maven wrapper downloads Maven, and ccsa-web downloads its pinned Node.
RUN ./mvnw -B -ntp -pl ccsa-server -am package -DskipTests

FROM docker.io/library/eclipse-temurin:21-jre
# user.home=/data, so the defaults are /data/.claude (mount read-only) and /data/.ccsa (volume).
RUN mkdir -p /data/.claude /data/.ccsa && chown -R 1000:1000 /data
COPY --from=build /src/ccsa-server/target/ccsa.jar /app/ccsa.jar
USER 1000:1000
# Not loopback inside the container, so the API requires a bearer token (CCSA_TOKEN).
ENV SERVER_ADDRESS=0.0.0.0
VOLUME /data/.ccsa
EXPOSE 7878
ENTRYPOINT ["java", "-Duser.home=/data", "-jar", "/app/ccsa.jar"]
