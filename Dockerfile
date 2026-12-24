# Build stage
FROM maven:3.9-eclipse-temurin-17 AS builder
WORKDIR /app
COPY pom.xml .
RUN mvn -B dependency:go-offline
COPY src ./src
RUN mvn -B package -DskipTests

# Runtime stage: no secrets are copied into the image.
# Configuration is provided exclusively through environment variables.
FROM eclipse-temurin:17-jre
WORKDIR /app
RUN useradd --system --no-create-home appuser
COPY --from=builder /app/target/*.jar ./app.jar
USER appuser
ENV PORT=3000
# Heap plafonné pour Render Free (512 Mo).
ENV JAVA_TOOL_OPTIONS="-Xmx320m -XX:+UseSerialGC"
EXPOSE 3000
ENTRYPOINT ["java", "-jar", "app.jar"]
