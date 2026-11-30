# Runtime image for the traffic-gen service.
# The jar is built OUTSIDE Docker first (./mvnw -B package -DskipTests), which keeps
# images small and builds fast: the image only needs a JRE, not Maven or a JDK.
FROM eclipse-temurin:17-jre
# curl is used only by the container health check
RUN apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/*
# run as a non-root user (least privilege)
RUN useradd --system --uid 10001 app
WORKDIR /app
COPY target/traffic-gen.jar app.jar
USER app
EXPOSE 9000/udp
# traffic-gen is a CLI tool: arguments come from `docker compose run traffic-gen ...`
# -XX:MaxRAMPercentage makes the JVM respect the container's memory limit
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
