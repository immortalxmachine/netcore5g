# Runtime image for the upf service.
# The jar is built OUTSIDE Docker first (./mvnw -B package -DskipTests), which keeps
# images small and builds fast: the image only needs a JRE, not Maven or a JDK.
FROM eclipse-temurin:17-jre
# curl is used only by the container health check
RUN apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/*
# run as a non-root user (least privilege)
RUN useradd --system --uid 10001 app
WORKDIR /app
COPY target/upf.jar app.jar
USER app
EXPOSE 8084 8805 2152/udp 2153/udp
# -XX:MaxRAMPercentage makes the JVM respect the container's memory limit
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
